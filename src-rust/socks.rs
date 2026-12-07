//! Transparent Telegram SOCKS5 listener (no proxy settings required inside Telegram).
//! Ported from `valnesfjord/tg-ws-proxy-rs` (`src/inbound/socks.rs`) to feed directly
//! into MultiBypass's WS Pool -> Direct WS -> Cloudflare WS -> TCP fallback ladder.

use crate::cfproxy::start_cfproxy_refresh;
use crate::config::*;
use crate::crypto::*;
use crate::proxy::{bridge_mtproto_upstream, WsPool};
use crate::{ldebug, linfo, lwarn};
use byteorder::{ByteOrder, LittleEndian};
use std::collections::HashMap;
use std::io::{self, ErrorKind};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio_util::sync::CancellationToken;

const fn v4(a: u8, b: u8, c: u8, d: u8) -> IpAddr {
    IpAddr::V4(Ipv4Addr::new(a, b, c, d))
}

/// Official Telegram production & media DC endpoints (Android tgnet + tdesktop + help.getConfig).
/// Negative DC means media/download endpoint (`-2` = DC2 media).
pub const DC_IPS: &[(i16, IpAddr)] = &[
    // DC 1
    (1, v4(149, 154, 175, 50)),
    (1, v4(149, 154, 175, 51)),
    (1, v4(149, 154, 175, 53)),
    (1, v4(149, 154, 175, 54)),
    (1, v4(149, 154, 175, 55)),
    (-1, v4(149, 154, 175, 52)),
    // DC 2
    (2, v4(149, 154, 167, 41)),
    (2, v4(149, 154, 167, 50)),
    (2, v4(149, 154, 167, 51)),
    (2, v4(149, 154, 167, 220)),
    (2, v4(95, 161, 76, 100)),
    (-2, v4(149, 154, 167, 151)),
    (-2, v4(149, 154, 167, 222)),
    (-2, v4(149, 154, 167, 223)),
    (-2, v4(149, 154, 162, 123)),
    // DC 3
    (3, v4(149, 154, 175, 100)),
    (3, v4(149, 154, 175, 101)),
    (-3, v4(149, 154, 175, 102)),
    // DC 4
    (4, v4(149, 154, 167, 91)),
    (4, v4(149, 154, 167, 92)),
    (-4, v4(149, 154, 164, 250)),
    (-4, v4(149, 154, 166, 120)),
    (-4, v4(149, 154, 166, 121)),
    (-4, v4(149, 154, 167, 118)),
    (-4, v4(149, 154, 165, 111)),
    (-4, v4(149, 154, 165, 136)),
    // DC 5
    (5, v4(91, 108, 56, 100)),
    (5, v4(91, 108, 56, 101)),
    (5, v4(91, 108, 56, 116)),
    (5, v4(91, 108, 56, 126)),
    (5, v4(149, 154, 171, 5)),
    (-5, v4(91, 108, 56, 102)),
    (-5, v4(91, 108, 56, 128)),
    (-5, v4(91, 108, 56, 130)),
    (-5, v4(91, 108, 56, 140)),
    (-5, v4(91, 108, 56, 147)),
    (-5, v4(91, 108, 56, 151)),
    // DC 203 (mapped to DC 2)
    (203, v4(91, 105, 192, 100)),
    // Production IPv6
    (1, IpAddr::V6(Ipv6Addr::new(0x2001, 0xb28, 0xf23d, 0xf001, 0, 0, 0, 0xa))),
    (2, IpAddr::V6(Ipv6Addr::new(0x2001, 0x67c, 0x4e8, 0xf002, 0, 0, 0, 0xa))),
    (3, IpAddr::V6(Ipv6Addr::new(0x2001, 0xb28, 0xf23d, 0xf003, 0, 0, 0, 0xa))),
    (4, IpAddr::V6(Ipv6Addr::new(0x2001, 0x67c, 0x4e8, 0xf004, 0, 0, 0, 0xa))),
    (5, IpAddr::V6(Ipv6Addr::new(0x2001, 0xb28, 0xf23f, 0xf005, 0, 0, 0, 0xa))),
];

