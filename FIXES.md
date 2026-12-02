# Фиксы аудита BunnyGate (v1.1)

Править ТОЛЬКО существующие файлы. Не менять архитектуру, не добавлять новых библиотек, не трогать libbox.aar. После правок gradle НЕ запускать.

## FIX 1 (критично) — запрос разрешения VPN
Сейчас `VpnService.prepare()` вызывается только внутри `openTun()` (поздно), поэтому `establish()` никогда не выполняется и VPN не поднимается.

В `MainActivity.kt`:
- добавить поле `private lateinit var vpnPermission: androidx.activity.result.ActivityResultLauncher<Intent>`
- в `onCreate` до `setupActions()`:
  `vpnPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result -> if (result.resultCode == RESULT_OK) startVpnService() else BunnyBox.log("разрешение VPN не выдано") }`
- `startVpn()` переименовать в `startVpnService()` (без аргументов), она только делает `ContextCompat.startForegroundService(this, Intent(this, VpnService::class.java))` + `if (Settings.mode(this) == Settings.MODE_ONAPP) startWatch()`
- создать новую `private fun startVpn()`:
  - если `Settings.allowlist(this).isEmpty()` → `Toast(R.string.empty_allowlist)` и `return` (не стартовать)
  - `val prep = VpnService.prepare(this)`; если `prep != null` → `vpnPermission.launch(prep)` и `return`
  - иначе `startVpnService()`
- в `strings.xml` добавить `<string name="empty_allowlist">Сначала отметьте приложения в списке</string>`

## FIX 2 (критично) — пустой allowlist не должен проксировать весь телефон
В `BunnyBox.kt` функция `overrideOptions(context)`: если allowlist пуст — возвращать `OverrideOptions()` БЕЗ includePackage, НО при этом `startInternal` не должен стартовать сервис. Проще: в `startInternal` в самом начале:
`if (Settings.allowlist(service).isEmpty()) { log("пустой список — не стартую"); return }`
и в `VpnService.onStartCommand` после `startForeground(...)` проверять то же самое: если пусто — `BunnyBox.log("пустой список")`, `stopSelf()`, `return START_NOT_STICKY`.

## v1.2 (сделано) — рабочий конфиг и видимые ошибки

1. C1: buildConfig в BunnySession.kt переведён на актуальный формат sing-box: у tun-инбаунда dns_mode=hijack и dns_address, в route.rules появилось правило {protocol: dns, action: hijack-dns}, добавлен route.default_domain_resolver = dns-direct.
2. Найдена настоящая причина FATAL "detour to an empty direct outbound": DNS-серверу нельзя указывать detour на пустой direct outbound. У dns-direct теперь нет поля detour.
3. C2: DNS идёт через DoH (type=https, server=dns.google, detour=bunny) — прокси Bunny умеет только TCP, поэтому обычный UDP-DNS не работал (506 ошибок "UDP is not supported by outbound: bunny").
4. C3: весь UDP из туннеля отклоняется правилом {inbound: tun-in, network: udp, action: reject}; UDP (QUIC, звонки) через HTTP-прокси невозможен по природе прокси.
5. Проверено на ПК sing-box 1.14.6 с живой сессией Bunny: страницы открываются, ipify возвращает IP прокси (45.88.183.221).
6. S1: статусы 0/2/1/3 (выкл/подключаюсь/включён/ошибка), errorText, ошибки видны на экране, лог 100 строк с меткой времени.
7. S2: openTun берёт DNS из TunOptions.dnsServerAddress (фолбэк 8.8.8.8).
8. S4: рефреш-цикл раз в 30 с, перезапуск движка только если конфиг изменился.
9. S6: BootReceiver ловит исключения старта foreground-сервиса.
10. S9: versionCode 2, versionName 1.2, appVersion = BuildConfig.VERSION_NAME.

## v1.3 — рабочий туннель (проверено на эмуляторе)

1. `getInterfaces()` реализован (java.net.NetworkInterface, типы wifi/cellular/ethernet). Вызывается libbox только при активном мониторе — но при `auto_detect_interface=false` не нужен.
2. `startDefaultInterfaceMonitor` осознанно пустой: любой вызов `listener.updateDefaultInterface` даёт нативный SIGABRT в libbox 1.14 (даже через Handler(mainLooper)).
3. DNS: DoH `type=https, server=1.1.1.1, path=/dns-query, tls.server_name=cloudflare-dns.com, detour=bunny`. Резолв имени не нужен, поэтому поле IP.
4. `stack: "gvisor"` — единственный стек, который на эмуляторе пропускает TCP из tun. `system` и `mixed` пропускают только DNS.
5. `route.default_interface` не работает: Go внутри приложения не видит интерфейсов (SELinux режет netlink), ответ `route ip+net : no such network interface`.
6. Найдено: «авто»-выбор брал мёртвый сервер 89.169.53.40:6443 (недоступен и с ПК) — отсюда `dial tcp ... i/o timeout`.
7. Проверка: tun0 UP, `/dns/query` → 200 NOERROR, Chrome на api.ipify.org показывает IP прокси (35.181.18.221) при реальном IP машины 80.234.77.96.

