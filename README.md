<div align="center">

# TG WS Proxy для Android

**Локальный MTProto-прокси для Telegram на базе WebSocket и HTTP/2 с интерфейсом Material Design 3**

`2.1 MB · Без VPN и root · Без аналитики · Подпись V2 + V3 · Открытый код`

[![Android CI](https://github.com/requiemxdxd/android-tg-ws-proxy/actions/workflows/android-ci.yml/badge.svg)](https://github.com/requiemxdxd/android-tg-ws-proxy/actions/workflows/android-ci.yml)
[![Release](https://img.shields.io/github/v/release/requiemxdxd/android-tg-ws-proxy?label=%D0%A0%D0%B5%D0%BB%D0%B8%D0%B7)](https://github.com/requiemxdxd/android-tg-ws-proxy/releases)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Pure%20Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

</div>

---

**TG WS Proxy** поднимает лёгкий локальный MTProto-мост прямо на смартфоне (`127.0.0.1:1443`) и перенаправляет трафик Telegram через прямые WebSocket-туннели и сеть Cloudflare — **без VPN**, без перехвата остального трафика устройства и без сторонних бинарников.

Протокольное ядро совместимо с [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) (`v1.12.0`) и полностью реализовано на **чистом Kotlin + OkHttp HTTP/2**.

<p align="center">
  <img src="docs/screenshots/proxy.png" alt="TG WS Proxy — Прокси" width="260" />
  <img src="docs/screenshots/settings.png" alt="TG WS Proxy — Настройки" width="260" />
  <img src="docs/screenshots/about.png" alt="TG WS Proxy — О приложении" width="260" />
</p>

---

## Содержание

- [Возможности](#возможности)
- [Цепочка маршрутизации](#цепочка-маршрутизации)
- [Установка и запуск](#установка-и-запуск)
- [Автоматизация (MacroDroid / Tasker)](#автоматизация-macrodroid--tasker)
- [Решение частых проблем](#решение-частых-проблем)
- [Сборка из исходников](#сборка-из-исходников)
- [Структура проекта](#структура-проекта)
- [Лицензия и благодарности](#лицензия-и-благодарности)

---

## Возможности

| Категория | Что умеет приложение |
| :--- | :--- |
| **Чистое ядро** | 100% Kotlin + OkHttp HTTP/2 с изолированными пулами потоков (`ProxyDispatchers`) — без Python, Rust, JNA и нативных `.so`-библиотек (~2.1 MB APK) |
| **Ускорение медиа** | Выделенный пул **Cloudflare HTTP/2 (`CfH2Pool`)** (12 потоков / 12 МБ на канал, буферы `128–256 КБ`), склейка кадров при отправке и распределение параллельных видео-потоков сразу по нескольким доменам Cloudflare |
| **Стабильность отправки** | Сторожевой контроль записи и ACK (10–12 с только при реальной отдаче ≥ 32 КБ), защита от взаимной блокировки сокетов, троттлинг спама битых handshake и авто-карантин сбойного `WS Pool` |
| **Автоподбор маршрутов** | Параллельная волновая проверка доменов Cloudflare и режимов **TLS Split (`Авто` / `Rec` / `SNI` / `2B`)** с сохранением гонки **Happy Eyeballs** (`2.0 с`), быстрый старт ~`0.6 с` на рабочем `CF 443` и фиксация порта `80` при блокировке 443 |
| **Защита от фантомных зависаний** | `HealthMonitor` при возврате в Telegram мгновенно сбрасывает протухшие сокеты, а **WebSocket Ping/Pong + Watchdog** рвёт «зомби»-соединения без длинных таймаутов |
| **Умный сон и батарея** | Без `PARTIAL_WAKE_LOCK`: через 60 с тишины при выключенном экране пулы и H2-линии усыпляются (`SCREEN_OFF`), а при включении экрана (`SCREEN_ON`) активный пул прогревается заранее |
| **Fake TLS (`ee`-секрет)** | Опциональная маскировка локального handshake с произвольным SNI-доменом |
| **Смена сети без обрывов** | `NetworkMonitor` (800 мс дебаунс) при переходе Wi-Fi ↔ мобильная сеть сбрасывает пулы, 20-минутный DNS-кэш и TLS 1.3 PSK-сессии и запускает автоподбор под нового оператора |
| **Автоматизация** | Внешние Broadcast Intent (`START` / `STOP` / `TOGGLE` / `RESTART`) для **MacroDroid**, **Tasker** и `adb`, плитка **Quick Settings Tile** и автозапуск при включении телефона |
| **Material 3 / Material You** | Приглушённая матовая светлая и глубокая тёмная темы с повышенным контрастом Material You, edge-to-edge плавающая панель навигации, морфинг форм (круг → квадрат), концентричные переключатели, `NavigationRail` на планшетах, **8 встроенных палитр** и иконка **Outline Arc** (Android 13+) |
| **Диагностика и обновления** | Замер задержки маршрутов (ms), живые метрики скорости/сессий, поиск по логам и экспорт в `.txt`, структурированный чейнжлог в нижней шторке, автопроверка релизов на GitHub и предзаполненный баг-репорт |

---

## Цепочка маршрутизации

При обращении Telegram к дата-центру (DC) прокси автоматически подбирает рабочий и самый быстрый маршрут:

```text
Telegram (127.0.0.1:1443)
   ├── 1. Прямой WsPool (DC2 / DC4 · 149.154.167.220:443 + SNI fronting)
   ├── 2. Cloudflare HTTP/2 (/api, мультиплексирование медиафайлов)
   ├── 3. Cloudflare WebSocket (TLS 443 → авто-откат на порт 80 при таймауте)
   ├── 4. Cloudflare Worker (wss://{worker}/apiws — при указании своих доменов)
   └── 5. Прямой TCP fallback (с экспоненциальным backoff)
```

---

## Установка и запуск

1. Скачайте последний `TG-WS-Proxy-v*.apk` на странице [**Releases**](https://github.com/requiemxdxd/android-tg-ws-proxy/releases) и установите его на Android 7.0+.
2. На главном экране нажмите большую **кнопку питания**, чтобы запустить локальный прокси.
3. Нажмите **«Подключить в Telegram»** — приложение передаст параметры `tg://proxy?...` напрямую в установленный клиент Telegram (поддерживаются официальный клиент, AyuGram, exteraGram, Nekogram, Cherrygram, Nagram, Nicegram, Forkgram и др.).
4. Если появится плашка **«Работа в фоне»**, нажмите **«Разрешить»** и отключите оптимизацию батареи для приложения, чтобы Android не останавливал сервис при погашенном экране.

> **Совет:** вы также можете добавить плитку **TG WS Proxy** в панель быстрых настроек Android, чтобы включать и отключать прокси из шторки уведомлений.

### Автообновление через Obtainium

Если пользуетесь [**Obtainium**](https://github.com/ImranR98/Obtainium), можно получать обновления напрямую из GitHub Releases:

- [**Добавить TG WS Proxy в Obtainium в один клик**](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.requiemsystems.tgwsproxy%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Frequiemxdxd%2Fandroid-tg-ws-proxy%22%2C%22author%22%3A%22requiemxdxd%22%2C%22name%22%3A%22TG%20WS%20Proxy%22%2C%22preferredApkIndex%22%3A0%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Afalse%2C%5C%22fallbackToOlderReleases%5C%22%3Atrue%2C%5C%22filterReleaseTitlesByRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22filterReleaseNotesByRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22verifyLatestTag%5C%22%3Afalse%2C%5C%22dontSortReleasesList%5C%22%3Afalse%2C%5C%22useLatestAssetDateAsReleaseDate%5C%22%3Afalse%2C%5C%22trackOnly%5C%22%3Afalse%2C%5C%22versionExtractionRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22matchGroupToUse%5C%22%3A%5C%22%5C%22%2C%5C%22versionDetection%5C%22%3Atrue%2C%5C%22releaseDateAsVersion%5C%22%3Afalse%2C%5C%22useVersionCodeAsOSVersion%5C%22%3Afalse%2C%5C%22apkFilterRegEx%5C%22%3A%5C%22TG-WS-Proxy-v.%2A-release%5C%5C%5C%5C.apk%5C%22%2C%5C%22invertAPKFilter%5C%22%3Afalse%2C%5C%22autoApkFilterByArch%5C%22%3Afalse%2C%5C%22appName%5C%22%3A%22TG%20WS%20Proxy%5C%22%2C%5C%22exemptFromBackgroundUpdates%5C%22%3Afalse%2C%5C%22skipUpdateNotifications%5C%22%3Afalse%2C%5C%22about%5C%22%3A%5C%22Local%20MTProto%20WebSocket%20%26%20HTTP%2F2%20proxy%20for%20Telegram%20on%20Android%20%28no%20VPN%2C%20pure%20Kotlin%29.%5C%22%7D%22%7D)
- **Вручную:** вставьте URL `https://github.com/requiemxdxd/android-tg-ws-proxy` или импортируйте конфиг [`docs/obtainium.json`](docs/obtainium.json) (фильтр APK: `TG-WS-Proxy-v.*-release\.apk`).

---

## Автоматизация (MacroDroid / Tasker)

Приложение поддерживает внешние Broadcast Intent, чтобы автоматически включать и выключать прокси при открытии Telegram (через MacroDroid, Tasker, Automate или `adb`). Спасибо **@faliner** за идею!

- **Target / Тип:** `Broadcast` (Широковещательное намерение)
- **Package / Пакет:** `com.requiemsystems.tgwsproxy`

| Action | Действие |
| :--- | :--- |
| `com.requiemsystems.tgwsproxy.START` | Запустить прокси (если ещё не запущен) |
| `com.requiemsystems.tgwsproxy.STOP` | Остановить прокси (если запущен) |
| `com.requiemsystems.tgwsproxy.TOGGLE` | Переключить состояние прокси |
| `com.requiemsystems.tgwsproxy.RESTART` | Перезапустить прокси (или запустить, если остановлен) |

Пример через `adb`:
```bash
adb shell am broadcast -a com.requiemsystems.tgwsproxy.START -p com.requiemsystems.tgwsproxy
```

> **Для Android 12+:** чтобы прокси мог запускаться из фона по Intent, отключите для TG WS Proxy оптимизацию батареи (**Настройки → Батарея → Не ограничивать**).

---

## Решение частых проблем

<details>
<summary><strong>Прокси запущен, но Telegram долго подключается или не грузит медиа</strong></summary>

1. На главном экране нажмите **«Проверить маршруты»** — диагностика покажет, какие пути (`WS Direct`, `WS Fronting`, `CF H2`, `CF WS`) доступны у вашего провайдера и с какой задержкой.
2. Если провайдер режет TLS на порту `443`, прокси автоматически переключится на порт `80` (`CF WS 80`). При желании этот режим можно зафиксировать в **Настройки → Только порт 80 HTTP (`--no-secure`)**.
3. Откройте вкладку **Логи** и включите фильтр **Отладка** — там видно, к какому DC и через какой маршрут уходят соединения.

</details>

<details>
<summary><strong>Прокси самопроизвольно останавливается в фоне</strong></summary>

- Убедитесь, что для приложения отключена оптимизация расхода заряда батареи (**Настройки Android → Приложения → TG WS Proxy → Батарея → Не ограничивать**).
- На прошивках MIUI / HyperOS / ColorOS / Realme UI дополнительно разрешите **Автозапуск** в настройках системы и закрепите уведомление/задачу при необходимости.

</details>

<details>
<summary><strong>Где взять секрет или как включить Fake TLS</strong></summary>

- При первом запуске приложение само генерирует случайный 32-символьный hex-секрет (`dd...`).
- Если нужен `ee`-секрет с маскировкой под домен, укажите домен (например, `google.com`) в поле **Настройки → Маскировка Fake TLS**, сохраните настройки и повторно нажмите **«Подключить в Telegram»**.

</details>

---

## Сборка из исходников

### Окружение
- **JDK:** 17 или 21
- **Gradle:** `9.6.0` (Wrapper включён в репозиторий)
- **Android SDK:** `compileSdk 35`, `minSdk 24`, `targetSdk 35`

### Отладочная сборка и юнит-тесты
```bash
git clone https://github.com/requiemxdxd/android-tg-ws-proxy.git
cd android-tg-ws-proxy
./gradlew testDebugUnitTest assembleDebug
```

### Подписанный релизный APK (с R8)
Создайте `local.properties` в корне проекта (файл исключён из Git в `.gitignore`):

```properties
sdk.dir=/path/to/Android/sdk
KEYSTORE_FILE=keystore/release.jks
KEYSTORE_PASSWORD=your_store_password
KEY_ALIAS=your_alias
KEY_PASSWORD=your_key_password
```

Запустите сборку:
```bash
./gradlew testDebugUnitTest assembleRelease
```
Собранный и подписанный APK будет находиться по пути `app/build/outputs/apk/release/TG-WS-Proxy-v*-release.apk`.

---

## Криптография и проверка подлинности APK

Каждый официальный релиз подписывается **APK Signature Scheme v2 + v3** (без устаревшего JAR v1) выделенным RSA-2048 ключом, а к релизу прилагаются `verify-SHA256SUMS`, отсоединенная RSA-подпись `verify-SHA256SUMS.sig` и публичный сертификат:

- **Subject:** `CN=TG WS Proxy, OU=Mobile, O=requiemsystems, L=Global, C=US`
- **Certificate SHA-256:** `691ae8296f61de93558707f09fb5e5e5dccec516489c6e4e6b16d060af0d9db8`
- **Public Key SHA-256:** `ac0c551156b64fe19f796e9bea09c01bbf95c427465a6e2ba289812f6cf5c2a5`
- **Публичный сертификат в репозитории:** [`security/release-signing-cert.pem`](security/release-signing-cert.pem) и [`security/release-signing-pubkey.pem`](security/release-signing-pubkey.pem)

### Проверка контрольной суммы и подписи

```bash
# 1. Проверить SHA-256 хэш APK
sha256sum -c verify-SHA256SUMS

# 2. Проверить RSA-подпись файла verify-SHA256SUMS публичным ключом
openssl dgst -sha256 -verify verify-signing-pubkey.pem -signature verify-SHA256SUMS.sig verify-SHA256SUMS

# 3. Проверить V2/V3-подпись самого APK и отпечаток сертификата
apksigner verify --verbose --print-certs TG-WS-Proxy-v*-release.apk
```

---

## Структура проекта

```text
app/src/main/java/com/requiemsystems/tgwsproxy/
├── core/                         # Сетевое ядро (MTProto, Fake TLS, ProxyDispatchers, RouteAutoTuner, TlsSplitSocket, пулы WS/H2/TCP, диагностика, AppUpdater)
├── ui/
│   ├── components/               # Карточки, кнопка питания, навигация, Markdown-рендерер, диалоги обновлений
│   ├── screens/                  # Экраны «Прокси», «Настройки», «Логи», «Инфо»
│   └── theme/                    # Типографика, скругления, Material You и 8 встроенных палитр
├── MainActivity.kt               # Корневой экран и адаптивный контейнер навигации
├── ProxyService.kt               # Foreground-сервис, телеметрия и управление жизненным циклом
├── ProxyController.kt            # Инициализация конфигурации и запуск/остановка туннеля
├── SettingsStore.kt              # DataStore-хранилище с @Immutable-снимками настроек
├── NetworkMonitor.kt             # Реакция на смену Wi-Fi / мобильной сети
├── BatteryOptimizationHelper.kt  # Запрос исключения из оптимизации батареи Android
├── ProxyTileService.kt           # Плитка в шторке быстрых настроек Android
├── ProxyControlReceiver.kt       # Приём Intent-команд (MacroDroid / Tasker)
├── BootReceiver.kt               # Автозапуск после перезагрузки устройства
└── LogEntry.kt                   # Модель записи живого лога
```

---

## Лицензия и благодарности

- Исходный код распространяется по лицензии [**MIT**](LICENSE).
- Автор Android-проекта: **[@requiemxdxd](https://github.com/requiemxdxd)** (`requiemsystems`).
- Оригинальный протокольный движок: [**Flowseal/tg-ws-proxy**](https://github.com/Flowseal/tg-ws-proxy).
- Идея интеграции с MacroDroid / Tasker: **@faliner**.
- Вопросы по провайдерам, идеи и предложения: [**GitHub Discussions**](https://github.com/requiemxdxd/android-tg-ws-proxy/discussions), баг-репорты — [**Issues**](https://github.com/requiemxdxd/android-tg-ws-proxy/issues).