fn canonical_ip(ip: IpAddr) -> IpAddr {
    match ip {
        IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                IpAddr::V4(v4)
            } else {
                IpAddr::V6(v6)
            }
        }
        v4 => v4,
    }
}

pub fn is_production_dc(dc: i16) -> bool {
    matches!(dc.unsigned_abs(), 1..=5 | 203)
}

pub fn dc_for_ip(ip: IpAddr) -> Option<i16> {
    let target = canonical_ip(ip);
    DC_IPS
        .iter()
        .find_map(|&(dc, entry)| if entry == target { Some(dc) } else { None })
}

pub fn is_telegram_ip(ip: IpAddr) -> bool {
    match canonical_ip(ip) {
        IpAddr::V4(v4) => {
            let bits = u32::from(v4);
            let cidrs: &[(u32, u8)] = &[
                (u32::from(Ipv4Addr::new(149, 154, 160, 0)), 20),
                (u32::from(Ipv4Addr::new(91, 108, 4, 0)), 22),
                (u32::from(Ipv4Addr::new(91, 108, 8, 0)), 22),
                (u32::from(Ipv4Addr::new(91, 108, 12, 0)), 22),
                (u32::from(Ipv4Addr::new(91, 108, 16, 0)), 22),
                (u32::from(Ipv4Addr::new(91, 108, 20, 0)), 22),
                (u32::from(Ipv4Addr::new(91, 108, 56, 0)), 22),
                (u32::from(Ipv4Addr::new(91, 105, 192, 0)), 23),
                (u32::from(Ipv4Addr::new(95, 161, 64, 0)), 20),
                (u32::from(Ipv4Addr::new(185, 76, 151, 0)), 24),
            ];
            cidrs.iter().any(|&(net, prefix)| {
                let mask = u32::MAX.checked_shl(32 - u32::from(prefix)).unwrap_or(0);
                (bits & mask) == (net & mask)
            })
        }
        IpAddr::V6(v6) => {
            let seg = v6.segments();
            matches!(
                (seg[0], seg[1], seg[2]),
                (0x2001, 0x0b28, 0xf23d | 0xf23f | 0xf23c)
                    | (0x2001, 0x067c, 0x04e8)
                    | (0x2a0a, 0xf280, _)
            )
        }
    }
}

fn invalid(msg: &'static str) -> io::Error {
    io::Error::new(ErrorKind::InvalidData, msg)
}

async fn socks_reply(stream: &mut TcpStream, code: u8) -> io::Result<()> {
    stream
        .write_all(&[5, code, 0, 1, 0, 0, 0, 0, 0, 0])
        .await
}

