# 4. План разработки и дорожная карта (Roadmap)

## 4.1. Текущая итерация — Переходный релиз `v3.3.3` (завершён)

> [!NOTE]
> Переходный релиз `v3.3.3` успешно опубликован на старом ключе и включает плашку-уведомление для переустановки `v4.0.0` начисто.

| Статус | Этап / Задача | Описание / Компоненты |
| :--- | :--- | :--- |
| ✅ Выполнено | Переработка иконки в строгом плоском стиле | Сплошной графитовый фон `#121417`, строгая двухцветная плоская геометрия (`#29B6F6` маршрутные дуги + `#2ECC71` щит с вырезом) без градиентов и переливов; обновлены векторные XML и все растры `mipmap-*`. |
| ✅ Выполнено | **Этап 1: Надёжность и баги** | 1) Единый список `CORE_ANTIDPI_ROOT_DOMAINS` (`AppModels.kt`).<br>2) Подключение флага `smartHostsConfig.enabled` в `SmartHostsDnsRelay`.<br>3) Подмешивание пользовательских доменов `antiDpiConfig.domains` в `ByeDpiController` и `SmartHostsDnsRelay`.<br>4) Кнопка «Применить стратегии» в `AntiDpiGroupScreen` вместо рестарта на каждую букву.<br>5) Сброс пула соединений DoH при смене сети (`evictAll()`) и корректное закрытие полуоткрытых сокетов в `Socks5Dispatcher`.<br>6) Маскировка секрета Telegram-прокси в логах, вывод динамического `$port`, запрет облачного бэкапа `multibypass_prefs.xml`. |
| ✅ Выполнено | **Этап 2: Безопасность и тесты** | 1) Проверка `responseCode` при загрузке APK в `AppUpdateManager`.<br>2) Проверка `SHA-256` списков по `domains_version.json` и санитизация резервного источника в `ListUpdateManager`.<br>3) Включение R8 (`isMinifyEnabled = true`, `isShrinkResources = true`) и правил ProGuard для `hev.htproxy` / `Gson`.<br>4) Добавление юнит-тестов `CoreLogicTest` (`ByeDpiController`, `AppUpdateManager`, `ListUpdateManager`, общие константы). |
| ✅ Выполнено | **Этап 3.1: Поддержка миграции подписи** | Автоопределение релиза с новой подписью (`version >= 4.0.0` или тег `[NEW_SIGNATURE]`) в `AppUpdateManager`, отображение предупреждения-плашки на `MainScreen` и в `SettingsScreen` со ссылкой на GitHub Releases. |

---

## 4.2. Текущий релиз — `v4.0.0` (Новая приватная подпись)

| Статус | Задача | Описание |
| :--- | :--- | :--- |
| ✅ Выполнено | **Этап 3.2: Смена ключа подписи разработчика** | Сгенерирован новый приватный keystore (RSA 4096, вне Git в `keystore/`), секреты `KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` загружены в GitHub Secrets и `local.properties`, старый `app/release.p12` удалён из репозитория, обновлён `.github/workflows/release.yml`, выпуск `v4.0.0` (`[NEW_SIGNATURE]`). |
| ✅ Выполнено | **Верификация TLS в `libtgwsproxy.so` (Rust)** | Удалён `NoVerify` в `src-rust/ws.rs`, включена проверка цепочки сертификатов и подписей по корневому хранилищу `webpki-roots` (`rustls::RootCertStore`) + добавлены юнит-тесты и автоматическая сборка `.so` через `cargo-ndk` (c флагом `-Wl,-z,max-page-size=16384`) в `.github/workflows/build.yml` и `.github/workflows/release.yml`. |

---

## 4.3. Релиз `v4.1.0` — Бэклог и финализация плана

| Статус | Задача | Описание |
| :--- | :--- | :--- |
| ✅ Выполнено | **Health-check SNI-релеев** | Параллельная TCP `:443` проверка европейских прокси IP в `scripts/update_domains.py`, сортировка по минимальной задержке и отсев недоступных узлов (с безопасным фоллбэком). |
| ✅ Выполнено | **Кнопка остановки автоподбора в уведомлении** | Action «Остановить» (`StrategyStopReceiver` + `StrategyTester.ACTION_STOP_STRATEGY_TEST`) в шторке Android с корректной отменой HTTP-вызовов и восстановлением `ByeDpiController`. |
| ✅ Выполнено | **Экспорт отчёта «Сетевого доктора»** | Включение версии приложения, типа физической сети (`Wi-Fi` / `LTE/5G`), DNS и сводки профилей в `DiagnosticsReport.toPlainText()` + кнопка «Отправить» (`Intent.ACTION_SEND`) в `DiagnosticsDialog`. |

