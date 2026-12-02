# «Ну, ВПН, погоди!» — BunnyGate

Android-клиент VPN на базе [sing-box](https://github.com/SagerNet/sing-box) (нативная библиотека
`libbox.aar`). Интерфейс оформлен в духе мультфильма «Ну, погоди!»: бумажные карточки, волк-маскот,
кнопки-плашки.

## Структура

```
app/                     Gradle-проект (корень)
├── app/                 модуль приложения
│   ├── build.gradle.kts applicationId com.bunnygate.vpn, versionName 2.1
│   ├── libs/libbox.aar  нативная библиотека sing-box (НЕ в репозитории, см. ниже)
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

Файл `app/libs/libbox.aar` (~119 МБ) **не хранится в git** — он превышает лимит GitHub в 100 МБ.
Перед сборкой положите его вручную:

```bash
mkdir -p app/libs
# скачать libbox.aar из релизов SagerNet/sing-box
cp /path/to/libbox.aar app/libs/libbox.aar
```

Брать: <https://github.com/SagerNet/sing-box/releases> (актив `libbox.aar`).

## Готовые сборки

Готовые APK (arm64-v8a, Android 7.0+) лежат в **Releases** этого репозитория.