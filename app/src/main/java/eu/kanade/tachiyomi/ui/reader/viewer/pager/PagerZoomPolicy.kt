package eu.kanade.tachiyomi.ui.reader.viewer.pager

internal object PagerZoomPolicy {
    fun multiplier(scale: Float, fit: Float): Float? {
        if (!scale.isFinite() || !fit.isFinite() || fit <= 0f) return null
        val ratio = scale / fit
        return if (ratio <= 1.001f) 1f else ratio
    }
}
