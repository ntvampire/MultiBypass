use crate::config::*;
use crate::crypto::xor_mask_in_place;
use crate::{ldebug};
use base64::Engine;
use byteorder::{BigEndian, ByteOrder};
use rand::RngCore;
use rustls::{ClientConfig, RootCertStore};
use rustls_pki_types::ServerName;
use std::collections::HashMap;
use std::net::IpAddr;
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::task::{Context, Poll};
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, BufReader, ReadBuf};
use tokio::net::TcpStream;
use tokio_rustls::client::TlsStream;
use tokio_rustls::TlsConnector;

// ---------------------------------------------------------------------------
// WS opcodes
// ---------------------------------------------------------------------------

pub const OP_TEXT: u8 = 0x1;
pub const OP_BINARY: u8 = 0x2;
pub const OP_CLOSE: u8 = 0x8;
pub const OP_PING: u8 = 0x9;
pub const OP_PONG: u8 = 0xA;

// ---------------------------------------------------------------------------
// TLS config: проверка сертификатов по Mozilla CA (webpki-roots) + session cache
// ---------------------------------------------------------------------------

use once_cell::sync::Lazy;

static TLS_CONFIG: Lazy<Arc<ClientConfig>> = Lazy::new(|| {
    let mut root_store = RootCertStore::empty();
    root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());

    let mut cfg = ClientConfig::builder_with_provider(Arc::new(
        rustls::crypto::ring::default_provider(),
    ))
    .with_safe_default_protocol_versions()
    .expect("valid default TLS protocol versions")
    .with_root_certificates(root_store)
    .with_no_client_auth();
    cfg.resumption = rustls::client::Resumption::in_memory_sessions(100);
    Arc::new(cfg)
});

// ---------------------------------------------------------------------------
// WsHandshakeError
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
pub struct WsHandshakeError {
    pub status_code: i32,
    pub status_line: String,
    pub headers: HashMap<String, String>,
    pub location: String,
}

impl WsHandshakeError {
    pub fn is_redirect(&self) -> bool {
        matches!(self.status_code, 301 | 302 | 303 | 307 | 308)
    }
}

#[derive(Debug)]
pub enum WsError {
    Io(std::io::Error),
    Handshake(WsHandshakeError),
    Timeout,
    Canceled,
    Other(String),
}

impl WsError {
    pub fn compact(&self) -> String {
        match self {
            WsError::Canceled => "canceled".to_string(),
            WsError::Timeout => "timeout".to_string(),
            WsError::Handshake(h) => format!("http {}", h.status_code),
            WsError::Io(e) => {
                if e.kind() == std::io::ErrorKind::TimedOut
                    || e.kind() == std::io::ErrorKind::WouldBlock
                {
                    "timeout".to_string()
                } else {
                    e.to_string()
                }
            }
            WsError::Other(s) => s.clone(),
        }
    }
    pub fn handshake_status(&self) -> Option<i32> {
        if let WsError::Handshake(h) = self {
            Some(h.status_code)
        } else {
            None
        }
    }
    pub fn handshake(&self) -> Option<&WsHandshakeError> {
        if let WsError::Handshake(h) = self {
            Some(h)
        } else {
            None
        }
    }
}

pub fn is_http_status_error(err: &WsError, code: i32) -> bool {
    err.handshake_status() == Some(code)
}

impl From<std::io::Error> for WsError {
    fn from(e: std::io::Error) -> Self {
        WsError::Io(e)
    }
}

// ---------------------------------------------------------------------------
// RawWebSocket
// ---------------------------------------------------------------------------

type WsTlsStream = TlsStream<HelloSplitStream<TcpStream>>;

/// Разрезает первый исходящий TLS ClientHello на 2 отдельные TLS-записи (`0x16`)
/// после 1-го байта имени SNI (аналог `hellosplit.go` в режиме Record) для обхода ТСПУ.
pub struct HelloSplitStream<S> {
    inner: S,
    passthrough: bool,
    checked_hello: bool,
    first_write_done: bool,
    split_buf: Vec<u8>,
    split_offset: usize,
    split_boundary: usize,
    orig_len: usize,
}