---

## 4.4. Релиз `v4.1.1` — Фикс LTE Telegram Proxy, DNS-петли и безфейковых стратегий ByeByeDPI

| Статус | Задача | Описание |
| :--- | :--- | :--- |
| ✅ Выполнено | **Реанимация Telegram WS Proxy на LTE (`libtgwsproxy.so`)** | В `src-rust/ws.rs` внедрена нарезка `ClientHello` на 2 TLS-записи (`HelloSplitStream`), в `src-rust/cfproxy.rs` удалена гонка `lookup_host` впереди DoH, в `src-rust/proxy.rs` перебор CF-доменов переведён на `JoinSet` + возвращены дефолтные DC IP (`TelegramProxyService.kt`). |
| ✅ Выполнено | **Фикс выбора физического DNS и не-VPN сети** | `SmartHostsDnsRelay.getUpstreamDnsIp()` и `MultiBypassVpnService` строго исключают `TRANSPORT_VPN` и `10.10.10.53` при выборе upstream-сети и DNS. |
| ✅ Выполнено | **Безфейковые стратегии ByeDPI и миграция v16** | Дефолты обновлены на `-r1+s -d1+s -Z` и `-r1+s -s1+s -Z`, расширены мобильные домены `CORE_ANTIDPI_ROOT_DOMAINS` / `seeds_antidpi.txt`, добавлена автомиграция `CURRENT_DOMAINS_VERSION = 16`. |

---

## 4.5. Релиз `v4.1.2` — Хотфикс DoH/TLS Telegram Proxy и устранение нативного краша в автоподборе

| Статус | Задача | Описание |
| :--- | :--- | :--- |
| ✅ Выполнено | **Исправление DoH `/resolve` и `WHOLE -> HelloSplit` TLS в Rust** | Исправлены URL DoH (`dns.google/resolve`, `dns.adguard-dns.com/resolve`), обновлён приоритетный пул живых CF-доменов (`notelega.co.uk`, `pclead.co.uk` и др.), включён режим «сначала целый `ClientHello` (для `188.114.*`), затем `HelloSplit` fallback», ускорен прямой DC fail-fast (`1.5s`). |
| ✅ Выполнено | **Синхронизация JNI `jniStartProxy` / `jniForceClose` и `CarMode`** | В `native-lib.c` и `ByeDpiController.kt` устранён race-condition между остановкой и запуском `ciadpi` при 50 перезапусках, добавлен `android:configChanges` для `uiMode`/Bluetooth, сохранение прогресса каждые 5 стратегий и таймаут `16s` в `PresetStrategies.kt`. |

---

## 4.6. Релиз `v5.0.0` — Прозрачный Telegram, Opera Proxy и UX-улучшения

| Статус | Задача | Описание |
| :--- | :--- | :--- |
| ✅ Выполнено | **Прозрачный режим Telegram (`Zero-Config`)** | Удалены `TelegramProxyService`, плитка и ручная привязка `tg://proxy` (`:1443`). В `src-rust/socks.rs` добавлен прозрачный SOCKS5-вход `StartSocksProxy` (`:1444`, порт `tg-ws-proxy-rs`), `Socks5Dispatcher` и `MultiBypassVpnService` автоматически перехватывают `TELEGRAM_PACKAGES` / подсети Telegram DC/CDN. |
| ✅ Выполнено | **Интеграция `Alexey71/opera-proxy` (`liboperaproxy.so`)** | Сборка Go-бинарника для `arm64-v8a`/`armeabi-v7a` в CI, `OperaProxyController`, переключатель `ByeByeDPI` / `Opera Proxy` на `MainScreen`, выбор локации (`EU`/`AS`/`AM`) и `-fake-SNI`, прямое сохранение IP релеев `SmartHosts` и авторезервирование поверх ByeDPI. |
| ✅ Выполнено | **Автообновление при запуске и фикс UI** | Автопроверка обновлений при открытии `MainScreen` (диалог + карточка), исправлен перенос текста в кнопках (`Пресеты YT`/`IG`, `Автоподбор стратегий`) и карточке фонового подбора (`Открыть`) на `AntiDpiGroupScreen.kt`. |

### Архитектурные инварианты (не нарушать)
- Не пропускать российские сервисы, банки, `4pda.*`, `apis.google.com` и `suggestqueries.google.com` через SNI-релеи или десинхронизацию.
- Не добавлять `com.google.android.gms` в автовыборку приложений и держать `routeAllApps = false` по умолчанию.
- Не смешивать домены Anti-DPI и SmartHosts.
- Не удалять предыдущие релизы и теги на GitHub.
