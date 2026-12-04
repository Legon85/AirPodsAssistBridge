# Техническая архитектура и эксплуатация

Этот документ фиксирует архитектуру и конфигурацию baseline v0.4.0 по состоянию на 2026-12-02. Он описывает реально проверенную конфигурацию; неподтверждённые параметры явно отмечены.

# AirPods Pro 2 → Home Assistant Assist на Android

> [!success] Текущее состояние — 2026-12-02
> Пользователь подтвердил, что после последних исправлений схема, похоже, наконец работает. Bridge v0.4.0 установлен и запущен. В текущей проверке ADB приложение владело медиакнопками, работало как foreground service, а разрешение Notification Listener было включено. Полный набор регрессионных тестов после подтверждения не выполнялся.

## 1. Назначение и текущая архитектура

Цель — использовать физические нажатия AirPods Pro 2 на Poco X6 Pro 5G для управления реальным Android-медиаплеером и Home Assistant Assist, не ломая управление воспроизведением.

Это не штатная интеграция AirPods с Home Assistant. AirPods передают обычные Bluetooth media-key события Android. Наше приложение Bridge становится владельцем MediaSession для медиакнопок, интерпретирует события и перенаправляет нужные команды настоящему проигрывателю через Android MediaController.

Bridge не открывает Home Assistant напрямую по API. Для запуска Assist он отправляет собственный broadcast в MacroDroid. MacroDroid открывает Activity приложения Home Assistant Companion. После завершения Assist shell-скрипт отправляет обратный broadcast в Bridge, и Bridge восстанавливает прежнее воспроизведение.

### 1.1. Общая схема

~~~mermaid
flowchart TD
    A["AirPods Pro 2<br/>нажатие на ножку"] --> B["Bluetooth media-key event<br/>Android / HyperOS"]
    B --> C["AirPods Assist Bridge<br/>MediaSession + Priority Keeper"]
    C -->|"1×"| D["MediaController"]
    D --> E["Настоящий плеер<br/>Play / Pause"]
    C -->|"2×"| F["MediaController"]
    F --> G["Настоящий плеер<br/>skipToNext"]
    C -->|"3×"| H["Снимок состояния плеера<br/>и Pause"]
    H --> I["Broadcast REQUEST_ASSIST"]
    I --> J["MacroDroid: макрос v3"]
    J --> K["Home Assistant Companion<br/>AssistActivity"]
    K --> L["MacroDroid: watchdog v2/v3"]
    L --> M["assist-watchdog.sh<br/>Shizuku"]
    M --> N["Контроль Assist / микрофона / аудио"]
    N --> O["Закрытие Assist или обнаружение выхода"]
    O --> P["Broadcast ASSIST_FINISHED"]
    P --> Q["AssistReturnReceiver"]
    Q --> R["BridgeService"]
    R --> S{"Та же медиасессия<br/>и тот же материал?"}
    S -->|"Да, пользователь не отменил"| T["MediaController.play()"]
    S -->|"Нет / пользователь отменил"| U["Не возобновлять"]
~~~

### 1.2. Компоненты и границы ответственности

| Компонент | Что делает | Чего не делает |
|---|---|---|
| AirPods Pro 2 | Передают media-key события через Bluetooth | Не запускают HA API и не знают о MacroDroid |
| Android / HyperOS | Маршрутизирует события к активной MediaSession | Не гарантирует, что команды попадут именно в нужный плеер |
| Bridge MainActivity | Настройка режима, разрешения, START/STOP, статус | Не управляет голосовым конвейером HA |
| BridgeService | Удерживает приоритет медиакнопок, маршрутизирует команды, сохраняет состояние плеера | Не воспроизводит пользовательскую музыку и не записывает микрофон |
| MediaAccess | Даёт Android доступ к активным MediaSession через Notification Listener | Не анализирует содержимое уведомлений |
| MacroDroid | Запускает Assist и watchdog | Не выбирает медиасессию и не управляет воспроизведением напрямую |
| Shizuku-Next | Исполняет shell-команду MacroDroid с правами shell | Не является частью кода Bridge |
| assist-watchdog.sh | Контролирует жизненный цикл Assist и отправляет сигнал завершения | Не распознаёт речь и не читает аудиоданные |
| AssistReturnReceiver | Принимает обратный broadcast | Не восстанавливает музыку самостоятельно |
| Home Assistant Companion | Открывает Assist, использует микрофон и выбранный HA Assist pipeline | Не управляет приоритетом AirPods media-key событий |


## 2. Зафиксированная среда

### 2.1. Телефон и Android

| Параметр | Подтверждённое значение |
|---|---|
| Телефон | POCO X6 Pro 5G |
| Product model | `2311DRK48G` |
| Android | `16` |
| SDK | `36` |
| HyperOS | `3.0.302.0.WNLRUXM` |
| AirPods | AirPods Pro 2 |
| Режим Bridge | **B — 1× Play/Pause, 2× Next, 3× Assist** |

### 2.2. Установленные приложения

| Приложение | Package ID | Версия на момент проверки |
|---|---|---|
| AirPods Assist Bridge | `com.homelab.airpodsassistbridge` | `0.4.0-playback-resume`, versionCode `4` |
| MacroDroid | `com.arlosoft.macrodroid` | `6.1.5` |
| Home Assistant Companion | `io.homeassistant.companion.android` | `2026.11.1-full`, versionCode `25506` |
| Shizuku-Next | `moe.shizuku.privileged.api` | `14.0.42-next`, versionCode `2166` |

Версии считаны через ADB-команду `dumpsys package` 2026-12-02.

