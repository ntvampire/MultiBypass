# 2. Архитектура системы MultiBypass

## 2.1. Схема потоков данных

```text
                    [ Android VpnService (TUN 10.10.10.10) ]
                     (routedApps + TELEGRAM_PACKAGES, кроме LAN/Multicast)
                                        │
                            hev-socks5-tunnel (v2.19.1)
                                        │
                        Socks5Dispatcher (127.0.0.1:10800)
               ┌────────────────────────┴────────────────────────┐
               ▼                                                 ▼
      [ TCP-соединения ]                                [ UDP ASSOCIATE ]
       ├─ SmartHosts IP (в Opera) -> Прямой TCP (protect)        │
       ├─ Telegram DC (прозрачно)                      ┌─────────┴─────────┐
       │   ├─ BYEDPI -> 127.0.0.1:1444 (libtgwsproxy)  ▼                   ▼
       │   └─ OPERA  -> 127.0.0.1:1081 (liboperaproxy) [ DNS :53 ]   [ Прочий UDP ]
       └─ Anti-DPI / прочий TCP                     SmartHostsDnsRelay   Прямой сокет
           ├─ ByeDpiController (:1080)              ├─ Type 65 -> NODATA  (protect())
           └─ OperaProxyController (:1081)          ├─ SmartHosts -> SNI IP
                                                    ├─ Anti-DPI -> Clean DoH/DNS
                                                    └─ Прочее -> DNS оператора
```

## 2.2. Ключевые программные модули (`app/src/main/java/com/multibypass/app`)

### Ядро и сеть (`core/`)
- `core/vpn/MultiBypassVpnService.kt` — управление TUN-интерфейсом, маршрутами (`excludeRoute` для LAN и `224.0.0.0/4`), списком `addAllowedApplication` (+ автодобавление `TELEGRAM_PACKAGES` при включённом прозрачном режиме), мониторинг сети (`NetworkCallback`) и перезапуск при смене движка/настроек.
- `core/vpn/Socks5Dispatcher.kt` — асинхронный локальный SOCKS5-диспетчер на порту `10800`: прямое проксирование `SmartHosts` IP в режиме Opera, прозрачная маршрутизация подсетей Telegram (`TelegramIpRanges`) в `libtgwsproxy.so` / `OperaProxyController`, остального TCP в выбранный движок, и перехват UDP-DNS (`UDP :53`).
- `core/byedpi/ByeDpiController.kt` — обёртка над `ByeDpiProxy` (`libbyedpi.so`), генерация раздельных файлов хостов (`domains_antidpi_meta.txt`, `domains_antidpi_general.txt`, `domains_antidpi_clean.txt`), запуск в одно- или мультигрупповом режиме (`-A n`).
- `core/operaproxy/OperaProxyController.kt` — управление нативным Go-бинарником `liboperaproxy.so` (`Alexey71/opera-proxy`) на порту `1081`, настройка региона (`EU`/`AS`/`AM`), `-fake-SNI`, `-proxy-bypass` для доменов РФ и авторезервирование поверх ByeDPI (`-proxy socks5://127.0.0.1:1080`).
- `core/byedpi/PresetStrategies.kt` (`StrategyTester`) — движок автоподбора из 50 стратегий, DoH-клиент проверки, `WakeLock`, уведомление с переходом на экран тестирования (`PendingIntent` -> `MainActivity` + `EXTRA_NAVIGATE_TO`).
- `core/smarthosts/SmartHostsDnsRelay.kt` & `DnsPacketCodec.kt` — разбор/сборка DNS-пакетов (RFC 1035), подавление `TYPE_HTTPS` (`65`), локальный резолвинг `SmartHostsManager`, суффиксный матчинг `CORE_ANTIDPI_ROOT_DOMAINS` и запрос к чистым/операторским DNS через `protect()`.
- `core/smarthosts/SmartHostsManager.kt` — загрузка, иерархический поиск `smart-no-crutch.hosts` и O(1)-проверка IP SNI-релеев `isSmartHostIp()`.
- `core/tgproxy/NativeTgProxy.kt` & `TelegramIpRanges.kt` — прозрачный SOCKS5-демон в `libtgwsproxy.so` (порт `1444`) и фильтр подсетей Telegram (`149.154.*`, `91.108.*`, `95.161.*`, `185.76.151.*`, IPv6).
- `core/watchdog/ServiceWatchdog.kt` — контроль живучести `ByeDpiController` / `OperaProxyController` и прозрачного Telegram SOCKS5 (приостанавливается на время автоподбора).
- `core/lists/ListUpdateManager.kt` — обновление списков с `ntvampire.github.io/MultiBypass` + GitHub Raw fallback + немедленная инвалидация кэшей DNS и ByeDPI.
- `core/updater/AppUpdateManager.kt` — автопроверка релизов GitHub при запуске (`MainScreen`) и в настройках, загрузка APK с прогресс-уведомлением и установка через `FileProvider` + `Intent.ACTION_VIEW`.
- `core/diagnostics/NetworkDiagnostics.kt` — «Сетевой доктор» (проверка активного движка ByeDPI/Opera, DNS, YouTube, SmartHosts и прозрачного Telegram).
- `core/tiles/VpnTileService.kt` — плитка быстрых настроек Android.

### Данные и UI (`data/`, `ui/`)
- `data/repository/SettingsRepository.kt` — хранение настроек в `SharedPreferences` (`CURRENT_DOMAINS_VERSION = 17`), автомиграции (`v16 -> v17`), выбор `TunnelEngine`, параметры `OperaProxyConfig` и `TelegramBypassConfig`.
- `data/model/AppModels.kt` — модели конфигураций, пресеты пакетов `GEOBLOCK_PACKAGES`, `ANTIDPI_PACKAGES`, `TELEGRAM_PACKAGES`.
- `MainActivity.kt` — одноэкранный Compose-хост (`singleTop`), обработка deep-link интентов из уведомлений (`onCreate` + `onNewIntent`).
- `ui/screens/` — `MainScreen.kt`, `AntiDpiGroupScreen.kt`, `AutoStrategyScreen.kt`, `SettingsScreen.kt`.
- `ui/components/` — `AppPickerBottomSheet.kt`, `DiagnosticsDialog.kt`.

## 2.3. Нативные библиотеки и внешний контур
- **C/C++ (`app/src/main/cpp/`)**: `ciadpi` (`libbyedpi.so`), `hev-socks5-tunnel` (`libhev-socks5-tunnel.so`), JNI-обвязка.
- **Rust (`src-rust/`)**: `libtgwsproxy.so` — прозрачный SOCKS5 (`socks.rs` -> WebSocket / Cloudflare WS / TCP fallback) с верификацией TLS через `rustls` + `webpki-roots` (`cargo-ndk`, 16 КБ page-size alignment).
- **Go (`liboperaproxy.so`)**: кросс-компиляция `Alexey71/opera-proxy` под `android/arm64` и `android/arm` (NDK API 28, `-Wl,-z,max-page-size=16384`) в GitHub Actions.
- **Автономный генератор списков (`scripts/update_domains.py` + `seeds/`)**:
  - Запускается ежедневно по расписанию в `.github/workflows/update_domains.yml`.
  - Собирает SmartHosts из первичных источников (`GeoHide EU`, `ImMALWARE`, `AstraCat`, резерв `Noktomezo`) + `seeds/seeds_geoblock.txt`.
  - Собирает Anti-DPI домены из `seeds/seeds_antidpi.txt` + `Flowseal/zapret-discord-youtube`.
  - Выкладывает готовые артефакты и `domains_version.json` в `docs/` и `app/src/main/assets/`.
