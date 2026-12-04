# AirPods Assist Bridge

**Текущая Stable:** `v0.4.2` (Android versionCode 10)

**Предыдущая Stable:** `v0.4.1`; последний проверенный кандидат: `v0.4.2-rc.4`.
**Android package:** `com.homelab.airpodsassistbridge`  
**Назначение:** управление Android-медиаплеером и Home Assistant Assist с помощью нажатий на AirPods Pro 2.

> [!note]
> В `v0.4.2` перенесены протестированные возможности `rc.4`: AudioTrack watchdog, автоматическая привязка/запуск/остановка по AirPods, обновление UI по событиям. На POCO X6 Pro с Android 16 проверены подключение, отключение, освобождение MediaSession и работа Assist; полный повторный тест после reboot и длительного Doze остаётся ограничением.

## Возможности

Приложение поддерживает два режима. Фактические события на проверенной связке AirPods Pro 2 + POCO X6 Pro 5G + HyperOS:

| Жест | Android KeyEvent | Режим A | Режим B |
|---|---|---|---|
| 1 нажатие | `KEYCODE_MEDIA_PAUSE` (127) | Home Assistant Assist | Play/Pause |
| 2 нажатия | `KEYCODE_MEDIA_NEXT` (87) | Play/Pause | Следующий трек/видео |
| 3 нажатия | `KEYCODE_MEDIA_PREVIOUS` (88) | Следующий трек/видео | Home Assistant Assist |

Режим выбирается в приложении и сохраняется локально. Bridge обрабатывает команды реального медиаплеера через Android MediaController.

При вызове Assist Bridge сохраняет состояние текущего проигрывателя, ставит его на паузу и после закрытия Assist пытается возобновить тот же материал. Если плеер до вызова Assist уже был на паузе, автоматического запуска не происходит. Если пользователь успел переключить материал или отправил другую медиакоманду, автоматическое возобновление отменяется.

В `v0.4.2-rc.1` добавлен контроль состояния silent AudioTrack: сервис проверяет поток записи, состояние трека и свежесть успешных записей, а при зависании или остановке пытается пересоздать keepalive с ограничением частоты повторов. Экран приложения прокручивается по вертикали и показывает состояние Audio keepalive.

## Автозапуск по AirPods (Android 16)

Автозапуск **выключен по умолчанию**. Для включения откройте приложение, нажмите **«Автозапуск AirPods: привязать / включить»** и подтвердите выбор AirPods в системном интерфейсе Android Companion Device Manager. Это отдельное подтверждение для приложения Bridge, не требующее удаления Bluetooth-пары.

После успешной привязки Android наблюдает за соединением выбранной гарнитуры:
- `BT_CONNECTED` — Bridge запускается в foreground, если он ещё не работает.
- `BT_DISCONNECTED` — Bridge останавливается, **только если он был запущен автоматически**.
- `BLE_APPEARED` — не запускает Bridge: нахождение AirPods рядом не означает активное аудиоподключение.
- При перезагрузке/обновлении приложения `BootRestoreReceiver` восстанавливает наблюдение, но не включает AudioTrack просто по факту загрузки системы.
- Ручная кнопка **START** сохраняется: пользовательский запуск переводит службу в ручной режим, и отключение AirPods не завершит её.
- **«Автозапуск AirPods: выключить»** прекращает системное наблюдение и останавливает только автоматически запущенную службу.

В строке состояния отображается `Автозапуск AirPods: OFF / OBSERVING / CONNECTED / DISCONNECTED / START_FAILED`. Сам `Bridge: ACTIVE` теперь определяется по реально работающей службе в процессе, а не по старому флагу, сохранившемуся после перезагрузки.

Проводные USB-гарнитуры пока **не включены в автоматическую обработку**: у них будет отдельный источник событий и проверка аудиомаршрута. Обычная кнопка START/STOP доступна и с ними. Автозапуск по AirPods не использует непрерывный Bluetooth-опрос и не держит AudioTrack включённым без подключённого устройства.

## Как устроено

1. AirPods передают Bluetooth media-key события Android.
2. Foreground service Bridge владеет собственной Android MediaSession и удерживает приоритет медиакнопок с помощью бесшумного AudioTrack и Priority Keeper.
3. Bridge получает доступ к внешним медиасессиям через Android Notification Listener и отправляет команды реальному плееру через MediaController.
4. Для запуска Home Assistant Assist Bridge отправляет broadcast в MacroDroid.
5. MacroDroid открывает AssistActivity приложения Home Assistant Companion и запускает `assist-watchdog.sh` через Shizuku-Next.
6. Watchdog отслеживает системные признаки активности Assist и микрофона, закрывает завершённый экран Assist и отправляет обратный broadcast.
7. AssistReturnReceiver передаёт событие BridgeService, который проверяет исходную медиасессию и при выполнении условий отправляет PLAY.

