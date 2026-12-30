# Ritela

[Добавить в Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.ritela%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fjeezab%2Fritela%22%2C%22author%22%3A%22jeezab%22%2C%22name%22%3A%22Ritela%22%7D) · [Скачать APK из Releases](https://github.com/jeezab/ritela/releases/latest)

Ritela — Android-трекер цикла с локальным дневником. Для ведения записей интернет и аккаунт не нужны. Обновления через Obtainium поступают из [GitHub Releases](docs/RELEASES.md).

В календаре выберите первый день месячных. Приложение подставит длительность из настроек, по умолчанию 7 дней. Даты можно исправить в истории. На главной доступны отметки самочувствия и графики. В настройках можно выбрать язык, тему и сохранить резервную копию с паролем или без него. Подробнее о [расчёте прогнозов](docs/PREDICTION.md).

## Подключение в 0.5.0

В разработке. [Что изменится](docs/releases/v0.5.0.md). Сервер уже поддерживает ссылки. Для подключения по ссылке на обоих телефонах нужна версия 0.5.0 или новее. Уже опубликованная 0.4.6 поддерживает подключение по файлу.

1. В разделе партнёра выберите «Пригласить по ссылке». Разрешите интернет для этого профиля и отправьте ссылку лично.
2. Получатель открывает ссылку. Если приложения ещё нет, нужно установить APK и повторно открыть исходную ссылку.
3. Проверьте имя профиля. Сверьте коды голосом или лично. При совпадении каждый подтверждает подключение на своём телефоне.
4. Можно сразу писать в чат. Чтобы передавать записи, отдельно настройте доступ. Файл и Bluetooth остаются доступны.

## Подключение в 0.4.6

1. Для чата через интернет включите синхронизацию на обоих телефонах до создания приглашения.
2. Нажмите «Добавить партнёра» → «Моё приглашение» и отправьте файл через мессенджер. На втором телефоне откройте приглашение в Ritela.
3. Сверьте коды на двух телефонах. Подтверждайте связь только при совпадении кодов.
4. В чате выберите, чем поделиться. Приглашение не содержит дневник или календарь. Для автоматических обновлений нужно согласие получателя.

Без интернета можно обмениваться файлами или использовать Bluetooth.

## Разработка

Для продолжения работы открой [состояние проекта](docs/STATUS.md) и [карту](docs/PROJECT_MAP.md). Полные требования сохранены в [PROJECT_BRIEF](docs/PROJECT_BRIEF.md), роль и правила работы — в [AGENTS.md](AGENTS.md).

Интерфейс на русском и английском. Выбранный по макету стиль, цветовые tokens и поведение локализации: [STYLE_GUIDE.md](docs/STYLE_GUIDE.md).

Из корня репозитория в Windows PowerShell:

```powershell
powershell -NoProfile -File scripts/resume.ps1
powershell -NoProfile -File scripts/check-workspace.ps1
& ./scripts/read-brief.ps1 -Section 58,60,63
powershell -NoProfile -File scripts/bootstrap-toolchain.ps1
powershell -NoProfile -File scripts/bootstrap-toolchain.ps1 -VerifyOnly
powershell -NoProfile -File scripts/setup-sdk.ps1 -AcceptLicenses
& ./scripts/gradle.ps1 checkKotlin assembleDebug testDebugUnitTest lintDebug
```

`resume.ps1` показывает текущий статус, Git и инструменты. `check-workspace.ps1` проверяет документацию, реестр скиллов и синтаксис PowerShell. `read-brief.ps1` выводит выбранные разделы требований. `bootstrap-toolchain.ps1` устанавливает инструменты в локальную `.toolchain/` с проверкой SHA-256. Для проверки без загрузки добавьте `-VerifyOnly`. SDK-пакеты устанавливаются отдельно.

APK создаётся в `app/build/outputs/apk/debug/app-debug.apk`. Команды форматирования, Linux/macOS, установки и отчёты: [TESTING.md](docs/TESTING.md). Устройство можно проверить через `& ./.toolchain/android-sdk/platform-tools/adb.exe devices`.

Посмотреть интерфейс на компьютере без установки APK:

```powershell
& ./scripts/preview-ui.ps1 -Open
```

Скрипт обновляет Compose-снимки и открывает их галерею в браузере. После уже выполненных тестов достаточно `& ./scripts/preview-ui.ps1 -SkipRender -Open`. Для интерактивного просмотра используй эмулятор Android Studio. План интерфейса и исследование трекеров: [UI_DESIGN.md](docs/UI_DESIGN.md).

Архитектура: [ARCHITECTURE.md](ARCHITECTURE.md). Текущие меры защиты: [PRIVACY.md](PRIVACY.md). Правила коммитов: [CONTRIBUTING.md](CONTRIBUTING.md). Локальные скиллы: [AGENT_SKILLS.md](docs/AGENT_SKILLS.md).