**Про Assist pipeline:** Bridge запускает только Activity `io.homeassistant.companion.android.assist.AssistActivity`. Какой STT, conversation agent и TTS будут использоваться, определяется настройкой Assist в Home Assistant Companion / Home Assistant. Точный выбранный на телефоне pipeline в этой контрольной точке отдельно не прочитан — не подменять это предположением.

## 3. AirPods: реальные события и режимы

### 3.1. Фактические KeyEvent на Poco X6 Pro

В ходе физического теста наушников ADB зафиксировал следующую последовательность:

| Жест AirPods | KeyCode | Android constant | Назначение в текущем режиме B |
|---|---:|---|---|
| 1 нажатие | `127` | `KEYCODE_MEDIA_PAUSE` | Переключение Play/Pause по фактическому состоянию плеера |
| 2 нажатия | `87` | `KEYCODE_MEDIA_NEXT` | Следующее видео/трек |
| 3 нажатия | `88` | `KEYCODE_MEDIA_PREVIOUS` | Вызов Home Assistant Assist |

Это наблюдение относится к текущей связке AirPods Pro 2 + Poco X6 Pro + HyperOS. Не считать его универсальным для всех Android-телефонов и прошивок.

### 3.2. Текущий режим B

В SharedPreferences приложения `bridge` параметр `assist_single` установлен в `false`.

- 1× — Play/Pause.
- 2× — Next.
- 3× — Assist.

Важная особенность: физическое одиночное нажатие на этой связке может приходить в Bridge как `KEYCODE_MEDIA_PAUSE`, даже когда настоящий плеер уже находится в состоянии PAUSED. Поэтому в v0.4.0 этот код нельзя трактовать как безусловный `pause()`.

Bridge проверяет реальное состояние внешней MediaSession:
- если плеер `PLAYING` или `BUFFERING` — отправляет `pause()`;
- если плеер не играет — отправляет `play()`, если сессия поддерживает `ACTION_PLAY`.

Именно это исправляет прежнюю ситуацию, когда одиночное нажатие повторно ставило на паузу уже остановленное воспроизведение.

### 3.3. Альтернативный режим A

В интерфейсе Bridge оставлен альтернативный режим:

- 1× — Assist;
- 2× — Play/Pause;
- 3× — Next.

Сейчас он **не выбран**. Не переключать на него при обычной эксплуатации.

## 4. AirPods Assist Bridge — приложение и исходный код

### 4.1. Идентификаторы и версия

~~~text
App label: AirPods Assist Bridge
Package:   com.homelab.airpodsassistbridge
Version:   0.4.0-playback-resume
VersionCode: 4
minSdk:    26
targetSdk: 34
~~~

Приложение самописное, устанавливается как обычный APK. Это не приложение Assistant Trigger и не установленный Media Button Blocker.

### 4.2. AndroidManifest и разрешения

В актуальном манифесте объявлены:

- `android.permission.FOREGROUND_SERVICE`
- `android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK`
- `android.permission.POST_NOTIFICATIONS`

Компоненты:
- `MainActivity` — launcher Activity;
- `BridgeService` — foreground service типа `mediaPlayback`;
- `MediaAccess` — `NotificationListenerService` с `BIND_NOTIFICATION_LISTENER_SERVICE`;
- `AssistReturnReceiver` — экспортированный receiver для обратного сигнала, защищённый `android.permission.DUMP`.

В манифесте нет разрешения `INTERNET`. Bridge не обращается к Home Assistant REST/WebSocket API, не хранит HA-токен и не требует root.

### 4.3. MainActivity

Главный экран приложения содержит:

1. **Доступ к медиасессиям (Android)** — открывает настройки Notification Listener.
2. **Режим A** — альтернативная схема нажатий.
3. **Режим B** — текущая схема.
4. **START** — запускает `BridgeService` через `startForegroundService()`.
5. **STOP** — останавливает Bridge и освобождает его MediaSession/AudioTrack.
6. **Тест: открыть Home Assistant Assist** — отдельная проверка запуска Assist, не основной маршрут AirPods.
7. **Обновить статус** — показывает:
   - `MediaSession access: OK/НЕТ`;
   - выбранный режим;
   - `Bridge: ACTIVE/OFF`;
   - последнее событие.

Для START приложение проверяет, что компонент `MediaAccess` присутствует в системном `enabled_notification_listeners`.

### 4.4. MediaAccess и доступ к медиасессиям

Файл: `MediaAccess.java`.

Класс наследуется от `NotificationListenerService`. Он нужен прежде всего как разрешённый Android-компонент, через который `MediaSessionManager.getActiveSessions()` получает список активных медиасессий.

Сервис не извлекает текст уведомлений и не обрабатывает их содержимое. В `onListenerConnected()` записывается только диагностическое сообщение в Logcat.

**Разрешение обязательно:** системный доступ «Уведомления и доступ к уведомлениям» для `AirPods Assist Bridge`. На 2026-12-02 компонент Bridge присутствовал в `settings get secure enabled_notification_listeners`.

Следствие разрешения: Android предоставляет приложению класс доступа Notification Listener, который потенциально может видеть уведомления. Выдавать его следует только доверенному приложению. В текущем коде Bridge использует его для получения MediaSession.


### 4.5. BridgeService: MediaSession и удержание приоритета

Файл: `BridgeService.java`.

`BridgeService` — основная логика приложения. При запуске он:

1. Создаёт low-importance notification channel `airpods_bridge_test`.
2. Запускает foreground notification с заголовком `AirPods Assist Bridge` и действием STOP.
3. Получает `MediaSessionManager`.
4. Создаёт собственную активную `MediaSession` с тегом `AirPods_Assist_Bridge`.
5. Запускает бесшумный `AudioTrack`.
6. Подписывается на события смены владельца media keys, изменения активных сессий и аудиорежима.
7. Запускает периодический Priority Watchdog.

