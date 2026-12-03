# Сборка v0.4.0 — ограничения текущего build script

## Что использовалось при создании установленного APK

- Windows PowerShell.
- JDK 22 (javac / keytool).
- Android SDK Platform 36 (`android.jar`).
- Android build tools: `aapt`, `d8`, `zipalign`, `apksigner`.
- 7-Zip.
- PowerShell DPAPI для локального хранения пароля keystore.

В исходном окружении Legion пути к JDK и 7-Zip заданы непосредственно в `experiments/PlaybackPaused/Build-Experiment.ps1`. SDK Platform 36 и каталог build tools находятся вне отслеживаемой части исходников и не включены в Git.

## Подпись APK

Локальные файлы подписи:
- `experiments/PlaybackPaused/experiment-signing.jks`
- `%APPDATA%/AirPodsAssistBridge/experiment-signing-password.dpapi`

Оба файла исключены из Git намеренно.

Отпечаток SHA-256 сертификата, которым подписан текущий APK:

```text
a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9
```

## Важное предупреждение

Если keystore отсутствует, текущий Build-Experiment.ps1 может создать новый локальный ключ. Такой ключ **не совпадёт** с сертификатом установленной v0.4.0. APK с новой подписью нельзя установить поверх текущей версии обычным обновлением.

Перед дальнейшей разработкой необходимо сохранить оригинальный keystore и проверить доступность DPAPI-файла под тем же Windows-пользователем. Не помещать ключ или пароль в GitHub, даже в private repository.

## Воспроизведение сборки

На исходном ПК после проверки наличия keystore и DPAPI-файла:

```powershell
& ".\experiments\PlaybackPaused\Build-Experiment.ps1"
```

Результат создаётся в:

```text
experiments/PlaybackPaused/build/AirPodsAssistBridge.apk
```

Сборка в рамках первичной публикации репозитория не выполнялась. Файл APK для релиза берётся из уже существующего артефакта, SHA-256 которого указан в корневом README.
