package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.graphics.PointF
import com.davemorrissey.labs.subscaleview.ImageViewState
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView

/** A single turn, including the drag before the pager commits its selection. */
internal class ZoomSlide private constructor(
    private val from: PagerPageHolder,
    val to: PagerPageHolder,
    private val source: Viewport,
    private val multiplier: Float,
) {
    private class Viewport(val image: SubsamplingScaleImageView, val state: ImageViewState) {
        private val range = PagerZoomPolicy.VerticalRange(image.sHeight, image.height, state.scale)
        private val anchor = state.center
        val position = range.position(anchor.y)
        private var lastCenter: Float? = null

        fun moveTo(position: Float) {
            val center = range.center(position)
            if (lastCenter == center) return
            image.setScaleAndCenter(state.scale, PointF(anchor.x, center))
            lastCenter = center
        }
    }

    // A loading page can become ready on any frame. Keep the original source position
    // and use the native slide if there was no static image at the start of the turn.
    private val easeSlide = to.staticImage != null
    private var destination: Viewport? = null
    private var settleStart: Int? = null
    private var finishImmediately = false

    fun settle(start: Int) {
        settleStart = start
    }

    fun update(scroll: Int, animate: Boolean) {
        val start = settleStart
        if (!animate) finishImmediately = true
        // The native pager owns the selection and idle callback. When motion is disabled,
        // hold the selected page in place until the native scroller finishes.
        val offset = when {
            finishImmediately -> (scroll - if (start == null) from.left else to.left).toFloat()
            start != null && easeSlide -> PagerZoomPolicy.slideOffset(start, to.left, scroll)
            else -> 0f
        }
        from.translationX = offset
        to.translationX = offset

        // Use the displayed edge, including any drag before release and the easing correction.
        val distance = to.left - from.left
        if (distance == 0) return
        val progress = ((scroll - from.left - offset) / distance).coerceIn(0f, 1f)
        val target = destination ?: captureDestination() ?: return
        val position = source.position + (target.position - source.position) * progress
        if (source.position != target.position) source.moveTo(position)
        target.moveTo(position)
    }

    private fun captureDestination(): Viewport? {
        val image = to.staticImage ?: return null
        val state = to.retainedViewport(multiplier) ?: return null
        return Viewport(image, state).also { destination = it }
    }

    fun clear() {
        from.translationX = 0f
        to.translationX = 0f
        val target = destination ?: return
        if (settleStart == null && source.position != target.position) source.moveTo(source.position)
        target.moveTo(target.position)
    }

    companion object {
        fun create(from: PagerPageHolder, to: PagerPageHolder, multiplier: Float): ZoomSlide? {
            val source = from.staticImage ?: return null
            val start = source.state ?: return null
            if (!source.isReady || source.height == 0 || start.scale <= 0f) return null
            return ZoomSlide(from, to, Viewport(source, start), multiplier)
        }
    }
}