Foreground service использует тип `mediaPlayback`. Уведомление постоянно отображается, пока Bridge работает. Это не ошибка и не лишний медиаплеер, а часть механизма удержания маршрутизации.

#### Собственная MediaSession

Bridge публикует следующие действия:

- `ACTION_PLAY`
- `ACTION_PAUSE`
- `ACTION_PLAY_PAUSE`
- `ACTION_SKIP_TO_NEXT`
- `ACTION_SKIP_TO_PREVIOUS`

В `PlaybackState` собственная сессия публикуется как `STATE_PLAYING`, позиция `0`, скорость `1.0`. В metadata указаны:
- Title: `AirPods Assist Bridge`;
- Artist: `Media button priority keeper`.

Это служебная MediaSession. Она не является настоящим проигрывателем пользователя.

#### Бесшумный AudioTrack

Чтобы Android/HyperOS учитывал Bridge как активного воспроизводящего участника и направлял media keys в его сессию, приложение запускает настоящий, но бесшумный AudioTrack.

Параметры из исходного кода:

| Параметр | Значение |
|---|---|
| Stream | `AudioManager.STREAM_MUSIC` |
| Sample rate | `16000 Hz` |
| Каналы | `CHANNEL_OUT_MONO` |
| Формат | `ENCODING_PCM_16BIT` |
| Режим | `AudioTrack.MODE_STREAM` |
| Данные | Массив нулевых байтов |
| Запись | Цикл с паузой около `60 ms` |

Таким образом, аудиопоток реально запущен, но в него передаются нули. Он не должен создавать слышимый звук.

При остановке сервиса AudioTrack приостанавливается, очищается, останавливается и освобождается.

#### Priority Keeper

Назначение — поддерживать Bridge владельцем media-key событий, поскольку Android может передать приоритет другому приложению после его запуска или изменения аудиорежима.

В коде предусмотрены:

- проверка владельца через `MediaSessionManager.getMediaKeyEventSessionPackageName()` на Android 13+ (API 33+);
- `OnMediaKeyEventSessionChangedListener`;
- `OnActiveSessionsChangedListener` — отслеживание изменения набора сторонних медиасессий;
- `AudioManager.OnModeChangedListener` на Android 12+ (API 31+);
- периодический watchdog с интервалом `1000 ms`;
- debounce запроса восстановления `150 ms`;
- проверка результата примерно через `400 ms`;
- до четырёх повторных попыток, если владелец не вернулся к Bridge.

Для восстановления приоритета выполняется soft restart:
1. Создаётся новая активная MediaSession.
2. Старая сессия освобождается.
3. Перезапускается бесшумный AudioTrack.
4. Повторно создаётся foreground notification.

Soft restart не должен останавливать настоящий плеер и не меняет его аудиофокус.

### 4.6. Обработка media keys

Внутренний callback `Buttons` переопределяет `onMediaButtonEvent()`.

Обрабатываются события только:
- `ACTION_DOWN`;
- `repeatCount == 0`.

После обработки возвращается `true`, то есть событие считается обработанным Bridge и не должно повторно уходить обычному медиаплееру как исходная кнопка.

В Logcat сохраняются:
- action;
- keyCode;
- repeatCount;
- eventTime;
- downTime;
- deviceId;
- source;
- текущий media-key owner.

Также обрабатываются callbacks `onPlay()`, `onPause()`, `onSkipToNext()` и `onSkipToPrevious()`.

### 4.7. Выбор настоящего плеера

Bridge получает список через:

~~~java
manager.getActiveSessions(
    new ComponentName(this, MediaAccess.class)
)
~~~

В v0.4.0 используется следующий алгоритм:

1. Исключить собственную MediaSession Bridge.
2. Перебирать сторонние сессии в порядке приоритета, который вернул Android.
3. Если найдена сессия `PLAYING`, выбрать её.
4. Если играющей нет, запомнить первую `PAUSED`, `STOPPED` или `NONE` сессию, поддерживающую команды управления.
5. Если такой нет, использовать первый подходящий fallback.

Для выбранного `MediaController` читаются `PlaybackState` и доступные `actions`.

Команды:
- Play — только при наличии `ACTION_PLAY`;
- Pause — только при наличии `ACTION_PAUSE`;
- Next — только при наличии `ACTION_SKIP_TO_NEXT`.

После команды Bridge повторно читает состояние выбранной сессии примерно через `700 ms` и пишет результат в Logcat.

Это не жёсткая привязка к YouTube: приложение рассчитано на любую внешнюю MediaSession, которая предоставляет нужные действия. В ходе тестов использовалась сессия `anddea.youtube` (YouTube Player).

## 5. Вызов Assist и возврат воспроизведения

### 5.1. Что происходит перед Assist

При тройном нажатии Bridge вызывает `assist()`.

Если предыдущий снимок ещё не ожидает возврата, выполняется `capturePlaybackForAssist()`:

1. Выбирается текущая внешняя MediaSession.
2. Проверяется состояние.
3. Если плеер не в `PLAYING` или `BUFFERING`, снимок не создаётся и автоматического возобновления не будет.
4. Если плеер играет, сохраняются:
   - package name приложения;
   - `mediaId`;
   - title;
   - artist;
   - текущая позиция PlaybackState.
5. Устанавливается `assistResumePending = true`.
6. Настоящему плееру отправляется `pause()`.
7. Bridge отправляет MacroDroid broadcast `com.homelab.airpodsassistbridge.REQUEST_ASSIST`.

Позиция сохраняется для диагностики, но Bridge не делает seek при возврате. Поскольку плеер не уничтожается, а только ставится на паузу, он должен продолжить с собственной сохранённой позиции.

### 5.2. Что происходит после Assist

После получения `ASSIST_FINISHED`:

