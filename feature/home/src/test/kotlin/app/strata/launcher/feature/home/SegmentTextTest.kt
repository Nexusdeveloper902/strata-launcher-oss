package app.strata.launcher.feature.home

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** T-THEME-58: the segmented clock shows only digit-and-separator times; locale text falls back to the plain clock. */
class SegmentTextTest {
    @Test
    fun tTheme58_digitsAndSeparatorsOnly() {
        assertThat(segmentText(ClockText("21", "05", null, null, full = "21:05", time = "21:05"))).isEqualTo("21:05")
        assertThat(segmentText(ClockText("9", "05", "07", "PM", full = "9:05:07 PM", time = "9:05:07")))
            .isEqualTo("9:05:07")
        // Finnish writes 21.05: still only digits and a separator.
        assertThat(segmentText(ClockText("21", "05", null, null, full = "21.05", time = "21.05"))).isEqualTo("21:05")
        // Arabic-Indic digits are digits.
        assertThat(segmentText(ClockText("٢١", "٠٥", null, null, full = "٢١:٠٥", time = "٢١:٠٥"))).isEqualTo("٢١:٠٥")
    }

    @Test
    fun tTheme58_localeLiteralsFallBack() {
        assertThat(
            segmentText(ClockText("21", "05", null, null, separator = " h ", full = "21 h 05", time = "21 h 05")),
        ).isNull()
        assertThat(segmentText(ClockText("21", "05", null, null, full = "21:05 ч.", time = "21:05 ч."))).isNull()
    }
}
