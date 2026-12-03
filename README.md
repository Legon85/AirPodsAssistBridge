# AirPods Assist Bridge

**Текущая тестовая версия:** `v0.4.2-rc.1` (Pre-release candidate)  
**Последняя Stable:** `v0.4.1`
**Android package:** `com.homelab.airpodsassistbridge`  
**Назначение:** управление Android-медиаплеером и Home Assistant Assist с помощью нажатий на AirPods Pro 2.

> [!note]
> Кандидат `v0.4.2-rc.1` добавляет независимый watchdog восстановления silent AudioTrack, отображение его состояния и прокручиваемый экран настроек. Сборка и подпись проверены на Ubuntu VM109. Физические тесты на телефоне, включая длительный Doze/экран блокировки, ещё не выполнены. Автозапуск после полной перезагрузки Android по-прежнему не реализован.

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
| Bridge | Установленная Stable: 0.4.1; кандидат: 0.4.2-rc.1, versionCode 6 (ещё не проверен на телефоне) |
| minSdk / targetSdk | 26 / 34 |
| MacroDroid | 6.1.5 |
| Home Assistant Companion | 2026.11.1-full |
| Shizuku-Next | 14.0.42-next |

Это подтверждённая конфигурация тестового телефона, а не заявление о проверке на всех Android-устройствах.

## Установка

1. Для обычного использования установите Stable `v0.4.1`. Для проверки кандидата скачайте APK из Pre-release `v0.4.2-rc.1` и включите **Include betas** в Komi Store.
2. Установите APK как обычное Android-приложение.
3. В системных настройках Android выдайте **AirPods Assist Bridge** доступ к уведомлениям / Notification Listener. Это разрешение необходимо для получения списка активных MediaSession.
4. Откройте приложение, выберите режим A или B и нажмите **START**.
5. Убедитесь, что приложение показывает активный статус. MacroDroid и Shizuku-Next должны быть настроены и доступны для запуска watchdog.

### После перезагрузки телефона

В версиях v0.4.0 и v0.4.1 нет `BOOT_COMPLETED` receiver. После полной перезагрузки телефона Bridge нужно открыть вручную и нажать START. Автозапуск после reboot — известная задача для следующей версии.

## Разрешения и приватность

- Для доступа к активным медиасессиям требуется системное разрешение Notification Listener.
- Используется foreground service типа `mediaPlayback`.
- Приложение объявляет `POST_NOTIFICATIONS`.
- В AndroidManifest v0.4.0 нет разрешения `INTERNET`.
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
│       └── src/
│           └── com/homelab/airpodsassistbridge/
│               ├── MainActivity.java
│               ├── BridgeService.java
│               ├── MediaAccess.java
│               └── AssistReturnReceiver.java
└── scripts/
    └── assist-watchdog.sh
```

В репозиторий включена только каноническая исходная ветка `experiments/PlaybackPaused`, соответствующая v0.4.0. Старые корневые исходники, промежуточные APK и предыдущие экспериментальные сборки не публикуются.

## Сборка из исходников

Текущий PowerShell build script рассчитан на исходную среду разработки Legion и использует локально установленные JDK 22, Android SDK Platform 36, Android build tools и 7-Zip. Подробности и ограничения описаны в [docs/BUILD.md](docs/BUILD.md).

**Важно о подписи:** keystore и DPAPI-файл с паролем не включены в Git. Они остаются только в локальной среде владельца. Без исходного keystore нельзя подписать новую сборку тем же сертификатом; APK, подписанный новым ключом, не установится поверх текущего приложения как обычное обновление. Не удаляйте локальный keystore и не создавайте новый, если требуется сохранить возможность обновления установленного приложения.

## Кандидат v0.4.2-rc.1

- Android `versionName=0.4.2-rc.1`, `versionCode=6`; Git tag: `v0.4.2-rc.1`.
- Добавлен независимый AudioTrack health watchdog: проверяет состояние трека, writer thread и прогресс записи; при сбое пересоздаёт keepalive с backoff 5 секунд.
- MainActivity теперь прокручивается и показывает `Audio keepalive` (ACTIVE / RECOVERING / DEGRADED / ERROR / STOPPED).
- Сборка на VM109 прошла; подписи v2/v3 валидны, сертификат совпадает с предыдущими версиями.
- SHA-256 APK: `e6197482f7172ef7dc325685f3d8bbd49c28281fe95be99d623404c7d9ecbaab`.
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

## Известные ограничения кандидата v0.4.2-rc.1

- Нет автозапуска Bridge после полной перезагрузки Android; после reboot сервис нужно запустить вручную.
- Новый AudioTrack watchdog прошёл компиляцию и проверку подписи, но его восстановление после длительного Doze ещё требует физического теста на Poco X6 Pro.
- Если медиаплеер полностью уничтожает собственную MediaSession, универсально восстановить его воспроизведение нельзя.
- Сценарий Assist зависит от MacroDroid, Shizuku-Next и работающего watchdog для закрытия Assist и возврата к медиаплееру.
- Полный автоматизированный регрессионный набор для всех плееров и устройств не создан.

## Происхождение и лицензия

Механика удержания приоритета MediaSession и бесшумного AudioTrack изучалась на примере [JKPR0D/media-button-blocker](https://github.com/JKPR0D/media-button-blocker). AirPods Assist Bridge — отдельная реализация с собственной маршрутизацией команд, интеграцией MacroDroid и логикой возврата медиасессии.

Лицензия этого проекта пока не назначена. До добавления отдельного файла LICENSE права на исходный код не следует считать предоставляющими разрешение на распространение, модификацию или коммерческое использование.
