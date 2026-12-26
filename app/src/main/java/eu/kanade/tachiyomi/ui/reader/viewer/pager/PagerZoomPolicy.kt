package eu.kanade.tachiyomi.ui.reader.viewer.pager

import kotlin.math.pow
import kotlin.math.roundToInt

internal object PagerZoomPolicy {
    // Work in source coordinates. Each page has its own travel even at the same relative zoom.
    class VerticalRange(imageHeight: Int, viewportHeight: Int, scale: Float) {
        private val travel = (imageHeight - viewportHeight / scale).coerceAtLeast(0f)
        private val top = (imageHeight - travel) / 2f

        fun position(center: Float): Float = if (travel == 0f) {
            0.5f
        } else {
            ((center - top) / travel).coerceIn(0f, 1f)
        }

        fun center(position: Float): Float = top + position * travel
    }

    // DirectionalViewPager settles with a quintic ease-out. Limit the initial acceleration
    // without extending its duration or introducing a second animation clock.
    fun slideOffset(start: Int, end: Int, scroll: Int): Float {
        val distance = end - start
        if (distance == 0) return 0f
        val progress = ((scroll - start).toFloat() / distance).coerceIn(0f, 1f)
        val eased = progress * (1f - (1f - progress).pow(0.6f))
        return (scroll - start - (distance * eased).roundToInt()).toFloat()
    }

    fun multiplier(scale: Float, fit: Float): Float? {
        if (!scale.isFinite() || !fit.isFinite() || fit <= 0f) return null
        val ratio = scale / fit
        return if (ratio <= 1.001f) 1f else ratio
    }
}
