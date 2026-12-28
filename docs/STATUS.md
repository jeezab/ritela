# Точка продолжения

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