async fn negotiate_socks5(stream: &mut TcpStream) -> io::Result<(IpAddr, u16, Option<i16>)> {
    let mut greeting = [0u8; 2];
    stream.read_exact(&mut greeting).await?;
    if greeting[0] != 5 {
        return Err(invalid("expected SOCKS5"));
    }

    let nmethods = usize::from(greeting[1]);
    let mut methods = vec![0u8; nmethods];
    stream.read_exact(&mut methods).await?;
    if !methods.contains(&0) {
        let _ = stream.write_all(&[5, 255]).await;
        return Err(invalid("SOCKS5 no-auth required"));
    }
    stream.write_all(&[5, 0]).await?;

    let mut req = [0u8; 4];
    stream.read_exact(&mut req).await?;

    let host: Option<IpAddr> = match req[3] {
        1 => {
            let mut b = [0u8; 4];
            stream.read_exact(&mut b).await?;
            Some(IpAddr::V4(Ipv4Addr::from(b)))
        }
        4 => {
            let mut b = [0u8; 16];
            stream.read_exact(&mut b).await?;
            Some(IpAddr::V6(Ipv6Addr::from(b)))
        }
        3 => {
            let len = usize::from(stream.read_u8().await?);
            let mut b = vec![0u8; len];
            stream.read_exact(&mut b).await?;
            std::str::from_utf8(&b).ok().and_then(|s| s.parse().ok())
        }
        _ => {
            let _ = socks_reply(stream, 8).await;
            return Err(invalid("unsupported SOCKS address type"));
        }
    };

    let port = stream.read_u16().await?;
    if req[0] != 5 || req[2] != 0 {
        let _ = socks_reply(stream, 1).await;
        return Err(invalid("invalid SOCKS5 request"));
    }
    if req[1] != 1 {
        let _ = socks_reply(stream, 7).await;
        return Err(invalid("only SOCKS5 CONNECT is supported"));
    }
    let Some(host) = host else {
        let _ = socks_reply(stream, 4).await;
        return Err(invalid("SOCKS destination must be a literal IP"));
    };

    let ip = canonical_ip(host);
    let mapped_dc = dc_for_ip(ip);
    if mapped_dc.is_none() && !is_telegram_ip(ip) {
        let _ = socks_reply(stream, 2).await;
        return Err(invalid("not a Telegram destination"));
    }

    // Acknowledge CONNECT before reading client MTProto / obfuscated2 payload.
    socks_reply(stream, 0).await?;
    Ok((ip, port, mapped_dc))
}

enum ParsedTransport {
    Mtproto {
        proto: u32,
        proto_bytes: [u8; 4],
        clt_decryptor: TrackedStream,
        clt_encryptor: TrackedStream,
        named_dc: Option<i16>,
    },
    Passthrough {
        prefix: Vec<u8>,
    },
}

async fn read_transparent_transport(stream: &mut TcpStream) -> io::Result<ParsedTransport> {
    let mut header = [0u8; 64];
    stream.read_exact(&mut header[..1]).await?;

    // Un-obfuscated Abridged (single 0xEF prefix byte)
    if header[0] == 0xEF {
        return Ok(ParsedTransport::Mtproto {
            proto: 0xEFEFEFEF,
            proto_bytes: [0xEF, 0xEF, 0xEF, 0xEF],
            clt_decryptor: TrackedStream::passthrough(),
            clt_encryptor: TrackedStream::passthrough(),
            named_dc: None,
        });
    }

    stream.read_exact(&mut header[1..4]).await?;

    // Un-obfuscated Intermediate or PaddedIntermediate
    if header[..4] == [0xEE, 0xEE, 0xEE, 0xEE] || header[..4] == [0xDD, 0xDD, 0xDD, 0xDD] {
        let proto = LittleEndian::read_u32(&header[..4]);
        let mut proto_bytes = [0u8; 4];
        proto_bytes.copy_from_slice(&header[..4]);
        return Ok(ParsedTransport::Mtproto {
            proto,
            proto_bytes,
            clt_decryptor: TrackedStream::passthrough(),
            clt_encryptor: TrackedStream::passthrough(),
            named_dc: None,
        });
    }

    // TLS ClientHello or HTTP(S) traffic (e.g. CDN / media HTTPS fallback): passthrough intact
    let head4 = &header[..4];
    if matches!(
        head4,
        [0x16, 0x03, 0..=4, _]
            | b"GET "
            | b"POST"
            | b"HEAD"
            | b"OPTI"
            | b"CONN"
            | b"PUT "
            | b"DELE"
            | b"PATC"
    ) {
        return Ok(ParsedTransport::Passthrough {
            prefix: header[..4].to_vec(),
        });
    }

    stream.read_exact(&mut header[4..64]).await?;

    // Plain MTProto Full starts with zeroed seqno at bytes [4..8]
    if header[4..8] == [0, 0, 0, 0] {
        return Ok(ParsedTransport::Passthrough {
            prefix: header.to_vec(),
        });
    }

    // Standard raw Obfuscated2 (NO proxy secret hash — direct client handshake)
    let mut clt_decryptor = new_aes_ctr(&header[8..40], &header[40..56]);
    let mut decrypted = header;
    clt_decryptor.xor(&mut decrypted);

    let proto = LittleEndian::read_u32(&decrypted[56..60]);
    if !valid_proto(proto) {
        return Ok(ParsedTransport::Passthrough {
            prefix: header.to_vec(),
        });
    }

    let mut clt_enc_key_iv = [0u8; 48];
    for i in 0..48 {
        clt_enc_key_iv[i] = header[8 + 47 - i];
    }
    let clt_encryptor = new_aes_ctr(&clt_enc_key_iv[..32], &clt_enc_key_iv[32..]);

    let named_raw = LittleEndian::read_i16(&decrypted[60..62]);
    let named_dc = is_production_dc(named_raw).then_some(named_raw);

    let mut proto_bytes = [0u8; 4];
    proto_bytes.copy_from_slice(&decrypted[56..60]);

    Ok(ParsedTransport::Mtproto {
        proto,
        proto_bytes,
        clt_decryptor,
        clt_encryptor,
        named_dc,
    })
}

