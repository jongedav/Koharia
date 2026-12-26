package eu.kanade.tachiyomi.ui.reader.viewer.pager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PagerZoomPolicyTest {
    @Test
    fun `the same vertical position maps to each page's own travel`() {
        val tall = PagerZoomPolicy.VerticalRange(1600, 800, 1f)
        val shorter = PagerZoomPolicy.VerticalRange(2400, 800, 0.5f)
        assertEquals(1f, tall.position(1200f))
        assertEquals(0.75f, tall.position(1000f))
        assertEquals(0f, tall.position(0f))
        assertEquals(1000f, tall.center(0.75f))
        assertEquals(1400f, shorter.center(0.75f))
        assertEquals(800f, shorter.center(0f))
        assertEquals(1600f, shorter.center(1f))
    }

    @Test
    fun `an image that fits vertically stays centered during the entire turn`() {
        val range = PagerZoomPolicy.VerticalRange(600, 800, 1f)
        assertEquals(0.5f, range.position(300f))
        assertEquals(300f, range.center(0f))
        assertEquals(300f, range.center(1f))
    }

    @Test
    fun `slide eases from the current drag offset to the target in either direction`() {
        for (direction in listOf(-1, 1)) {
            val start = 480
            val end = start + direction * 720
            var previous = 0f
            for (step in 0..720) {
                val scroll = start + direction * step
                val travel = step - direction * PagerZoomPolicy.slideOffset(start, end, scroll)
                assertTrue(travel in previous..720f)
                if (step == 0) assertEquals(0f, travel)
                if (step == 360) assertTrue(travel < 180f)
                previous = travel
            }
            assertEquals(720f, previous)
        }
    }

    @Test
    fun `magnification is relative to each page fit`() {
        assertEquals(1.25f, PagerZoomPolicy.multiplier(0.625f, 0.5f))
        assertEquals(1.25f, PagerZoomPolicy.multiplier(2.5f, 2f))
    }

    @Test
    fun `returning to fit resets zoom and ignores rounding error`() {
        assertEquals(1f, PagerZoomPolicy.multiplier(0.50001f, 0.5f))
        assertEquals(1f, PagerZoomPolicy.multiplier(0.5f, 0.5f))
    }

    @Test
    fun `unmeasured images have no usable magnification`() {
        assertNull(PagerZoomPolicy.multiplier(0f, 0f))
        assertNull(PagerZoomPolicy.multiplier(Float.NaN, 1f))
    }
}