1. Receiver вызывает `BridgeService.notifyAssistFinished()`.
2. Сигнал передаётся в основной Handler сервиса.
3. Если нет ожидающего снимка, ничего не происходит.
4. Если пользователь успел дать другую медиакоманду, автозапуск отменяется.
5. Bridge повторно ищет сессию сохранённого package name.
6. Проверяет, что текущий материал соответствует сохранённому `mediaId`/title.
7. Если сессия уже `PLAYING` или `BUFFERING`, ничего не делает.
8. Проверяет `ACTION_PLAY`.
9. Отправляет `TransportControls.play()`.
10. Через `1200 ms` повторно читает состояние и пишет результат проверки в Logcat.
11. Снимок очищается.

### 5.3. Условия, при которых Bridge НЕ возобновляет плеер

Это защитная логика, а не ошибка:

- До вызова Assist плеер уже был на паузе.
- Внешняя MediaSession отсутствовала.
- Целевая сессия исчезла.
- Текущий материал отличается от сохранённого.
- Плеер уже сам возобновился.
- Нет `ACTION_PLAY`.
- Пользователь во время Assist дал другую медиакоманду, которая отменяет автоматический возврат.
- Сам BridgeService остановлен или уничтожен до получения обратного сигнала.

Если приложение-плеер полностью уничтожило свою MediaSession, Bridge не может гарантировать универсальное восстановление. Это ограничение Android и самого медиаплеера.

### 5.4. AssistReturnReceiver

Файл: `AssistReturnReceiver.java`.

Действие:

~~~text
com.homelab.airpodsassistbridge.ASSIST_FINISHED
~~~

Receiver:
- `exported=true`;
- защищён разрешением `android.permission.DUMP`;
- принимает только указанный action;
- вызывает `BridgeService.notifyAssistFinished()`.

BridgeService хранит ссылку на работающий экземпляр в `runningInstance`. Если сервис не запущен, сигнал не сможет восстановить плеер — поэтому Bridge должен оставаться активным до завершения Assist.


## 6. MacroDroid — фактическая конфигурация

Версия MacroDroid: `6.1.5`.

Конфигурация проверена по последнему доступному автоматическому backup:

~~~text
/sdcard/Android/data/com.arlosoft.macrodroid/files/MacroDroid/AutoBackup/[2026_12_02_02_30].mdr
~~~

Внутри `.mdr` находится JSON-экспорт MacroDroid. Он содержит 11 макросов. Для этой схемы важны два активных макроса.

### 6.1. Основной макрос v3 — запуск Assist по команде Bridge

**Имя:** `AirPods → Home Assistant Assist + автозакрытие v3`  
**GUID:** `-6503967708643217576`  
**Состояние в backup:** enabled = `true`.

Trigger:
- тип `IntentReceivedTrigger`;
- action: `com.homelab.airpodsassistbridge.REQUEST_ASSIST`.

Actions строго по порядку:

1. **Send Intent**
   - Action: `android.intent.action.ASSIST`
   - Package: `io.homeassistant.companion.android`
   - Explicit Activity: `io.homeassistant.companion.android.assist.AssistActivity`
   - Target: `Activity`

2. **Pause**
   - `1 second + 500 milliseconds` (1,5 секунды).

3. **Shell Script**
   - команда: `sh /sdcard/Android/data/com.arlosoft.macrodroid/files/assist-watchdog.sh`
   - timeout: `180 seconds`;
   - `useShizuku = true`;
   - `useHelper = false`;
   - `blockNextAction = true`.

Именно этот макрос связывает Bridge с Home Assistant Companion.

### 6.2. Дополнительный watchdog-макрос v2

**Имя:** `Home Assistant Assist + автозакрытие v2`  
**GUID:** `-4813002527428866670`  
**Состояние в backup:** enabled = `true`.

Два триггера `AppActivityLaunchedTrigger`:

- `io.homeassistant.companion.android.assist.AssistActivity`;
- `io.homeassistant.companion.android.assist.VoiceCommandIntentActivity`.

Action:
- тот же `assist-watchdog.sh`;
- timeout `180 seconds`;
- `useShizuku = true`;
- `useHelper = false`;
- блокирующее выполнение до завершения shell action.

Этот макрос следит за Assist не только при запуске через AirPods Bridge, но и при запуске соответствующих Activity другим способом.

### 6.3. Почему v2 и v3 запускают один и тот же скрипт

При запуске Assist через v3:
1. v3 отправляет Intent в Home Assistant Companion;
2. Android открывает AssistActivity;
3. срабатывает activity-trigger v2, который тоже запускает watchdog;
4. через 1,5 секунды v3 запускает тот же скрипт.

Чтобы два экземпляра не конкурировали, в самом `assist-watchdog.sh` предусмотрен lock:

~~~text
/data/local/tmp/assist-watchdog.lock
~~~

Если процесс с PID из lock уже работает, второй экземпляр завершает работу. Если lock остался от завершившегося процесса, скрипт пытается очистить его и создать заново.

Поэтому два активных макроса — не две независимые копии логики закрытия. Это два способа запустить один watchdog: v3 для цепочки Bridge, v2 для контроля Assist Activity в целом.

### 6.4. Старые макросы — не часть текущей цепочки

В backup также обнаружены:

| Старый макрос | Состояние | Примечание |
|---|---|---|
| `AirPods Bridge → HA Assist` | Disabled | Старый IntentReceived trigger и общий `ACTION_ASSIST`; вместо него используется v3 с явной Activity |
| `Home Assistant Assist + автозакрытие` (без v2/v3) | Disabled | Старая сложная схема из 20 действий; использовала `assist-close-activity.sh` |
| `AirPods Pro → Assist → Logcat` | Disabled | Диагностический макрос, не участвует в рабочей цепочке |

