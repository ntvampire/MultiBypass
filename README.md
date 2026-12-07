# MultiBypass for Android

<div align="center">
  <h3>Сетевая утилита раздельной маршрутизации, тестирования устойчивости соединений и анализа транспортных протоколов для Android 9+</h3>

  <p>
    <a href="https://github.com/ntvampire/MultiBypass"><img src="https://img.shields.io/badge/%D0%A1%D1%82%D0%B0%D1%82%D1%83%D1%81-%D0%90%D0%BA%D1%82%D0%B8%D0%B2%D0%B5%D0%BD-brightgreen?style=flat-square" alt="Статус: Активен" /></a>
    <a href="https://github.com/ntvampire/MultiBypass/releases/latest"><img src="https://img.shields.io/github/v/release/ntvampire/MultiBypass?style=flat-square&color=007acc&label=%D0%A0%D0%B5%D0%BB%D0%B8%D0%B7" alt="Последний релиз" /></a>
    <a href="https://github.com/ntvampire/MultiBypass/actions"><img src="https://img.shields.io/github/actions/workflow/status/ntvampire/MultiBypass/release.yml?style=flat-square&label=%D0%A1%D0%B1%D0%BE%D1%80%D0%BA%D0%B0" alt="Статус сборки" /></a>
    <img src="https://img.shields.io/badge/%D0%9F%D0%BB%D0%B0%D1%82%D1%84%D0%BE%D1%80%D0%BC%D0%B0-Android%209%2B-green?style=flat-square&logo=android" alt="Платформа: Android 9+" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/%D0%9B%D0%B8%D1%86%D0%B5%D0%BD%D0%B7%D0%B8%D1%8F-MIT-blue?style=flat-square" alt="Лицензия: MIT" /></a>
  </p>
</div>

---

## ⚠️ Отказ от ответственности / Disclaimer

> [!IMPORTANT]
> **Исключительно в исследовательских, диагностических и образовательных целях (Educational & Research Purpose Only)**
>
> Данное программное обеспечение разработано как инженерный инструмент для:
> - анализа работы сетевых протоколов стека TCP/IP, UDP и DNS (включая RFC 8484 DNS-over-HTTPS);
> - исследования поведения промежуточных сетевых узлов (Middleboxes) при фрагментации и десинхронизации TCP-сегментов;
> - тестирования механизмов избирательной маршрутизации (Split-tunneling) на уровне сетевого стека Android (`VpnService`).
>
> **Ограничение ответственности:**
> 1. Автор проекта не поощряет, не призывает и не одобряет использование данного программного обеспечения для совершения противоправных действий или нарушения законодательства какой-либо юрисдикции.
> 2. Программное обеспечение предоставляется на условиях **«AS IS» («Как есть»)**, без каких-либо явных или подразумеваемых гарантий пригодности для конкретных целей.
> 3. Вся ответственность за сценарии практического применения программы возлагается исключительно на конечного пользователя.
> 4. Проект является некоммерческой интеграционной сборкой независимых открытых компонентов (Open Source) и не содержит вредоносного программного кода.

---

## 🌟 Основные функциональные модули

### 1. Обход DPI (Десинхронизация TCP/TLS)
- Низкоуровневая десинхронизация пакетов на базе нативного движка ByeByeDPI (`ciadpi`): нарезка TLS-записей (`--tlsrec 1+s`), изменение порядка следования сегментов (`--disorder 1`), подделка SNI (`--fake-sni google.com`) и защита от глубокого сигнатурного анализа DPI.
- **Прозрачная передача QUIC (UDP 443)**: прямая передача через защищенный сокет обеспечивает стабильный стриминг историй Instagram, видео Reels и потоков YouTube без задержек и прерываний.
- **Автоподбор стратегий (Benchmark)**: встроенный циклический замер задержки (RTT, latency в мс) к контрольным мобильным узлам (интерфейс YouTube, потоковые серверы Googlevideo, Instagram) и применение наиболее эффективного пресета в один клик.
- Точечная фильтрация: десинхронизация применяется строго к проблемным доменам, отечественные сервисы передаются прозрачно без искажения пакетов.

### 2. Обход Telegram (Прозрачный режим внутри VPN)
- Полностью прозрачный перехват трафика Telegram (`TELEGRAM_PACKAGES`) на уровне TUN-интерфейса (`Socks5Dispatcher`) без необходимости прописывать прокси или секрет в самом клиенте Telegram.
- В режиме **ByeByeDPI** трафик подсетей Telegram (`149.154.*`, `91.108.*`, `95.161.*`, `185.76.151.*`) автоматически уходит на прозрачный SOCKS5-вход `libtgwsproxy.so` (`127.0.0.1:1444`) с балансировкой WS / Cloudflare WS / TCP.
- В режиме **Opera Proxy** соединения Telegram прозрачно маршрутизируются через туннель Opera Proxy выбранного региона.

### 3. Туннельный движок Opera Proxy (`liboperaproxy.so`)
- Переключаемый нативный движок **`Alexey71/opera-proxy`** (Go, SOCKS5 на `127.0.0.1:1081`) для сетей, где TCP-десинхронизация заблокирована.
- Выбор локации (`EU`, `AS`, `AM`), опциональный `-fake-SNI`, автоматический обход российских доменов (`-proxy-bypass *.ru,*.su,*.xn--p1ai`) и сохранение прямой работы `SmartHosts`.

