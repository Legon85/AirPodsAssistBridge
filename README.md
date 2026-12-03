# AirPods Assist Bridge

**Текущая версия:** `v0.4.1`
**Android package:** `com.homelab.airpodsassistbridge`  
**Назначение:** управление Android-медиаплеером и Home Assistant Assist с помощью нажатий на AirPods Pro 2.

> [!note]
> Версия `v0.4.0` — исходная рабочая сборка, проверенная 2 декабря 2026 года. Версия `v0.4.1` исправляет исключительно Android-метаданные версии для корректного отслеживания обновлений Komi Store. Исполняемый DEX-код обеих сборок идентичен. Автозапуск после reboot и прокрутка UI пока не добавлены.

## Возможности

На проверенной связке **AirPods Pro 2 + POCO X6 Pro 5G + HyperOS** выбран режим B:

| Действие | Результат |
|---|---|
| 1 нажатие | Переключение Play/Pause по фактическому состоянию внешнего плеера |
| 2 нажатия | Следующий трек/видео |
| 3 нажатия | Запуск Home Assistant Assist |

При вызове Assist Bridge сохраняет состояние текущего проигрывателя, ставит его на паузу и после закрытия Assist пытается возобновить тот же материал. Если плеер до вызова Assist уже был на паузе, автоматического запуска не происходит. Если пользователь успел переключить материал или отправил другую медиакоманду, автоматическое возобновление отменяется.

Режим A также присутствует в приложении, но в рабочей конфигурации выбран режим B.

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
| Bridge | 0.4.0-playback-resume, versionCode 4 |
| minSdk / targetSdk | 26 / 34 |
| MacroDroid | 6.1.5 |
| Home Assistant Companion | 2026.11.1-full |
| Shizuku-Next | 14.0.42-next |

Это подтверждённая конфигурация тестового телефона, а не заявление о проверке на всех Android-устройствах.

## Установка

1. Откройте [Releases](https://github.com/Legon85/AirPodsAssistBridge/releases) и скачайте `AirPodsAssistBridge.apk` из последнего стабильного релиза (`v0.4.1`).
2. Установите APK как обычное Android-приложение.
3. В системных настройках Android выдайте **AirPods Assist Bridge** доступ к уведомлениям / Notification Listener. Это разрешение необходимо для получения списка активных MediaSession.
4. Откройте приложение, выберите режим B и нажмите **START**.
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

## Известные ограничения v0.4.0 и v0.4.1

- Нет автозапуска Bridge после полной перезагрузки Android.
- Экран MainActivity не имеет вертикальной прокрутки; на телефонах с небольшой доступной высотой нижние элементы интерфейса могут быть обрезаны.
- Если медиаплеер полностью уничтожает собственную MediaSession, универсально восстановить его воспроизведение нельзя.
- Сценарий зависит от MacroDroid, Shizuku-Next и работающего watchdog для закрытия Assist и возврата к медиаплееру.
- Полный автоматизированный регрессионный набор для всех плееров и устройств не создан.

## Происхождение и лицензия

Механика удержания приоритета MediaSession и бесшумного AudioTrack изучалась на примере [JKPR0D/media-button-blocker](https://github.com/JKPR0D/media-button-blocker). AirPods Assist Bridge — отдельная реализация с собственной маршрутизацией команд, интеграцией MacroDroid и логикой возврата медиасессии.

Лицензия этого проекта пока не назначена. До добавления отдельного файла LICENSE права на исходный код не следует считать предоставляющими разрешение на распространение, модификацию или коммерческое использование.
