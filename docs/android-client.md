# Android-клиент для awg-panel: руководство

Как написать приложение под Android, которое управляет клиентами VPN так же, как веб-панель: добавляет, переименовывает, включает, выключает, удаляет и отдаёт конфиги.

Рассчитано на разработчика, который знает Kotlin на базовом уровне. Всё про сервер сверено с кодом панели версии 1.0.0 и проверено запросами к ней, всё про AmneziaVPN — с исходниками её Android-приложения (ссылки в конце). Примеры кода не компилировались: это рабочие эскизы, а не готовый проект.

## Содержание

1. [Что вы делаете, а чего нет](#1-что-вы-делаете-а-чего-нет)
2. [Как телефон добирается до панели](#2-как-телефон-добирается-до-панели)
3. [Контракт API панели](#3-контракт-api-панели)
4. [Что нужно знать про Android](#4-что-нужно-знать-про-android)
5. [Путь А: обёртка над WebView за вечер](#5-путь-а-обёртка-над-webview-за-вечер)
6. [Путь Б: нативный клиент](#6-путь-б-нативный-клиент)
7. [Разработка без VPN: демо-сервер и adb reverse](#7-разработка-без-vpn-демо-сервер-и-adb-reverse)
8. [План работ](#8-план-работ)
9. [Чего в API не хватает](#9-чего-в-api-не-хватает)
10. [Чек-лист перед публикацией](#10-чек-лист-перед-публикацией)

---

## 1. Что вы делаете, а чего нет

Панель — это маленький HTTP-сервер внутри туннеля. Веб-страница ходит к нему запросами и рисует результат. Приложение будет делать то же самое: это ещё один клиент того же API.

| | Кто делает |
|---|---|
| Хранит конфиг туннеля и список клиентов | сервер (панель) |
| Применяет изменения к туннелю | сервер (`wg syncconf`) |
| Держит VPN-соединение телефона | AmneziaVPN или WireGuard — не ваше приложение |
| Показывает список, кнопки, конфиги, QR | ваше приложение |

Три следствия, из-за которых чаще всего спотыкаются:

- **Приложение работает, только когда телефон подключён к VPN.** Без туннеля адрес панели недостижим — это сделано намеренно.
- **Первый конфиг это приложение себе не доставит.** Чтобы им воспользоваться, телефон уже должен быть в VPN. Первый конфиг для нового телефона получают через веб-панель на другом устройстве (QR-код) или у того, кто администрирует сервер.
- **Не встраивайте VPN в это же приложение без необходимости.** На Android может работать только один VPN-сервис. Пока его держит AmneziaVPN, ваше приложение — обычное, без `VpnService`.

---

## 2. Как телефон добирается до панели

```
[ваше приложение] ──HTTP──> [AmneziaVPN на телефоне] ═══ туннель ═══> [сервер, панель]
                               10.8.0.1:51821
```

- Адрес панели — адрес самого туннеля, например `http://10.8.0.1:51821/`. Он указан в строке под заголовком веб-страницы.
- Панель говорит по обычному HTTP, без TLS. Это допустимо только потому, что трафик уже зашифрован туннелем.
- Заголовок `Host` запроса должен совпадать с адресом панели (`адрес:порт`). OkHttp ставит его из URL автоматически — просто не меняйте.
- Не открывайте панель в интернет. Если когда-нибудь понадобится доступ извне VPN, это настраивается на сервере (HTTPS-прокси и `allowed_hosts` в конфиге панели), а не отключением проверок в приложении.

---

## 3. Контракт API панели

### 3.1 Общие правила

| Правило | Значение |
|---|---|
| Авторизация | HTTP Basic на каждом запросе: `Authorization: Basic base64(логин:пароль)` |
| Неверный пароль | `401`, сервер намеренно держит ответ полсекунды |
| Чужой `Host` | `403` |
| Формат данных | JSON (кириллица экранирована как `\uXXXX` — любой парсер это понимает) |
| Протокол ответа | `HTTP/1.0`: каждое соединение закрывается после ответа, keep-alive нет |
| Тело POST | `application/x-www-form-urlencoded`, до 64 КБ |
| Ответ на `POST` | JSON с кодом `200` — и при успехе, и при отказе (см. 3.7) |
| Изменяющие запросы | выполняются на сервере по одному |
| `HEAD` | не поддерживается (`501`) — используйте `GET` |

### 3.2 Точки входа

| Метод | Путь | Что делает |
|---|---|---|
| `GET` | `/` | HTML-страница панели (нужна только обёртке из раздела 5) |
| `GET` | `/api/status` | список клиентов с состоянием |
| `GET` | `/api/traffic` | трафик за месяц |
| `GET` | `/conf/<имя>` | конфиг клиента текстом (`.conf`) |
| `GET` | `/qr/<имя>.png` | QR-код конфига картинкой |
| `POST` | `/add` | добавить клиента |
| `POST` | `/del` | удалить |
| `POST` | `/rename` | переименовать |
| `POST` | `/toggle` | включить или выключить |

Для `POST` добавляйте к пути `?json=1` и заголовок `X-Awg-Panel: 1`. Без заголовка сервер ответит `403 cross-site request refused`. Это защита от чужих веб-страниц: браузер сам такой заголовок межсайтово не отправит, а вы ставите его явно.

### 3.3 `GET /api/status`

Массив, отсортированный: сначала активные, потом онлайн, потом по алфавиту. Это настоящий ответ демо-сервера (раздел 7):

```json
[
  {
    "name": "alice",
    "ip": "10.8.0.2",
    "cfg": true,
    "online": true,
    "enabled": true,
    "hs": "3 сек",
    "rx": 1589392697304,
    "tx": 55939779912,
    "rin": 2400000,
    "rout": 800000,
    "active": true,
    "level": 4
  },
  {
    "name": "henry",
    "ip": "10.8.0.9",
    "cfg": true,
    "online": true,
    "enabled": true,
    "hs": "47 сек",
    "rx": 5683281920,
    "tx": 1094713344,
    "rin": 0,
    "rout": 0,
    "active": false,
    "level": 0
  },
  {
    "name": "dave",
    "ip": "10.8.0.5",
    "cfg": true,
    "online": false,
    "enabled": false,
    "hs": "никогда",
    "rx": 12931039232,
    "tx": 419430400,
    "rin": 0,
    "rout": 0,
    "active": false,
    "level": 0
  },
  {
    "name": "iris",
    "ip": "10.8.0.10",
    "cfg": true,
    "online": false,
    "enabled": true,
    "hs": "3 дн",
    "rx": 157286400,
    "tx": 31457280,
    "rin": 0,
    "rout": 0,
    "active": false,
    "level": 0
  }
]
```

| Поле | Тип | Смысл |
|---|---|---|
| `name` | string | имя клиента |
| `ip` | string | адрес клиента в туннеле |
| `cfg` | bool | панель может собрать конфиг (в её ведомости есть приватный ключ); если `false` — кнопки «конфиг» и «QR» не показывать |
| `online` | bool | рукопожатие не старше 3 минут |
| `enabled` | bool | пир включён в конфиге туннеля |
| `hs` | string | давность рукопожатия, строкой на русском: `никогда`, `47 сек`, `5 мин`, `3 ч`, `2 дн` |
| `rx`, `tx` | long | принято и отправлено в байтах с последнего перезапуска туннеля |
| `rin`, `rout` | long | текущая скорость в байт/с |
| `active` | bool | онлайн и передаёт данные (сумма скоростей не меньше 512 байт/с) |
| `level` | int | интенсивность для анимации: `0` нет, `1`–`4` растёт |

В примере `alice` передаёт данные, `henry` онлайн, но молчит, `dave` выключен, `iris` офлайн три дня.

### 3.4 `GET /api/traffic`

```json
{
  "month": "декабрь 2026",
  "nic": [442706690048, 40928018432],
  "vpn": [416627556352, 23219666944],
  "since": "26.11.2026 18:12",
  "clients": 0,
  "nic_tracked": true
}
```

| Поле | Смысл |
|---|---|
| `month` | месяц строкой на русском |
| `nic` | `[принято, отправлено]` за месяц сетевым интерфейсом сервера, байты |
| `vpn` | `[принято, отправлено]` за месяц всеми клиентами, байты |
| `since` | с какого момента считается, `ДД.ММ.ГГГГ ЧЧ:ММ`; пустая строка, если учёт ещё не начался |
| `clients` | сколько клиентов передавали данные в этом месяце |
| `nic_tracked` | `false` — счётчик сервера на этой панели отключён, `nic` показывать не нужно |

### 3.5 `GET /conf/<имя>`

Обычный конфиг WireGuard текстом (`text/plain; charset=utf-8`). То же самое, что кнопка «конфиг» на странице. Пример из демо:

```ini
[Interface]
PrivateKey = <приватный ключ клиента>
Address = 10.8.0.2/24
DNS = 1.1.1.1, 8.8.8.8
Jc = 4
Jmin = 40
Jmax = 70
S1 = 15
S2 = 15
H1 = 1234567891
H2 = 1471930578
H3 = 1937485262
H4 = 1000000007

[Peer]
PublicKey = <публичный ключ сервера>
PresharedKey = <pre-shared ключ клиента>
AllowedIPs = 0.0.0.0/0
PersistentKeepalive = 25
Endpoint = vpn.example.com:51820
```

Строки `Jc`…`H4` — параметры обфускации AmneziaWG; обычный WireGuard их игнорирует. Такой конфиг занимает около 350 байт и помещается в один QR-код. `404` — клиент неизвестен или приватного ключа у панели нет (`cfg: false`).

### 3.6 `GET /qr/<имя>.png`

`image/png` с QR-кодом того же конфига. `503`, если на сервере нет `qrencode`; `500`, если он не справился; `404` — клиент неизвестен. В нативном приложении QR удобнее рисовать самому из текста конфига (раздел 6.7): не зависит от сервера и работает офлайн.

### 3.7 Изменяющие запросы

Тело — форма, ответ — JSON **с кодом 200 и при успехе, и при отказе**. Всегда смотрите на поле `ok`.

| Действие | Путь | Поля формы | Сообщение при успехе |
|---|---|---|---|
| добавить | `/add` | `name` | `Клиент добавлен` |
| удалить | `/del` | `name` | `Клиент удалён` |
| переименовать | `/rename` | `old`, `new` | `Переименовано` |
| включить / выключить | `/toggle` | `name`, `state` = `on` или `off` | `Состояние изменено` |

```http
POST /add?json=1 HTTP/1.1
Host: 10.8.0.1:51821
Authorization: Basic YWRtaW46…
X-Awg-Panel: 1
Content-Type: application/x-www-form-urlencoded

name=laptop
```

```json
{"ok": true, "msg": "Клиент добавлен"}
```

```json
{"ok": false, "msg": "клиент уже существует"}
```

Строка запроса должна быть ровно `json=1` — сервер сравнивает её целиком. Без неё `POST` возвращает HTML-страницу вместо JSON.

Правила, которые проверяет сервер:

- **Имя:** латиница, цифры, `_`, `-`, от 1 до 32 символов. Иначе — `недопустимое имя: латиница, цифры, _ и -`.
- **Добавление:** имя занято — `клиент уже существует`; адреса закончились — `нет свободных адресов в …`.
- **Удаление, включение, выключение:** `клиент не найден`, `пир не найден на сервере`.
- **Переименование:** `имя занято`.
- **Туннель отклонил конфиг:** `туннель отклонил конфиг, изменения отменены: …`. Сервер к этому моменту уже вернул конфиг и ведомость к прежнему виду.
- **Внутренний сбой сервера** приходит так же — `ok: false` с текстом `ошибка: …`.

Другие сообщения показывайте пользователю как есть — они уже написаны для человека.

### 3.8 Ошибки транспорта

| Ответ | Что значит | Что делать |
|---|---|---|
| нет ответа, таймаут | VPN выключен или неверный адрес | показать «Подключитесь к VPN» или «Панель недоступна» |
| `401` | неверный логин или пароль | открыть настройки |
| `403` | не тот `Host` (любой запрос) или `POST` без `X-Awg-Panel: 1`, с чужим `Origin` | искать ошибку в запросе |
| `400` | битое тело запроса | искать ошибку в запросе |
| `404` | неизвестный путь или клиент | обновить список |
| `500`, `503` | только у `/qr/…`: `qrencode` не справился или не установлен | показать QR, нарисованный локально |

### 3.9 Особенности, о которых легко споткнуться

- **Скорости появляются со второго опроса.** Сервер считает скорость между двумя запросами `/api/status`. Если их никто не делал дольше двух минут, первый ответ придёт с `rin: 0`, `rout: 0`, `active: false`. Второй (через 3 секунды) — уже настоящий.
- **`hs` и `month` — готовые русские строки.** Если приложение будет на других языках, для локализации понадобятся сырые данные (раздел 9).
- **Пока список никто не опрашивает, «активность» не считается.** Это нормально: серверу не с чем сравнивать счётчики.
- **Операция занимает от долей секунды до нескольких секунд.** Одна команда `wg` на сервере может длиться до 30 секунд, а в операции их несколько: ставьте таймаут чтения не меньше 60 секунд.
- **Соединение не переиспользуется.** Из-за `HTTP/1.0` каждый запрос — новое TCP-соединение. Внутри туннеля это незаметно.

---

## 4. Что нужно знать про Android

**Обычный HTTP по умолчанию запрещён.** С Android 9 cleartext-трафик заблокирован. Разрешайте его только для адреса панели — через `network_security_config`, а не общим флагом.

**Один VPN на устройство.** Пока туннель держит AmneziaVPN, другое приложение не может стать VPN-сервисом. Ваше приложение — обычный клиент API.

**Фоновые ограничения.** Опрашивать сервер каждые 3 секунды в фоне нельзя (да и не нужно). Опрос — только пока экран приложения виден.

**Настройки приватны.** В настройках лежат пароль панели и адрес сервера: храните зашифрованными и исключите из резервных копий.

**Конфиг клиента — это секрет.** В нём приватный ключ. Не пишите его в логи и crash-репорты; файл, созданный для передачи в AmneziaVPN, удаляйте после использования.

---

## 5. Путь А: обёртка над WebView за вечер

Самый быстрый способ получить «приложение»: экран с WebView, которое открывает панель и само подставляет пароль. Вы получаете весь интерфейс, включая обновление каждые 3 секунды и цвета.

```kotlin
class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = PanelPreferences(this)
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.webViewClient = object : WebViewClient() {
            // Сервер отвечает 401 — WebView спрашивает пароль у нас, а не у пользователя.
            override fun onReceivedHttpAuthRequest(
                view: WebView, handler: HttpAuthHandler, host: String, realm: String,
            ) = handler.proceed(prefs.login, prefs.password)

            // Не даём странице уводить WebView на чужой адрес.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val allowed = request.url.host == Uri.parse(prefs.server).host
                if (!allowed) return true
                return super.shouldOverrideUrlLoading(view, request)
            }
        }
        web.loadUrl(prefs.server)
    }
}
```

Что этот путь даёт и чего не даёт:

- Нужны те же `network_security_config` и надёжное хранение пароля, что и в нативном варианте (разделы 6.1, 6.8).
- Не будет виджетов, push-уведомлений, нативных диалогов и передачи конфига в AmneziaVPN в один нажим.

Для «попробовать и понять, нужно ли это вообще» — отличный вариант.

---

## 6. Путь Б: нативный клиент

### 6.1 Стек

| Задача | Библиотека |
|---|---|
| Язык | Kotlin |
| Интерфейс | Jetpack Compose, Material 3 |
| Сеть | OkHttp |
| JSON | kotlinx.serialization |
| Асинхронность | Coroutines + Flow |
| Шифрованные настройки | `androidx.security:security-crypto` |
| QR-код | ZXing Core (`com.google.zxing:core`) |
| Минимальный SDK | 26 |

```kotlin
// build.gradle.kts модуля app: что добавить к шаблону Android Studio
// «Empty Activity» (Compose уже внутри)
plugins {
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21"   // версия вашего Kotlin
}

dependencies {
    implementation(platform("com.squareup.okhttp3:okhttp-bom:4.12.0"))
    implementation("com.squareup.okhttp3:okhttp")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
}
```

Версии приведены для примера — сверьте с актуальными.

Разрешение обычного HTTP только для адреса панели — `res/xml/network_security_config.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false" />
    <domain-config cleartextTrafficPermitted="true">
        <!-- Адрес туннеля. Для разработки добавьте сюда 127.0.0.1 (раздел 7). -->
        <domain includeSubdomains="false">10.8.0.1</domain>
    </domain-config>
</network-security-config>
```

И в `AndroidManifest.xml`:

```xml
<!-- Обычные разрешения: пользователь их не подтверждает. -->
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />

<!-- Android 11 и новнее: без этого приложение «не видит» AmneziaVPN. -->
<queries>
    <intent>
        <action android:name="android.intent.action.SEND" />
        <data android:mimeType="text/plain" />
    </intent>
    <intent>
        <action android:name="android.intent.action.VIEW" />
        <data android:scheme="content" />
    </intent>
    <package android:name="org.amnezia.vpn" />
</queries>

<application
    android:allowBackup="false"
    android:networkSecurityConfig="@xml/network_security_config"
    ...>
```

### 6.2 Структура проекта

```
app/src/main/java/<ваш-пакет>/awgpanel/
  data/
    Models.kt            Client, Traffic, ActionResult
    PanelApi.kt          все запросы к панели
    PanelPreferences.kt  адрес, логин, пароль
    ClientsViewModel.kt  опрос и действия
  ui/
    settings/            экран настроек
    clients/             список клиентов, диалоги
    config/              конфиг: текст, QR, передача
  util/
    Qr.kt                QR-код из текста
    AmneziaImport.kt     передача конфига в AmneziaVPN
    VpnState.kt          подключён ли телефон к VPN
```

### 6.3 Сетевой уровень

Модели — поле в поле с ответами сервера. `ignoreUnknownKeys` пригодится, когда в API появятся новые поля:

```kotlin
// data/Models.kt
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val json = Json { ignoreUnknownKeys = true }

@Serializable
data class Client(
    val name: String,
    val ip: String,
    val cfg: Boolean = false,
    val online: Boolean,
    val enabled: Boolean,
    val hs: String,
    val rx: Long,
    val tx: Long,
    val rin: Long,
    val rout: Long,
    val active: Boolean,
    val level: Int,
)

@Serializable
data class Traffic(
    val month: String,
    val nic: List<Long>,
    val vpn: List<Long>,
    val since: String,
    val clients: Int,
    val nic_tracked: Boolean,
)

// Не Result: это имя занято классом из самой Kotlin.
@Serializable
data class ActionResult(val ok: Boolean, val msg: String)

sealed class PanelException(message: String) : IOException(message) {
    class Unreachable(cause: Throwable) : IOException("Панель недоступна: ${cause.message}") {
        init { initCause(cause) }
    }
    class BadCredentials : IOException("Неверный логин или пароль")
    class Refused : IOException("Панель отклонила запрос: сверьте адрес панели в настройках")
    class Http(code: Int) : IOException("Ошибка сервера: $code")
    class Rejected(reason: String) : IOException(reason)   // ответ {"ok": false}
}
```

Клиент API. Всё, что сервер требует для защиты от чужих страниц, собрано в одном месте:

```kotlin
// data/PanelApi.kt
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

class PanelApi(
    private val http: OkHttpClient,
    baseUrl: String,          // "http://10.8.0.1:51821/" — со слэшем в конце
    login: String,
    password: String,
) {
    private val base = baseUrl.toHttpUrl()
    private val auth = Credentials.basic(login, password)

    suspend fun status(): List<Client> = json.decodeFromString(get("api/status"))
    suspend fun traffic(): Traffic = json.decodeFromString(get("api/traffic"))
    suspend fun config(name: String): String = get("conf/$name")

    suspend fun add(name: String) = post("add", "name" to name)
    suspend fun delete(name: String) = post("del", "name" to name)
    suspend fun rename(old: String, new: String) = post("rename", "old" to old, "new" to new)
    suspend fun setEnabled(name: String, enabled: Boolean) =
        post("toggle", "name" to name, "state" to if (enabled) "on" else "off")

    private suspend fun post(path: String, vararg fields: Pair<String, String>) {
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val request = Request.Builder()
            .url(base.resolve("$path?json=1")!!)
            .header("Authorization", auth)
            .header("X-Awg-Panel", "1")          // без него сервер отвечает 403
            .post(body)
            .build()
        val result: ActionResult = json.decodeFromString(call(request))
        if (!result.ok) throw PanelException.Rejected(result.msg)
    }

    private suspend fun get(path: String) =
        call(Request.Builder().url(base.resolve(path)!!).header("Authorization", auth).build())

    private suspend fun call(request: Request): String = withContext(Dispatchers.IO) {
        try {
            http.newCall(request).execute().use { response ->
                when (response.code) {
                    401 -> throw PanelException.BadCredentials()
                    403 -> throw PanelException.Refused()
                }
                if (!response.isSuccessful) throw PanelException.Http(response.code)
                response.body?.string() ?: ""
            }
        } catch (e: IOException) {
            throw if (e is PanelException) e else PanelException.Unreachable(e)
        }
    }
}
```

Клиент OkHttp:

```kotlin
val http = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)   // операции с туннелем небыстрые (раздел 3.9)
    .build()
```

### 6.4 Опрос сервера и жизненный цикл

Два таймера, как у веб-страницы: состояние каждые 3 секунды, трафик каждые 15. При сбое последний хороший список остаётся на экране, а ошибка показывается баннером.

```kotlin
// data/ClientsViewModel.kt
import java.io.CancellationException
import kotlin.time.Duration
import kotlin.time.seconds
import kotlinx.coroutines.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.runningReduce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

class ClientsViewModel(private val api: PanelApi) : ViewModel() {
    private val busy = MutableStateFlow(false)
    private val messages = Channel<String>(Channel.BUFFERED)

    private fun <T> pollEvery(period: Duration, request: suspend () -> T): Flow<Result<T>> = flow {
        while (currentCoroutineContext().isActive) {
            emit(runCatching { request() })
            delay(period.inWholeMilliseconds)
        }
    }

    val state: StateFlow<ClientsState> = combine(
        pollEvery(3.seconds) { api.status() },
        pollEvery(15.seconds) { api.traffic() },
    ) { clients, traffic -> clients to traffic }
        .runningReduce(ClientsState(loading = true)) { prev, (clients, traffic) ->
            if (clients.isSuccess) ClientsState(
                loading = false,
                clients = clients.getOrThrow(),
                traffic = traffic.getOrNull() ?: prev.traffic,
            )
            else prev.copy(
                loading = false,
                error = clients.exceptionOrNull()?.message ?: "Нет связи с панелью",
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ClientsState(loading = true))

    val isBusy = busy.asStateFlow()
    val events = messages.receiveAsFlow()

    fun add(name: String) = launchAction { api.add(name); messages.send("Клиент «$name» добавлен") }
    fun delete(name: String) = launchAction { api.delete(name); messages.send("Клиент «$name» удалён") }
    fun rename(old: String, new: String) = launchAction { api.rename(old, new); messages.send("Переименовано") }
    fun setEnabled(name: String, enabled: Boolean) = launchAction {
        api.setEnabled(name, enabled)
        messages.send(if (enabled) "Пир «$name» включён" else "Пир «$name» выключен")
    }

    private fun launchAction(action: suspend () -> Unit) = viewModelScope.launch {
        busy.value = true
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            messages.send(e.message ?: "Неизвестная ошибка")
        } finally {
            busy.value = false
        }
    }
}

data class ClientsState(
    val loading: Boolean = false,
    val clients: List<Client> = emptyList(),
    val traffic: Traffic? = null,
    val error: String? = null,
)
```

В Compose (`Loading`, `ErrorPane` и `ClientsList` — ваши функции):

```kotlin
@Composable
fun ClientsRoute() {
    val prefs = PanelPreferences(LocalContext.current)
    // Экран закрывают и открывают снова — настройки читаются заново.
    val api = remember { PanelApi(http, prefs.server, prefs.login, prefs.password) }
    val vm: ClientsViewModel = viewModel { ClientsViewModel(api) }
    val state by vm.state.collectAsStateWithLifecycle()
    val busy by vm.isBusy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val error = state.error
    LaunchedEffect(Unit) { vm.events.collect { snackbar.showSnackbar(it) } }
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Box(Modifier.padding(padding)) {
            when {
                state.loading -> Loading()
                error != null && state.clients.isEmpty() -> ErrorPane(error)
                else -> ClientsList(state.clients, state.traffic, busy, vm, error)
            }
        }
    }
}
```

Опрос идёт, только пока экран в кадре: `collectAsStateWithLifecycle()` перестаёт собирать поток в фоне, а `WhileSubscribed(5_000)` через 5 секунд после этого гасит таймеры. При возврате опрос начинается с нового запроса, так что скорости появятся на втором ответе.

### 6.5 Экран списка

- **Три плитки сверху** — из `/api/traffic`: «Сервер», «VPN-клиенты», «Период» (месяц и `since`). При `nic_tracked == false` первую плитку не показывайте.
- **Список** — `LazyColumn` из `Client`. У строки: имя, адрес, плашка состояния, рукопожатие (`hs`), принято и отправлено, скорости под ними.
- **Плашка состояния:** `!enabled` → «выкл»; `active` → «онлайн» с анимацией; `online` → «онлайн»; иначе «офлайн».
- **Свои цвета активным.** Сервер цвета не присылает — веб-страница раздаёт их сама. Можно так же: активным по очереди из палитры, у одновременно активных цвета разные.
- **Кнопка «Добавить»** — `FloatingActionButton`, диалог с полем имени. Проверяйте имя локально тем же правилом, что сервер: `^[A-Za-z0-9_-]{1,32}$`.
- **Действия над строкой** — длинное нажатие или меню: переименовать (диалог), включить/выключить, удалить (подтверждение: «Конфиг этого клиента перестанет работать»).
- **Баннер ошибки** — последний аргумент `ClientsList`. Когда телефон не в VPN (раздел 6.9), вместо текста ошибки пишите «Подключитесь к VPN и откройте приложение ещё раз».

### 6.6 Что происходит после действия

Изменяющий запрос синхронный: к моменту ответа туннель уже применён. После успеха достаточно дождаться следующего опроса (до 3 секунд). На время запроса блокируйте остальные кнопки (`busy`), чтобы операции не накладывались.

### 6.7 Конфиг: показать, QR, передать в AmneziaVPN

Текст конфига приходит из `GET /conf/<имя>` целиком — приватный ключ в том числе.

**QR-код локально, из текста:**

```kotlin
// util/Qr.kt
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

fun qrCode(text: String, sizePx: Int): Bitmap {
    val hints = mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8")
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val pixels = IntArray(sizePx * sizePx)
    for (y in 0 until sizePx) for (x in 0 until sizePx) {
        pixels[y * sizePx + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
}
```

**Передать в AmneziaVPN.** У её Android-приложения есть три входа для чужих приложений. Они не описаны в документации, но читаются в манифесте и исходниках (ссылки в конце), поэтому проверяйте на той версии, что у вас установлена.

Способ 1 — напрямую, без диалогов:

```kotlin
// util/AmneziaImport.kt
import android.content.Context
import android.content.Intent

// false, если AmneziaVPN не установлен
fun importToAmnezia(context: Context, config: String): Boolean {
    val intent = Intent("org.amnezia.vpn.IMPORT_CONFIG").apply {
        setPackage("org.amnezia.vpn")
        addCategory(Intent.CATEGORY_DEFAULT)
        putExtra("CONFIG", config)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching { context.startActivity(intent) }.isSuccess
}
```

Способ 2 — через системный диалог «Поделиться»:

```kotlin
fun shareToAmnezia(context: Context, config: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, config)
    }
    context.startActivity(Intent.createChooser(send, "Импортировать в AmneziaVPN"))
}
```

Чтобы открыть AmneziaVPN сразу, без диалога, добавьте `setPackage("org.amnezia.vpn")` — но тогда перед запуском убедитесь, что он установлен: `packageManager.getLaunchIntentForPackage("org.amnezia.vpn") != null`.

Способ 3 — файлом, если первые два не сработали. Понадобится `FileProvider`:

```xml
<!-- res/xml/file_paths.xml -->
<paths>
    <cache-path name="configs" path="configs/" />
</paths>
```

```xml
<!-- внутри <application> в манифесте -->
<provider
    android:name="androidx.core.content.FileProvider"
    android:authorities="${applicationId}.files"
    android:exported="false"
    android:grantUriPermissions="true">
    <meta-data
        android:name="android.support.FILE_PROVIDER_PATHS"
        android:resource="@xml/file_paths" />
</provider>
```

```kotlin
import androidx.core.content.FileProvider
import java.io.File

fun openConfigFile(context: Context, name: String, config: String) {
    val dir = File(context.cacheDir, "configs").apply { mkdirs() }
    val file = File(dir, "$name.conf").apply { writeText(config) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val open = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "*/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(open, "Открыть в AmneziaVPN"))
}
```

AmneziaVPN принимает файлы с именами, заканчивающимися на `.conf`, `.cfg` или `.vpn`. Файл с приватным ключом остаётся в кэше приложения — удаляйте каталог `configs` при каждом запуске.

Универсальная замена всем трём — QR на экране, который пользователь сканирует внутри AmneziaVPN. Работает всегда и ничего не знает о чужих приложениях.

Официальное приложение WireGuard конфиг из чужого приложения открыть не может: у него нет такого входа. Там — QR, «Import from file or archive» внутри самого приложения и включение/выключение туннелей широковещательными командами `com.wireguard.android.action.SET_TUNNEL_UP` и `SET_TUNNEL_DOWN` (нужно включить «Allow remote control apps» в его настройках).

### 6.8 Хранение пароля

`EncryptedSharedPreferences` — шифрует ключом из Android Keystore и подключается парой строк:

```kotlin
// data/PanelPreferences.kt
import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class PanelPreferences(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "panel",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueScheme.AES256_GCM,
    )

    var server: String
        get() = prefs.getString("server", "") ?: ""
        set(value) = prefs.edit().putString("server", value).apply()
    var login: String
        get() = prefs.getString("login", "") ?: ""
        set(value) = prefs.edit().putString("login", value).apply()
    var password: String
        get() = prefs.getString("password", "") ?: ""
        set(value) = prefs.edit().putString("password", value).apply()
}
```

Библиотека помечена как устаревающая, но работает; альтернатива — DataStore с ключом в Keystore. В любом случае держите `android:allowBackup="false"`.

### 6.9 Подключён ли телефон к VPN

```kotlin
// util/VpnState.kt
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

fun Context.isBehindVpn(): Boolean {
    val cm = getSystemService(ConnectivityManager::class.java)
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
}
```

Чтобы баннер появлялся и исчезал сам, подпишитесь на `cm.registerDefaultNetworkCallback(...)` и пересчитывайте при каждом изменении сети.

---

## 7. Разработка без VPN: демо-сервер и adb reverse

Для разработки не нужно подключать телефон к настоящему VPN. Есть демо-сервер: та же панель с выдуманными клиентами, без файлов, без `wg`, без туннеля.

```bash
python panel_demo.py
#    http://127.0.0.1:51899/   логин admin, пароль demo
```

Демо слушает `127.0.0.1` компьютера. Чтобы телефон или эмулятор видел этот адрес как свой собственный:

```bash
adb reverse tcp:51899 tcp:51899
```

Теперь на устройстве `http://127.0.0.1:51899/` — это демо. В отладочной сборке укажите его в настройках приложения и добавьте `127.0.0.1` в `network_security_config`. Для эмулятора `adb reverse` тоже работает. А вот `10.0.2.2` (адрес компьютера глазами эмулятора) использовать нельзя: панель сверяет заголовок `Host` со своим адресом и ответит `403`.

Что умеет демо:

| Запрос | Работает? |
|---|---|
| `GET /api/status` | да: три активных, один онлайн, один выключенный, остальные офлайн; скорости растут |
| `GET /api/traffic` | да |
| `GET /conf/<имя>` | да, ключи в конфиге выдуманные |
| `GET /qr/<имя>.png` | `503` — на Windows нет `qrencode`; QR рисуйте локально |
| `/rename`, `/toggle`, `/del` | да, но изменения живут до перезапуска демо |
| `/add` | отвечает `{"ok": false, "msg": "не удалось сгенерировать ключи (wg genkey / wg pubkey / wg genpsk)"}` — демо не умеет создавать ключи |

Для модульных тестов — `MockWebServer` с ответами из раздела 3.

---

## 8. План работ

| Этап | Что делаете | Готово, когда |
|---|---|---|
| 0. Скелет | проект, `network_security_config`, экран настроек (адрес, логин, пароль), шифрованное хранение, кнопка «Проверить связь» | кнопка зелёная на демо, а при неверном пароле объясняет причину |
| 1. Список | модели, `PanelApi`, опрос каждые 3 с, плитки трафика | список на демо обновляется, скорости считаются |
| 2. Действия | добавить, переименовать, вкл/выкл, удалить, подтверждения | полный цикл на демо без ошибок |
| 3. Конфиг | текст, QR, передача в AmneziaVPN всеми тремя способами | конфиг из приложения подключается |
| 3а. Полировка | состояния «нет VPN» / «нет связи» / «неверный пароль», баннеры, свои цвета активным | каждый сбой объяснён на экране |
| 4. Публикация | подпись, R8, страница в магазине | — |

Грубая оценка времени:

| | |
|---|---|
| WebView-обёртка | один вечер |
| Этапы 0–2 | пара вечеров |
| Этап 3 | ещё один-два вечера |
| Полировка и публикация | по вкусу |

Четыре основных риска:

1. **Тексты на русском.** `hs` и `month` приходят готовыми строками — для другого языка потребуются изменения на сервере.
2. **Входы AmneziaVPN не задокументированы.** Способы 1–3 могут измениться с обновлением приложения; держите QR как запасной.
3. **Первый конфиг.** Приложение бесполезно на телефоне, который ещё не в VPN: предусмотрите в интерфейсе подсказку об этом.
4. **Адрес панели.** Если он в настройках неверен, всё выглядит как «нет связи». Поэтому на экране настроек нужна кнопка «Проверить связь», которая показывает причину ошибки из раздела 3.8.

---

## 9. Чего в API не хватает

Это не претензии, а список на будущее. Любой пункт — маленькое изменение в панели.

| Чего нет | Зачем | Что добавить на сервере |
|---|---|---|
| времени рукопожатия числом | локализовать «3 дн» на других языках | поле `hs_ts` в `/api/status` |
| месяца числом | показать «декабрь 2026» на своём языке | поле `month_id` (`2026-12`) в `/api/traffic` |
| трафика по каждому клиенту за месяц | экран статистики клиента | поле `peers` в `/api/traffic` с именами |
| keep-alive | меньше соединений на опрос | `protocol_version = 'HTTP/1.1'` в обработчике панели |
| токенов и сессий | отзыв доступа без смены пароля | вход по долгоживущему токену |
| WebSocket или SSE | обновления без опроса | новый эндпоинт с потоком событий |

Отдельно, к приложению отношения не имеет: если панель слушает IPv6-адрес, она ждёт заголовок `Host` без квадратных скобок, а клиенты шлют `Host: [адрес]:порт` — доступ закроется `403`. Для IPv4-адреса туннеля всё работает.

---

## 10. Чек-лист перед публикацией

- [ ] Пароль хранится зашифрованным, `android:allowBackup="false"`
- [ ] Обычный HTTP разрешён только для адреса панели (и убран `127.0.0.1` из `network_security_config`)
- [ ] Ни пароль, ни текст конфига не попадают в логи и аналитику
- [ ] Файлы конфигов в `cacheDir` удаляются
- [ ] Опрос останавливается, когда приложение не на экране
- [ ] Все ошибки из раздела 3.8 показаны пользователю понятным текстом
- [ ] Экран настроек и первый запуск объясняют, что нужен VPN и откуда взять первый конфиг
- [ ] Передача в AmneziaVPN проверена на текущей версии приложения
- [ ] `X-Awg-Panel: 1` и `?json=1` есть на каждом изменяющем запросе
- [ ] Приложение не просит права, которых не использует

## Источники

- Панель и её API: `awg_panel.py` в этом репозитории.
- AmneziaVPN, Android: [манифест](https://github.com/amnezia-vpn/amnezia-client/blob/master/client/android/AndroidManifest.xml), [ImportConfigActivity.kt](https://github.com/amnezia-vpn/amnezia-client/blob/master/client/android/src/org/amnezia/vpn/ImportConfigActivity.kt), [importController.cpp](https://github.com/amnezia-vpn/amnezia-client/blob/master/client/core/controllers/selfhosted/importController.cpp) — по ним сверены способы передачи конфига (ветка `master` на 16.12.2026).
- WireGuard для Android: [манифест](https://github.com/WireGuard/wireguard-android/blob/master/ui/src/main/AndroidManifest.xml) — по нему видно, что входа для `.conf` из чужого приложения нет.