### 3. Обход геоблока (SmartHosts & DNS-релей)
- Локальная прозрачная маршрутизация (0 мс) зарубежных сервисов с санкционными ограничениями (ChatGPT, Claude, Gemini, Adobe, Canva и др.) на проверенные европейские SNI-шлюзы.
- **Автоматизированный серверный пайплайн**: база хостов ежедневно загружается в репозиторий через GitHub Actions, очищается от несовместимых адресов (4PDA, Google Sign-In `apis.google.com`, поисковые подсказки `suggestqueries.google.com`, ресурсы зоны `.ru`/`.by`) и централизованно раздается с GitHub Pages (`ntvampire.github.io/MultiBypass`).
- **Тройное резервирование**: клиент загружает обновления списков с GitHub Pages с автоматическим резервным переходом на raw-репозиторий и апстрим при сетевых сбоях.
- Все остальные DNS-запросы направляются напрямую в нативный DNS оператора связи через защищенный сокет (`protect()`), сохраняя максимальную скорость и совместимость с банковскими клиентами и государственными порталами.

### 4. Бесшовный хэндовер сетей (Wi-Fi ↔ Мобильная сеть)
- Мониторинг сетевых интерфейсов на уровне `NetworkCallback`: при переключении между Wi-Fi и сотовой сетью стек мгновенно сбрасывает зависшие сокеты и обновляет сетевые маршруты без прерывания пользовательских сессий.

### 5. Сетевой доктор и диагностика
- Экспресс-проверка сетевого окружения в один клик: замер пинга, проверка доступности локальных шлюзов и качества десинхронизации TCP.

### 6. Избирательная маршрутизация (Split-Tunneling)
- Возможность выбора конкретных приложений устройства для изоляции в защищенном туннеле (`addAllowedApplication`). Невыбранные программы работают напрямую через физическую сеть оператора без накладных расходов.

---

## 📥 Загрузка (Сборки APK)

Готовые скомпилированные и подписанные пакеты актуальной версии всегда доступны на странице последнего опубликованного релиза:  
👉 **[Скачать последнюю версию MultiBypass на GitHub Releases](https://github.com/ntvampire/MultiBypass/releases/latest)**

Доступные установочные пакеты:
- **`MultiBypass-*-arm64-v8a.apk`** — 64-битная архитектура ARM (рекомендуется для подавляющего большинства современных смартфонов и планшетов на Android 9+).
- **`MultiBypass-*-universal.apk`** — универсальный пакет, содержащий нативные библиотеки для всех поддерживаемых архитектур (подходит для любых устройств, включая эмуляторы).
- **`MultiBypass-*-armeabi-v7a.apk`** — 32-битная архитектура ARM для более ранних моделей устройств.

---

## 💖 Сторонние компоненты и благодарности (Credits & Attribution)

Проект **MultiBypass** разработан с интеграцией наработок независимых открытых проектов:

- **[ByeByeDPI (ciadpi)](https://github.com/hufrea/byedpi)** (автор: [@hufrea](https://github.com/hufrea), форки: [@romanvht](https://github.com/romanvht), [@ValdikSS](https://github.com/ValdikSS))  
  Низкоуровневая реализация на C для управления фрагментацией TCP-пакетов, манипуляций с заголовками TLS ClientHello и генерации OOB-данных (`libbyedpi.so`).

- **[hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)** (автор: [@heiher](https://github.com/heiher))  
  Высокопроизводительный транслятор виртуального интерфейса TUN в протокол SOCKS5 (`libhev-socks5-tunnel.so`).

- **[tg-ws-proxy](https://github.com/Flowseal/zapret-discord-youtube)** / **[tg-ws-proxy-rs](https://github.com/valnesfjord/tg-ws-proxy-rs)** (авторы: Flowseal, valnesfjord, amurcanov, coyove)  
  Высокопроизводительный нативный движок инкапсуляции MTProto в WebSocket over TLS и прозрачный SOCKS5-режим (`libtgwsproxy.so`).

- **[opera-proxy](https://github.com/Alexey71/opera-proxy)** (автор: [@Snawoot](https://github.com/Snawoot), форк: [@Alexey71](https://github.com/Alexey71))  
  Локальный SOCKS5-туннель с поддержкой выбора региона, `-fake-SNI` и DoH bootstrap (`liboperaproxy.so`).

- **[RussiaFancyLists](https://github.com/Noktomezo/RussiaFancyLists)** (автор: [@Noktomezo](https://github.com/Noktomezo))  
  База соответствий доменов и адресов (`smart-no-crutch`) для локальной маршрутизации и обхода геоблоков.

- **[zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube)** (автор: [@Flowseal](https://github.com/Flowseal))  
  Базовые списки доменов и узлов для обхода замедлений и фильтрации DPI.

- **[OkHttp & okhttp-dnsoverhttps](https://github.com/square/okhttp)** (Square)  
  Сетевой стек для работы с HTTP-клиентами и DNS-over-HTTPS (RFC 8484).

- **[Jetpack Compose](https://developer.android.com/jetpack/compose)** (Google)  
  Декларативный UI-фреймворк для Android.

---

## 📄 Лицензия

Проект распространяется на условиях свободной лицензии **MIT** (см. файл [LICENSE](LICENSE)).  
Сторонние нативные компоненты (`ciadpi`, `hev-socks5-tunnel`, `libtgwsproxy`) распространяются в соответствии с условиями их оригинальных лицензий (MIT / GPLv3 / Apache 2.0).
