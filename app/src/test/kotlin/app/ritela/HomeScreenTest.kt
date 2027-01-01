package app.ritela

import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.ritela.domain.Period
import app.ritela.domain.analyzeCycles
import app.ritela.ui.AppNavigation
import app.ritela.ui.CalendarScreen
import app.ritela.ui.HomeScreen
import app.ritela.ui.PeriodUiState
import app.ritela.ui.RitelaTheme
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru-rRU-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Before fun awaitProfileInitialization() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("nav-today").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("log-day").fetchSemanticsNodes().singleOrNull()
                    ?.config?.contains(SemanticsProperties.Disabled) == false
        }
    }

    @Test
    fun emptyHomeExplainsLocalPrivacy() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Начнём с даты").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Начнём с даты").assertIsDisplayed()
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNodeWithText(
            "Записи хранятся на этом устройстве"
        ).performScrollTo().assertIsDisplayed()
        assertTrue(
            compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0
        )
        val applicationInfo = compose.activity.applicationInfo
        assertFalse(
            applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP != 0
        )
        val permissions = compose.activity.packageManager.getPackageInfo(
            compose.activity.packageName,
            PackageManager.GET_PERMISSIONS
        ).requestedPermissions.orEmpty()
        assertTrue("android.permission.INTERNET" in permissions)
    }

    @Test
    fun periodCanBeSavedAndFinishedAfterActivityRecreation() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Начнём с даты").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Отметить месячные").performClick()
        saveRendering("period-entry", dialog = true)
        val repository = (compose.activity.application as RitelaApplication).periods
        assertTrue(runBlocking { repository.periods.first().isEmpty() })
        compose.onNodeWithTag("entry-save").assertIsEnabled().performClick()
        val start = LocalDate.now()
        compose.waitUntil(10_000) {
            runBlocking {
                val period = repository.periods.first().singleOrNull()
                period?.start == start && period.end == start.plusDays(4)
            } && compose.onAllNodesWithTag("forecast-hero").fetchSemanticsNodes().isNotEmpty()
        }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("forecast-hero").assertIsDisplayed()
        compose.onNodeWithText("Изменить даты").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Завершить").assertDoesNotExist()
        saveRendering("home-active")
        val saved = runBlocking { repository.periods.first().single() }
        check(
            runBlocking {
                repository.edit(saved.id, start.minusDays(10), start.minusDays(6))
            } == null
        )
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Отметить месячные").fetchSemanticsNodes().isNotEmpty()
        }
        saveRendering("home-recorded")
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-rRU-w320dp-h740dp")
    fun narrowHomeKeepsPrimaryActionAtLargeFont() {
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                    RitelaTheme(dynamicColor = false) {
                        Scaffold { HomeScreen(it, today = LocalDate.of(2026, 10, 5)) }
                    }
                }
            }
        }
        compose.onNodeWithText("Отметить месячные").assertIsDisplayed()
        saveRendering("home-narrow-large-text")
    }

    @Test
    fun darkHomeShowsRecordedAndOngoingStates() {
        val today = LocalDate.of(2026, 10, 5)
        for (ongoing in listOf(false, true)) {
            val period = Period(
                UUID(0, 1),
                today.minusDays(4),
                if (ongoing) null else today,
                Instant.EPOCH,
                Instant.EPOCH
            )
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    RitelaTheme(darkTheme = true, dynamicColor = false) {
                        Scaffold {
                            HomeScreen(
                                it,
                                PeriodUiState(periods = listOf(period), loading = false),
                                today = today
                            )
                        }
                    }
                }
            }
            compose.onNodeWithText("Изменить даты").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Завершить").assertDoesNotExist()
            saveRendering(if (ongoing) "home-active-dark" else "home-recorded-dark")
        }
    }

    @Test
    fun renderLightAndDarkHome() {
        for (dark in listOf(false, true)) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    RitelaTheme(darkTheme = dark, dynamicColor = false) {
                        Scaffold { HomeScreen(it) }
                    }
                }
            }
            compose.waitForIdle()
            saveRendering("home-${if (dark) "dark" else "light"}")
        }
    }

    @Test
    fun editingKeepsTheRecordAndDeletionRequiresConfirmation() {
        val repository = (compose.activity.application as RitelaApplication).periods
        val today = LocalDate.now()
        val original = runBlocking {
            repository.add(today.minusDays(6), today.minusDays(2))
            repository.periods.first().single()
        }
        compose.onNodeWithTag("nav-calendar").performClick()
        compose.onNodeWithTag("calendar-history").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Изменить").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Изменить").performScrollTo().performClick()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Изменить даты").fetchSemanticsNodes().isNotEmpty()
        }
        saveRendering("period-edit", dialog = true)
        val earlier = requireNotNull(original.end).minusDays(1)
        compose.onNodeWithTag("entry-end").performClick()
        compose.onNodeWithTag("entry-day-$earlier").performScrollTo().performClick()
        compose.onNodeWithTag("entry-save").performClick()
        compose.waitUntil(10_000) {
            runBlocking { repository.periods.first().single().end == earlier }
        }
        val changed = runBlocking { repository.periods.first().single() }
        assertEquals(original.id, changed.id)
        assertEquals(original.createdAt, changed.createdAt)
        assertEquals(earlier, changed.end)
        compose.onNodeWithTag("calendar-history").performClick()
        compose.onNodeWithText("Удалить").performScrollTo().performClick()
        saveRendering("period-delete", dialog = true)
        compose.onNodeWithText("Отмена").performClick()
        assertEquals(changed, runBlocking { repository.periods.first().single() })
        compose.onNodeWithTag("calendar-history-panel").assertIsDisplayed()
        compose.onNodeWithText("Удалить").performScrollTo().performClick()
        compose.onNodeWithText("Удалить запись").performClick()
        compose.waitUntil(10_000) {
            runBlocking { repository.periods.first().isEmpty() }
        }
        compose.onNodeWithTag("calendar-history-panel").assertIsDisplayed()
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithTag("nav-today").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Начнём с даты").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(runBlocking { repository.periods.first().isEmpty() })
    }

    @Test
    fun calendarLogsSelectedPastDayAndOpensExistingRecord() {
        val repository = (compose.activity.application as RitelaApplication).periods
        val today = LocalDate.now()
        runBlocking { repository.add(today, today) }
        compose.onNodeWithTag("nav-calendar").performClick()
        compose.onNodeWithTag("month-grid").performScrollToNode(hasTestTag("calendar-day-$today"))
        compose.onNodeWithTag("calendar-day-$today").performClick()
        compose.onNodeWithText("Изменить даты").performScrollTo().performClick()
        compose.onNodeWithText("Изменить даты").assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithTag("month-grid").performScrollToIndex(1199)
        val day = YearMonth.from(today).minusMonths(1).atDay(15)
        compose.onNodeWithTag("month-grid").performScrollToNode(hasTestTag("calendar-day-$day"))
        compose.onNodeWithTag("calendar-day-$day").performClick()
        compose.onNodeWithTag("selected-day-status").assertDoesNotExist()
        saveRendering("calendar-day-details", dialog = true)
        compose.onNodeWithText("Отметить месячные").performScrollTo().performClick()
        compose.onNodeWithTag("entry-save").performClick()
        compose.waitUntil(10_000) { runBlocking { repository.periods.first().size == 2 } }
        val saved = runBlocking { repository.periods.first().first { it.start == day } }
        val earlier = runBlocking { repository.periods.first().first { it.start == today } }
        val length = app.ritela.domain.analyzeCycles(listOf(earlier), today).periodDuration
        assertEquals(app.ritela.domain.filledPeriodEnd(day, length, listOf(earlier)), saved.end)
        saveRendering("calendar-recorded")
    }

    @Test
    fun calendarShowsForecastRangeAndSupportsMonthSwipe() {
        val today = LocalDate.of(2026, 10, 5)
        val lastStart = today.minusDays(7)
        val records = (0..6).map {
            val start = lastStart.minusDays(28L * (6 - it))
            Period(UUID(0, it.toLong()), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH)
        }
        val state =
            PeriodUiState(
                periods = records,
                loading = false,
                today = today,
                analysis = analyzeCycles(records, today)
            )
        val predicted = state.analysis.forecasts.first().predictedStartDate
        for (dark in listOf(false, true)) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    RitelaTheme(darkTheme = dark, dynamicColor = false) {
                        Scaffold(bottomBar = { app.ritela.ui.HomeTheme { AppNavigation(1) {} } }) {
                            CalendarScreen(it, state, {}, {}, {})
                        }
                    }
                }
            }
            compose.onNodeWithTag(
                "month-grid"
            ).performScrollToNode(hasTestTag("calendar-day-$predicted"))
            saveRendering(if (dark) "calendar-dark" else "calendar-forecast")
            compose.onNodeWithTag("calendar-day-$predicted").performClick()
            val forecast = state.analysis.forecasts.first()
            val range = app.ritela.ui.CalendarDayFormatter(
                compose.activity.resources,
                Locale.forLanguageTag("ru-RU")
            ).expected(forecast)
            compose.onNode(hasAnyAncestor(hasTestTag("day-details")) and hasText(range))
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Ниже по прогнозу").assertDoesNotExist()
            saveRendering(
                if (dark) "calendar-day-details-dark" else "calendar-day-forecast-details",
                dialog = true
            )
            compose.onNodeWithTag("day-details-close").performScrollTo().performClick()
        }
        assertTrue(compose.onAllNodesWithText("Отметить месячные").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("month-selector").assertIsDisplayed()
        val before = compose.onNodeWithTag("month-grid").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
            .value()
        compose.onNodeWithTag("month-grid").performTouchInput {
            swipeUp(startY = centerY, endY = centerY - 100, durationMillis = 1000)
        }
        val after = compose.onNodeWithTag("month-grid").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
            .value()
        assertTrue(after > before)
        saveRendering("calendar-free-scroll")
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-rRU-w320dp-h740dp")
    fun narrowCalendarKeepsDaysAndActionsAccessibleAtLargeFonts() {
        checkNarrowCalendar()
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h740dp")
    fun narrowEnglishCalendarKeepsDaysAndActionsAccessibleAtLargeFonts() {
        checkNarrowCalendar()
    }

    private fun checkNarrowCalendar() {
        val english = compose.activity.resources.configuration.locales[0].language == "en"
        val today = LocalDate.of(2026, 10, 5)
        for (scale in listOf(1.3f, 2f)) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    val density = LocalDensity.current.density
                    CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                        RitelaTheme(dynamicColor = false) {
                            key(scale) {
                                Scaffold(bottomBar = {
                                    app.ritela.ui.HomeTheme { AppNavigation(1) {} }
                                }) {
                                    CalendarScreen(
                                        it,
                                        PeriodUiState(loading = false, today = today),
                                        {},
                                        {},
                                        {}
                                    )
                                }
                            }
                        }
                    }
                }
            }
            compose.onNodeWithTag(
                "month-grid"
            ).performScrollToNode(hasTestTag("calendar-day-$today"))
            compose.onNodeWithTag("calendar-day-$today").assertIsDisplayed()
            saveRendering(
                "calendar-narrow-${if (english) "english-" else ""}${if (scale == 2f) "large" else "medium"}-text"
            )
            compose.onNodeWithTag("calendar-day-$today").performClick()
            compose.onNodeWithText(
                compose.activity.getString(app.ritela.R.string.add_period)
            ).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("day-details-close").performScrollTo().performClick()
            compose.onNodeWithTag("month-selector").assertIsDisplayed()
            compose.onNodeWithTag(
                "month-grid"
            ).performScrollToNode(hasTestTag("calendar-day-2026-10-05"))
            compose.onNodeWithTag("calendar-day-2026-10-11").assertIsDisplayed()
            val first = compose.onNodeWithTag(
                "calendar-day-2026-10-05"
            ).fetchSemanticsNode().boundsInRoot
            val last = compose.onNodeWithTag(
                "calendar-day-2026-10-11"
            ).fetchSemanticsNode().boundsInRoot
            val viewport = compose.onRoot().fetchSemanticsNode().boundsInRoot
            assertTrue(first.left >= viewport.left && last.right <= viewport.right)
            compose.onNodeWithTag("month-grid").performScrollToIndex(1201)
            compose.onNodeWithTag("month-selector").assertIsDisplayed()
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
    fun englishPeriodCanBeSavedEditedAndDeleted() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Start with a date").fetchSemanticsNodes().isNotEmpty()
        }
        saveRendering("home-english")
        compose.onNodeWithText("Log period").performClick()
        saveRendering("period-entry-english", dialog = true)
        compose.onNodeWithTag("entry-save").performClick()
        compose.onNodeWithTag("nav-calendar").performClick()
        compose.onNodeWithTag("calendar-history").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Edit").performScrollTo().performClick()
        compose.onNodeWithText("Edit dates").assertIsDisplayed()
        val end = LocalDate.now()
        compose.onNodeWithTag("entry-end").performClick()
        compose.onNodeWithTag("entry-day-$end").performScrollTo().performClick()
        compose.onNodeWithTag("entry-save").performClick()
        compose.waitUntil(10_000) {
            runBlocking {
                (compose.activity.application as RitelaApplication)
                    .periods.periods.first().single().end == end
            }
        }
        compose.onNodeWithTag("calendar-history").performClick()
        compose.onNodeWithText("Delete").performScrollTo().performClick()
        compose.onNodeWithText("Delete this period?").assertIsDisplayed()
        compose.onNodeWithText("Delete period").performClick()
        compose.waitUntil(10_000) {
            runBlocking {
                val repository = (compose.activity.application as RitelaApplication).periods
                repository.periods.first().isEmpty()
            }
        }
        compose.onNodeWithTag("calendar-history-panel").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithTag("nav-today").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Start with a date").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("nav-calendar").performClick()
        compose.onNodeWithTag("month-selector").assertIsDisplayed()
        saveRendering("calendar-english")
    }

    @Test
    fun renderReferenceStyleWithRealForecastInBothThemes() {
        renderForecastHome()
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
    fun englishForecastKeepsDatesAndHistoryLocalized() {
        renderForecastHome()
        compose.onNodeWithText("Ritela").performScrollTo()
        compose.onNodeWithText("Oct 19").assertIsDisplayed()
        compose.onNodeWithText("Based on 6 completed cycles").assertDoesNotExist()
        compose.onNodeWithTag("forecast-info").performClick()
        compose.onNodeWithText("Based on 6 completed cycles").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h740dp")
    fun englishForecastAtLargeFontKeepsLoggingAccessible() {
        val today = LocalDate.of(2026, 10, 14)
        val records = (0..6).map {
            val start = today.minusDays(23 + 28L * it)
            Period(UUID(0, it.toLong()), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH)
        }
        val state =
            PeriodUiState(
                periods = records,
                loading = false,
                today = today,
                analysis = analyzeCycles(records, today)
            )
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, 2f)) {
                    RitelaTheme {
                        Scaffold(bottomBar = {
                            AppNavigation(0) {}
                        }) { HomeScreen(it, state, today = today) }
                    }
                }
            }
        }
        saveRendering("home-forecast-narrow-english")
        compose.onNodeWithText("Log period").performScrollTo().assertIsDisplayed()
        saveRendering("home-forecast-narrow-action-english")
    }

    @Test
    fun settingsPersistAndCalendarHeaderSelectsYearAndMonth() {
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNodeWithTag("settings-heading").assertIsDisplayed()
        saveRendering("settings")
        compose.onNodeWithTag("cycle-plus").assertDoesNotExist()
        compose.onNodeWithTag("duration-plus").assertDoesNotExist()
        compose.onNodeWithTag("theme-selector").assertDoesNotExist()
        val settings = (compose.activity.application as RitelaApplication).settings
        runBlocking { settings.saveTheme(app.ritela.data.ThemeMode.DARK) }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("theme-selector").assertDoesNotExist()
        assertEquals(app.ritela.data.ThemeMode.DARK, settings.theme.value)
        assertHomeGradientBackground()
        saveRendering("settings-dark")
        compose.onNodeWithTag("nav-calendar").performClick()
        compose.onNodeWithTag("month-selector").performClick()
        saveRendering("calendar-month-picker", dialog = true)
        compose.onNodeWithTag("month-year").performClick()
        compose.onNodeWithTag("month-year-list").performScrollToNode(hasTestTag("select-year-2024"))
        compose.onNodeWithTag("select-year-2024").performClick()
        compose.onNodeWithTag("select-month-2").performClick()
        compose.onNodeWithTag("month-selector").assertIsDisplayed()
        compose.onNodeWithTag(
            "month-grid"
        ).performScrollToNode(hasTestTag("calendar-day-2024-02-29"))
        compose.onNodeWithTag("calendar-day-2024-02-29").assertIsDisplayed()
        compose.onNodeWithTag("next-month").assertDoesNotExist()
        compose.onNodeWithTag("previous-month").assertDoesNotExist()
    }

    @Test
    fun periodRangeAcrossLeapDayCanBeSavedWithTwoCalendarTaps() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Начнём с даты").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Отметить месячные").performClick()
        compose.onNodeWithTag("month-selector").performClick()
        compose.onNodeWithTag("month-year").performClick()
        compose.onNodeWithTag("month-year-list").performScrollToNode(hasTestTag("select-year-2024"))
        compose.onNodeWithTag("select-year-2024").performClick()
        compose.onNodeWithTag("select-month-2").performClick()
        compose.onNodeWithTag("entry-day-2024-02-27").performScrollTo().performClick()
        compose.onNodeWithTag("entry-month-grid")
            .performScrollToNode(hasTestTag("entry-day-2024-03-01"))
        compose.onNodeWithTag("entry-day-2024-03-01").performClick()
        saveRendering("period-range", dialog = true)
        compose.onNodeWithTag("entry-save").performClick()
        compose.waitUntil(10_000) {
            runBlocking {
                (compose.activity.application as RitelaApplication)
                    .periods.periods.first().isNotEmpty()
            }
        }
        val record =
            runBlocking {
                (compose.activity.application as RitelaApplication).periods.periods.first().single()
            }
        assertEquals(LocalDate.of(2024, 2, 27), record.start)
        assertEquals(LocalDate.of(2024, 3, 1), record.end)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
    fun englishSettingsAreReachableFromBottomNavigation() {
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNodeWithTag("settings-heading").assertIsDisplayed()
        compose.onNodeWithText("Language").assertIsDisplayed()
        saveRendering("settings-english")
        compose.onNodeWithText("Theme").assertDoesNotExist()
        compose.onNodeWithTag("theme-selector").assertDoesNotExist()
        runBlocking {
            (compose.activity.application as RitelaApplication).settings.saveTheme(
                app.ritela.data.ThemeMode.DARK
            )
        }
        compose.waitForIdle()
        saveRendering("settings-dark-english")
    }

    @Test
    fun dayCanBeLoggedOnHomeAndEditedInCalendarAfterRecreation() {
        useLegacyJournal()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Начнём с даты").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("log-day").performScrollTo().performClick()
        compose.onNodeWithTag("headache-NONE").performClick()
        compose.onNodeWithTag("cramps-MODERATE").performClick()
        saveRendering("day-entry", dialog = true)
        compose.onNodeWithTag("sex-CONDOM").performScrollTo().performClick()
        compose.onNodeWithTag("sex-ORAL").performScrollTo().performClick()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("headache-NONE").assertIsSelected()
        compose.onNodeWithTag("save-day").performClick()
        compose.waitUntil(10_000) {
            runBlocking {
                (compose.activity.application as RitelaApplication).days.logs.first().size == 1
            }
        }
        val saved = runBlocking {
            (compose.activity.application as RitelaApplication).days.logs.first().single()
        }
        assertEquals(app.ritela.domain.Pain.NONE, saved.headache)
        assertEquals(app.ritela.domain.Pain.MODERATE, saved.cramps)
        assertEquals(
            setOf(app.ritela.domain.Sex.CONDOM, app.ritela.domain.Sex.ORAL),
            saved.sex
        )
        compose.onNodeWithTag("log-day").performScrollTo()
        saveRendering("home-day-log")
        compose.onNodeWithTag("nav-calendar").performClick()
        compose.onNodeWithTag(
            "month-grid"
        ).performScrollToNode(hasTestTag("calendar-day-${saved.date}"))
        compose.onNodeWithTag("calendar-day-${saved.date}").performClick()
        compose.onNodeWithTag("log-day").performScrollTo().performClick()
        compose.onNodeWithTag("cramps-NONE").performClick()
        compose.onNodeWithTag("save-day").performClick()
        compose.waitUntil(10_000) {
            runBlocking {
                (compose.activity.application as RitelaApplication)
                    .days.logs.first().single().cramps ==
                    app.ritela.domain.Pain.NONE
            }
        }
    }

    @Test
    fun quickJournalActionOpensOnlyTheSelectedField() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(compose.activity.getString(R.string.empty_title))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("quick-discharge").performScrollTo().performClick()
        compose.onNodeWithTag("quick-entry-discharge").assertExists()
        compose.onNodeWithTag("day-note").assertDoesNotExist()
        compose.onNodeWithTag("journal-edit-discharge").assertDoesNotExist()
        compose.onNodeWithTag("discharge-WATERY").assertExists()
    }

    @Test
    fun calendarAlwaysUsesVerticalMonthStream() {
        val today = LocalDate.of(2026, 10, 8)
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                RitelaTheme {
                    Scaffold {
                        CalendarScreen(it, PeriodUiState(loading = false, today = today), {
                        }, {}, {})
                    }
                }
            }
        }
        compose.onNodeWithTag("calendar-mode").assertDoesNotExist()
        compose.onNodeWithTag("next-month").assertDoesNotExist()
        compose.onNodeWithTag("previous-month").assertDoesNotExist()
        compose.onNodeWithTag("month-grid").performScrollToIndex(1201)
        compose.onNodeWithTag("calendar-day-2026-11-08").assertIsDisplayed()
        val grid = compose.onNodeWithTag("month-grid")
        val november = compose.onNodeWithTag("calendar-month-2026-11")
        val firstDay = compose.onNodeWithTag("calendar-day-2026-11-01")
        fun dayOffset() = firstDay.fetchSemanticsNode().boundsInRoot.top -
            november.fetchSemanticsNode().boundsInRoot.top
        val initial = dayOffset()
        grid.performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 150, durationMillis = 1000)
        }
        val gridTop = grid.fetchSemanticsNode().boundsInRoot.top
        assertTrue(november.fetchSemanticsNode().boundsInRoot.top > gridTop)
        assertEquals(initial, dayOffset(), 1f)
        grid.performTouchInput {
            swipeUp(startY = centerY, endY = centerY - 220, durationMillis = 1000)
        }
        compose.onNodeWithTag("calendar-day-2026-11-08").assertIsDisplayed()
        compose.onNodeWithTag("month-grid").performScrollToIndex(1202)
        compose.onNodeWithTag("calendar-day-2026-12-08").assertIsDisplayed()
        compose.onNodeWithTag("month-grid").performScrollToIndex(1199)
        compose.onNodeWithTag("calendar-day-2026-09-08").assertIsDisplayed()
        compose.onNodeWithTag("calendar-today").performClick()
        compose.onNodeWithTag("calendar-day-2026-10-08").assertIsDisplayed()
    }

    @Test
    fun medicationArticleShowsCautionsBeforeAdultDose() {
        compose.onNodeWithTag("help-all").performScrollTo().performClick()
        compose.onNodeWithTag("help-library").performScrollToNode(hasTestTag("help-ibuprofen"))
        compose.onNodeWithTag("help-ibuprofen").performClick()
        compose.onNodeWithTag("medicine-dose").assertDoesNotExist()
        compose.onNodeWithTag("medicine-ack").performScrollTo().performClick()
        compose.onNodeWithTag("medicine-dose").performScrollTo().assertIsDisplayed()
        saveRendering("help-medication", dialog = true)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
    fun englishDayFormAndBackupPasswordAreLocalized() {
        compose.onNodeWithTag("log-day").assertIsEnabled().performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("How was your day?").fetchSemanticsNodes().any {
                it.boundsInRoot.width > 0f && it.boundsInRoot.height > 0f
            }
        }
        compose.onNodeWithText("How was your day?").assertIsDisplayed()
        compose.onNodeWithTag("mood-HAPPY").performClick()
        saveRendering("day-entry-english", dialog = true)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNodeWithTag("backup-export").performScrollTo().performClick()
        compose.onNodeWithTag("backup-confirm").performClick()
        compose.onNodeWithText(
            "Leave blank to export without a password. Keep the password if you set one."
        )
            .assertIsDisplayed()
        saveRendering("backup-password-english", dialog = true)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h740dp", fontScale = 2f)
    fun dayFormKeepsSaveVisibleAtLargeFont() {
        var saved: app.ritela.domain.DayLog? = null
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                    RitelaTheme(darkTheme = true) {
                        app.ritela.ui.DayLogEntry(
                            app.ritela.domain.DayLog(LocalDate.of(2026, 10, 5)),
                            PeriodUiState(loading = false),
                            {},
                            { saved = it }
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("save-day").assertIsDisplayed()
        compose.onNodeWithTag("energy-NORMAL").performScrollTo().performClick()
        saveRendering("day-entry-narrow-dark-english", dialog = true)
        compose.onNodeWithTag("save-day").performClick()
        assertEquals(app.ritela.domain.Energy.NORMAL, saved?.energy)
    }

    @Test
    fun periodEntryBlocksOccupiedDaysAndRangesAcrossThemButAllowsEditing() {
        val today = LocalDate.of(2026, 10, 20)
        val record = Period(
            UUID.randomUUID(),
            today.minusDays(10),
            today.minusDays(6),
            Instant.EPOCH,
            Instant.EPOCH
        )
        val state = PeriodUiState(periods = listOf(record), today = today, loading = false)
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                RitelaTheme {
                    app.ritela.ui.PeriodEntry(state, {}, { _, _ -> }, initialStart = today)
                }
            }
        }
        compose.onNodeWithTag("entry-day-2026-10-10").performScrollTo().assertIsNotEnabled()
        saveRendering("period-occupied", dialog = true)
        compose.onNodeWithTag("entry-day-2026-10-08").performClick()
        compose.onNodeWithTag("entry-day-2026-10-16").assertIsNotEnabled()
        compose.onNodeWithTag("entry-save").assertIsEnabled()
        compose.onNodeWithTag("entry-day-2026-10-09").performClick()
        compose.onNodeWithTag("entry-save").assertIsEnabled()
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                RitelaTheme {
                    key("edit") {
                        app.ritela.ui.PeriodEntry(
                            state,
                            {
                            },
                            { _, _ -> },
                            initialStart = record.start,
                            initialEnd = record.end,
                            editing = true,
                            editingId = record.id
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("entry-day-2026-10-10").performScrollTo().assertIsEnabled()
        compose.onNodeWithTag("entry-save").assertIsEnabled()
    }

    @Test
    fun variableMeasurementsRenderSelectableSparklines() {
        val today = LocalDate.of(2026, 10, 6)
        val starts = listOf(180L, 152L, 121L, 94L, 65L, 36L, 7L)
        val periods = starts.mapIndexed { index, offset ->
            val start = today.minusDays(offset)
            Period(
                UUID(0, index.toLong()),
                start,
                start.plusDays(3L + index % 3),
                Instant.EPOCH,
                Instant.EPOCH
            )
        }
        val state = PeriodUiState(
            periods = periods,
            today = today,
            loading = false,
            analysis = analyzeCycles(periods, today)
        )
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                RitelaTheme { HomeScreen(state = state, today = today) }
            }
        }
        compose.onNodeWithTag("cycle-insights").performScrollTo()
        saveRendering("home-sparklines")
        compose.onNodeWithText("31", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("7 мая 2026 · 31 дн.").performScrollTo().assertIsDisplayed()
    }

    private fun renderForecastHome() {
        val today = LocalDate.of(2026, 10, 14)
        val records = (0..6).map {
            val start = today.minusDays(23 + 28L * (6 - it))
            Period(UUID(0, it.toLong()), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH)
        }
        val state =
            PeriodUiState(
                periods = records.asReversed(),
                loading = false,
                today = today,
                analysis = analyzeCycles(records, today)
            )
        for (dark in listOf(false, true)) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    RitelaTheme(darkTheme = dark) {
                        Scaffold(bottomBar = { AppNavigation(0) {} }) {
                            HomeScreen(it, state, today = today)
                        }
                    }
                }
            }
            compose.onNodeWithText("Ritela").performScrollTo()
            val english = compose.activity.resources.configuration.locales[0].language == "en"
            compose.onNodeWithText(
                if (english) "Cycle day 24" else "День 24 цикла"
            ).assertIsDisplayed()
            compose.onNodeWithText(
                if (english) "Log period" else "Отметить месячные"
            ).assertIsDisplayed()
            val name = if (dark) "home-forecast-dark" else "home-forecast"
            saveRendering(if (english) "$name-english" else name)
            compose.onNodeWithTag("cycle-insights").performScrollTo()
            val insights = if (dark) "home-insights-dark" else "home-insights"
            saveRendering(if (english) "$insights-english" else insights)
            compose.onNodeWithTag("help-cards").performScrollTo()
            val help = if (dark) "home-help-dark" else "home-help"
            saveRendering(if (english) "$help-english" else help)
        }
    }

    @Test
    fun journalEditorPersistsTagsTitleIconsAndAllowsNoSections() {
        useLegacyJournal()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Начнём с даты").fetchSemanticsNodes().isNotEmpty()
        }
        val app = compose.activity.application as RitelaApplication
        fun awaitLayout(predicate: (app.ritela.domain.JournalLayout) -> Boolean) {
            try {
                compose.waitUntil(10_000) { runBlocking { predicate(app.journal.layout.first()) } }
            } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
                val actual = runBlocking { app.journal.layout.first() }
                throw AssertionError(
                    "Journal update did not finish: " +
                        actual.sections.map { it.id to it.tags.map { tag -> tag.id } } +
                        "; saving=" + app.profiles.session.value.model.uiState.value.saving +
                        "; problem=" + app.profiles.session.value.model.uiState.value.problem,
                    timeout
                )
            }
            compose.waitForIdle()
        }
        compose.onNodeWithTag("log-day").performScrollTo().performClick()
        compose.onNodeWithTag("journal-customize").performClick()
        compose.onNodeWithTag("journal-edit-headache").performScrollTo().performClick()
        saveRendering("journal-editor", dialog = true)
        val reorder = compose.onNodeWithTag("headache-SEVERE").performScrollTo()
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .first()
        compose.runOnIdle { reorder.action() }
        awaitLayout { it.sections.first().tags[2].id == "SEVERE" }
        for (tag in listOf("NONE", "MILD", "MODERATE")) {
            compose.onNodeWithTag("journal-remove-headache-$tag").performScrollTo().performClick()
            awaitLayout { it.sections.first().tags.none { tagValue -> tagValue.id == tag } }
        }
        compose.onNodeWithTag("journal-remove-headache-SEVERE").assertIsNotEnabled()
        compose.onNodeWithTag("journal-edit-title").performClick()
        compose.onNodeWithTag("journal-name").performTextReplacement("Мой день")
        compose.onNodeWithTag("journal-confirm").performClick()
        awaitLayout { it.title == "Мой день" }
        compose.onNodeWithTag("journal-add-section").performScrollTo().performClick()
        compose.onNodeWithTag("journal-name").performTextReplacement("Сон")
        compose.onNodeWithTag("journal-first-tag").performTextReplacement("Выспалась")
        compose.onNodeWithTag("journal-confirm").performClick()
        awaitLayout { it.sections.size == 8 }
        val custom = runBlocking { app.journal.layout.first().sections.last() }
        compose.onNodeWithTag(
            "${custom.id}-${custom.tags.single().id}"
        ).performScrollTo().performClick()
        compose.onNodeWithTag("journal-icon-STAR").performScrollTo().performClick()
        compose.onNodeWithTag("save-day").performClick()
        compose.waitUntil(10_000) { runBlocking { app.days.logs.first().isNotEmpty() } }
        // Await the completed UI save before recreation, not only the earlier Room write.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("save-day").fetchSemanticsNodes().isEmpty()
        }
        compose.activityRule.scenario.recreate()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("log-day").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("log-day").performScrollTo().performClick()
        compose.onNodeWithText("Мой день").assertIsDisplayed()
        compose.onNodeWithTag(
            "${custom.id}-${custom.tags.single().id}"
        ).performScrollTo().assertIsSelected()
        compose.onNodeWithTag("journal-icon-STAR").performScrollTo().assertIsSelected()
        val sections = runBlocking { app.journal.layout.first().sections }
        compose.onNodeWithTag("journal-customize").performClick()
        for (section in sections) {
            compose.onNodeWithTag("journal-edit-${section.id}").performScrollTo().performClick()
            compose.onNodeWithTag("journal-delete-${section.id}").performScrollTo().performClick()
            awaitLayout { it.sections.none { item -> item.id == section.id } }
        }
        compose.onNodeWithTag("day-note").performTextReplacement("Заметка остаётся")
        saveRendering("journal-note-only", dialog = true)
        compose.onNodeWithTag("save-day").performClick()
        compose.waitUntil(10_000) {
            runBlocking {
                app.days.logs.first().single().note ==
                    "Заметка остаётся"
            }
        }
        assertTrue(runBlocking { app.journal.layout.first().sections.isEmpty() })
        assertEquals(
            setOf(custom.tags.single().id),
            runBlocking {
                app.days.logs.first().single().custom[custom.id]
            }
        )
    }

    @Test
    fun journalTagsCanBeReorderedWithLongPressDrag() {
        val section = app.ritela.domain.JournalSection(
            "sleep",
            "Sleep",
            tags = listOf(
                app.ritela.domain.JournalTag("a", "Short"),
                app.ritela.domain.JournalTag("b", "Rested"),
                app.ritela.domain.JournalTag("c", "Long")
            )
        )
        var layout = app.ritela.domain.JournalLayout(sections = listOf(section))
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                RitelaTheme {
                    app.ritela.ui.DayLogEntry(
                        app.ritela.domain.DayLog(LocalDate.now()),
                        PeriodUiState(journalLayout = layout),
                        {},
                        {},
                        onLayoutChange = {
                            layout =
                                it
                        }
                    )
                }
            }
        }
        compose.onNodeWithTag("journal-customize").performClick()
        compose.onNodeWithTag("journal-edit-sleep").performClick()
        val from = compose.onNodeWithTag("sleep-a").fetchSemanticsNode().boundsInRoot
        val to = compose.onNodeWithTag("sleep-b").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("sleep-a").performTouchInput {
            down(center)
            advanceEventTime(700)
            moveTo(center + (to.center - from.center), delayMillis = 300)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c"), layout.sections.single().tags.map { it.id })
        compose.onNodeWithTag("journal-remove-sleep-a").performClick()
        val remainingFrom = compose.onNodeWithTag("sleep-b").fetchSemanticsNode().boundsInRoot
        val remainingTo = compose.onNodeWithTag("sleep-c").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("sleep-b").performTouchInput {
            down(center)
            advanceEventTime(700)
            moveTo(center + (remainingTo.center - remainingFrom.center), delayMillis = 300)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("c", "b"), layout.sections.single().tags.map { it.id })
        compose.onNodeWithText("Название и иконка").performClick()
        compose.onNodeWithTag("journal-section-icon-STAR").performClick()
        compose.onNodeWithTag("journal-config-cancel").performClick()
        assertEquals(app.ritela.domain.JournalIcon.NOTE, layout.sections.single().icon)
        compose.onNodeWithText("Название и иконка").performClick()
        compose.onNodeWithTag("journal-section-icon-STAR").performClick()
        compose.onNodeWithTag("journal-confirm").performClick()
        assertEquals(app.ritela.domain.JournalIcon.STAR, layout.sections.single().icon)
    }

    @Test
    fun durationIsAutomaticAndSurvivesRestartWithoutChangingRecords() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(
                "\u041d\u0430\u0447\u043d\u0451\u043c \u0441 \u0434\u0430\u0442\u044b"
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("nav-settings").performClick()
        compose.onNodeWithTag("forecast-duration").assertDoesNotExist()
        val application = compose.activity.application as RitelaApplication
        val start = LocalDate.now().minusDays(20)
        runBlocking { application.periods.add(start, start.plusDays(6)) }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("nav-today").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("expected-period-duration").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(
            "expected-period-duration"
        ).performScrollTo().assertTextEquals("6 \u0434\u043d.")
        assertEquals(
            start.plusDays(6),
            runBlocking {
                application.periods.periods.first().single().end
            }
        )
    }

    @Test
    fun calendarDayScrollingDoesNotMoveOrDismissTheSheet() {
        val today = LocalDate.of(2026, 10, 7)
        val state = PeriodUiState(
            loading = false,
            today = today,
            dayLogs = listOf(app.ritela.domain.DayLog(today, note = "Synthetic note. ".repeat(60)))
        )
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                RitelaTheme {
                    CalendarScreen(androidx.compose.foundation.layout.PaddingValues(), state, {
                    }, {}, {})
                }
            }
        }
        compose.onNodeWithTag("calendar-day-$today").performClick()
        compose.onNodeWithTag("day-details-close").performScrollTo()
        val initialTop = compose.onNodeWithTag(
            "day-details-frame"
        ).fetchSemanticsNode().boundsInRoot.top
        repeat(4) { compose.onNodeWithTag("day-details").performTouchInput { swipeDown() } }
        val finalTop = compose.onNodeWithTag(
            "day-details-frame"
        ).fetchSemanticsNode().boundsInRoot.top
        assertTrue(kotlin.math.abs(initialTop - finalTop) < 1f)
        compose.onNodeWithTag("day-details-drag-header").performTouchInput {
            swipeDown()
        }
        compose.onNodeWithTag("day-details").assertDoesNotExist()
    }

    @Test
    fun forecastHeroKeepsDataReadableWithLargeTextAndMovesBasisIntoDetails() {
        val today = LocalDate.of(2026, 10, 7)
        val start = today.minusDays(7)
        val records =
            listOf(Period(UUID(0, 1), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH))
        val basisAnalysis = analyzeCycles(records, today)
        val analysis = basisAnalysis.copy(
            forecasts = basisAnalysis.forecasts.map {
                it.copy(predictedStartDate = LocalDate.of(2026, 10, 30))
            }
        )
        for ((scale, dark) in listOf(1f to false, 2f to false, 2f to true)) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(density.density, scale)
                    ) {
                        RitelaTheme(darkTheme = dark) {
                            androidx.compose.foundation.layout.Column(
                                androidx.compose.ui.Modifier.width(320.dp)
                            ) {
                                app.ritela.ui.ForecastCard(analysis, today, reducedMotion = true)
                            }
                        }
                    }
                }
            }
            compose.onNodeWithTag(
                "forecast-date"
            ).assertTextEquals("30 октября").assertIsDisplayed()
            val hero = compose.onNodeWithTag("forecast-hero").fetchSemanticsNode().boundsInRoot
            val date = compose.onNodeWithTag("forecast-date").fetchSemanticsNode().boundsInRoot
            assertTrue(date.left >= hero.left && date.right <= hero.right)
            val countdown = compose.onNodeWithTag("forecast-countdown")
                .fetchSemanticsNode().boundsInRoot
            assertTrue(date.right <= countdown.left)
            assertTrue(kotlin.math.abs(date.center.y - countdown.center.y) < 1f)
            compose.onNodeWithTag("forecast-window").assertDoesNotExist()
            val basis = compose.activity.getString(R.string.default_forecast_basis, 28)
            compose.onNodeWithText(basis).assertDoesNotExist()
            compose.onNodeWithTag("forecast-info").performClick()
            compose.onNodeWithText(basis).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.done)).performClick()
            compose.onNodeWithTag("orbit-open").performClick()
            compose.onNodeWithTag("orbit-reset").performScrollTo()
            val previous = compose.onNodeWithTag("orbit-previous").fetchSemanticsNode().boundsInRoot
            val reset = compose.onNodeWithTag("orbit-reset").fetchSemanticsNode().boundsInRoot
            val next = compose.onNodeWithTag("orbit-next").fetchSemanticsNode().boundsInRoot
            val controls = compose.onNodeWithTag(
                "orbit-day-controls"
            ).fetchSemanticsNode().boundsInRoot
            assertTrue(kotlin.math.abs(previous.center.y - reset.center.y) < 1f)
            assertTrue(kotlin.math.abs(next.center.y - reset.center.y) < 1f)
            assertTrue(kotlin.math.abs(reset.center.x - controls.center.x) < 1f)
            compose.onNodeWithTag("orbit-detail-close").performClick()
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h740dp")
    fun insightTilesHaveEqualHeightWithWrappedLabels() {
        val today = LocalDate.of(2026, 10, 8)
        val start = today.minusDays(8)
        val analysis = analyzeCycles(
            listOf(Period(UUID(0, 1), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH)),
            today
        )
        for (scale in listOf(1f, 2f)) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(density.density, scale)
                    ) {
                        app.ritela.ui.HomeTheme {
                            androidx.compose.foundation.layout.Box(
                                androidx.compose.ui.Modifier.width(320.dp)
                            ) {
                                app.ritela.ui.HomeInsightTiles(analysis)
                            }
                        }
                    }
                }
            }
            val cycle = compose.onNodeWithTag(
                "home-insight-cycle"
            ).fetchSemanticsNode().boundsInRoot
            val duration = compose.onNodeWithTag(
                "home-insight-duration"
            ).fetchSemanticsNode().boundsInRoot
            assertTrue(kotlin.math.abs(cycle.height - duration.height) < 1f)
            assertEquals(cycle.top, duration.top)
        }
    }

    @Test
    fun homeCountdownUsesTodayAndHandlesExpectedDatePassing() {
        val start = LocalDate.of(2026, 9, 20)
        val records =
            listOf(Period(UUID(0, 1), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH))
        for ((today, expected) in listOf(
            start.plusDays(25) to "3 дня",
            start.plusDays(28) to "Ожидаются сегодня",
            start.plusDays(30) to "2 дня"
        )) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    RitelaTheme { app.ritela.ui.ForecastCard(analyzeCycles(records, today), today) }
                }
            }
            compose.onNodeWithText(expected).assertIsDisplayed()
            assertTrue(compose.onAllNodesWithText("Мало данных").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun renderPolishedOrbitHeroInLightDarkAndLargeText() {
        val today = LocalDate.of(2026, 10, 7)
        val start = today.minusDays(7)
        val records =
            listOf(Period(UUID(0, 1), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH))
        val basis = analyzeCycles(records, today)
        val analysis = basis.copy(
            forecasts = listOf(
                basis.forecasts.first().copy(
                    predictedStartDate = LocalDate.of(2026, 11, 2),
                    lowerBound = LocalDate.of(2026, 10, 30),
                    upperBound = LocalDate.of(2026, 11, 5),
                    cycleMedian = 29
                )
            )
        )
        for ((name, scale, dark) in listOf(
            Triple("orbit-hero-light", 1f, false),
            Triple("orbit-hero-dark", 1f, true),
            Triple("orbit-hero-large-text", 2f, false)
        )) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(density.density, scale)
                    ) {
                        RitelaTheme(darkTheme = dark) {
                            androidx.compose.material3.Surface {
                                androidx.compose.foundation.layout.Column(
                                    androidx.compose.ui.Modifier.width(360.dp)
                                        .then(androidx.compose.ui.Modifier.padding(16.dp))
                                ) {
                                    app.ritela.ui.ForecastCard(
                                        analysis,
                                        today,
                                        reducedMotion = true
                                    )
                                }
                            }
                        }
                    }
                }
            }
            compose.onNodeWithTag("forecast-date").assertTextEquals("2 ноября").assertIsDisplayed()
            compose.onNodeWithText("26 дней").assertIsDisplayed()
            compose.onNodeWithText("День 8 цикла").assertIsDisplayed()
            saveRendering(name)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-rRU-w390dp-h844dp")
    fun renderHomeReferenceComposition() {
        renderHomeReferenceFixture("home-reference-light", false, 1f)
        renderHomeReferenceFixture("home-reference-dark", true, 1f)
        compose.onNodeWithTag("quick-note").performScrollTo().assertIsDisplayed()
        saveRendering("home-reference-today")
        compose.onNodeWithTag("help-cards").performScrollTo().assertIsDisplayed()
        saveRendering("home-reference-articles")
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h740dp")
    fun renderHomeReferenceAtLargeText() {
        renderHomeReferenceFixture("home-reference-large-text", false, 2f)
        compose.onNodeWithText("Log period").performScrollTo().assertIsDisplayed()
        saveRendering("home-reference-large-text-action")
        compose.onNodeWithTag("quick-note").performScrollTo().assertIsDisplayed()
        saveRendering("home-reference-large-text-today")
    }

    private fun renderHomeReferenceFixture(name: String, dark: Boolean, scale: Float) {
        val today = LocalDate.of(2026, 10, 7)
        val records = (0L..3L).map {
            val start = today.minusDays(7 + it * 29)
            Period(UUID(0, it + 1), start, start.plusDays(6), Instant.EPOCH, Instant.EPOCH)
        }
        val basis = analyzeCycles(records, today)
        val analysis = basis.copy(
            forecasts = listOf(
                basis.forecasts.first().copy(
                    predictedStartDate = LocalDate.of(2026, 11, 2),
                    lowerBound = LocalDate.of(2026, 10, 30),
                    upperBound = LocalDate.of(2026, 11, 5)
                )
            )
        )
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                    RitelaTheme(darkTheme = dark) {
                        Scaffold(bottomBar = { app.ritela.ui.HomeTheme { AppNavigation(0) {} } }) {
                            HomeScreen(
                                it,
                                PeriodUiState(
                                    loading = false,
                                    periods = records,
                                    today = today,
                                    analysis = analysis
                                ),
                                today = today
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("forecast-date").assertIsDisplayed()
        saveRendering(name)
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-rRU-w390dp-h844dp")
    fun renderCalendarWithHomeDesignSystem() {
        renderCalendarHomeFixture("calendar-home-system")
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp")
    fun renderCalendarWithHomeDesignSystemInEnglish() {
        renderCalendarHomeFixture("calendar-home-system-english")
    }

    private fun renderCalendarHomeFixture(prefix: String) {
        val today = LocalDate.of(2026, 10, 8)
        val records = (0L..4L).map {
            val start = LocalDate.of(2026, 10, 1).minusDays(it * 32)
            Period(UUID(0, it + 1), start, start.plusDays(5), Instant.EPOCH, Instant.EPOCH)
        }
        val state =
            PeriodUiState(
                loading = false,
                periods = records,
                today = today,
                analysis = analyzeCycles(records, today)
            )
        for (dark in listOf(false, true)) {
            compose.activity.runOnUiThread {
                compose.activity.setContent {
                    RitelaTheme(darkTheme = dark) {
                        Scaffold(bottomBar = { app.ritela.ui.HomeTheme { AppNavigation(1) {} } }) {
                            CalendarScreen(it, state, {}, {}, {})
                        }
                    }
                }
            }
            compose.onNodeWithTag("calendar-day-$today").assertIsDisplayed()
            saveRendering("$prefix-${if (dark) "dark" else "light"}")
            compose.onNodeWithTag("calendar-day-2026-10-19").performClick()
            compose.onNodeWithTag("day-ranges-toggle").performScrollTo().performClick()
            compose.onNodeWithTag("fertility-window-range").performScrollTo().assertIsDisplayed()
            saveRendering("$prefix-details", dialog = true)
            compose.onNodeWithTag("day-details-close").performScrollTo().performClick()
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-rRU-w390dp-h844dp")
    fun renderSettingsWithHomeDesignSystem() {
        renderSettingsHomeFixture("settings-home-system")
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp")
    fun renderSettingsWithHomeDesignSystemInEnglish() {
        renderSettingsHomeFixture("settings-home-system-english")
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h740dp")
    fun settingsKeepActionsAccessibleAtLargeText() {
        renderSettingsHomeFixture("settings-home-system-large", 2f)
    }

    private fun renderSettingsHomeFixture(prefix: String, scale: Float = 1f) {
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                    RitelaTheme {
                        Scaffold(bottomBar = { app.ritela.ui.HomeTheme { AppNavigation(2) {} } }) {
                            app.ritela.ui.SettingsScreen(it, PeriodUiState(loading = false))
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("settings-heading").assertIsDisplayed()
        val versionName = if (android.os.Build.VERSION.SDK_INT >= 33) {
            compose.activity.packageManager.getPackageInfo(
                compose.activity.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0)
            ).versionName
        } else {
            @Suppress("DEPRECATION")
            compose.activity.packageManager.getPackageInfo(compose.activity.packageName, 0)
                .versionName
        }
        compose.onNodeWithTag("app-version").assertTextEquals("v$versionName")
        saveRendering(prefix)
        compose.onNodeWithTag("backup-export").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("backup-import").performScrollTo().assertIsDisplayed()
        saveRendering("$prefix-data")
        compose.onNodeWithTag("theme-selector").assertDoesNotExist()
        compose.onNodeWithTag("forecast-duration").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-rRU-w390dp-h844dp")
    fun flatOrbitLandmarksExplainPhasesAndDraggingOnlyChangesFocus() {
        renderHomeReferenceFixture("home-flat-orbit", false, 1f)
        compose.onNodeWithTag("orbit-center-day", useUnmergedTree = true).assertTextEquals("8")
        compose.onNodeWithText("От солнца по часовой стрелке").assertDoesNotExist()
        compose.onNodeWithText("Подробнее").assertDoesNotExist()
        val compactBounds = compose.onNodeWithTag(
            "orbit-canvas",
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot
        for (marker in app.ritela.ui.OrbitMarker.entries) {
            compose.onNodeWithTag("orbit-marker-${marker.name}").performClick()
            compose.onNodeWithTag("orbit-phase-info").assertIsDisplayed()
            if (marker ==
                app.ritela.ui.OrbitMarker.OVULATION
            ) {
                saveRendering("orbit-phase-info", dialog = true)
            }
            compose.onNodeWithTag("orbit-phase-close").performClick()
        }
        compose.onNodeWithTag("orbit-current").performClick()
        compose.onNodeWithTag("orbit-detail").assertIsDisplayed()
        val detailBounds = compose.onNode(
            hasTestTag("orbit-canvas") and
                hasAnyAncestor(hasTestTag("orbit-detail"))
        ).fetchSemanticsNode().boundsInRoot
        assertEquals(
            compactBounds.width / compactBounds.height,
            detailBounds.width / detailBounds.height,
            0.01f
        )
        saveRendering("orbit-detail", dialog = true)
        compose.onNodeWithTag("orbit-scrub").performScrollTo()
        val bounds = compose.onNodeWithTag("orbit-scrub").fetchSemanticsNode().boundsInRoot
        val geometry = app.ritela.ui.OrbitGeometry.inViewport(
            androidx.compose.ui.geometry.Size(bounds.width, bounds.height),
            32f * compose.activity.resources.displayMetrics.density
        )
        compose.onNodeWithTag("orbit-scrub").performTouchInput {
            down(geometry.position(0.3f))
            moveTo(geometry.position(0.5f))
            moveTo(geometry.position(0.75f))
            up()
        }
        compose.onNodeWithTag("orbit-focus-day").performScrollTo().assertTextEquals(
            compose.activity.getString(app.ritela.R.string.orbit_focus_day, 23)
        )
        compose.onNodeWithTag("orbit-focus-phase").assertTextEquals(
            compose.activity.getString(app.ritela.R.string.phase_luteal_name)
        )
        compose.onNode(
            hasTestTag("orbit-center-day") and
                hasAnyAncestor(hasTestTag("orbit-detail"))
        ).assertTextEquals("23")
        saveRendering("orbit-detail-scrubbed", dialog = true)
        compose.onNodeWithTag(
            "orbit-day-slider"
        ).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) {
            it(14f)
        }
        compose.onNodeWithTag("orbit-focus-day").performScrollTo().assertTextEquals(
            compose.activity.getString(app.ritela.R.string.orbit_focus_day, 14)
        )
        compose.onNodeWithTag("orbit-reset").performScrollTo().performClick()
        compose.onNodeWithTag("orbit-focus-day").performScrollTo().assertTextEquals(
            compose.activity.getString(app.ritela.R.string.orbit_focus_day, 8)
        )
        compose.onNodeWithTag("orbit-next").performScrollTo().performClick()
        compose.onNodeWithTag("orbit-focus-day").performScrollTo().assertTextEquals(
            compose.activity.getString(app.ritela.R.string.orbit_focus_day, 9)
        )
        compose.onNodeWithTag("orbit-previous").performScrollTo().performClick()
        compose.onNodeWithTag("orbit-detail-close").performClick()
        compose.onNodeWithTag(
            "forecast-date"
        ).assertTextEquals("2 \u043d\u043e\u044f\u0431\u0440\u044f")
        compose.onNodeWithTag("forecast-info").performClick()
        compose.onNodeWithText(
            compose.activity.getString(app.ritela.R.string.forecast_info)
        ).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h740dp")
    fun expandedOrbitRemainsAccessibleWhenCompactSceneIsHiddenAtLargeText() {
        renderHomeReferenceFixture("home-flat-orbit-large", true, 2f)
        compose.onNodeWithTag("cycle-orbit-8").assertDoesNotExist()
        compose.onNodeWithTag("orbit-open").performScrollTo().performClick()
        compose.onNodeWithTag(
            "orbit-day-slider"
        ).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) {
            it(22f)
        }
        compose.onNodeWithTag("orbit-focus-day").performScrollTo().assertTextEquals(
            compose.activity.getString(app.ritela.R.string.orbit_focus_day, 22)
        )
        saveRendering("orbit-detail-large", dialog = true)
        compose.onNodeWithTag("orbit-legend-END").performScrollTo().performClick()
        compose.onNodeWithTag("orbit-phase-info").assertIsDisplayed()
        compose.onNodeWithTag("orbit-phase-close").performClick()
        compose.onNodeWithTag("orbit-detail-close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("forecast-date").assertIsDisplayed()
    }

    @Test fun calendarShowsMucusSignalAndSharedMethodInfoWithoutRiskLabels() {
        val today = LocalDate.of(2026, 10, 8)
        val start = today.minusDays(8)
        val periods =
            listOf(Period(UUID(0, 1), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH))
        val logs = listOf(
            app.ritela.domain.DayLog(
                today,
                custom = mapOf("discharge" to setOf("WATERY"))
            )
        )
        val state = PeriodUiState(
            loading = false,
            today = today,
            periods = periods,
            dayLogs = logs,
            analysis = analyzeCycles(periods, today, dayLogs = logs)
        )
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                RitelaTheme {
                    CalendarScreen(androidx.compose.foundation.layout.PaddingValues(), state, {
                    }, {}, {})
                }
            }
        }
        compose.onNodeWithTag("calendar-day-$today").performClick()
        compose.onNodeWithTag("mucus-fertility-signal").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("day-ranges-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("fertility-window-range").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Вероятность беременности").assertDoesNotExist()
        compose.onNodeWithTag("day-details-close").performScrollTo().performClick()
        compose.onNodeWithTag("calendar-forecast-info").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.prediction_method_info))
            .assertIsDisplayed()
        compose.onNodeWithText("На орбите:", substring = true)
            .assertDoesNotExist()
    }

    private fun useLegacyJournal() {
        val application = compose.activity.application as RitelaApplication
        val layout = app.ritela.domain.JournalLayout(
            sections = app.ritela.domain.builtInJournalSections()
        )
        runBlocking { application.journal.save(layout) }
        // Room commit precedes the model's asynchronous configuration/prediction refresh.
        compose.waitUntil(10_000) {
            val action = compose.onAllNodesWithTag("log-day").fetchSemanticsNodes().singleOrNull()
            action != null && !action.config.contains(SemanticsProperties.Disabled) &&
                application.profiles.session.value.model.uiState.value.journalLayout.sections ==
                layout.sections
        }
        compose.waitForIdle()
    }

    @Test fun calendarSummaryCollapseSurvivesNavigationAndHistoryOpensStartMonth() {
        val application = compose.activity.application as RitelaApplication
        val today = LocalDate.now()
        val start = YearMonth.from(today).minusMonths(3).atDay(10)
        runBlocking {
            application.periods.add(start, start.plusDays(4))
            application.periods.add(today.minusDays(8), today.minusDays(4))
        }
        compose.onNodeWithTag("nav-calendar").performClick()
        compose.onNodeWithTag("calendar-heading").assertDoesNotExist()
        compose.onNodeWithTag(
            "month-grid"
        ).performScrollToNode(hasTestTag("calendar-summaries-toggle"))
        compose.onNodeWithTag("calendar-summaries").assertExists()
        compose.onNodeWithText(
            compose.activity.getString(R.string.current_cycle_phase)
        ).assertExists()
        compose.onNodeWithTag("calendar-summaries-toggle").performClick()
        compose.onNodeWithTag("calendar-summaries").assertDoesNotExist()
        compose.onNodeWithText(
            compose.activity.getString(R.string.current_cycle_phase)
        ).assertDoesNotExist()
        compose.onNodeWithTag("nav-today").performClick()
        compose.onNodeWithTag("nav-calendar").performClick()
        compose.onNodeWithTag("calendar-summaries").assertDoesNotExist()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("calendar-summaries").assertDoesNotExist()
        compose.onNodeWithTag(
            "month-grid"
        ).performScrollToNode(hasTestTag("calendar-summaries-toggle"))
        compose.onNodeWithTag("calendar-summaries-toggle").performClick()
        compose.onNodeWithTag("calendar-summaries").assertExists()
        compose.onNodeWithTag("calendar-history").performClick()
        val period = runBlocking { application.periods.periods.first().first { it.start == start } }
        compose.onNodeWithTag("history-period-${period.id}").performClick()
        compose.onNodeWithTag("month-grid").performScrollToNode(hasTestTag("calendar-day-$start"))
        compose.onNodeWithTag("calendar-day-$start").assertIsDisplayed()
        compose.onNodeWithTag("calendar-today").performClick()
        compose.onNodeWithTag(
            "month-grid"
        ).performScrollToNode(hasTestTag("calendar-summaries-toggle"))
        compose.onNodeWithTag("calendar-summaries").assertExists()
    }

    @Test fun dischargeDefaultsAreProtectedAndSelectionsSurviveRecreation() {
        val application = compose.activity.application as RitelaApplication
        openDischargeJournal()
        assertEquals(
            listOf("mood", "discharge", "sex", "energy"),
            runBlocking { application.journal.layout.first().sections.map { it.id } }
        )
        compose.onNodeWithTag("journal-edit-discharge").performScrollTo().performClick()
        compose.onNodeWithTag("journal-remove-discharge-DRY").assertDoesNotExist()
        compose.onNodeWithText(
            compose.activity.getString(R.string.journal_add_tag)
        ).assertExists()
        compose.onNodeWithTag("discharge-UNUSUAL").assertDoesNotExist()
        compose.onNodeWithTag("journal-edit-discharge").performScrollTo().performClick()
        compose.onNodeWithTag("discharge-WATERY").performScrollTo().performClick()
        compose.onNodeWithTag("save-day").performClick()
        compose.waitUntil(10_000) {
            runBlocking {
                application.days.logs.first().firstOrNull()?.custom?.get("discharge") ==
                    setOf("WATERY")
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("save-day").fetchSemanticsNodes().isEmpty()
        }
        compose.activityRule.scenario.recreate()
        openDischargeJournal()
        compose.onNodeWithTag("discharge-WATERY").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("mood-HAPPY").performScrollTo().performClick()
        compose.onNodeWithTag("save-day").performClick()
        compose.waitUntil(10_000) {
            runBlocking {
                application.days.logs.first().single().mood ==
                    app.ritela.domain.Mood.HAPPY
            }
        }
        assertEquals(
            setOf("WATERY"),
            runBlocking {
                application.days.logs.first().single().custom["discharge"]
            }
        )
    }

    private fun openDischargeJournal() {
        // Room collection and prediction run outside Compose's idling resources.
        // Both initial launch and recreation must finish loading before tapping.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("log-day").fetchSemanticsNodes().singleOrNull()
                ?.config?.contains(SemanticsProperties.Disabled) == false
        }
        compose.onNodeWithTag("log-day")
            .performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("journal-edit-discharge").assertDoesNotExist()
        compose.onNodeWithTag("journal-customize").performClick()
        compose.onNodeWithTag("journal-edit-discharge").assertExists()
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-rRU-w320dp-h740dp")
    fun selectedFutureDaySheetWrapsContentInsteadOfFillingScreen() {
        val today = LocalDate.of(2026, 10, 8)
        val start = today.minusDays(8)
        val periods =
            listOf(Period(UUID(0, 1), start, start.plusDays(4), Instant.EPOCH, Instant.EPOCH))
        val state = PeriodUiState(
            loading = false,
            today = today,
            periods = periods,
            analysis = analyzeCycles(periods, today)
        )
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                RitelaTheme {
                    CalendarScreen(androidx.compose.foundation.layout.PaddingValues(), state, {
                    }, {}, {})
                }
            }
        }
        compose.onNodeWithTag("calendar-day-${today.plusDays(1)}").performClick()
        compose.onNodeWithTag("selected-day-status").assertTextEquals("Фертильный период")
        compose.onNodeWithTag("log-day").assertDoesNotExist()
        compose.onNodeWithTag("fertility-window-range").assertDoesNotExist()
        val frame = compose.onNodeWithTag("day-details-frame").fetchSemanticsNode().boundsInRoot
        val screenHeight =
            with(compose.activity.resources.displayMetrics) { heightPixels.toFloat() }
        assertTrue(frame.height < screenHeight * 0.7f)
        compose.onNodeWithTag("day-details-close").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h740dp")
    fun selectedDayKeepsHiddenJournalSectionsAndScrollsAtLargeText() {
        val today = LocalDate.of(2026, 10, 8)
        val date = today.minusDays(2)
        val log = app.ritela.domain.DayLog(
            date,
            mood = app.ritela.domain.Mood.HAPPY,
            sex = setOf(app.ritela.domain.Sex.CONDOM),
            note = "Saved note. ".repeat(60),
            custom = mapOf("archived" to setOf("saved-tag"))
        )
        val state = PeriodUiState(
            loading = false,
            today = today,
            dayLogs = listOf(log),
            journalLayout = app.ritela.domain.JournalLayout(
                sections = emptyList(),
                archivedSections = listOf(
                    app.ritela.domain.JournalSection(
                        "archived",
                        "Saved section",
                        tags = listOf(app.ritela.domain.JournalTag("saved-tag", "Saved tag"))
                    )
                )
            )
        )
        var opened: LocalDate? = null
        compose.activity.runOnUiThread {
            compose.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    RitelaTheme {
                        CalendarScreen(
                            androidx.compose.foundation.layout.PaddingValues(),
                            state,
                            {},
                            {},
                            {},
                            onLogDay = { opened = it }
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("calendar-day-$date").performScrollTo().performClick()
        compose.onNodeWithText("Day records").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mood: Happy").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Saved section: Saved tag").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(log.note).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("day-details-close").performScrollTo().assertIsDisplayed()
        val frame = compose.onNodeWithTag("day-details-frame").fetchSemanticsNode().boundsInRoot
        val close = compose.onNodeWithTag("day-details-close").fetchSemanticsNode().boundsInRoot
        assertTrue(close.bottom <= frame.bottom + 1f)
        compose.onNodeWithTag("selected-day-status").assertDoesNotExist()
        compose.onNodeWithTag("log-day").performScrollTo().performClick()
        assertEquals(date, opened)
    }

    private fun assertHomeGradientBackground() {
        val actual = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(0, 0)
        val expected = 0xFF523243.toInt()
        // Shader interpolation can round each RGB channel down by one.
        for (shift in listOf(0, 8, 16)) {
            assertTrue(
                kotlin.math.abs(((actual shr shift) and 255) - ((expected shr shift) and 255)) <= 1
            )
        }
    }

    private fun saveRendering(name: String, dialog: Boolean = false) {
        if (System.getProperty("ritela.skipScreenshots") == "true") return
        compose.waitForIdle()
        val bitmap = if (dialog) {
            // Robolectric PixelCopy can sample the Activity behind a separate dialog window.
            val decor = requireNotNull(
                ShadowDialog.getShownDialogs().last {
                    it.isShowing
                }.window
            ).decorView
            android.graphics.Bitmap.createBitmap(
                decor.width,
                decor.height,
                android.graphics.Bitmap.Config.ARGB_8888
            ).also {
                decor.draw(android.graphics.Canvas(it))
            }
        } else {
            compose.onRoot().captureToImage().asAndroidBitmap()
        }
        val directory = File(requireNotNull(System.getProperty("ritela.screenshotDir"))).apply {
            mkdirs()
        }
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
