package app.strata.launcher.home

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.strata.launcher.core.theme.model.ClockStyle
import app.strata.launcher.core.theme.model.HourFormat
import app.strata.launcher.feature.home.HomeTestTags
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * T-THEME-62 (FR-THEME-38): `clock.topSpacePercent` moves the whole clock block down by that share of the home column,
 * stays centred, and never collides: at font 2.0 on a short screen with the maximum (25 %) the space shrinks so the
 * clock, the date, the favourites and the pill do not overlap. Board and numeric styles, a sample preset.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeaderTopSpaceTest(
    private val style: ClockStyle,
) {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val screen = ClockScreen(compose)

    @Before
    fun fixTime() = screen.fixTime()

    @After
    fun restoreTime() = screen.restoreTime()

    private fun bounds(view: android.view.View): Map<String, Rect> =
        screen
            .nodes(view)
            .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.TestTag)?.let { it to n.boundsInRoot } }
            .toMap()

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun tTheme62_moveDownByThePercent() {
        val activity =
            screen.start("graphite", rtl = false) {
                it.copy(style = style, hourFormat = HourFormat.H24, topSpacePercent = PERCENT)
            }
        val view = activity.window.decorView
        val clock = bounds(view).getValue(HomeTestTags.CLOCK)
        val density = activity.resources.displayMetrics.density
        // Without the option the clock starts at the header's 24 dp top padding; the option adds 12 % of the column.
        val expected = HEADER_TOP_DP * density + view.height * PERCENT / 100f
        assertWithMessage("$style: clock top ${clock.top / density} dp, expected ${expected / density} dp")
            .that(abs(clock.top - expected) / density)
            .isAtMost(2f)
        screen.assertCentred(activity, "$style with topSpacePercent $PERCENT")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h568dp-xxxhdpi")
    fun tTheme62_noCollisionAtFont2OnAShortScreen() {
        RuntimeEnvironment.setFontScale(2f)
        val activity =
            screen.start("graphite", rtl = false) {
                it.copy(style = style, hourFormat = HourFormat.H24, sizeSp = 96, topSpacePercent = 25)
            }
        val b = bounds(activity.window.decorView)
        val date = b.getValue(HomeTestTags.DATE)
        val favourites = b.getValue(HomeTestTags.FAVORITES)
        assertWithMessage(
            "$style: clock over the date",
        ).that(b.getValue(HomeTestTags.CLOCK).bottom).isAtMost(date.top + 1f)
        assertWithMessage("$style: date over the favourites").that(date.bottom).isAtMost(favourites.top + 1f)
        b[HomeTestTags.PILL]?.let { pill ->
            assertWithMessage("$style: favourites over the pill").that(favourites.bottom).isAtMost(pill.top + 1f)
        }
        // The extra space is capped at half of what the header leaves below it.
        val density = activity.resources.displayMetrics.density
        val clock = b.getValue(HomeTestTags.CLOCK)
        val extra = clock.top - HEADER_TOP_DP * density
        val header = date.bottom - clock.top + HEADER_TOP_DP * density
        val cap = (activity.window.decorView.height - header) / 2f
        assertWithMessage("$style: extra space $extra px over the cap $cap px").that(extra).isAtMost(cap + 1f)
    }

    companion object {
        private const val PERCENT = 12
        private const val HEADER_TOP_DP = 24f

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun parameters(): List<Array<Any>> =
            listOf(ClockStyle.COUNTDOWN_BOARD, ClockStyle.NUMERIC).map { arrayOf<Any>(it) }
    }
}
