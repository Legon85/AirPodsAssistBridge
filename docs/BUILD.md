# Сборка Android APK

## Среда сборки

Поддерживаются две локальные среды сборки.

**Windows:**
- Windows PowerShell и JDK 22 (javac / keytool).
- Android SDK Platform 36 и Build Tools 35.0.0.
- 7-Zip.
- DPAPI для локального хранения пароля keystore.
- Сборка: experiments/PlaybackPaused/Build-Experiment.ps1.

**Ubuntu VM109:**
- Ubuntu 24.04, OpenJDK 21 LTS.
- Android SDK Platform 36, Build Tools 35.0.0 и Platform Tools 37.0.3.
- zip / unzip.
- Сборка: experiments/PlaybackPaused/Build-Experiment.sh.
- SDK: /home/zre12f/Android/Sdk.

## Исходники и артефакт

Канонические исходники находятся в:

~~~text
experiments/PlaybackPaused/
~~~

Команды сборки из корня репозитория:

Windows PowerShell:

~~~powershell
& ".\experiments\PlaybackPaused\Build-Experiment.ps1"
~~~

Ubuntu VM109:

~~~bash
./experiments/PlaybackPaused/Build-Experiment.sh
~~~

Результат:

~~~text
experiments/PlaybackPaused/build/AirPodsAssistBridge.apk
~~~

Скрипт очищает только генерируемые каталоги classes, dex и файлы APK в build, затем выполняет javac, D8, aapt, zipalign и apksigner.

## Подпись APK

Обе среды используют один оригинальный keystore и сертификат:

- Windows keystore: experiments/PlaybackPaused/experiment-signing.jks.
- Windows DPAPI credential: %APPDATA%/AirPodsAssistBridge/experiment-signing-password.dpapi.
- Ubuntu keystore: /home/zre12f/.config/airpodsassistbridge/experiment-signing.jks (каталог 700, файл 600).
- Ubuntu encrypted credential: /etc/credstore.encrypted/airpodsassistbridge-signing-password (владелец root:root, режим 600).

### Однократная настройка Ubuntu

Пароль переносится из Windows DPAPI один раз специальным provisioning-скриптом:

~~~powershell
.\scripts\provision-linux-signing-credential.ps1
~~~

Скрипт:
1. Расшифровывает DPAPI только в памяти Windows.
2. Передаёт UTF-8 данные через stdin внутри SSH-соединения.
3. На VM109 шифрует их штатной командой systemd-creds encrypt --with-key=host.
4. Проверяет результат сравнением SHA-256, не выводя пароль.
5. Устанавливает права 600 root:root.

На VM109 используется systemd 255. Host key находится в /var/lib/systemd/credential.secret (режим 400 root:root), а зашифрованный credential — в /etc/credstore.encrypted. TPM2 не предоставлен этой VM, поэтому используется привязка к host key systemd. Это защищает credential от чтения непривилегированным пользователем, но не от компрометации root или копирования всего незашифрованного диска VM вместе с host key.

После однократной настройки Linux build script работает без ручного ввода пароля. Он получает credential через sudo -n systemd-creds decrypt и передаёт его непосредственно в stdin keytool и apksigner. Открытый пароль не создаётся в файле, аргументах процессов, переменных окружения или логах.

DPAPI-файл остаётся на Windows. DPAPI-привязка относится к Windows-пользователю и не является переносимым форматом хранения секрета.

## Fail-closed защита

Ни один build script не создаёт signing key автоматически. Windows-скрипт прекращает работу, если отсутствует keystore или DPAPI-файл. Linux-скрипт прекращает работу, если отсутствует оригинальный keystore, encrypted credential или доступ к systemd-creds.

Оба сценария проверяют SHA-256 сертификата в keystore. Если отпечаток не совпадает с сертификатом опубликованных версий, сборка прекращается. После подписи Linux-скрипт дополнительно проверяет сертификат готового APK.

SHA-256 сертификата опубликованных версий:

~~~text
a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9
~~~

Если один из файлов потерян, восстановить оригинал из защищённого хранилища владельца. Не генерировать новый ключ и не удалять имеющийся keystore.

Не помещать keystore, DPAPI-файл, encrypted credential или пароль в Git, GitHub Releases, Issues, Pull Requests или логи — в том числе в private repository.

## Проверки после сборки

Build script выполняет apksigner verify --verbose --print-certs и выводит package metadata через aapt dump badging.

Перед публикацией каждого APK дополнительно сверить:

1. Package ID: com.homelab.airpodsassistbridge.
2. Android versionName: соответствует Git tag без начального v.
3. Android versionCode: больше, чем у любого ранее опубликованного APK, включая Pre-release.
4. SHA-256 сертификата: совпадает с отпечатком выше.
5. SHA-256 APK: записан в release notes.
6. Физические тесты соответствуют заявленным в release notes результатам.

Подробный порядок публикации Stable и Pre-release описан в [RELEASE_PROCESS.md](RELEASE_PROCESS.md).