async fn direct_tcp_passthrough(
    mut client: TcpStream,
    dest_ip: IpAddr,
    port: u16,
    prefix: &[u8],
    cancel_token: CancellationToken,
) {
    let target = (dest_ip, port);
    let mut remote = match tokio::time::timeout(Duration::from_secs(10), TcpStream::connect(target)).await
    {
        Ok(Ok(s)) => s,
        _ => return,
    };
    let _ = remote.set_nodelay(true);
    if !prefix.is_empty() && remote.write_all(prefix).await.is_err() {
        return;
    }
    STATS.connections_passthrough.fetch_add(1, Ordering::Relaxed);
    tokio::select! {
        _ = cancel_token.cancelled() => {}
        _ = tokio::io::copy_bidirectional(&mut client, &mut remote) => {}
    }
}

pub async fn handle_socks_client(
    pool: Arc<WsPool>,
    mut conn: TcpStream,
    cancel_token: CancellationToken,
) {
    STATS.connections_total.fetch_add(1, Ordering::Relaxed);
    STATS.connections_active.fetch_add(1, Ordering::Relaxed);
    struct ActiveGuard;
    impl Drop for ActiveGuard {
        fn drop(&mut self) {
            if STATS.connections_active.load(Ordering::Relaxed) > 0 {
                STATS.connections_active.fetch_sub(1, Ordering::Relaxed);
            }
        }
    }
    let _guard = ActiveGuard;

    let _ = conn.set_nodelay(true);

    let (dest_ip, dest_port, mapped_dc) = match tokio::time::timeout(
        Duration::from_secs(10),
        negotiate_socks5(&mut conn),
    )
    .await
    {
        Ok(Ok(v)) => v,
        Ok(Err(e)) => {
            ldebug!("SOCKS5 handshake rejected: {}", e);
            STATS.connections_bad.fetch_add(1, Ordering::Relaxed);
            return;
        }
        Err(_) => {
            STATS.connections_bad.fetch_add(1, Ordering::Relaxed);
            return;
        }
    };

    let transport = match tokio::time::timeout(
        Duration::from_secs(10),
        read_transparent_transport(&mut conn),
    )
    .await
    {
        Ok(Ok(t)) => t,
        _ => return,
    };

    let label = format!("{}:{}", dest_ip, dest_port);

    match transport {
        ParsedTransport::Passthrough { prefix } => {
            ldebug!("SOCKS5 passthrough {} ({}B peeked)", label, prefix.len());
            direct_tcp_passthrough(conn, dest_ip, dest_port, &prefix, cancel_token).await;
        }
        ParsedTransport::Mtproto {
            proto,
            proto_bytes,
            clt_decryptor,
            clt_encryptor,
            named_dc,
        } => {
            let Some(dc_signed) = mapped_dc.or(named_dc) else {
                lwarn!("SOCKS5 unmapped Telegram {} with no DC header; closing", label);
                STATS.connections_bad.fetch_add(1, Ordering::Relaxed);
                return;
            };

            let is_media = dc_signed < 0;
            let dc = (dc_signed as i32).abs();
            ldebug!("SOCKS5 {} -> DC{}{}", label, dc, if is_media { "m" } else { "" });

            bridge_mtproto_upstream(
                pool,
                conn,
                label,
                dc,
                is_media,
                proto,
                proto_bytes,
                clt_decryptor,
                clt_encryptor,
                cancel_token,
            )
            .await;
        }
    }
}