Подробная схема и технические детали: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

Правила разработки, тестовых Pre-release и стабильных выпусков: [docs/RELEASE_PROCESS.md](docs/RELEASE_PROCESS.md).

Подробные примечания к конкретной сборке: [experiments/PlaybackPaused/README.md](experiments/PlaybackPaused/README.md).

## Проверенная среда

| Компонент | Значение на момент фиксации |
|---|---|
| Телефон | POCO X6 Pro 5G, модель 2311DRK48G |
| Android | 16 / API 36 |
| HyperOS | 3.0.302.0.WNLRUXM |
| Bridge | Проверенный кандидат: `0.4.2-rc.4` (code 9); Stable: `0.4.2` (code 10), та же функциональность |
| minSdk / targetSdk | 26 / 34 |
| MacroDroid | 6.1.5 |
| Home Assistant Companion | 2026.11.1-full |
| Shizuku-Next | 14.0.42-next |

Это подтверждённая конфигурация тестового телефона, а не заявление о проверке на всех Android-устройствах.

## Установка

1. Для обычного использования установите Stable `v0.4.2` через Komi Store (канал **Stable**). Установленная `0.4.2-rc.4` обновляется поверх с сохранением настроек: versionCode 9 → 10, прежний сертификат.
2. Установите APK как обычное Android-приложение.
3. В системных настройках Android выдайте **AirPods Assist Bridge** доступ к уведомлениям / Notification Listener. Это разрешение необходимо для получения списка активных MediaSession.
4. Откройте приложение, выберите режим A или B и нажмите **START**.
5. Убедитесь, что приложение показывает активный статус. MacroDroid и Shizuku-Next должны быть настроены и доступны для запуска watchdog.

### После перезагрузки телефона

В версиях v0.4.0 и v0.4.1 нет `BOOT_COMPLETED` receiver. В `v0.4.2` после перезагрузки автоматически восстанавливается наблюдение за **ранее привязанными** AirPods; сам сервис запускается при событии Bluetooth-подключения, если функция включена и Android разрешает фоновый старт. Без привязки доступен ручной START.

## Разрешения и приватность

- Для доступа к активным медиасессиям требуется системное разрешение Notification Listener.
- Используется foreground service типа `mediaPlayback`.
- Приложение объявляет `POST_NOTIFICATIONS`.
- В AndroidManifest v0.4.2 нет разрешения `INTERNET`.
- Bridge не хранит Home Assistant token, не отправляет голосовые данные в Home Assistant самостоятельно и не записывает содержимое микрофона.
- Голосовой ввод выполняет Home Assistant Companion. Watchdog читает только системные признаки активности аудиозаписи/воспроизведения и состояние окна.

## Структура репозитория

```text
AirPodsAssistBridge/
├── README.md
├── CHANGELOG.md
├── .gitignore
├── .gitattributes
├── docs/
│   ├── ARCHITECTURE.md
│   ├── BUILD.md
│   ├── RELEASE_PROCESS.md
├── experiments/
│   └── PlaybackPaused/
│       ├── AndroidManifest.xml
│       ├── Build-Experiment.ps1
│       ├── Build-Experiment.sh
│       └── src/
│           └── com/homelab/airpodsassistbridge/
│               ├── MainActivity.java
│               ├── BridgeService.java
│               ├── MediaAccess.java
│               ├── AssistReturnReceiver.java
│               ├── HeadsetAutoStart.java
│               ├── AirPodsCompanionService.java
│               └── BootRestoreReceiver.java
└── scripts/
    └── assist-watchdog.sh
```

В репозитории сохраняется единственная актуальная реализация `experiments/PlaybackPaused`, соответствующая Stable v0.4.2. Старые корневые исходники, промежуточные APK и предыдущие экспериментальные сборки не публикуются.

## Сборка из исходников

Linux-сборка для VM109 выполняется `experiments/PlaybackPaused/Build-Experiment.sh` (JDK 21, Android SDK Platform 36, Build Tools 35.0.0). Поддерживается и Windows PowerShell-сборка. Подробности в [docs/BUILD.md](docs/BUILD.md).

**Важно о подписи:** исходный keystore и пароли не включены в Git. На VM109 пароль хранится только в защищённом systemd credential и передаётся инструментам через stdin. Все APK подписываются прежним сертификатом: новый ключ не позволит обновить установленное приложение без удаления данных.