Не включать старые макросы параллельно с v3/v2 без отдельной необходимости.

Старый файл также остаётся на телефоне:

~~~text
/sdcard/Android/data/com.arlosoft.macrodroid/files/assist-close-activity.sh
~~~

Это короткий legacy-скрипт: проверяет текущий фокус окна и отправляет Back только если на переднем плане AssistActivity или VoiceCommandIntentActivity. Текущие активные макросы v2/v3 его не вызывают; они используют только assist-watchdog.sh. Не путать эти два файла при диагностике и обновлении.

## 7. Shizuku-Next и запуск shell-команд

Shizuku-Next установлен:

~~~text
Package: moe.shizuku.privileged.api
Version: 14.0.42-next
~~~

MacroDroid в двух активных Assist-макросах запускает `ShellScriptAction` с `useShizuku=true`, `useHelper=false`.

Shizuku используется для выполнения системных shell-команд:
- `dumpsys audio`;
- `dumpsys window`;
- `cmd package list packages -U`;
- `input keyevent 4`;
- `am broadcast`;
- `log`.

Само приложение AirPods Assist Bridge не использует Shizuku и не требует root.

Если Shizuku-Next остановлен или MacroDroid потерял к нему доступ, Bridge всё ещё сможет перехватывать медиакнопки и отправлять Intent, но автоматическое наблюдение/закрытие Assist и возврат воспроизведения могут перестать работать.

## 8. assist-watchdog.sh — логика завершения Assist

### 8.1. Расположение

Исходник на Windows:

~~~text
<корень проекта>/scripts/assist-watchdog.sh
~~~

Установленный файл на телефоне:

~~~text
/sdcard/Android/data/com.arlosoft.macrodroid/files/assist-watchdog.sh
~~~

SHA-256 исходника и установленной копии совпадает:

~~~text
F1BA3C41B55D6CFA49CC7DACF4274BF38C436C48762A92E7AA72870ADDCAA009
~~~

Скрипт установлен через ADB, права файла `755`, проверка `sh -n` прошла.

### 8.2. Как скрипт работает

1. Создаёт lock `/data/local/tmp/assist-watchdog.lock`, записывает PID.
2. Находит UID пакета `io.homeassistant.companion.android` через `cmd package list packages -U`.
3. Устанавливает максимальное время работы `150 seconds` (если переменная `MAX_SECONDS` не переопределена).
4. Раз в секунду читает `dumpsys audio`.
5. Отслеживает:
   - начало/остановку записи микрофона для Home Assistant Companion;
   - активное воспроизведение `USAGE_ASSISTANT` для UID HA Companion.
6. Читает текущий `mCurrentFocus` через `dumpsys window`.
7. Определяет, находится ли на переднем плане:
   - `io.homeassistant.companion.android.assist.AssistActivity`;
   - `io.homeassistant.companion.android.assist.VoiceCommandIntentActivity`.

Содержимое микрофона скрипт не получает. Он видит только системные признаки записи и воспроизведения аудио.

### 8.3. Когда закрывает Assist

Условия автоматического закрытия:

- прошло не менее `10 seconds` с запуска watchdog;
- Assist Activity всё ещё на переднем плане;
- не было активности микрофона/assistant audio не менее `5 seconds`.

Тогда выполняется:

~~~sh
input keyevent 4
sleep 1
~~~

То есть отправляется системная команда Back, затем даётся время на закрытие Activity.

### 8.4. Когда отправляет сигнал завершения

`ASSIST_FINISHED` отправляется, если:

- Assist уже был замечен на переднем плане, а затем ушёл с него (в том числе пользователь закрыл окно вручную);
- Assist не вышел на передний план в течение первых `8 seconds`;
- watchdog завершил автоматическое закрытие Assist.

После закрытия выполняется:

~~~sh
am broadcast -a com.homelab.airpodsassistbridge.ASSIST_FINISHED \
  -p com.homelab.airpodsassistbridge
~~~

Если watchdog дошёл до максимального времени `150 seconds`, но Assist всё ещё может быть открыт, он **не отправляет** сигнал завершения. Это намеренная защита: не возобновлять музыку поверх ещё работающего Assist.

### 8.5. Защита от параллельных запусков и тестовый режим

- Lock + PID не дают двум макросам одновременно выполнять один watchdog.
- При обнаружении мёртвого PID скрипт очищает устаревший lock.
- `MAX_SECONDS` позволяет ограничить время тестового запуска.
- `DRY_RUN=1` включает диагностический режим без реального закрытия Assist и без отправки broadcast.


## 9. Управление и эксплуатация

### 9.1. Обычный запуск

1. Открыть `AirPods Assist Bridge`.
2. Убедиться, что `MediaSession access: OK`.
3. Выбрать режим B.
4. Нажать START.
5. Убедиться, что отображается `Bridge: ACTIVE`.
6. Не нажимать STOP, пока требуется управление AirPods через Bridge.

Текущее состояние на 2026-12-02:
- BridgeService работает как foreground service;
- Android показывает владельцем media button session `com.homelab.airpodsassistbridge`;
- Notification Listener для `com.homelab.airpodsassistbridge.MediaAccess` включён.

### 9.2. Остановка

В приложении нажать STOP либо использовать STOP в постоянном уведомлении Bridge.

При остановке:
- снимается периодический watchdog;
- удаляются listeners;
- останавливается и освобождается AudioTrack;
- MediaSession деактивируется и освобождается;
- SharedPreferences `bridge.on` устанавливается в `false`.

После этого Android должен вернуться к обычной маршрутизации медиакнопок AirPods.

### 9.3. Перезапуск после перезагрузки телефона