pub fn default_dc_opt_map() -> HashMap<i32, String> {
    DC_DEFAULT_IPS
        .iter()
        .map(|(&dc, &ip)| (dc, ip.to_string()))
        .collect()
}

pub async fn run_socks_proxy(
    pool: Arc<WsPool>,
    host: String,
    port: u16,
    mut dc_opt_map: HashMap<i32, String>,
    cancel_root: CancellationToken,
    listener: TcpListener,
) -> io::Result<()> {
    if dc_opt_map.is_empty() {
        dc_opt_map = default_dc_opt_map();
    }
    {
        let mut m = DC_OPT.write();
        *m = dc_opt_map.clone();
    }

    start_cfproxy_refresh();

    {
        let p = pool.clone();
        let map = dc_opt_map.clone();
        tokio::spawn(async move {
            p.warmup(&map).await;
        });
    }

    linfo!("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━");
    linfo!("  TG Transparent SOCKS5 запущен");
    linfo!("  Адрес: {}:{}", host, port);

    loop {
        tokio::select! {
            _ = cancel_root.cancelled() => {
                break;
            }
            accept = listener.accept() => {
                match accept {
                    Ok((conn, _)) => {
                        let p = pool.clone();
                        let cancel = cancel_root.child_token();
                        tokio::spawn(async move {
                            handle_socks_client(p, conn, cancel).await;
                        });
                    }
                    Err(_) => continue,
                }
            }
        }
    }

    drop(listener);
    cancel_root.cancel();
    tokio::time::sleep(Duration::from_millis(100)).await;
    pool.close_all().await;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_dc_ip_lookup_and_cidr_matching() {
        assert_eq!(dc_for_ip("149.154.175.50".parse().unwrap()), Some(1));
        assert_eq!(dc_for_ip("149.154.167.220".parse().unwrap()), Some(2));
        assert_eq!(dc_for_ip("149.154.167.222".parse().unwrap()), Some(-2));
        assert_eq!(dc_for_ip("95.161.76.100".parse().unwrap()), Some(2));
        assert_eq!(dc_for_ip("91.105.192.100".parse().unwrap()), Some(203));
        assert_eq!(dc_for_ip("2001:67c:4e8:f002::a".parse().unwrap()), Some(2));
        assert_eq!(dc_for_ip("8.8.8.8".parse().unwrap()), None);

        assert!(is_telegram_ip("149.154.167.51".parse().unwrap()));
        assert!(is_telegram_ip("91.108.56.130".parse().unwrap()));
        assert!(is_telegram_ip("185.76.151.10".parse().unwrap()));
        assert!(!is_telegram_ip("1.1.1.1".parse().unwrap()));
    }

    #[test]
    fn test_tracked_stream_passthrough_is_noop() {
        let mut s = TrackedStream::passthrough();
        let original = b"hello mtproto".to_vec();
        let mut buf = original.clone();
        s.xor(&mut buf);
        assert_eq!(buf, original);
        let mut cloned = s.clone_state();
        cloned.xor(&mut buf);
        assert_eq!(buf, original);
    }
}
