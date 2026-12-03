# Сборка Android APK

## Среда сборки

Поддерживаются две локальные среды сборки:

**Windows:**
- Windows PowerShell и JDK 22 (`javac` / `keytool`).
- Android SDK Platform 36 и Build Tools 35.0.0.
- 7-Zip и PowerShell DPAPI для локального хранения пароля keystore.
- Сборка: `experiments/PlaybackPaused/Build-Experiment.ps1`.

**Ubuntu VM109:**
- Ubuntu 24.04, OpenJDK 21 LTS.
- Android SDK Platform 36, Build Tools 35.0.0 и Platform Tools 37.0.3.
- `zip` / `unzip`.
- Сборка: `experiments/PlaybackPaused/Build-Experiment.sh`.
- SDK установлен вне репозитория в `/home/zre12f/Android/Sdk`.

Linux-сценарий использует тот же оригинальный signing keystore, но не хранит пароль на VM: `Build-Experiment.sh` запрашивает его скрытым интерактивным вводом и передаёт `keytool` / `apksigner` через stdin. Пароль не помещается в аргументы процессов или временные файлы.

Это не Gradle-проект и не GitHub Actions-сборка. Подписанный APK собирается в контролируемой локальной среде; приватный ключ не передаётся CI.

## Исходники и артефакт

Канонические исходники находятся в:

```text
experiments/PlaybackPaused/
```

Команды сборки из корня репозитория:

Windows PowerShell:

```powershell
& ".\experiments\PlaybackPaused\Build-Experiment.ps1"
```

Ubuntu VM109:

```bash
./experiments/PlaybackPaused/Build-Experiment.sh
```

Результат:

```text
experiments/PlaybackPaused/build/AirPodsAssistBridge.apk
```

Скрипт очищает только генерируемые каталоги `classes`, `dex` и файлы APK в `build`, затем выполняет javac, D8, aapt, zipalign и apksigner.

## Подпись APK

Локальные файлы подписи:

- Windows: `experiments/PlaybackPaused/experiment-signing.jks` и `%APPDATA%/AirPodsAssistBridge/experiment-signing-password.dpapi`.
- Ubuntu VM109: `/home/zre12f/.config/airpodsassistbridge/experiment-signing.jks` (каталог `700`, файл `600`). Пароль на VM не хранится: Linux build script запрашивает его при каждой сборке.

DPAPI-файл остаётся на Windows и не копируется на Ubuntu: DPAPI-привязка относится к Windows-пользователю и не является переносимым форматом хранения секрета.

Оба файла исключены из Git намеренно.

SHA-256 сертификата опубликованных версий:

```text
a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9
```

### Fail-closed защита

Ни один build script не создаёт signing key автоматически. Windows-скрипт прекращает работу, если отсутствует keystore или DPAPI-файл с паролем. Linux-скрипт требует оригинальный keystore и интерактивно запрашивает пароль до компиляции.

Оба сценария проверяют SHA-256 сертификата в keystore. Если отпечаток не совпадает с сертификатом опубликованных версий, сборка прекращается. После подписи Linux-скрипт дополнительно проверяет сертификат готового APK. Это защищает от случайного выпуска APK, который не сможет обновить уже установленное приложение.

Если один из файлов потерян, восстановить оригинал из защищённого хранилища владельца. Не генерировать новый ключ и не удалять имеющийся keystore.

Не помещать keystore, DPAPI-файл или пароль в Git, GitHub Releases, Issues, Pull Requests или логи — в том числе в private repository.

## Проверки после сборки

Build script выполняет `apksigner verify --verbose --print-certs` и выводит package metadata через `aapt dump badging`.

Перед публикацией каждого APK дополнительно сверить:

1. Package ID: `com.homelab.airpodsassistbridge`.
2. Android `versionName`: соответствует Git tag без начального `v`.
3. Android `versionCode`: больше, чем у любого ранее опубликованного APK, включая Pre-release.
4. SHA-256 сертификата: совпадает с отпечатком выше.
5. SHA-256 APK: записан в release notes.
6. Физические тесты соответствуют заявленным в release notes результатам.

Подробный порядок публикации Stable и Pre-release описан в [RELEASE_PROCESS.md](RELEASE_PROCESS.md).