В манифесте Bridge нет `BOOT_COMPLETED` receiver. Значит, автоматический запуск Bridge после полной перезагрузки телефона не реализован.

`START_STICKY` помогает Android восстановить сервис после некоторых сценариев уничтожения процесса уже запущенного сервиса, но не заменяет запуск после reboot.

После перезагрузки:
1. проверить, что Shizuku-Next работает;
2. открыть Bridge;
3. нажать START;
4. проверить `Bridge: ACTIVE`.

## 10. Диагностика через ADB

Команды ниже выполняются с ПК при подключённом ADB.

### 10.1. Кто сейчас владеет медиакнопками

~~~sh
adb shell dumpsys media_session
~~~

Искомая строка:

~~~text
Media button session is com.homelab.airpodsassistbridge/AirPods_Assist_Bridge/...
~~~

Если владельцем стал YouTube/VLC или другое приложение, Priority Keeper должен попытаться вернуть владельца Bridge.

### 10.2. Состояние foreground service

~~~sh
adb shell dumpsys activity services com.homelab.airpodsassistbridge
~~~

Искать `BridgeService`, `isForeground=true`, foreground notification и тип `mediaPlayback`.

### 10.3. Разрешение Notification Listener

~~~sh
adb shell settings get secure enabled_notification_listeners
~~~

В выводе должна присутствовать запись:

~~~text
com.homelab.airpodsassistbridge/com.homelab.airpodsassistbridge.MediaAccess
~~~

### 10.4. Состояние реальных медиасессий

~~~sh
adb shell dumpsys media_session
~~~

Проверять:
- package name нужного плеера;
- `PlaybackState`;
- `actions`;
- наличие `ACTION_PLAY`, `ACTION_PAUSE`, `ACTION_SKIP_TO_NEXT`.

Для тестового YouTube Player ранее наблюдалась сессия `anddea.youtube`.

### 10.5. Логи Bridge

~~~sh
adb logcat -d -s APB:I APB:W APB:E
~~~

Важные сообщения:
- `Bridge started`;
- `media key session changed`;
- `priority soft restart complete`;
- `media button event`;
- `Music PLAY sent`;
- `Music PAUSE sent`;
- `Music NEXT sent`;
- `Assist snapshot`;
- `Assist requested`;
- `Assist finished broadcast received`;
- `Assist return`;
- `Assist resume verification`.

### 10.6. Логи watchdog

~~~sh
adb logcat -d -s AssistWatchdog:I AssistWatchdog:W
~~~

Важные сообщения:
- `start uid=... max=150`;
- `closing AssistActivity`;
- `Assist left foreground`;
- `Bridge ASSIST_FINISHED broadcast sent`;
- `timeout while Assist may still be open`.

### 10.7. Проверка установленного watchdog

~~~sh
adb shell ls -l /sdcard/Android/data/com.arlosoft.macrodroid/files/assist-watchdog.sh
adb shell sha256sum /sdcard/Android/data/com.arlosoft.macrodroid/files/assist-watchdog.sh
adb shell sh -n /sdcard/Android/data/com.arlosoft.macrodroid/files/assist-watchdog.sh
~~~

Сверять SHA-256 с исходником из проекта.

## 11. Проект Bridge на Windows: исходники и сборка

### 11.1. Канонический каталог

Проект находится на ПК Legion:

~~~text
C:/Users/User/Documents/Codex/AirPodsAssistBridge/
~~~

**Актуальная исходная версия v0.4.0 находится не в корневом `src`, а в:**

~~~text
experiments/PlaybackPaused/
~~~

Название `PlaybackPaused` — историческое имя экспериментальной папки. Оно не означает, что текущая версия не умеет возобновлять воспроизведение.

Актуальные файлы:

| Файл | Назначение |
|---|---|
| `experiments/PlaybackPaused/AndroidManifest.xml` | Манифест v0.4.1 |
| `experiments/PlaybackPaused/src/com/homelab/airpodsassistbridge/MainActivity.java` | UI и настройки |
| `experiments/PlaybackPaused/src/com/homelab/airpodsassistbridge/BridgeService.java` | MediaSession, Priority Keeper, MediaController, snapshot/resume |
| `experiments/PlaybackPaused/src/com/homelab/airpodsassistbridge/MediaAccess.java` | NotificationListenerService |
| `experiments/PlaybackPaused/src/com/homelab/airpodsassistbridge/AssistReturnReceiver.java` | Обратный broadcast от watchdog |
| `experiments/PlaybackPaused/Build-Experiment.ps1` | Полная сборка APK в Windows |
| `experiments/PlaybackPaused/Build-Experiment.sh` | Полная сборка APK в Ubuntu VM109 |
| `scripts/provision-linux-signing-credential.ps1` | Однократный перенос DPAPI-секрета в зашифрованное systemd credential на VM109 |
| `scripts/assist-watchdog.sh` | Исходник shell watchdog |

В корне проекта также остались старые `src`, `AndroidManifest.xml`, `AirPodsAssistBridge-test.apk`, `aligned.apk`, `installed-base.apk` и другие артефакты предыдущих сборок. **Не использовать их как источник текущей версии.** Каноническая сборка — только `experiments/PlaybackPaused`.

### 11.2. Среда сборки

Поддерживаются две локальные среды сборки:

**Windows (`Build-Experiment.ps1`):**
- JDK 22: `D:/Pico 4 soft/apk instllers/EZPico/tools/jdk-22/bin`;
- Android platform 36: `platform/android-36/android.jar`;
- build tools из `build/android-15` (aapt, d8, zipalign, apksigner);
- 7-Zip: `C:/Program Files (x86)/FFAIO/bin/7z.exe`;
- пароль keystore хранится локально в DPAPI.

