# Сборка Android APK

## Среда сборки

Текущая сборка выполняется локально на Windows:

- Windows PowerShell.
- JDK 22 (`javac` / `keytool`).
- Android SDK Platform 36 (`android.jar`).
- Android build tools: `aapt`, `d8`, `zipalign`, `apksigner`.
- 7-Zip.
- PowerShell DPAPI для локального хранения пароля keystore.

Пути к JDK, Android SDK и 7-Zip заданы в `experiments/PlaybackPaused/Build-Experiment.ps1`. SDK и build-tools находятся вне репозитория и не включены в Git.

Это не Gradle-проект и не воспроизводимая GitHub Actions-сборка. Подписанный APK собирается в локальном окружении владельца.

## Исходники и артефакт

Канонические исходники находятся в:

```text
experiments/PlaybackPaused/
```

Команда сборки из корня репозитория:

```powershell
& ".\experiments\PlaybackPaused\Build-Experiment.ps1"
```

Результат:

```text
experiments/PlaybackPaused/build/AirPodsAssistBridge.apk
```

Скрипт очищает только генерируемые каталоги `classes`, `dex` и файлы APK в `build`, затем выполняет javac, D8, aapt, zipalign и apksigner.

## Подпись APK

Локальные файлы подписи:

- `experiments/PlaybackPaused/experiment-signing.jks`
- `%APPDATA%/AirPodsAssistBridge/experiment-signing-password.dpapi`

Оба файла исключены из Git намеренно.

SHA-256 сертификата опубликованных версий:

```text
a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9
```

### Fail-closed защита

Build-Experiment.ps1 не создаёт signing key автоматически. Если keystore или DPAPI-файл с паролем отсутствует, сборка прекращается до компиляции.

Перед сборкой скрипт проверяет SHA-256 сертификата в keystore. Если отпечаток не совпадает с сертификатом опубликованных версий, сборка прекращается. Это защищает от случайного выпуска APK, который не сможет обновить уже установленное приложение.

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
