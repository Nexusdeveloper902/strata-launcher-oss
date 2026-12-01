package app.strata.launcher.home

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.strata.launcher.a11y.ContrastTest
import app.strata.launcher.a11y.KeyboardFixture
import app.strata.launcher.a11y.clippedTexts
import app.strata.launcher.core.theme.model.ClockStyle
import app.strata.launcher.core.theme.model.HourFormat
import app.strata.launcher.core.theme.resolve.ResolvedTheme
import app.strata.launcher.core.theme.store.ThemePair
import app.strata.launcher.core.theme.store.ThemeState
import app.strata.launcher.feature.home.HomeTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import java.util.TimeZone

/**
 * T-THEME-59 (large text, NFR-A11Y-02): the `countdownBoard` clock on a sample preset, German, font 2.0 and the
 * largest display size, with a long date (`EEEEdMMMM`, "MITTWOCH, 25. NOVEMBER"). No text is clipped or ellipsized
 * (the status line wraps), and TalkBack reads the date in its original case.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "de-w320dp-h693dp-xxxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardClockLargeTextTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private var zone: TimeZone? = null

    @Before
    fun setUp() {
        RuntimeEnvironment.setFontScale(2f)
        zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun tearDown() {
        zone?.let { TimeZone.setDefault(it) }
    }

    @Test
    fun tTheme59_boardStatusLineAtFont2() {
        fun board(t: ResolvedTheme) =
            t.copy(
                clock =
                    t.clock.copy(
                        style = ClockStyle.COUNTDOWN_BOARD,
                        hourFormat = HourFormat.H24,
                        sizeSp = 64,
                        dateVisible = true,
                        dateSkeleton = "EEEEdMMMM",
                    ),
            )
        val base = ContrastTest.presetState("graphite")
        val state = ThemeState(themes = ThemePair(board(base.themes.light), board(base.themes.dark)), loaded = true)
        KeyboardFixture
            .graph(theme = state)
            .apply { timeTicks.fixedNowMillis = WEDNESDAY_MILLIS }
            .install()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Robolectric.buildActivity(HomeActivity::class.java, KeyboardFixture.homeIntent(context)).setup()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()

        assertWithMessage("clipped text at font 2.0").that(compose.clippedTexts()).isEmpty()
        val date = compose.onNodeWithTag(HomeTestTags.DATE).fetchSemanticsNode().config
        val spoken = date.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("").orEmpty()
        val shown = date.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
        assertThat(spoken).isEqualTo("Mittwoch, 25. November")
        assertThat(shown).isEqualTo(spoken.uppercase(Locale.GERMAN))
    }

    private companion object {
        /** 2026-11-25 21:47 UTC, a Wednesday. */
        const val WEDNESDAY_MILLIS = 1_795_643_220_000L
    }
}
