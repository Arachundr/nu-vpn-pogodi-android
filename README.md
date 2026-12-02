# «Ну, ВПН, погоди!» — BunnyGate

Android-клиент VPN на базе [sing-box](https://github.com/SagerNet/sing-box) (нативная библиотека
`libbox.aar`). Интерфейс оформлен в духе мультфильма «Ну, погоди!»: бумажные карточки, волк-маскот,
кнопки-плашки.

## Структура

```
app/                     Gradle-проект (корень)
├── app/                 модуль приложения
│   ├── build.gradle.kts applicationId com.bunnygate.vpn, versionName 2.2
│   ├── libs/libbox.aar  нативная библиотека sing-box, arm64 (см. ниже)
│   └── src/main/        Kotlin-код (14 файлов) + ресурсы (res/)
├── build.gradle.kts     AGP 8.7.3, Kotlin 2.0.21
├── settings.gradle.kts  rootProject.name = "BunnyGate"
├── gradle.properties
├── SPEC.md, FIXES.md    описание и список исправлений
└── local.properties     sdk.dir — машинно-зависимый, в git не хранится
```

## Требования

- JDK 17 или 21 (сборка проверена на JDK 21)
- Android SDK Platform 35 (compileSdk / targetSdk 35, minSdk 24 — Android 7.0+)
- Gradle 8.7+ (проект собран на Gradle 8.9)
- Gradle wrapper в репозитории отсутствует: используйте установленный Gradle (`gradle assembleDebug`)
  или сгенерируйте wrapper локально (`gradle wrapper --gradle-version 8.9`).

## Сборка

```bash
# из корня проекта (app/)
gradle assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Для сборки под эмулятор x86_64: `gradle assembleDebug -Pemu`.

## libbox.aar

В репозитории лежит **урезанная версия** `app/libs/libbox.aar` — 27 МБ, только ABI `arm64-v8a`
(Android-телефон). Этого достаточно для сборки и установки на телефон.

Полная библиотека со всеми ABI (~119 МБ) не хранится: она нужна только для сборки под
x86_64-эмулятор (`-Pemu`). Взять её можно из релизов
[sing-box](https://github.com/SagerNet/sing-box/releases) (актив `libbox.aar`) и положить как
`app/libs/libbox-full.aar`, подменив урезанную копию.

## Серверы

Три эшелона, переключение автоматическое:

1. **Основные** — три ключа Bunny: Франкфурт, Нидерланды, Вена.
2. **Запасные** — другие машины тех же стран (`vienna_free_2/3/5/6`, `netherlands_backup_3/5/10`,
   `frankfurt_backup_5/6/20`). Включаются, когда основные не отвечают.
3. **Публичные прокси** — 60 бесплатных HTTP-прокси в `app/src/main/assets/proxies.json`,
   проверенных живым запросом через HTTPS. Последний рубеж: работают без аккаунта и без ключей.

Если API Bunny недоступен целиком (все ключи ходят на один хост), приложение не перебирает
13 ключей, а сразу уходит в третий эшелон — это заметно быстрее.

## Проект

Сделано для друзей с помощью DeepSeek 4.1.

Проект некоммерческий и живёт на бесплатных данных: публичные прокси и бесплатные сессии Bunny.
Без подписок, рекламы и слежки — просто чтобы у друзей открывалось то, что должно открываться.
Бесплатные серверы — чужие машины: не гоняйте через них пароли и деньги.

## Готовые сборки

Готовые APK (arm64-v8a, Android 7.0+) лежат в **Releases** этого репозитория.