package eu.kanade.tachiyomi.ui.reader.viewer.pager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PagerZoomPolicyTest {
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