impl<S> HelloSplitStream<S> {
    fn new(inner: S, enable_split: bool) -> Self {
        Self {
            inner,
            passthrough: !enable_split,
            checked_hello: !enable_split,
            first_write_done: !enable_split,
            split_buf: Vec::new(),
            split_offset: 0,
            split_boundary: 0,
            orig_len: 0,
        }
    }
}

fn find_tls_sni_name_offset(p: &[u8]) -> Option<usize> {
    const RECORD_HDR: usize = 5;
    if p.len() < RECORD_HDR + 39 || p[0] != 0x16 || p[1] != 0x03 || p[5] != 0x01 {
        return None;
    }
    let sid_len = *p.get(RECORD_HDR + 38)? as usize;
    let mut pos = RECORD_HDR + 39 + sid_len;
    if pos + 2 > p.len() {
        return None;
    }
    let cs_len = BigEndian::read_u16(&p[pos..pos + 2]) as usize;
    pos += 2 + cs_len;
    if pos + 1 > p.len() {
        return None;
    }
    let comp_len = *p.get(pos)? as usize;
    pos += 1 + comp_len;
    if pos + 2 > p.len() {
        return None;
    }
    let ext_len = BigEndian::read_u16(&p[pos..pos + 2]) as usize;
    pos += 2;
    let ext_end = std::cmp::min(pos + ext_len, p.len());
    while pos + 4 <= ext_end {
        let ext_type = BigEndian::read_u16(&p[pos..pos + 2]);
        let item_len = BigEndian::read_u16(&p[pos + 2..pos + 4]) as usize;
        pos += 4;
        if pos + item_len > ext_end {
            return None;
        }
        if ext_type == 0x0000 {
            if item_len < 5 {
                return None;
            }
            let name_len = BigEndian::read_u16(&p[pos + 3..pos + 5]) as usize;
            if 5 + name_len > item_len || name_len < 2 {
                return None;
            }
            return Some(pos + 5);
        }
        pos += item_len;
    }
    None
}

fn split_client_hello_records(p: &[u8]) -> Option<(Vec<u8>, usize)> {
    const RECORD_HDR: usize = 5;
    if p.len() < RECORD_HDR + 2 || p[0] != 0x16 || p[1] != 0x03 || p[5] != 0x01 {
        return None;
    }
    let rec_len = BigEndian::read_u16(&p[3..5]) as usize;
    if RECORD_HDR + rec_len != p.len() {
        return None;
    }
    let cut = find_tls_sni_name_offset(p)
        .map(|s| s + 1)
        .filter(|&c| c > RECORD_HDR && c < p.len())
        .unwrap_or(RECORD_HDR + 1);
    let first_payload = &p[RECORD_HDR..cut];
    let second_payload = &p[cut..];
    if first_payload.is_empty() || second_payload.is_empty() {
        return None;
    }

    let mut out = Vec::with_capacity(p.len() + RECORD_HDR);
    out.extend_from_slice(&p[..3]);
    out.extend_from_slice(&(first_payload.len() as u16).to_be_bytes());
    out.extend_from_slice(first_payload);
    let boundary = out.len();

    out.extend_from_slice(&p[..3]);
    out.extend_from_slice(&(second_payload.len() as u16).to_be_bytes());
    out.extend_from_slice(second_payload);
    Some((out, boundary))
}

impl<S: AsyncRead + Unpin> AsyncRead for HelloSplitStream<S> {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<std::io::Result<()>> {
        Pin::new(&mut self.inner).poll_read(cx, buf)
    }
}

