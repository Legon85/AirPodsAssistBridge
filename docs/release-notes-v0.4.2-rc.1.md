# AirPods Assist Bridge v0.4.2-rc.1

Тестовый кандидат для POCO X6 Pro 5G / Android 16.

## Изменения
- Независимый watchdog silent AudioTrack проверяет состояние трека, writer thread и прогресс записи.
- При остановке или зависании keepalive сервис пересоздаёт AudioTrack; повторные попытки ограничены backoff 5 секунд.
- MainActivity прокручивается по вертикали и показывает состояние Audio keepalive.
- Существующая маршрутизация AirPods, запуск Assist и возврат воспроизведения не переписывались.

## Проверено
- Сборка APK на Ubuntu VM109.
- Package ID: `com.homelab.airpodsassistbridge`.
- Android versionName: `0.4.2-rc.1`; versionCode: `6`.
- Подписи APK v2/v3 валидны.
- SHA-256 сертификата подписи: `a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9`.

## Что проверить на телефоне
1. Прокрутку интерфейса.
2. Оба режима AirPods, управление YouTube и запуск Assist.
3. Возврат воспроизведения после закрытия Assist.
4. Длительную блокировку экрана и Doze: Audio keepalive должен оставаться ACTIVE либо восстанавливаться после DEGRADED/RECOVERING.

Автозапуск после полной перезагрузки Android пока не реализован. До физического теста эту RC нельзя считать подтверждённо стабильной.

## APK
- SHA-256: `d056a57ede62110c6910465a0f7beda6f281517bbbc5d5acf0a6ba0700eec251`