## v1.4 — устойчивость и мелочи

1. `setUnderlyingNetworks(null)` сразу после `establish()`, `registerMyInterface("tun0")` — чтобы свой tun не попадал в список сетей.
2. `protect(fd)` с проверкой результата (иначе бросает исключение).
3. `route.override_android_vpn = true` (валидно только на Android; `sing-box check` на Windows на этом падает — это нормально).
4. Правило `{inbound: tun-in, port: [853], action: "reject"}` + на устройстве `settings put global private_dns_mode off` — DoT не обходит hijack.
5. `buildConfigForStart` перебирает серверы: для `auto` — по нагрузке, иначе выбранный + остальные как fallback; каждый проверяется TCP-connect (4 с) через `requestAlive`/`portOpen`.
6. `mixed` проверен и откачен на `gvisor` (см. п.4 v1.3).

## v1.5 — установка на телефон и новый интерфейс

1. Причина «Приложение не установлено»: все APK собирались с флагом -Pemu и содержали только lib/x86_64/libbox.so, то есть были эмуляторными. Сборка без -Pemu даёт lib/arm64-v8a/libbox.so — такой APK ставится на телефон.
2. versionCode 3, versionName 1.5 (раньше код 2 и имя 1.2 не совпадали с реальной версией).
3. Исправлен зависший статус «Подключаюсь…»: log() перезаписывал status через postValue(status.value); теперь отдельный logTick, кнопка корректно переходит в «Выключить».
4. Интерфейс переделан в стиль «Ну, погоди!»: песочная бумага, пунктирные рамки, красные титры, маскот-заяц с вращающимся солнцем, журнал как экран телевизора.
5. Проверено на эмуляторе: tun0 UP, DNS NOERROR, «Проверить IP» показывает 178.236.246.241 при реальном IP 80.234.77.96, выключение возвращает tun0 в ноль.

## v1.6 — переименование и новый маскот

1. Приложение называется «Ну, ВПН, погоди!», название вынесено в титр-плашку, подпись «1969 · союзмультфильм» и нижний колонтитул убраны.
2. Маскот перерисован ближе к титрам: белые белки глаз с радужкой и зрачком, брови «домиком», нос, два резца, усы, румянец, зелёный воротник, солнце с вращающимися лучами.
3. versionCode 4, versionName 1.6, имя файла Nu-VPN-pogodi-v1.6-arm64.apk.
6. v1.7: у зайца убрано «напряжённое» выражение — брови-дуги вместо сведённых, мягкая улыбка, мелкие резцы.
7. v1.8: маскот переведён в вариант «минимал» — белая голова, глаза-точки с бликом, простая улыбка, усы; убраны белки, брови, резцы и румянец.

## v2.0 — надёжность

1. Все операции с libbox идут через один поток-очередь (Executors.newSingleThreadExecutor): включение и выключение больше не пересекаются, повторное подключение работает многократно (проверено 3 цикла подряд).
2. CommandServer больше не уничтожается при выключении — вызывается только closeService(), поэтому движок переиспользуется и не ломается на второй попытке.
3. openTun больше не бросает исключений наружу: при отказе prepare()/establish() возвращается -1, ошибка показывается в интерфейсе (раньше это давало молчаливый вылет).
4. startForeground обёрнут в runCatching — на Android 12+ отказ системы больше не роняет приложение.
5. Переключение сервера на лету: выбор другого жетона при включённом VPN пересобирает конфиг и перезапускает сервис (проверено: туннель переехал на tun1, трафик пошёл).
6. Автоподключение при запуске: если включено «Запускать при включении телефона», приложение само поднимает туннель (проверено: подключение за 5 с без нажатий).
7. WatchService переписан на queryEvents: запуск приложения из списка поднимает туннель за 2 с, простой 90 с без приложений из списка гасит его (проверено).
8. «Проверить IP» переписан: свежая сессия, повтор при ошибке, понятный текст вместо «нет связи».
9. Журнал: ANSI-коды sing-box вычищаются, показываются последние 12 строк.
10. Новая иконка: заяц на солнце, адаптивная (фон @color/paper).