impl<S: AsyncWrite + Unpin> AsyncWrite for HelloSplitStream<S> {
    fn poll_write(
        self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<std::io::Result<usize>> {
        let this = self.get_mut();
        if this.passthrough || this.first_write_done {
            return Pin::new(&mut this.inner).poll_write(cx, buf);
        }
        if !this.checked_hello {
            this.checked_hello = true;
            if let Some((out, boundary)) = split_client_hello_records(buf) {
                this.split_buf = out;
                this.split_boundary = boundary;
                this.orig_len = buf.len();
            } else {
                this.first_write_done = true;
            }
        }

        if this.first_write_done {
            return Pin::new(&mut this.inner).poll_write(cx, buf);
        }

        while this.split_offset < this.split_buf.len() {
            let off = this.split_offset;
            let end = if off < this.split_boundary {
                this.split_boundary
            } else {
                this.split_buf.len()
            };
            match Pin::new(&mut this.inner).poll_write(cx, &this.split_buf[off..end]) {
                Poll::Pending => return Poll::Pending,
                Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
                Poll::Ready(Ok(0)) => {
                    return Poll::Ready(Err(std::io::Error::new(
                        std::io::ErrorKind::WriteZero,
                        "write zero during hello split",
                    )))
                }
                Poll::Ready(Ok(n)) => {
                    this.split_offset += n;
                }
            }
        }

        this.first_write_done = true;
        this.split_buf = Vec::new();
        Poll::Ready(Ok(this.orig_len))
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<std::io::Result<()>> {
        Pin::new(&mut self.inner).poll_flush(cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<std::io::Result<()>> {
        Pin::new(&mut self.inner).poll_shutdown(cx)
    }
}

pub struct RawWebSocket {
    reader: tokio::sync::Mutex<BufReader<tokio::io::ReadHalf<WsTlsStream>>>,
    writer: tokio::sync::Mutex<tokio::io::WriteHalf<WsTlsStream>>,
    pub closed: AtomicBool,
}

impl RawWebSocket {
    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::Relaxed)
    }

    pub async fn send(&self, data: &[u8]) -> Result<(), WsError> {
        if self.is_closed() {
            return Err(WsError::Other("WebSocket closed".to_string()));
        }
        let frame = build_frame(OP_BINARY, data, true);
        self.write_frame(&frame, WS_WRITE_TIMEOUT).await
    }

    pub async fn send_batch(&self, parts: &[Vec<u8>]) -> Result<(), WsError> {
        if self.is_closed() {
            return Err(WsError::Other("WebSocket closed".to_string()));
        }
        let mut writer = self.writer.lock().await;
        for part in parts {
            let frame = build_frame(OP_BINARY, part, true);
            match tokio::time::timeout(WS_WRITE_TIMEOUT, writer.write_all(&frame)).await {
                Ok(Ok(())) => {}
                Ok(Err(e)) => {
                    self.closed.store(true, Ordering::Relaxed);
                    return Err(WsError::Io(e));
                }
                Err(_) => {
                    self.closed.store(true, Ordering::Relaxed);
                    return Err(WsError::Timeout);
                }
            }
        }
        Ok(())
    }

    pub async fn send_ping(&self) -> Result<(), WsError> {
        if self.is_closed() {
            return Err(WsError::Other("WebSocket closed".to_string()));
        }
        let frame = build_frame(OP_PING, &[], true);
        self.write_frame(&frame, WS_CONTROL_TIMEOUT).await
    }

    async fn write_frame(&self, frame: &[u8], timeout: Duration) -> Result<(), WsError> {
        let mut writer = self.writer.lock().await;
        let res = if timeout > Duration::ZERO {
            tokio::time::timeout(timeout, writer.write_all(frame)).await
        } else {
            Ok(writer.write_all(frame).await)
        };
        match res {
            Ok(Ok(())) => Ok(()),
            Ok(Err(e)) => {
                self.closed.store(true, Ordering::Relaxed);
                Err(WsError::Io(e))
            }
            Err(_) => {
                self.closed.store(true, Ordering::Relaxed);
                Err(WsError::Timeout)
            }
        }
    }

    // Recv обрабатывает контрольные фреймы (как Go Recv)
    pub async fn recv(&self) -> Result<Vec<u8>, WsError> {
        while !self.is_closed() {
            let (opcode, payload) = match self.read_frame().await {
                Ok(v) => v,
                Err(e) => {
                    self.closed.store(true, Ordering::Relaxed);
                    return Err(e);
                }
            };
            match opcode {
                OP_CLOSE => {
                    self.closed.store(true, Ordering::Relaxed);
                    let mut close_payload = payload;
                    if close_payload.len() > 2 {
                        close_payload.truncate(2);
                    }
                    let reply = build_frame(OP_CLOSE, &close_payload, true);
                    let _ = self.write_frame(&reply, WS_CONTROL_TIMEOUT).await;
                    return Err(WsError::Io(std::io::Error::new(
                        std::io::ErrorKind::UnexpectedEof,
                        "EOF",
                    )));
                }
                OP_PING => {
                    let pong = build_frame(OP_PONG, &payload, true);
                    let _ = self.write_frame(&pong, WS_CONTROL_TIMEOUT).await;
                    continue;
                }
                OP_PONG => continue,
                OP_TEXT | OP_BINARY => return Ok(payload),
                _ => {}
            }
        }
        Err(WsError::Io(std::io::Error::new(
            std::io::ErrorKind::UnexpectedEof,
            "EOF",
        )))
    }

    pub async fn close(&self) {
        if self.closed.swap(true, Ordering::Relaxed) {
            return;
        }
        let frame = build_frame(OP_CLOSE, &[], true);
        let _ = self.write_frame(&frame, WS_CONTROL_TIMEOUT).await;
        // Skipping writer.shutdown().await to avoid hanging on dead connections
    }

    // recv с дедлайном чтения (для bridge).
    // ВАЖНО: таймаут оборачивает только чтение ОДНОГО фрейма целиком под
    // удержанием lock, чтобы НЕ дропать future посреди read_exact (иначе
    // теряются уже прочитанные байты BufReader → рассинхрон потока).
    pub async fn recv_with_timeout(&self, dur: Duration) -> Result<Vec<u8>, WsError> {
        loop {
            if self.is_closed() {
                return Err(WsError::Io(std::io::Error::new(
                    std::io::ErrorKind::UnexpectedEof,
                    "EOF",
                )));
            }
            let frame = {
                let mut reader = self.reader.lock().await;
                match tokio::time::timeout(dur, read_frame_locked(&mut reader)).await {
                    Ok(Ok(v)) => v,
                    Ok(Err(e)) => {
                        self.closed.store(true, Ordering::Relaxed);
                        return Err(e);
                    }
                    Err(_) => return Err(WsError::Timeout),
                }
            };
            let (opcode, payload) = frame;
            match opcode {
                OP_CLOSE => {
                    self.closed.store(true, Ordering::Relaxed);
                    let mut close_payload = payload;
                    if close_payload.len() > 2 {
                        close_payload.truncate(2);
                    }
                    let reply = build_frame(OP_CLOSE, &close_payload, true);
                    let _ = self.write_frame(&reply, WS_CONTROL_TIMEOUT).await;
                    return Err(WsError::Io(std::io::Error::new(
                        std::io::ErrorKind::UnexpectedEof,
                        "EOF",
                    )));
                }
                OP_PING => {
                    let pong = build_frame(OP_PONG, &payload, true);
                    let _ = self.write_frame(&pong, WS_CONTROL_TIMEOUT).await;
                    continue;
                }
                OP_PONG => continue,
                OP_TEXT | OP_BINARY => return Ok(payload),
                _ => continue,
            }
        }
    }

    async fn read_frame(&self) -> Result<(u8, Vec<u8>), WsError> {
        let mut reader = self.reader.lock().await;
        let mut hdr = [0u8; 2];
        reader.read_exact(&mut hdr).await?;

        let opcode = hdr[0] & 0x0F;
        let mut length = (hdr[1] & 0x7F) as u64;

        if length == 126 {
            let mut buf = [0u8; 2];
            reader.read_exact(&mut buf).await?;
            length = BigEndian::read_u16(&buf) as u64;
        } else if length == 127 {
            let mut buf = [0u8; 8];
            reader.read_exact(&mut buf).await?;
            length = BigEndian::read_u64(&buf);
        }

        let has_mask = (hdr[1] & 0x80) != 0;
        let mut mask_key = [0u8; 4];
        if has_mask {
            reader.read_exact(&mut mask_key).await?;
        }

        const MAX_FRAME_PAYLOAD: u64 = 16 * 1024 * 1024;
        if length > MAX_FRAME_PAYLOAD {
            return Err(WsError::Other(format!("frame too large: {} bytes", length)));
        }
        let mut payload = vec![0u8; length as usize];
        if length > 0 {
            reader.read_exact(&mut payload).await?;
        }
        if has_mask {
            xor_mask_in_place(&mut payload, &mask_key);
        }
        Ok((opcode, payload))
    }
}

// Чтение одного фрейма из уже захваченного reader (без повторного lock).
// Используется recv_with_timeout, чтобы держать lock на всё время чтения фрейма.
async fn read_frame_locked(
    reader: &mut BufReader<tokio::io::ReadHalf<WsTlsStream>>,
) -> Result<(u8, Vec<u8>), WsError> {
    let mut hdr = [0u8; 2];
    reader.read_exact(&mut hdr).await?;

    let opcode = hdr[0] & 0x0F;
    let mut length = (hdr[1] & 0x7F) as u64;

    if length == 126 {
        let mut buf = [0u8; 2];
        reader.read_exact(&mut buf).await?;
        length = BigEndian::read_u16(&buf) as u64;
    } else if length == 127 {
        let mut buf = [0u8; 8];
        reader.read_exact(&mut buf).await?;
        length = BigEndian::read_u64(&buf);
    }

    let has_mask = (hdr[1] & 0x80) != 0;
    let mut mask_key = [0u8; 4];
    if has_mask {
        reader.read_exact(&mut mask_key).await?;
    }

    const MAX_FRAME_PAYLOAD: u64 = 16 * 1024 * 1024;
    if length > MAX_FRAME_PAYLOAD {
        return Err(WsError::Other(format!("frame too large: {} bytes", length)));
    }
    let mut payload = vec![0u8; length as usize];
    if length > 0 {
        reader.read_exact(&mut payload).await?;
    }
    if has_mask {
        xor_mask_in_place(&mut payload, &mask_key);
    }
    Ok((opcode, payload))
}

// ---------------------------------------------------------------------------
// Frame builder (mask=true всегда для клиента)
// ---------------------------------------------------------------------------

pub fn build_frame(opcode: u8, data: &[u8], mask: bool) -> Vec<u8> {
    let length = data.len();
    let fb = 0x80 | opcode;

    let mut header_size = 2;
    if mask {
        header_size += 4;
    }
    if length >= 126 && length < 65536 {
        header_size += 2;
    } else if length >= 65536 {
        header_size += 8;
    }

    let total_size = header_size + length;
    let mut result = vec![0u8; total_size];

    let mut pos = 0;
    result[pos] = fb;
    pos += 1;

    let mut mask_key = [0u8; 4];
    if mask {
        rand::thread_rng().fill_bytes(&mut mask_key);
    }

    if length < 126 {
        let mut lb = length as u8;
        if mask {
            lb |= 0x80;
        }
        result[pos] = lb;
        pos += 1;
    } else if length < 65536 {
        let mut lb = 126u8;
        if mask {
            lb |= 0x80;
        }
        result[pos] = lb;
        pos += 1;
        BigEndian::write_u16(&mut result[pos..], length as u16);
        pos += 2;
    } else {
        let mut lb = 127u8;
        if mask {
            lb |= 0x80;
        }
        result[pos] = lb;
        pos += 1;
        BigEndian::write_u64(&mut result[pos..], length as u64);
        pos += 8;
    }

    if mask {
        result[pos..pos + 4].copy_from_slice(&mask_key);
        pos += 4;
        result[pos..pos + length].copy_from_slice(data);
        xor_mask_in_place(&mut result[pos..pos + length], &mask_key);
    } else {
        result[pos..pos + length].copy_from_slice(data);
    }
    result
}

// ---------------------------------------------------------------------------
// Connection helpers
// ---------------------------------------------------------------------------

fn set_sock_opts(stream: &TcpStream) {
    if TCP_NODELAY {
        let _ = stream.set_nodelay(true);
    }
    // Аналог Go: SetKeepAlive(true)+SetKeepAlivePeriod(30s) — детект мёртвых соединений на мобиле.
    let sock = socket2::SockRef::from(stream);
    let ka = socket2::TcpKeepalive::new().with_time(Duration::from_secs(30));
    let _ = sock.set_tcp_keepalive(&ka);
}

pub fn ws_connect_timeout(timeout: f64) -> Duration {
    if timeout <= 0.0 {
        Duration::from_secs(5)
    } else {
        Duration::from_secs_f64(timeout)
    }
}

pub fn ws_handshake_timeout(total: Duration) -> Duration {
    if total <= Duration::ZERO {
        Duration::from_secs(3)
    } else if total > Duration::from_secs(3) {
        Duration::from_secs(3)
    } else {
        total
    }
}

fn server_name(domain: &str) -> Result<ServerName<'static>, WsError> {
    let trimmed = domain.trim();
    if trimmed.is_empty() {
        return Err(WsError::Other("empty TLS server name".to_string()));
    }
    ServerName::try_from(trimmed.to_string())
        .map_err(|_| WsError::Other(format!("invalid TLS server name: {}", trimmed)))
}

// wsConnectOnce — заголовки 1-в-1 как в Python raw_websocket.py (без User-Agent).
pub async fn ws_connect_once(
    dial_addr: &str,
    domain: &str,
    path: &str,
    timeout: Duration,
) -> Result<RawWebSocket, WsError> {
    ws_connect_once_mode(dial_addr, domain, path, timeout, false).await
}

pub async fn ws_connect_once_mode(
    dial_addr: &str,
    domain: &str,
    path: &str,
    timeout: Duration,
    split_hello: bool,
) -> Result<RawWebSocket, WsError> {
    if dial_addr.is_empty() {
        return Err(WsError::Other("empty dial address".to_string()));
    }
    let sni = server_name(domain)?;

    let target_addr = format!("{}:443", dial_addr);

    let raw_conn = match tokio::time::timeout(timeout, TcpStream::connect(&target_addr)).await {
        Ok(Ok(c)) => c,
        Ok(Err(e)) => return Err(WsError::Io(e)),
        Err(_) => return Err(WsError::Timeout),
    };
    set_sock_opts(&raw_conn);

    let connector = TlsConnector::from(TLS_CONFIG.clone());
    let split_conn = HelloSplitStream::new(raw_conn, split_hello);

    let handshake_timeout = ws_handshake_timeout(timeout);
    let tls_conn =
        match tokio::time::timeout(handshake_timeout, connector.connect(sni, split_conn)).await {
            Ok(Ok(c)) => c,
            Ok(Err(e)) => {
                if e.kind() == std::io::ErrorKind::ConnectionReset {
                    ldebug!(" ws tls reset {} via {}", domain, dial_addr);
                } else {
                    ldebug!(" ws tls fail {} via {}: {}", domain, dial_addr, e);
                }
                return Err(WsError::Io(e));
            }
            Err(_) => {
                ldebug!(" ws tls fail {} via {}: timeout", domain, dial_addr);
                return Err(WsError::Timeout);
            }
        };

    let (read_half, mut write_half) = tokio::io::split(tls_conn);

    // websocket key
    let mut ws_key_bytes = [0u8; 16];
    rand::thread_rng().fill_bytes(&mut ws_key_bytes);
    let ws_key = base64::engine::general_purpose::STANDARD.encode(ws_key_bytes);

    let req = format!(
        "GET {} HTTP/1.1\r\n\
         Host: {}\r\n\
         Upgrade: websocket\r\n\
         Connection: Upgrade\r\n\
         Sec-WebSocket-Key: {}\r\n\
         Sec-WebSocket-Version: 13\r\n\
         Sec-WebSocket-Protocol: binary\r\n\r\n",
        path, domain, ws_key
    );

    match tokio::time::timeout(timeout, write_half.write_all(req.as_bytes())).await {
        Ok(Ok(())) => {}
        Ok(Err(e)) => return Err(WsError::Io(e)),
        Err(_) => return Err(WsError::Timeout),
    }

    let mut bufreader = BufReader::with_capacity(4096, read_half);

    // читаем заголовки строками
    let mut response_lines: Vec<String> = Vec::new();
    let read_result = tokio::time::timeout(timeout, async {
        loop {
            let line = read_line(&mut bufreader).await?;
            let line = line.trim_end_matches(['\r', '\n']).to_string();
            if line.is_empty() {
                break;
            }
            response_lines.push(line);
            if response_lines.len() > 100 {
                return Err(WsError::Other("too many HTTP headers".to_string()));
            }
        }
        Ok::<(), WsError>(())
    })
    .await;

    match read_result {
        Ok(Ok(())) => {}
        Ok(Err(e)) => return Err(e),
        Err(_) => return Err(WsError::Timeout),
    }

    if response_lines.is_empty() {
        return Err(WsError::Handshake(WsHandshakeError {
            status_code: 0,
            status_line: "empty response".to_string(),
            headers: HashMap::new(),
            location: String::new(),
        }));
    }

    let first_line = response_lines[0].clone();
    let parts: Vec<&str> = first_line.splitn(3, ' ').collect();
    let mut status_code = 0;
    if parts.len() >= 2 {
        status_code = parts[1].parse::<i32>().unwrap_or(0);
    }

    if status_code == 101 {
        return Ok(RawWebSocket {
            reader: tokio::sync::Mutex::new(bufreader),
            writer: tokio::sync::Mutex::new(write_half),
            closed: AtomicBool::new(false),
        });
    }

    let mut headers = HashMap::new();
    for hl in &response_lines[1..] {
        if let Some(idx) = hl.find(':') {
            headers.insert(
                hl[..idx].trim().to_lowercase(),
                hl[idx + 1..].trim().to_string(),
            );
        }
    }
    let location = headers.get("location").cloned().unwrap_or_default();
    Err(WsError::Handshake(WsHandshakeError {
        status_code,
        status_line: first_line,
        headers,
        location,
    }))
}

async fn read_line<R: AsyncReadExt + Unpin>(reader: &mut R) -> Result<String, WsError> {
    let mut buf = Vec::with_capacity(128);
    let mut byte = [0u8; 1];
    loop {
        let n = reader.read(&mut byte).await?;
        if n == 0 {
            return Err(WsError::Io(std::io::Error::new(
                std::io::ErrorKind::UnexpectedEof,
                "EOF",
            )));
        }
        buf.push(byte[0]);
        if byte[0] == b'\n' {
            break;
        }
        if buf.len() > 16384 {
            return Err(WsError::Other("header line too long".to_string()));
        }
    }
    Ok(String::from_utf8_lossy(&buf).to_string())
}

// wsConnect: пытается ip, при необходимости резолвит DoH
pub async fn ws_connect(
    ip: &str,
    domain: &str,
    path: &str,
    timeout: f64,
) -> Result<RawWebSocket, WsError> {
    let path = if path.is_empty() { "/apiws" } else { path };
    let attempt_timeout = ws_connect_timeout(timeout);

    let primary_addr = if ip.trim().is_empty() {
        domain.to_string()
    } else {
        ip.trim().to_string()
    };

    match ws_connect_once(&primary_addr, domain, path, attempt_timeout).await {
        Ok(ws) => return Ok(ws),
        Err(e) => {
            if primary_addr == domain && primary_addr.parse::<IpAddr>().is_err() {
                if let Some(resolved) = crate::cfproxy::resolve_doh(domain).await {
                    if !resolved.is_empty() && resolved != primary_addr {
                        return ws_connect_once(&resolved, domain, path, attempt_timeout).await;
                    }
                }
            }
            Err(e)
        }
    }
}

// connectOneWS: перебор доменов
pub async fn connect_one_ws(ip: &str, domains: &[String]) -> Option<RawWebSocket> {
    for d in domains {
        if let Ok(ws) = ws_connect(ip, d, "/apiws", WS_POOL_CONNECT_TIMEOUT).await {
            return Some(ws);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tls_config_initializes_with_webpki_roots() {
        let _cfg = TLS_CONFIG.clone();
    }

    #[test]
    fn server_name_accepts_valid_domains_and_rejects_invalid() {
        assert!(matches!(
            server_name("kws2.web.telegram.org"),
            Ok(ServerName::DnsName(_))
        ));
        assert!(matches!(server_name("yo1nk.app"), Ok(ServerName::DnsName(_))));
        assert!(server_name("").is_err());
        assert!(server_name("   ").is_err());
        assert!(server_name("invalid host name").is_err());
    }

    #[test]
    fn split_client_hello_records_splits_at_sni_without_losing_bytes() {
        let sni = b"kws2.web.telegram.org";
        let sni_item_len = 5 + sni.len();
        let ext_list_len = 4 + sni_item_len;

        let mut body = Vec::new();
        body.extend_from_slice(&[0x03, 0x03]); // client_version
        body.extend_from_slice(&[0x11u8; 32]); // random
        body.push(0x00); // session_id len
        body.extend_from_slice(&2u16.to_be_bytes());
        body.extend_from_slice(&[0x13, 0x01]); // TLS_AES_128_GCM_SHA256
        body.push(0x01); // comp len
        body.push(0x00); // null comp
        body.extend_from_slice(&(ext_list_len as u16).to_be_bytes());
        body.extend_from_slice(&0x0000u16.to_be_bytes()); // SNI ext
        body.extend_from_slice(&(sni_item_len as u16).to_be_bytes());
        body.extend_from_slice(&((sni_item_len - 2) as u16).to_be_bytes());
        body.push(0x00); // host_name type
        body.extend_from_slice(&(sni.len() as u16).to_be_bytes());
        body.extend_from_slice(sni);

        let handshake_len = body.len() as u32;
        let mut record = vec![0x16, 0x03, 0x01];
        let rec_len = (4 + body.len()) as u16;
        record.extend_from_slice(&rec_len.to_be_bytes());
        record.push(0x01); // ClientHello
        record.extend_from_slice(&handshake_len.to_be_bytes()[1..]);
        record.extend_from_slice(&body);

        let (split_out, boundary) = split_client_hello_records(&record).expect("should split");
        assert_eq!(split_out.len(), record.len() + 5);
        assert_eq!(&split_out[..3], &[0x16, 0x03, 0x01]);
        assert_eq!(&split_out[boundary..boundary + 3], &[0x16, 0x03, 0x01]);

        let len1 = BigEndian::read_u16(&split_out[3..5]) as usize;
        let len2 = BigEndian::read_u16(&split_out[boundary + 3..boundary + 5]) as usize;
        assert_eq!(5 + len1, boundary);
        assert_eq!(boundary + 5 + len2, split_out.len());
        assert_eq!(len1 + len2, rec_len as usize);

        let mut reassembled = Vec::new();
        reassembled.extend_from_slice(&split_out[5..boundary]);
        reassembled.extend_from_slice(&split_out[boundary + 5..]);
        assert_eq!(reassembled, &record[5..]);
    }
}