**Ubuntu VM109 (`Build-Experiment.sh`):**
- Ubuntu 24.04 и OpenJDK 21 LTS;
- Android SDK Platform 36, Build Tools 35.0.0, Platform Tools 37.0.3;
- SDK: `/home/zre12f/Android/Sdk`;
- оригинальный keystore: `/home/zre12f/.config/airpodsassistbridge/experiment-signing.jks` (600);
- пароль однократно переносится из Windows DPAPI скриптом `scripts/provision-linux-signing-credential.ps1`;
- на VM пароль хранится только как зашифрованный systemd credential в `/etc/credstore.encrypted/` (600 root:root), а при сборке подаётся через stdin `keytool` / `apksigner` без ручного ввода;
- systemd host key: `/var/lib/systemd/credential.secret` (400 root:root); TPM2 в VM не предоставлен.

Сборка:
1. очищает только generated `classes`, `dex` и промежуточные APK внутри `experiments/PlaybackPaused`;
2. компилирует ровно 4 Java-файла через `javac --release 8`;
3. создаёт DEX через D8;
4. формирует APK через aapt;
5. добавляет `classes.dex`;
6. выполняет zipalign;
7. подписывает APK;
8. проверяет подпись и package metadata.

Команды сборки:

Windows PowerShell:

~~~powershell
& "C:/Users/User/Documents/Codex/AirPodsAssistBridge/experiments/PlaybackPaused/Build-Experiment.ps1"
~~~

Ubuntu VM109:

~~~bash
./experiments/PlaybackPaused/Build-Experiment.sh
~~~

### 11.3. APK и подпись

Текущий APK:

~~~text
C:/Users/User/Documents/Codex/AirPodsAssistBridge/experiments/PlaybackPaused/build/AirPodsAssistBridge.apk
~~~

SHA-256 APK:

~~~text
4E34B97D5AD9F9E0FE6C6E4B5444F3A904A4C484DA0EA689C83DD0CE078228B0
~~~

Signing certificate SHA-256:

~~~text
a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9
~~~

Keystore:

~~~text
experiments/PlaybackPaused/experiment-signing.jks
~~~

Пароль не записывать в заметку и не передавать. Build script использует защищённый DPAPI-файл текущего Windows-пользователя:

~~~text
%APPDATA%/AirPodsAssistBridge/experiment-signing-password.dpapi
~~~

APK проверен `apksigner`: v2 и v3 подписи валидны.

При обновлении установленного приложения использовать ту же подпись и обновление поверх текущей версии (`adb install -r`). Не удалять приложение перед обновлением без отдельной причины: uninstall может сбросить выданное разрешение Notification Listener и локальные настройки.

## 12. Известные ограничения и правила изменений

1. **Bridge должен быть запущен.** Если сервис остановлен, он не владеет media keys и не сможет принять обратный сигнал для resume.
2. **Notification Listener обязателен.** Без него Bridge не сможет получить список активных MediaSession.
3. **MacroDroid и Shizuku-Next должны работать.** Иначе цепочка Assist/watchdog/return может оборваться.
4. **Медиаплеер должен оставлять доступную MediaSession.** Если приложение полностью уничтожило её, универсального способа восстановить его через Bridge нет.
5. **Несколько активных плееров.** Bridge выбирает первую PLAYING-сессию по порядку Android; если играющей нет — первую подходящую PAUSED/STOPPED/NONE. При нескольких одновременно активных проигрывателях выбор может зависеть от системного приоритета.
6. **Возврат только того же материала.** Если пользователь переключил видео/трек или дал другую медиакоманду, автоматический resume отменяется.
7. **Исходная пауза сохраняется.** Bridge не запускает плеер, который до Assist уже был остановлен.
8. **Watchdog fail-safe.** Если Assist остаётся открытым при достижении 150-секундного тайм-аута, скрипт не отправляет сигнал возврата. Лучше оставить плеер на паузе, чем запустить его поверх активного ассистента.
9. **Assist pipeline отдельно.** Bridge не задаёт STT/TTS и не меняет pipeline Home Assistant.
10. **Нет автозапуска Bridge после reboot.** После полной перезагрузки телефона сервис запускается вручную.

При изменениях сначала сохранять рабочую v0.4.0 и её signing keystore. Не переписывать корневые старые исходники вместо канонической папки `experiments/PlaybackPaused`.

## 13. История изменений этой реализации

| Версия / этап | Изменение |
|---|---|
| Ранние эксперименты | Проверялись Assistant Trigger, прямой запуск Assist, различные варианты перехвата MediaSession и маршрутизации нажатий. Эти варианты не являются текущей рабочей схемой. |
| Bridge v0.3 | Удержание приоритета MediaSession через foreground service и silent AudioTrack. В режиме B одиночный `KEYCODE_MEDIA_PAUSE` отправлял безусловный Pause, а обратного восстановления после Assist ещё не было. |
| Bridge v0.4.0 | Исправлена обработка PAUSE как toggle по реальному состоянию внешнего плеера; переработан выбор MediaController; добавлены снимок состояния, временная пауза, `AssistReturnReceiver` и возврат PLAY после завершения Assist. |
| 2026-12-02 | Проверены фактическая конфигурация MacroDroid, версия Bridge, активный media-key owner, разрешение Notification Listener и совпадение SHA-256 watchdog на ПК и телефоне. Пользователь сообщил, что итоговая схема, похоже, работает. |

---

**Главный принцип для будущих изменений:** AirPods → Android media keys → Bridge → MediaController / MacroDroid → Home Assistant Assist → watchdog → обратный broadcast → Bridge → прежний плеер. Не заменять эту цепочку одним Assistant Trigger и не удалять silent AudioTrack/Priority Keeper, пока не разработан и не проверен эквивалентный способ удержания media-key owner на HyperOS.