## Выпуск v0.4.2

- Android `versionName=0.4.2`, `versionCode=10`; тег GitHub `v0.4.2`.
- AudioTrack watchdog восстанавливает бесшумный поток при его остановке/зависании (с ограничением повторов).
- Уже сопряжённые AirPods выбираются в системе через Companion Device Manager (с запросом `BLUETOOTH_CONNECT`), без удаления Bluetooth-пары.
- При подключении AirPods Bridge запускается автоматически, при отключении останавливается только автоматически запущенная сессия; ручной `START` имеет приоритет.
- При отключении освобождаются MediaSession и AudioTrack, постоянный Bluetooth-опрос отсутствует.
- Статусы UI обновляются по событиям SharedPreferences, без таймера и опроса.
- Обновление из `rc.4` с сохранением прежних настроек, пакета и сертификата.
- Подтверждено на POCO X6 Pro: системная ассоциация AirPods, `AUTO_START`, авто-STOP, отсутствие активного фейкового AudioTrack после отключения; медиажесты/Assist и обновление UI протестированы пользователем.
- Полный регрессионный тест после reboot и длительного Doze в `rc.4` ещё не проводился. USB-наушники пока управляются вручную.
## Кандидат v0.4.2-rc.1

- Android `versionName=0.4.2-rc.1`, `versionCode=6`; Git tag: `v0.4.2-rc.1`.
- Добавлен независимый AudioTrack health watchdog: проверяет состояние трека, writer thread и прогресс записи; при сбое пересоздаёт keepalive с backoff 5 секунд.
- MainActivity теперь прокручивается и показывает `Audio keepalive` (ACTIVE / RECOVERING / DEGRADED / ERROR / STOPPED).
- Сборка на VM109 прошла; подписи v2/v3 валидны, сертификат совпадает с предыдущими версиями.
- SHA-256 APK: `d056a57ede62110c6910465a0f7beda6f281517bbbc5d5acf0a6ba0700eec251`.
- SHA-256 сертификата: `a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9`.
- Физическая проверка восстановления после длительной блокировки/Doze ещё не выполнена. Не считать RC подтверждённо стабильной до этого теста.

## Релиз v0.4.1

- Версия Android: `0.4.1` (`versionCode=5`), тег GitHub: `v0.4.1`.
- Изменено только обозначение версии в AndroidManifest; Java/DEX-код идентичен `v0.4.0`.
- Можно установить поверх v0.4.0, поскольку package ID и подпись не менялись.
- SHA-256 APK: `B9C4B26B6228C0C73DA6A9299380BB6AB275F8312AD16EBFD85D7F7CF100A758`.
- SHA-256 сертификата подписи: `a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9`.

## Исторический релиз v0.4.0

- Версия: `0.4.0-playback-resume`
- Version code: `4`
- SHA-256 APK: `4E34B97D5AD9F9E0FE6C6E4B5444F3A904A4C484DA0EA689C83DD0CE078228B0`
- SHA-256 сертификата подписи: `a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9`

APK в релизе должен быть именно текущим артефактом `experiments/PlaybackPaused/build/AirPodsAssistBridge.apk`, а не любым другим файлом из локальных каталогов сборки.

## Известные ограничения v0.4.2

- Автоматический Bluetooth lifecycle реализован для выбранных AirPods через Companion Device Manager (тестовая среда Android 16 / HyperOS); на других Android-устройствах поведение не подтверждено.
- После reboot и длительного Doze полный тест `v0.4.2-rc.4` не завершён; системные ограничения HyperOS могут влиять на фоновый старт.
- Автоматическое управление подключением проводных USB-наушников ещё не реализовано, но ручной START/STOP доступен.
- При уничтожении MediaSession внешним плеером нельзя гарантировать автоматическое восстановление воспроизведения.
- Закрытие Assist и возврат воспроизведения зависят от настроенных MacroDroid, Shizuku-Next и watchdog.
- Нет полного автоматизированного регрессионного набора для всех плееров, Bluetooth-наушников и версий Android.
## Происхождение и лицензия

Механика удержания приоритета MediaSession и бесшумного AudioTrack изучалась на примере [JKPR0D/media-button-blocker](https://github.com/JKPR0D/media-button-blocker). AirPods Assist Bridge — отдельная реализация с собственной маршрутизацией команд, интеграцией MacroDroid и логикой возврата медиасессии.

Лицензия этого проекта пока не назначена. До добавления отдельного файла LICENSE права на исходный код не следует считать предоставляющими разрешение на распространение, модификацию или коммерческое использование.
