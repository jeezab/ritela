# Точка продолжения

## 2027-01-01 · Опубликована 0.5.3 (5003)

[Выпуск 0.5.3](https://github.com/jeezab/ritela/releases/tag/v0.5.3) подтверждён как latest. Тег и master отправлены атомарно на 4540ed6. Неудачный тег v0.5.2 сохранён без публикации APK. Прошли проверка версии по списку GitHub Releases, 8 тестов release.py, check-workspace, check-health-content, Android и Relay для ветки и тега, [Release APK](https://github.com/jeezab/ritela/actions/runs/53162107212).

Скачанный публичный APK проверен scripts/release.py prepare с сертификатом проверенной 0.5.1. Пакет app.ritela, код 5003. SHA-256 `f97b30036acec46ad17f1068e0f936fb006b83f7a1a52648f1b8916618b1173f` совпадает с GitHub и .sha256. Далее на телефонах проверить обновление поверх 0.5.1, подключение без аккаунта, сверку кода и первое сообщение.

## 2027-01-01 · Подготовка 0.5.3 (5003)

Release APK для v0.5.2 остановился на двух тестах до публикации. Тег сохранён согласно RELEASES.md. Исправление 61f0457 проверено локально. Следующий патч 0.5.3 содержит изменения 152df77 и исправленные проверки. Далее проверить CI, публикацию и подпись относительно последней опубликованной 0.5.1.

## 2027-01-01 · Проверки подключения и выбора года

На 05e310f в Android CI упали два теста из 386. SyncSettingsUiTest теперь проверяет ровно один запрос после согласия, без ожидания лишней загрузки почты. В 2027 году 2024-й оказался вне видимой части списка. Два сценария HomeScreenTest прокручивают список до нужного года. Добавлен только тестовый идентификатор списка, внешний вид не менялся.

Прошли formatKotlin, checkKotlin, assembleDebug, три затронутых теста с -Pritela.skipScreenshots=true, lintDebug без ошибок и предупреждений, verify-apk.ps1 для app/build/outputs/apk/debug/app-debug.apk, check-workspace и git diff --check. Далее опубликовать исправленный патч и проверить подписанный APK.

## 2027-01-01 · Подготовка 0.5.2 (5002)

В выпуск включён 152df77. Предыдущий публичный выпуск v0.5.1. Проверки перед отправкой включают release.py check по списку GitHub Releases, тесты release.py, check-workspace, check-health-content и git diff --check. Далее отправить master и аннотированный тег v0.5.2 атомарно, проверить CI, публикацию, версию и подпись APK.

## 2027-01-01 · Подключение профилей без аккаунта

После согласия SyncSettingsRepository ждёт только регистрацию устройства. При отказе приглашение не создаётся. Повторный запуск учитывает паузу после HTTP 429. Запросы ссылок по-прежнему сериализует LinkSession, но они больше не ждут освобождения очереди доставки. После подключения первый обмен запускается через канал активного профиля независимо от закрытия диалога. Добавлены этапы подключения и причины ошибок EN/RU без сохранения ответов сервера. Обновлена RITELA_SYNC_USING.

Проверены публичные /invite и /.well-known/assetlinks.json (HTTP 200), агрегат D1 только на чтение (лимит регистраций не исчерпан). На сервер ничего не выкладывали. Локально прошли 4 теста Worker (registration, both devices, generic page), formatKotlin, checkKotlin, assembleDebug, 45 тестов (RelayRuntimeTest, HttpRelayTransportTest, SyncSettingsTest), verify-apk.ps1 для app/build/outputs/apk/debug/app-debug.apk. Первый запуск lint упал внутри ConfigurationScreenWidthHeightDetector при анализе HomeScreenTest.kt. Повторный lintDebug с двумя рабочими процессами и 5 ГБ heap прошёл без ошибок и предупреждений. После замены состояния таймера на mutableLongStateOf повторены formatKotlin, checkKotlin, assembleDebug, lintDebug и verify-apk.ps1. Прошли check-workspace и git diff --check.

Устройства, эмулятор и снимки не проверялись. Точная причина сбоя пользователя не установлена. Далее проверить на двух телефонах подключение по ссылке, сверку кода и доставку первого сообщения через рабочий сервер. Отдельно проверить переключение между двумя профилями одного телефона. Выпуск 0.5.1 не изменён.

## 2026-12-30 · Опубликована 0.5.1 (5001)

[Выпуск 0.5.1](https://github.com/jeezab/ritela/releases/tag/v0.5.1) с исправлением прокрутки 8b0ade9 подтверждён как latest. Тег и master отправлены атомарно на 89cc127. Прошли проверка версии по списку GitHub Releases, 8 тестов release.py, check-workspace, check-health-content, Android, Relay и [Release APK](https://github.com/jeezab/ritela/actions/runs/52724932678). Публичный APK скачан и проверен apksigner и aapt2. Пакет app.ritela и сертификат совпадают с 0.5.0. SHA-256 `90f5292ec8ebb7192364dcad9e2c23a5e0aa87ad300d9c36bda0c5fc4b73ae20` совпадает с GitHub и .sha256. Далее проверить на телефонах обновление поверх 0.5.0 и медленную прокрутку в обе стороны в личном и партнёрском календарях.

## 2026-12-30 · Исправлена прокрутка календаря после 0.5.0

В общем CalendarMonthFeed разделитель месяцев теперь завершает предыдущий элемент. Высота сетки не зависит от того, какой месяц оказался первым видимым. Медленный свайп к предыдущему месяцу воспроизводил застревание на 0.5.0 в HomeScreenTest.calendarAlwaysUsesVerticalMonthStream. После исправления проверены оба направления жеста и стабильность положения первого дня относительно сетки.

Прошли formatKotlin, checkKotlin, assembleDebug, lintDebug без замечаний, 15 тестов календаря (13 HomeScreenTest и 2 партнёрских), verify-apk.ps1 для app/build/outputs/apk/debug/app-debug.apk, preview-ui.ps1 -SkipRender, check-workspace и git diff --check. Просмотрены снимки Compose после прокрутки, в тёмной теме и на узком экране EN с крупным шрифтом. Физический телефон не проверялся. Исправление локальное, опубликованная 0.5.0 не менялась. Далее проверить плавный переход через границу месяцев на телефоне и включить исправление в следующий выпуск.

## 2026-12-30 · Опубликована 0.5.0 (5000)

Тег v0.5.0 и master отправлены атомарно на 97c01e0. GitHub Releases latest подтверждён для [0.5.0](https://github.com/jeezab/ritela/releases/tag/v0.5.0). Android и Relay прошли. [Release APK](https://github.com/jeezab/ritela/actions/runs/52713473475) прошёл со второй попытки после ошибки загрузки Maven в первой. Публичные APK 0.4.6 и 0.5.0 скачаны и проверены apksigner и aapt2. Одинаковые app.ritela и сертификат, код вырос с 4006 до 5000. SHA-256 нового APK `2d7bb1266cb85ce221edf6de32ecc539b2279ad7837f44bbd2dd05459e0ad5f5` совпадает с GitHub и .sha256. В манифесте есть autoVerify для /invite на рабочем домене. Далее тест обновления, сохранности записей, ссылок, доступа и доставки на двух физических телефонах.

## 2026-12-30 · Публикация 0.5.0 для проверки на телефонах

Пользователь запросил общедоступный выпуск 0.5.0 до проверки на двух телефонах. Обновлены заметки выпуска и чтение UTF-8 списка GitHub Releases в Windows. Проверить автоматическую подпись, скачать опубликованный APK, сверить SHA-256 и сертификат с 0.4.6. Фактическое обновление и доставка на двух устройствах пока не проверены.

## 2026-12-30 · Сервер 0.5.0 обновлён

Рабочий ritela-relay.zabvenen.workers.dev обслуживает 100% запросов версией `ea641e8d-6393-465e-bcd8-8039b0e60d49` (код e914d0a). Для отката Worker прежняя версия `31246537-b6d1-4a25-afd0-1cd33c4ebe07`, таблицы сохранить. В D1 ritela_db до обновления была только 0001. Применены 0002_pairing и 0003_links, проверены таблицы и индексы, ожидающих миграций нет. Секреты не менялись. Сохранены лимиты, автоматическая регистрация и ежечасная очистка.

После deploy проверены RU/EN /invite, no-store, no-referrer, ссылка установки, /.well-known/assetlinks.json с app.ritela и отпечатком релизного сертификата. GET без авторизации на /, /v1/pairing/<slot> и /v1/links/<slot> возвращают 401. Локально 26/26 тестов relay, проверка типов и dry-run прошли. Далее проверить на двух телефонах подписанную 0.5.0, ссылки из мессенджеров, чат и обновление с 0.4.6 по docs/TESTING.md. Боевые устройства для теста не регистрировались. APK 0.5.0 не опубликован.

## 2026-12-30 · Подготовка обновления сервера 0.5.0

В relay прошли npm run check, npm test (26/26) и npm run build (dry-run). На SQLite после 0001 и 0002 миграция 0003 добавила только invite_links и два индекса, integrity_check успешен. На рабочем домене /invite и /.well-known/assetlinks.json пока возвращают 401. После входа Wrangler в доступном аккаунте не найдены ritela_db (7404) и ritela-relay (10007). Удалённая база и Worker не изменены.

Далее войти в аккаунт владельца ritela-relay.zabvenen.workers.dev. Сверить D1, список миграций, bindings и предыдущую версию Worker. Применить 0003, развернуть Worker и проверить страницу, сертификат и защиту API. Не создавать другой сервер взамен существующего.

## 2026-12-28 · Кандидат 0.5.0 (5000), только локально

Собраны debug и unsigned release. Последняя публикация 0.4.6. Полный прогон 383/383, затем после уточнения сброса истории повторно проверен изменённый тест PartnerMessenger. Итоговые formatKotlin, checkKotlin, assembleDebug, verify-apk, assembleRelease, lintDebug и lintRelease прошли. В манифесте APK проверены версия и /invite с autoVerify. Worker check, 26 тестов и dry-run, release.py check --tag v0.5.0, 8 тестов release.py, check-health-content, check-workspace, git diff --check прошли.

Далее по [TESTING](TESTING.md#проверка-050) проверить согласованный сервер с D1 0003, подписанное обновление 0.4.6, открытие из мессенджеров, потерю сети, фон и TalkBack на двух физических устройствах. ADB пуст, SDK без эмулятора. Новые ссылки до обновления сервера не работают. Рабочий сервер не менялся, тега и публикации нет. На C мало места, временные файлы последнего прогона направлены на D. Пользовательская docs/ui/ не добавлялась.

## 2026-12-28 · Повторное согласие при выборе полей

Изменение состава полей внутри открытого окна сбрасывает расширение истории и разрешение на текущий цикл. Подтверждение ждёт нового предпросмотра. Проверены formatKotlin, checkKotlin, assembleDebug, verify-apk, lintDebug, assembleRelease и PartnerMessengerTest.selectionRequiresConfirmationAndCancellationDoesNotPrepare с переходом «Вся история» → добавление прогнозов → «С сегодняшнего дня». Далее зафиксировать итоговый отчёт release lint и локальный кандидат.

## 2026-12-28 · Интерфейс 0.5.0

В дневнике настройка разделов вынесена в отдельный режим. На главной кнопка переносится при крупном шрифте. В календаре убран повтор месяца, в настройках видно состояние сети. В режиме партнёра есть пустое состояние и время получения. Переход в чат привязан к устройству. Просмотрены снимки Compose RU/EN для главной, календаря, дневника, настроек и подключения, включая узкий экран. Проверены formatKotlin, checkKotlin, assembleDebug, verify-apk, assembleRelease, testDebugUnitTest (383 из 383), lintDebug и lintRelease без замечаний. Далее зафиксировать версию, ограничения и сценарии проверки на устройствах.

## 2026-12-28 · Совместимость с прежним обменом

Устаревший автоматический пакет без даты не сохраняется и не получает квитанцию доставки. Следующий текст доставляется. При активных старых разрешениях есть однократное предложение проверки, остановка доступна из настроек. Прошли RelayRuntimeTest.legacyOutboxWaitsForNewConsent и approvedOutboxAppliesBeforeE2eReceipt, PartnerControlsTest, SyncSettingsUiTest, verify-apk. После промежуточного отчёта unused resource повторная проверка текущего дерева formatKotlin, checkKotlin, assembleDebug, lintDebug чистая. Далее завершить полную проверку UI и тестов.

## 2026-12-28 · Взаимные приглашения Android

Android принимает только точный URL приглашения, показывает профиль и согласие на интернет, хранит незавершённое подключение в профиле. Два подписанных подтверждения открывают чат. Исправлен порядок публикации маршрутов при последовательном подключении. Проверены formatKotlin, checkKotlin, assembleDebug, verify-apk, lintDebug, RelayRuntimeTest, PartnerControlsTest, PartnerExperienceTest, PartnerMessengerTest, PartnerUiTest, снимок подключения 320 dp. Два тестовых клиента прошли сверку и доставку. Проверить App Links, возврат из мессенджера и установку на устройствах после развёртывания. Далее проверить старые очереди и подсказку доступа.

## 2026-12-28 · Границы доступа 0.5.0

Фиксированная дата начала, отдельное согласие на цикл, проверка области при автоматической отправке и приёме, тихое обновление календаря и статусы чата. Старые автоматические разрешения требуют пересмотра. Проверены formatKotlin, checkKotlin, assembleDebug, lintDebug (6 hints), verify-apk, выбранные тесты RelayRuntime, PartnerReliability, PartnerRefinement, PartnerShareSelection, SyncQueue, PartnerExperience, PartnerControls и 5 сценариев PartnerMessenger, снимки RU/EN. Далее подключить Android к локально проверенному API ссылок. Проверки на двух устройствах пока нет.

## 2026-12-28 · Сервер приглашений 0.5.0

Локально добавлены страница установки, привязка сертификата 0.4.6 и одноразовые приглашения с отзывом. npm run check, npm test (26/26), npm run build (dry-run), check-workspace.ps1 и git diff --check PASS. Без развёртывания. Следующий шаг — подключить Android и проверить открытие на подписанной сборке.

## 2026-12-28 · 0.4.6 опубликована

[GitHub Release v0.4.6](https://github.com/jeezab/ritela/releases/tag/v0.4.6) — latest, code 4006. Master и аннотированный тег отправлены вместе. [Release APK](https://github.com/jeezab/ritela/actions/runs/52304548217), Android и Relay прошли. Скачанный APK проверен apksigner и scripts/release.py prepare. Сертификат совпадает с опубликованной 0.4.5. SHA-256 совпадает с файлом .sha256 и GitHub — 5e928a94341cf2ae21294c809f0df1b3040a006c1a3b01e4c036790d87486dbb.
PartnerMessengerTest.rendersConversationStatesAndLargeText и narrowLargeTextKeepsActionsAccessible PASS. Просмотрены 7 свежих Compose-снимков RU/EN. Дата и время дублируются в карточке переданных данных. Проверки документации — check-workspace.ps1 и git diff --check PASS.
Следующий шаг к 0.5.0 — упростить приглашение и убрать повтор даты, сохранив различие между временем записи и доставки. Проверить обновление и обмен на двух устройствах с синтетическими данными. Эмулятор в локальном SDK не установлен, физические устройства и живой сервер не проверялись. Старые пакеты и разрешения обновление не меняет.

## 2026-12-28 · Кандидат 0.4.6 / 4006

Разрешены выпуск и визуальная проверка. Включено исправление приватности чата. Добавлено двуязычное описание GitHub Release в docs/releases/v0.4.6.md.
scripts/release.py check --tag v0.4.6 --release-pages по 21 релизу PASS, test_release.py 8/8, actionlint release.yml PASS. scripts/gradle.ps1 --offline — formatKotlin, checkKotlin, assembleDebug, lintDebug (0 ошибок, 0 предупреждений, 6 подсказок) PASS. testDebugUnitTest 3/3 — plainChatNeverSendsJournalNotesOrChangesSharingPermissions, composerAndHeaderStayFixedWhileMessagesScrollAndActionsReferToSelectedPartner, setupReflectsRegistrationAndKeepsBothInvitationActions.
scripts/verify-apk.ps1 PASS для app/build/outputs/apk/debug/app-debug.apk, aapt2 0.4.6/4006. check-health-content.ps1, check-workspace.ps1 и git diff --check PASS.
Следующий шаг — отправить master и новый тег v0.4.6, проверить Release APK, подпись и контрольную сумму. Проверка двух телефонов пока не выполнялась.

## 2026-12-28 · Исправление приватности чата, локально после 0.4.5

Обычный текст больше не вызывает выгрузку заметок и не меняет разрешения. Убраны лишние действия карточки данных для простого текста. Черновик очищается после локального сохранения. PRIVACY.md обновлён. Старые пакеты, выбор полей и доступы не изменены. В опубликованной 0.4.5 риск остаётся.

scripts/gradle.ps1 --offline — formatKotlin, checkKotlin, assembleDebug, lintDebug (0 ошибок, 0 предупреждений, 6 подсказок) PASS. testDebugUnitTest — 3/3 PASS, RelayRuntimeTest.plainChatNeverSendsJournalNotesOrChangesSharingPermissions, invitationWizardEstablishesBothDirectionsWithoutManualSetupFiles и PartnerMessengerTest.composerAndHeaderStayFixedWhileMessagesScrollAndActionsReferToSelectedPartner.
scripts/verify-apk.ps1 PASS для app/build/outputs/apk/debug/app-debug.apk. scripts/check-workspace.ps1 и git diff --check PASS. Без визуального просмотра, эмулятора и живого сервера.

Следующий шаг — проверить обновление с 0.4.5 на двух телефонах с синтетическими данными, включая очередь, отмену, смену сети и отзыв доступа. Выпустить исправление отдельно после разрешения на публикацию.

## 2026-12-28 · Подключение партнёра

GitHub Releases подтвердил публикацию 0.4.5 с APK и SHA-256. Локально сокращены подсказки EN/RU, мастер отражает состояние синхронизации, отправка приглашения стоит первой. Выбор приглашения не зависит от MIME провайдера.
scripts/gradle.ps1 --offline — formatKotlin, checkKotlin, assembleDebug, lintDebug (0 ошибок, 0 предупреждений, 6 подсказок), testDebugUnitTest PASS. PartnerControlsTest, PartnerInvitationsTest и RelayRuntimeTest.invitationWizardEstablishesBothDirectionsWithoutManualSetupFiles / manualPairingAndDataStillWorkOfflineAfterPilotActivation — 12/12.
scripts/verify-apk.ps1 PASS для app/build/outputs/apk/debug/app-debug.apk. scripts/check-workspace.ps1 и git diff --check PASS. Без визуального просмотра и живого сервера.
Приоритет до выпуска — отделить текст чата от выгрузки заметок дневника.

## 2026-12-28 · Состояние после 0.4.5

Последний локальный тег v0.4.5, versionCode 4005. Выпуск и живой сервер в этой сессии не проверялись.
Локальный дневник, календарь, прогнозы, резервные копии, чат и обмен через файл, Bluetooth и интернет реализованы.
Перед следующим выпуском нужна проверка на двух телефонах с синтетическими записями.

История сохранена в [архиве](STATUS_ARCHIVE.md). README обновлён по текущему коду.
Проверки документации прошли — scripts/resume.ps1, scripts/check-workspace.ps1 и git diff --check.
Следующий шаг — упростить подключение партнёра и проверить сценарии обмена.