## 14. Дополнение к архитектуре v0.4.2-rc.1

Этот раздел описывает код кандидата; его физическая работа на телефоне после длительного Doze ещё не подтверждена. Предыдущие разделы сохраняют историческую фиксацию baseline v0.4.0.

### 14.1. Контроль silent AudioTrack

- Отдельный `audioHealthWatchdog` запускается вместе с BridgeService и проверяет keepalive каждые 2 секунды.
- Проверяются наличие AudioTrack, состояние `STATE_INITIALIZED`, `PLAYSTATE_PLAYING`, жизнь writer thread и время последней успешной записи.
- Если поток остановился или запись не продвигается более 6 секунд, сервис останавливает старый AudioTrack и создаёт новый.
- Повторные попытки ограничены интервалом 5 секунд; ошибки отражаются в SharedPreferences `bridge.audio_status` и журнале `APB`.
- Восстановление AudioTrack не меняет режим A/B, выбор внешнего MediaController или логику возврата после Assist.

### 14.2. Интерфейс

- Корневой экран MainActivity помещён в `ScrollView`; вертикальное содержимое больше не обрезается при недостаточной высоте окна.
- Статус показывает значение `Audio keepalive`: `ACTIVE`, `RECOVERING`, `DEGRADED`, `ERROR` или `STOPPED`.

### 14.3. Ограничения кандидата

- Автозапуск после полной перезагрузки Android не добавлен.
- Сборка и подпись v0.4.2-rc.1 проверены на VM109; физический тест восстановления после длительной блокировки и Doze обязателен до объявления версии стабильной.


## 15. Кандидат v0.4.2-rc.2 — управление жизненным циклом AirPods

Этот раздел описывает код тестовой ветки, а не физически подтверждённое поведение на HyperOS.

### 15.1. Системное наблюдение за Bluetooth

- `HeadsetAutoStart` отвечает за привязку одного выбранного AirPods через `CompanionDeviceManager` и хранит только ID ассоциации и пользовательский флаг разрешения автозапуска.
- `MainActivity` инициирует системный выбор устройства посредством `AssociationRequest` и фильтра по имени AirPods. Новая Bluetooth-пара вручную не создаётся.
- `CompanionDeviceService.onDevicePresenceEvent` реагирует на `EVENT_BT_CONNECTED` и `EVENT_BT_DISCONNECTED` только для выбранного ID. События BLE-приближения игнорируются: они не подтверждают подключение аудиопрофиля.
- На Android 16 наблюдение выполняет система, без постоянного собственного сканирования или периодического polling.
- В AndroidManifest добавлены `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE` и более узкое `REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`, а `CompanionDeviceService` защищена `BIND_COMPANION_DEVICE_SERVICE`.
- Автозапуск выключен до осознанного действия пользователя и системного одобрения ассоциации.

### 15.2. Запуск и остановка

- При `BT_CONNECTED` наблюдатель отправляет `AUTO_START` в обычный `BridgeService`; не создаётся отдельный AudioTrack или MediaSession.
- `BridgeService.automaticSession` отличает автозапуск от ручного START. Ручное нажатие START передаёт управление пользователю.
- При `BT_DISCONNECTED` останавливается только автоматически запущенная служба; ручная продолжает работать, пока пользователь сам не нажмёт STOP.
- При перезагрузке `BootRestoreReceiver` получает `BOOT_COMPLETED`, сбрасывает старый флаг и повторно регистрирует наблюдение. Сам `BridgeService` от события загрузки **не стартует**.
- `MainActivity` показывает реальную работу службы через `BridgeService.isRunningNow()` вместо сохранённого `bridge.on`.

### 15.3. Ограничения

- Полный аппаратный тест на POCO X6 Pro и AirPods после перезагрузки ещё не проведён.
- Проводные USB-гарнитуры не входят в наблюдение CDM; для них понадобится отдельный USB/AudioManager observer.
- Android может ограничивать фоновую активность, несмотря на разрешённый сценарий CDM. При `START_FAILED` остаётся ручной START и диагностика logcat.
- Временно поддерживается одна выбранная Bluetooth-ассоциация. Последующие устройства потребуют отдельного списка и учёта одновременных подключений.

## 16. Stable v0.4.2 — проверенный жизненный цикл и UI

Разделы 14–15 описывают исторические кандидаты rc.1/rc.2 до физического тестирования. В Stable `0.4.2` включены исправления rc.3/rc.4:

- Существующие Bluetooth-пары AirPods считываются через `BluetoothAdapter.getBondedDevices()` с разрешением `BLUETOOTH_CONNECT`. Пользователь выбирает пару; CompanionDeviceManager получает адресный фильтр с `setSingleDevice(true)`.
- Companion-ассоциация создаётся однократно; события `BT_CONNECTED`/`BT_DISCONNECTED` запускают и останавливают автоматически управляемый Bridge; ручное управление остаётся независимым.
- При отключении освобождаются MediaSession и AudioTrack. Android может продолжать держать `MediaAccess` как системный NotificationListenerService — это не значит, что работает фейковый AudioTrack.
- `MainActivity` регистрирует `SharedPreferences.OnSharedPreferenceChangeListener` при `onStart()`, снимает его при `onStop()`, и актуализирует UI без постоянного опроса.
- Сохраняется `BootRestoreReceiver`: восстанавливает наблюдение, но не запускает аудиосервис до Bluetooth-события.

Проверено через ADB на POCO X6 Pro: `AUTO_START`, автоостановка, отсутствие Bridge MediaSession и активного фейкового AudioTrack после отключения. Пользователь проверил медиажесты, Assist и обновление UI. Полный холодный reboot/Doze-регрессионный тест именно rc.4 отдельно не проводился.
