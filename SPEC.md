# BunnyGate — Android VPN (per-app) для Bunny VPN
Создай проект с нуля в этой папке. Kotlin, AGP 8.7.3, Gradle 8.9, compileSdk 35, minSdk 24, targetSdk 35.
Без Compose. Только XML + Views. Зависимости: androidx.appcompat:appcompat:1.7.0, androidx.recyclerview:recyclerview:1.3.2, androidx.core:core-ktx:1.13.1, androidx.lifecycle:lifecycle-service:2.8.6, org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0.
/app/libs/libbox.aar уже лежит — подключить implementation(files("libs/libbox.aar")).
Пакет: com.bunnygate.vpn. Класс приложения BunnyApp.

## Архитектура (как в sing-box-for-android, проверенный путь)
- Libbox.setup(SetupOptions) в BunnyApp.onCreate: basePath/workingPath/tempPath = filesDir, appVersion="1.0", debug=false.
- class BunnyBox (object-синглтон) держит CommandServer, статус (LiveData<Int>), список логов.
  - start(configJson): CommandServer(CommandServerHandlerImpl, PlatformInterfaceImpl).start(); затем startOrReloadService(configJson, OverrideOptions) 
  - stop(): commandServer.closeService(); close()
  - reload(configJson, includePkgs): startOrReloadService(configJson, OverrideOptions().apply{ includePackage = pkgList.toIterator() })
- class VpnService : android.net.VpnService(), PlatformInterfaceWrapper — реализует openTun(TunOptions): Int через Builder:
  addAddress("172.19.0.1",30); addRoute("0.0.0.0",0); addRoute("::",0); addDnsServer("8.8.8.8"); setMtu(options.mtu); setSession("BunnyGate");
  builder.addAllowedApplication(pkg) для каждого из includePackage (TunOptions.getIncludePackage()) — per-app whitelist;
  builder.allowBypass(); затем establish().fd. autoDetectInterfaceControl(fd) → protect(fd).
  Остальные методы PlatformInterface — заглушки (throw UnsupportedOperationException или no-op), кроме getInterfaces/localDNSTransport/findConnectionOwner (no-op/empty).
- CommandServerHandler: serviceReload/serviceStop → перезапуск/остановка; setSystemProxyEnabled → no-op; getSystemProxyStatus → SystemProxyStatus(); connectSSHAgent → 0; triggerNativeCrash → no-op; writeDebugMessage → log.
- StringIterator: свой класс с next()/hasNext() (реализует io.nekohasekai.libbox.StringIterator).

## BunnySession (io.nekohasekai.libbox не нужен)
object BunnySession:
  - installId: UUID из файла filesDir/install_id.txt (создать если нет)
  - SERVERS = listOf("frankfurt","netherlands_free","vienna_free") с русскими именами
  - fun request(serverKey): POST https://bal.clause.su/api/proxy-session/v2, JSON body {"actualServer":key,"installId":id,"version":"2.0.23","client":"chrome-extension","supportedProxySchemes":["http"]}, User-Agent Mozilla/5.0, читать ответ, достать server.host/server.port/auth.username/auth.password/auth.ttlSeconds. HttpURLConnection, всё в Dispatchers.IO. SSL: trustsManager all-trusting (сервис самоподписанный).
  - fun load(): GET https://bal.clause.su/api/server-load → JSONObject "servers"; вернуть map name→load.
  - fun pickAuto(): среди SERVERS выбрать online с минимальным load.
  - data class Session(host,port,user,pass,expiresAt,serverKey)
  - fun buildConfig(s: Session): String — sing-box JSON:
    log level info; dns servers [{tag dns-direct, address 8.8.8.8, detour direct}];
    inbounds [{type tun, tag tun-in, address ["172.19.0.1/30"], mtu 9000, auto_route true, strict_route false, stack "system", dns_hijack ["any:53"]}];
    outbounds [{type http, tag bunny, server host, server_port port, username user, password pass},{type direct, tag direct}];
    route {auto_detect_interface true, final "bunny"}.

## UI (MainActivity, XML)
Волко-зайчиковый стиль: тёмная тёплая палитра (#1A1410 фон, #2A211B карточки, акцент #FF8A3D оранжевый, #B98CFF сиреневый), скруглённые карточки 20dp, «уши» — треугольные выступы сверху карточек (drawable), маскот — кастомный View BunnyWolfMascot (Canvas: круглая голова, два длинных уха, волчьи глаза-щели, нос, лапы), рисуется без картинок.
Экран:
 - заголовок «BunnyGate» + подзаголовок «волко-зайчик · per-app VPN»
 - маскот 120dp
 - большая кнопка-переключатель «Включить / Выключить» (BackgroundTint меняется)
 - статус: сервер, «сессия до HH:MM», «через VPN: N приложений»
 - 4 чипа серверов: Авто, Франкфурт, Нидерланды, Вена (ToggleGroup-подобные кнопки, выбор подсвечивается)
 - RecyclerView со списком установленных приложений (иконка, имя, чекбокс) — фильтр: только не-системные (has launcher intent), сортировка по имени; сверху поиск (EditText).
 - секция «Режим»: RadioGroup always (Всегда в туннеле) / onapp (При открытии приложения) + Switch «Держать включённым после выхода».
 - кнопка «Проверить IP» — делает GET https://api.ipify.org через Bunny (HttpURLConnection с Proxy(HTTP, InetSocketAddress(host,port)) + Proxy-Authorization Basic) и показывает результат.
 - лог 5 строк внизу (серая моно).
Всё на русском. Тексты не выдумывать сверх этого.

## Автозапуск
- BootReceiver (BOOT_COMPLETED) → если Settings.autoStart → VpnService.start.
- AppOpenWatcher: foreground-сервис (класс WatchService : Service) с уведомлением, раз в 3с проверяет UsageStatsManager (нужен PACKAGE_USAGE_STATS, запрос через ACTION_USAGE_ACCESS_SETTINGS), если пакет из allowlist стал foreground и VPN не запущен → start; если режим always — ничего не делает.
- Settings (SharedPreferences): autoStart, mode(always/onapp), keepAlive, selectedServer, allowlist (Set<String>).

## Манифест
INTERNET, ACCESS_NETWORK_STATE, FOREGROUND_SERVICE, FOREGROUND_SERVICE_SPECIAL_USE, POST_NOTIFICATIONS, RECEIVE_BOOT_COMPLETED, PACKAGE_USAGE_STATS, QUERY_ALL_PACKAGES.
service android:name=".VpnService" android:permission="android.permission.BIND_VPN_SERVICE" intent-filter android.net.VpnService, foregroundServiceType="specialUse".
WatchService, BootReceiver, MainActivity (launcher, exported).

## Proguard
Не минифицировать (isMinifyEnabled false), proguard-rules.pro пустой.

Собери все файлы. Никаких TODO и заглушек в UI — всё рабочее.
