package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.domain.ui.EInkPreferences
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.PageLayout
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.transition.PageTransitionEffect
import eu.kanade.tachiyomi.ui.reader.transition.PageTurnSensitivity
import eu.kanade.tachiyomi.ui.reader.viewer.dispatchDoubleTap
import koharia.connection.ConnectionPreferences
import koharia.connection.LibraryConnectionProfile
import koharia.connection.SharedAppPreferences
import koharia.domain.manga.model.toDomainManga
import koharia.importing.IncomingMediaSessionLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ComicSwipeTransitionDeviceTest {
    @Test
    fun leftToRightNoAnimation() = verify(ReadingMode.LEFT_TO_RIGHT, PageTransitionEffect.NONE)

    @Test
    fun rightToLeftNoAnimation() = verify(ReadingMode.RIGHT_TO_LEFT, PageTransitionEffect.NONE)

    @Test
    fun verticalNoAnimation() = verify(ReadingMode.VERTICAL, PageTransitionEffect.NONE)

    @Test
    fun curlStillUsesPageFlipAfterSwipe() = verify(ReadingMode.LEFT_TO_RIGHT, PageTransitionEffect.CURL)

    @Test
    fun fadeStillTransformsNativeDragging() = verify(ReadingMode.LEFT_TO_RIGHT, PageTransitionEffect.FADE)

    @Test
    fun retainsPinchAcrossPreloadedPagesLeftToRight() = verifyRetainedZoom(ReadingMode.LEFT_TO_RIGHT)

    @Test
    fun retainsPinchAcrossPreloadedPagesRightToLeft() = verifyRetainedZoom(ReadingMode.RIGHT_TO_LEFT)

    @Test
    fun zoomedSlideKeepsBothPagesAlignedLeftToRight() = verifySlideFrames(ReadingMode.LEFT_TO_RIGHT)

    @Test
    fun zoomedSlideKeepsBothPagesAlignedRightToLeft() = verifySlideFrames(ReadingMode.RIGHT_TO_LEFT)

    @Test
    fun zoomedSlideLandsAtConfiguredCenter() = verifySlideFrames(ReadingMode.LEFT_TO_RIGHT, centered = true)

    private fun verifySlideFrames(mode: ReadingMode, centered: Boolean = false) = withComic(
        mode,
        PageTransitionEffect.SLIDE,
        retainZoom = true,
        zoomStart = if (centered) 4 else 1,
    ) { scenario, viewer ->
        val pager = viewer.pager
        val direction = if (mode == ReadingMode.RIGHT_TO_LEFT) -1 else 1
        val initial = pager.currentItem
        val next = initial + direction
        await(scenario, "Preloaded next page") { imageAt(viewer, next)?.isImageLoaded == true }
        scenario.onActivity {
            it.readerPreferences.navigateToPan.set(false)
            pinch(checkNotNull(imageAt(viewer, initial)))
        }
        await(scenario, "Prepared viewport") {
            val image = checkNotNull(imageAt(viewer, next))
            !viewer.config.navigateToPan && kotlin.math.abs(image.scale / image.minScale - 1.25f) < 0.001f
        }
        val end = if (centered) 0.5f else 0f
        var from = initial
        for (start in listOf(1f, 0.5f, 0f, 1f)) {
            val to = if (from == initial) next else initial
            scenario.onActivity { positionVertically(checkNotNull(imageAt(viewer, from)), start) }
            await(scenario, "Outgoing viewport at $start") {
                val image = checkNotNull(imageAt(viewer, from))
                kotlin.math.abs(verticalPosition(image) - start) < 0.005f
            }
            val travel = mutableListOf<Int>()
            var aligned = true
            var zoomPreserved = true
            var synchronous = true
            val observer = object : ViewTreeObserver.OnDrawListener {
                override fun onDraw() {
                    pager.post {
                        val source = checkNotNull(imageAt(viewer, from))
                        val destination = checkNotNull(imageAt(viewer, to))
                        val sourcePage = source.parent as View
                        val targetPage = destination.parent as View
                        val sign = if (to > from) 1 else -1
                        val offset = sign * (pager.scrollX - sourcePage.x.toInt())
                        aligned = aligned && sign * (targetPage.x - sourcePage.x).toInt() == pager.width
                        zoomPreserved = zoomPreserved &&
                            kotlin.math.abs(source.scale / source.minScale - 1.25f) < 0.001f &&
                            kotlin.math.abs(destination.scale / destination.minScale - 1.25f) < 0.001f
                        if (offset in 1 until pager.width) {
                            val expected = start + (end - start) * offset / pager.width
                            synchronous = synchronous &&
                                kotlin.math.abs(verticalPosition(source) - expected) < 0.005f &&
                                kotlin.math.abs(verticalPosition(destination) - expected) < 0.005f
                        }
                        travel += offset
                    }
                }
            }
            scenario.onActivity {
                pager.viewTreeObserver.addOnDrawListener(observer)
                if (to == next) viewer.moveToNext() else viewer.moveToPrevious()
            }
            try {
                await(scenario, "Settled slide") { travel.lastOrNull() == pager.width }
                scenario.onActivity {
                    assertEquals(to, pager.currentItem)
                    assertTrue("The page edges must stay together", aligned)
                    assertTrue("Both pages must retain magnification", zoomPreserved)
                    assertTrue("Both viewports must track the visible page edge", synchronous)
                    assertEquals(end, verticalPosition(checkNotNull(imageAt(viewer, to))), 0.005f)
                    assertTrue(travel.any { it in 1 until pager.width })
                    assertTrue(travel.zipWithNext().all { (a, b) -> a <= b })
                    assertEquals(0f, (checkNotNull(imageAt(viewer, to)).parent as View).translationX, 0f)
                }
            } finally {
                scenario.onActivity { pager.viewTreeObserver.removeOnDrawListener(observer) }
            }
            from = to
        }
    }

    @Test
    fun canceledSwipeRetracesTheViewportToItsOriginalPosition() = withComic(
        ReadingMode.LEFT_TO_RIGHT,
        PageTransitionEffect.SLIDE,
        retainZoom = true,
    ) { scenario, viewer ->
        val pager = viewer.pager
        val initial = pager.currentItem
        val next = initial + 1
        await(scenario, "Preloaded next page") { imageAt(viewer, next)?.isImageLoaded == true }
        scenario.onActivity {
            val source = checkNotNull(imageAt(viewer, initial))
            pinch(source)
            source.setScaleAndCenter(source.scale, PointF(source.sWidth.toFloat(), source.sHeight.toFloat()))
        }
        await(scenario, "Bottom-right corner") {
            val source = checkNotNull(imageAt(viewer, initial))
            verticalPosition(source) > 0.995f
        }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, pager.height / 2f, 0)
            pager.dispatchTouchEvent(event)
            event.recycle()
        }
        var originalX = 0f
        var origin = 0
        val returning = mutableListOf<Int>()
        var smoothReturn = true
        val observer = object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                pager.post {
                    val offset = pager.scrollX - origin
                    val expected = 1f - offset.toFloat() / pager.width
                    val source = checkNotNull(imageAt(viewer, initial))
                    smoothReturn = smoothReturn && kotlin.math.abs(verticalPosition(source) - expected) < 0.005f
                    if (offset > 0) {
                        val target = checkNotNull(imageAt(viewer, next))
                        smoothReturn = smoothReturn && kotlin.math.abs(verticalPosition(target) - expected) < 0.005f
                    }
                    returning += offset
                }
            }
        }
        scenario.onActivity {
            originalX = checkNotNull(imageAt(viewer, initial)?.center).x
            origin = pager.scrollX
            send(MotionEvent.ACTION_DOWN, pager.width * 0.8f)
            for (step in 1..8) send(MotionEvent.ACTION_MOVE, pager.width * (0.8f - step * 0.05f))
        }
        try {
            await(scenario, "Both pages moving before selection") {
                val progress = (pager.scrollX - origin).toFloat() / pager.width
                progress > 0f && pager.currentItem == initial &&
                    kotlin.math.abs(
                        verticalPosition(checkNotNull(imageAt(viewer, initial))) - (1f - progress),
                    ) < 0.005f &&
                    kotlin.math.abs(verticalPosition(checkNotNull(imageAt(viewer, next))) - (1f - progress)) < 0.005f
            }
        } finally {
            scenario.onActivity {
                pager.viewTreeObserver.addOnDrawListener(observer)
                send(MotionEvent.ACTION_CANCEL, pager.width * 0.4f)
            }
        }
        await(scenario, "Canceled turn restored") {
            val source = checkNotNull(imageAt(viewer, initial))
            pager.currentItem == initial && returning.lastOrNull() == 0 && verticalPosition(source) > 0.995f
        }
        scenario.onActivity {
            pager.viewTreeObserver.removeOnDrawListener(observer)
            assertTrue("The canceled swipe must retrace the same path", smoothReturn)
            assertTrue(returning.zipWithNext().all { (a, b) -> a >= b })
            val source = checkNotNull(imageAt(viewer, initial))
            assertEquals(originalX, checkNotNull(source.center).x, 1f)
            assertEquals(1.25f, source.scale / source.minScale, 0.001f)
        }
    }

    @Test
    fun queuedReverseTurnStartsFromTheNewReadingPosition() = withComic(
        ReadingMode.LEFT_TO_RIGHT,
        PageTransitionEffect.SLIDE,
        retainZoom = true,
    ) { scenario, viewer ->
        val pager = viewer.pager
        val initial = pager.currentItem
        val next = initial + 1
        await(scenario, "Preloaded next page") { imageAt(viewer, next)?.isImageLoaded == true }
        scenario.onActivity {
            it.readerPreferences.navigateToPan.set(false)
            val source = checkNotNull(imageAt(viewer, initial))
            pinch(source)
            positionVertically(source, 1f)
        }
        await(scenario, "Bottom edge") {
            !viewer.config.navigateToPan && verticalPosition(checkNotNull(imageAt(viewer, initial))) > 0.995f
        }
        scenario.onActivity {
            viewer.moveToNext()
            assertEquals(next, pager.currentItem)
            viewer.moveToPrevious()
        }
        await(scenario, "Reverse turn complete") {
            val source = checkNotNull(imageAt(viewer, initial))
            pager.currentItem == initial && pager.scrollX == (source.parent as View).left &&
                kotlin.math.abs(verticalPosition(source)) < 0.005f
        }
        awaitZoom(scenario, viewer, initial, 1.25f)
    }

    @Test
    fun switchingToEInkFinishesZoomedSlideAndPreservesPreference() = withComic(
        ReadingMode.LEFT_TO_RIGHT,
        PageTransitionEffect.SLIDE,
        retainZoom = true,
    ) { scenario, viewer ->
        val pager = viewer.pager
        val initial = pager.currentItem
        val eInk = Injekt.get<EInkPreferences>()
        await(scenario, "Preloaded destination") { imageAt(viewer, initial + 1) != null }
        scenario.onActivity {
            it.readerPreferences.navigateToPan.set(false)
            val source = checkNotNull(imageAt(viewer, initial))
            pinch(source)
            positionVertically(source, 1f)
        }
        await(scenario, "Page turn enabled") {
            !viewer.config.navigateToPan && verticalPosition(checkNotNull(imageAt(viewer, initial))) > 0.995f
        }
        scenario.onActivity {
            viewer.moveToNext()
            eInk.enabled.set(true)
        }
        await(scenario, "Immediate E-Ink position") {
            val image = imageAt(viewer, initial + 1) ?: return@await false
            val target = image.parent as View
            viewer.config.pageTransitionEffect == PageTransitionEffect.NONE && target.x == pager.scrollX.toFloat() &&
                kotlin.math.abs(verticalPosition(image)) < 0.005f
        }
        awaitZoom(scenario, viewer, initial + 1, 1.25f)
        scenario.onActivity {
            assertEquals(PageTransitionEffect.SLIDE.value, it.readerPreferences.pagerPageTransitionEffect.get())
            eInk.enabled.set(false)
        }
        await(scenario, "Slide restored") { viewer.config.pageTransitionEffect == PageTransitionEffect.SLIDE }
    }

    @Test
    fun disablingRetentionRestoresUnselectedViewport() = withComic(
        ReadingMode.LEFT_TO_RIGHT,
        PageTransitionEffect.SLIDE,
        retainZoom = true,
    ) { scenario, viewer ->
        val initial = viewer.pager.currentItem
        val next = initial + 1
        await(scenario, "Preloaded next page") { imageAt(viewer, next)?.isImageLoaded == true }
        scenario.onActivity { pinch(checkNotNull(imageAt(viewer, initial))) }
        await(scenario, "Prepared viewport") {
            val image = checkNotNull(imageAt(viewer, next))
            kotlin.math.abs(image.scale / image.minScale - 1.25f) < 0.001f
        }
        scenario.onActivity { it.readerPreferences.retainZoomBetweenPages.set(false) }
        await(scenario, "Zoom retention disabled") { !viewer.config.zoomRetentionEnabled }
        scenario.onActivity {
            val slot = (viewer.pager.adapter as PagerViewerAdapter).slots[next] as PagerSlot.Pages
            viewer.moveToPage(slot.first)
        }
        awaitZoom(scenario, viewer, next, 1f)
        scenario.onActivity { viewer.moveToPrevious() }
        awaitZoom(scenario, viewer, initial, 1.25f)
    }

    @Test
    fun disabledRetentionKeepsIndividualPageZoom() = withComic(
        ReadingMode.LEFT_TO_RIGHT,
        PageTransitionEffect.SLIDE,
    ) { scenario, viewer ->
        val initial = viewer.pager.currentItem
        scenario.onActivity {
            pinch(checkNotNull(imageAt(viewer, initial)))
            viewer.moveToNext()
        }
        awaitZoom(scenario, viewer, initial + 1, 1f)
        scenario.onActivity { viewer.moveToPrevious() }
        awaitZoom(scenario, viewer, initial, 1.25f)
    }

    @Test
    fun widePageAutoZoomDoesNotOverrideManualMagnification() = withComic(
        ReadingMode.LEFT_TO_RIGHT,
        PageTransitionEffect.NONE,
        retainZoom = true,
    ) { scenario, viewer ->
        val initial = viewer.pager.currentItem
        scenario.onActivity {
            pinch(checkNotNull(imageAt(viewer, initial)))
            viewer.moveToPage(checkNotNull(it.viewModel.state.value.currentChapter?.pages)[3])
        }
        awaitZoom(scenario, viewer, initial + 2, 1.25f)
        // The reader schedules landscape zoom after 500 ms and animates it for another 500 ms.
        SystemClock.sleep(1200)
        scenario.onActivity {
            val wide = checkNotNull(imageAt(viewer, initial + 2))
            assertTrue(wide.sWidth > wide.sHeight)
            assertEquals(1.25f, wide.scale / wide.minScale, 0.001f)
        }
    }

    @Test
    fun preloadedPageIsZoomedOnFirstDragFrameBeforeSelection() = verifyFirstDragFrame(loadDuringDrag = false)

    @Test
    fun pageLoadedDuringDragStartsAtTheCurrentViewport() = verifyFirstDragFrame(loadDuringDrag = true)

    private fun verifyFirstDragFrame(loadDuringDrag: Boolean) = withComic(
        ReadingMode.LEFT_TO_RIGHT,
        PageTransitionEffect.SLIDE,
        retainZoom = true,
    ) { scenario, viewer ->
        val pager = viewer.pager
        val initial = pager.currentItem
        await(scenario, "Preloaded destination") { imageAt(viewer, initial + 1) != null }
        var firstFrameZoom: Float? = null
        var firstFramePosition: Float? = null
        scenario.onActivity {
            val source = checkNotNull(imageAt(viewer, initial))
            pinch(source)
            positionVertically(source, 1f)
        }
        await(scenario, "Outgoing bottom edge") {
            verticalPosition(checkNotNull(imageAt(viewer, initial))) > 0.995f
        }
        scenario.onActivity {
            val destination = checkNotNull(imageAt(viewer, initial + 1))
            if (loadDuringDrag) destination.recycle()
            assertTrue(pager.beginFakeDrag())
            pager.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
                override fun onDraw() {
                    // Sample after the image has applied its pending scale during this frame.
                    pager.post {
                        pager.viewTreeObserver.removeOnDrawListener(this)
                        if (firstFrameZoom == null) {
                            firstFrameZoom = destination.scale / destination.minScale
                            firstFramePosition = verticalPosition(destination)
                        }
                    }
                }
            })
            pager.fakeDragBy(-pager.width / 4f)
            if (loadDuringDrag) {
                destination.setImage(ImageSource.bitmap(Bitmap.createBitmap(900, 1800, Bitmap.Config.ARGB_8888)))
            }
        }
        try {
            await(scenario, "First drag frame") { firstFrameZoom != null }
            scenario.onActivity {
                assertEquals(initial, pager.currentItem)
                assertEquals(1.25f, checkNotNull(firstFrameZoom), 0.001f)
                assertEquals(0.75f, checkNotNull(firstFramePosition), 0.005f)
            }
        } finally {
            scenario.onActivity { pager.endFakeDrag() }
        }
    }

    private fun verifyRetainedZoom(mode: ReadingMode) = withComic(
        mode,
        PageTransitionEffect.SLIDE,
        retainZoom = true,
    ) { scenario, viewer ->
        val rtl = mode == ReadingMode.RIGHT_TO_LEFT
        val initial = viewer.pager.currentItem
        val next = initial + if (rtl) -1 else 1
        await(scenario, "Preloaded destination") { imageAt(viewer, next) != null }
        scenario.onActivity {
            pinch(checkNotNull(imageAt(viewer, initial)))
            viewer.moveToNext()
        }
        await(scenario, "Pan to the reading edge") {
            val image = checkNotNull(imageAt(viewer, initial))
            val bounds = checkNotNull(image.viewToSourceCoord(if (rtl) 0f else image.width.toFloat(), 0f))
            if (rtl) bounds.x < 1f else bounds.x > image.sWidth - 1f
        }
        scenario.onActivity {
            assertEquals(initial, viewer.pager.currentItem)
            swipe(viewer.pager, mode)
        }
        // Selection happens at release, before the vertical viewport reaches its anchor.
        await(scenario, "Swipe settled") {
            val holder = imageAt(viewer, next)?.parent as? View ?: return@await false
            viewer.pager.scrollX == holder.left && holder.translationX == 0f
        }
        awaitZoom(scenario, viewer, next, 1.25f)
        scenario.onActivity {
            val image = checkNotNull(imageAt(viewer, next))
            val start = checkNotNull(image.viewToSourceCoord(if (rtl) image.width.toFloat() else 0f, 0f))
            // A tall page can still be narrower than the viewport at 1.25x. The reader
            // centers it horizontally in that case, leaving equal margins on both sides.
            val margin = ((image.width / image.scale - image.sWidth) / 2f).coerceAtLeast(0f)
            assertEquals(if (rtl) image.sWidth + margin else -margin, start.x, 1f)
            assertEquals(0f, start.y, 1f)
            val slot = (viewer.pager.adapter as PagerViewerAdapter).slots[initial] as PagerSlot.Pages
            viewer.moveToPage(slot.first)
        }
        awaitZoom(scenario, viewer, initial, 1.25f)
        scenario.onActivity {
            val image = checkNotNull(imageAt(viewer, initial))
            val start = checkNotNull(image.viewToSourceCoord(if (rtl) image.width.toFloat() else 0f, 0f))
            assertEquals(if (rtl) image.sWidth.toFloat() else 0f, start.x, 1f)
            dispatchDoubleTap(image)
        }
        awaitZoom(scenario, viewer, initial, 2f)
        scenario.onActivity { dispatchDoubleTap(checkNotNull(imageAt(viewer, initial))) }
        awaitZoom(scenario, viewer, initial, 1f)
        scenario.onActivity { viewer.moveToNext() }
        awaitZoom(scenario, viewer, next, 1f)
    }

    @Test
    fun retainsZoomAcrossIssuesAndClearsItWhenDisabled() = withComic(
        ReadingMode.LEFT_TO_RIGHT,
        PageTransitionEffect.NONE,
        eInk = true,
        retainZoom = true,
    ) { scenario, viewer ->
        val initial = viewer.pager.currentItem
        scenario.onActivity {
            pinch(checkNotNull(imageAt(viewer, initial)))
        }
        awaitZoom(scenario, viewer, initial, 1.25f)
        scenario.onActivity { viewer.moveToPage(checkNotNull(it.viewModel.state.value.currentChapter?.pages).last()) }
        awaitZoom(scenario, viewer, initial + 3, 1.25f)
        scenario.onActivity {
            viewer.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PAGE_DOWN))
        }
        await(scenario, "Chapter transition with preloaded next issue") {
            val adapter = viewer.pager.adapter as PagerViewerAdapter
            adapter.currentSlot() is PagerSlot.Transition &&
                adapter.slots.getOrNull(viewer.pager.currentItem + 1) is PagerSlot.Pages
        }
        scenario.onActivity { viewer.moveToNext() }
        await(scenario, "Next issue") {
            val slot = (viewer.pager.adapter as PagerViewerAdapter).currentSlot() as? PagerSlot.Pages
            slot?.first?.chapter?.chapter?.chapter_number == 2f
        }
        val target = viewer.pager.currentItem
        awaitZoom(scenario, viewer, target, 1.25f)
        scenario.onActivity { it.readerPreferences.retainZoomBetweenPages.set(false) }
        await(scenario, "Zoom retention disabled") { !viewer.config.zoomRetentionEnabled }
        scenario.onActivity { it.readerPreferences.retainZoomBetweenPages.set(true) }
        await(scenario, "Zoom retention enabled") { viewer.config.zoomRetentionEnabled }
        scenario.onActivity {
            viewer.moveToPage(checkNotNull(it.viewModel.state.value.currentChapter?.pages).last())
        }
        awaitZoom(scenario, viewer, target + 4, 1f)
    }

    private fun verticalPosition(image: SubsamplingScaleImageView): Float {
        val travel = image.sHeight * image.scale - image.height
        val top = checkNotNull(image.viewToSourceCoord(0f, 0f)).y * image.scale
        return top / travel
    }

    private fun positionVertically(image: SubsamplingScaleImageView, position: Float) {
        val visibleHeight = image.height / image.scale
        val center = visibleHeight / 2f + (image.sHeight - visibleHeight) * position
        image.setScaleAndCenter(image.scale, PointF(checkNotNull(image.center).x, center))
    }

    private fun imageAt(viewer: PagerViewer, position: Int): SubsamplingScaleImageView? {
        val slot = (viewer.pager.adapter as PagerViewerAdapter).slots.getOrNull(position)
        return viewer.pager.children.filterIsInstance<PagerPageHolder>().firstOrNull { it.slot == slot }
            ?.children?.filterIsInstance<SubsamplingScaleImageView>()?.firstOrNull { it.isReady }
    }

    private fun awaitZoom(
        scenario: ActivityScenario<ReaderActivity>,
        viewer: PagerViewer,
        position: Int,
        ratio: Float,
    ) {
        await(scenario, "Page $position at ${ratio}x") {
            val image = imageAt(viewer, position) ?: return@await false
            viewer.pager.currentItem == position && kotlin.math.abs(image.scale / image.minScale - ratio) < 0.001f
        }
    }

    private fun pinch(image: SubsamplingScaleImageView) {
        val down = SystemClock.uptimeMillis()
        val properties = Array(2) { index ->
            MotionEvent.PointerProperties().apply {
                id = index
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val actions = listOf(
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_UP or (1 shl 8),
            MotionEvent.ACTION_UP,
        )
        actions.forEachIndexed { index, action ->
            val distance = image.width * if (index < 2) 0.2f else 0.25f
            val points = Array(2) { pointer ->
                MotionEvent.PointerCoords().apply {
                    x = image.width / 2f + if (pointer == 0) -distance else distance
                    y = image.height / 2f
                    pressure = 1f
                }
            }
            val event = MotionEvent.obtain(
                down, down + index * 30L, action, if (index == 0 || index == 4) 1 else 2,
                properties, points, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            image.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    @Test
    fun commonSensitivityControlsShortComicSwipes() {
        for (mode in listOf(ReadingMode.LEFT_TO_RIGHT, ReadingMode.RIGHT_TO_LEFT, ReadingMode.VERTICAL)) {
            verify(mode, PageTransitionEffect.NONE, checkSensitivity = true)
            verify(mode, PageTransitionEffect.SLIDE, checkSensitivity = true)
        }
        verify(ReadingMode.LEFT_TO_RIGHT, PageTransitionEffect.CURL, checkSensitivity = true)
        verify(ReadingMode.LEFT_TO_RIGHT, PageTransitionEffect.NONE, checkSensitivity = true, eInk = true)
    }

    private fun verify(
        mode: ReadingMode,
        effect: PageTransitionEffect,
        checkSensitivity: Boolean = false,
        eInk: Boolean = false,
    ) = withComic(mode, effect, eInk) { scenario, viewer ->
        val states = mutableListOf<Int>()
        var initialItem = 0
        val delta = if (mode == ReadingMode.RIGHT_TO_LEFT) -1 else 1
        if (checkSensitivity) {
            scenario.onActivity {
                initialItem = viewer.pager.currentItem
                it.readerPreferences.pageTurnSensitivity.set(PageTurnSensitivity.LOWEST)
                swipe(viewer.pager, mode, distance = 0.1f, duration = 400)
            }
            SystemClock.sleep(500)
            scenario.onActivity {
                assertEquals(initialItem, viewer.pager.currentItem)
                it.readerPreferences.pageTurnSensitivity.set(PageTurnSensitivity.HIGHEST)
            }
        }
        scenario.onActivity {
            assertEquals(effect, viewer.config.pageTransitionEffect)
            initialItem = viewer.pager.currentItem
            viewer.pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
                override fun onPageScrollStateChanged(state: Int) {
                    states += state
                }
            })
            swipe(
                viewer.pager,
                mode,
                distance = if (checkSensitivity) 0.1f else 0.6f,
                duration = if (checkSensitivity) 400 else 240,
                beforeRelease = {
                    if (effect == PageTransitionEffect.NONE || effect == PageTransitionEffect.CURL) {
                        assertEquals(initialItem, viewer.pager.currentItem)
                        assertFalse(states.contains(ViewPager.SCROLL_STATE_DRAGGING))
                    } else {
                        assertTrue(states.contains(ViewPager.SCROLL_STATE_DRAGGING))
                    }
                },
            )
            if (effect == PageTransitionEffect.CURL) {
                val controller = PagerViewer::class.java.getDeclaredField("pageFlipController")
                    .apply { isAccessible = true }.get(viewer) as ComicPageFlipController
                assertTrue(controller.isRunning)
            }
        }
        await(scenario, "One comic page turn") { viewer.pager.currentItem == initialItem + delta }
        SystemClock.sleep(500)
        scenario.onActivity {
            assertEquals(initialItem + delta, viewer.pager.currentItem)
            if (effect == PageTransitionEffect.NONE) {
                assertFalse(states.contains(ViewPager.SCROLL_STATE_SETTLING))
            }
        }
    }

    private fun withComic(
        mode: ReadingMode,
        effect: PageTransitionEffect,
        eInk: Boolean = false,
        retainZoom: Boolean = false,
        zoomStart: Int = 1,
        test: (ActivityScenario<ReaderActivity>, PagerViewer) -> Unit,
    ): Unit = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.koharia.dev.devicefixture", context.packageName)
        val connections = Injekt.get<ConnectionPreferences>()
        val profiles = connections.getProfiles()
        val active = connections.activeConnectionId.get()
        val sourceId = connections.allocateConnectionId()
        val preferences = Injekt.get<SharedAppPreferences>().readerPreferences()
        val restores = mutableListOf<() -> Unit>()
        fun <T> override(preference: Preference<T>, value: T) {
            val wasSet = preference.isSet()
            val previous = preference.get()
            restores += { if (wasSet) preference.set(previous) else preference.delete() }
            preference.set(value)
        }
        val repository = Injekt.get<MangaRepository>()
        val sessionId = UUID.randomUUID().toString()
        val root = IncomingMediaSessionLocator.cacheRoot(context)
        val directory = File(root, sessionId).apply { mkdirs() }
        var mangaId: Long? = null
        try {
            connections.setProfiles(profiles + LibraryConnectionProfile(sourceId, "local-folder", "Swipe fixture"))
            val sourceDeadline = SystemClock.uptimeMillis() + 5_000
            while (Injekt.get<SourceManager>().get(sourceId) == null && SystemClock.uptimeMillis() < sourceDeadline) {
                SystemClock.sleep(25)
            }
            check(Injekt.get<SourceManager>().get(sourceId) != null)
            override(preferences.persistReaderSettingsChanges, false)
            override(preferences.pageLayout, PageLayout.SINGLE_PAGE.value)
            override(preferences.dualPageSplitPaged, false)
            override(preferences.retainZoomBetweenPages, retainZoom)
            override(preferences.alwaysShowChapterTransition, true)
            override(preferences.zoomStart, zoomStart)
            override(preferences.navigateToPan, retainZoom && !eInk)
            override(preferences.pagerPageTransitionEffect, effect.value)
            override(preferences.swipePageTurns, true)
            override(preferences.pageTurnSensitivity, PageTurnSensitivity.NORMAL)
            override(preferences.imageScaleType, SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE)
            override(preferences.landscapeZoom, retainZoom)
            override(preferences.cropBorders, false)
            override(Injekt.get<EInkPreferences>().enabled, eInk)
            val comic = File(directory, "swipe-fixture.cbz")
            ZipOutputStream(comic.outputStream()).use { zip ->
                repeat(5) { index ->
                    val bitmap = when {
                        retainZoom && index == 2 -> Bitmap.createBitmap(900, 1800, Bitmap.Config.ARGB_8888)
                        retainZoom && index == 3 -> Bitmap.createBitmap(1200, 600, Bitmap.Config.ARGB_8888)
                        else -> Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888)
                    }
                    bitmap.eraseColor(if (index % 2 == 0) Color.WHITE else Color.LTGRAY)
                    try {
                        zip.putNextEntry(ZipEntry("$index.png"))
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                        zip.closeEntry()
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
            val manga = repository.insertNetworkManga(
                listOf(
                    SManga.create().apply {
                        url = IncomingMediaSessionLocator.seriesUrl(sourceId, sessionId)
                        title = "Swipe fixture $sessionId"
                        initialized = true
                    }.toDomainManga(sourceId).copy(
                        viewerFlags = (mode.flagValue or ReaderOrientation.LOCKED_PORTRAIT.flagValue).toLong(),
                    ),
                ),
            ).single()
            mangaId = manga.id
            val issues = if (retainZoom) listOf(comic, comic.copyTo(File(directory, "next.cbz"))) else listOf(comic)
            val chapter = Injekt.get<ChapterRepository>().addAll(
                issues.mapIndexed { index, file ->
                    Chapter.create().copy(
                        mangaId = manga.id,
                        url = IncomingMediaSessionLocator.chapterUrl(sourceId, sessionId, file.name),
                        name = "Swipe fixture ${index + 1}",
                        chapterNumber = index + 1.0,
                    )
                },
            ).first()
            ActivityScenario.launch<ReaderActivity>(
                ReaderActivity.newIntent(context, manga.id, chapter.id, sourceId, pageIndex = 1),
            ).use { scenario ->
                lateinit var viewer: PagerViewer
                await(scenario, "Comic page ready") { activity ->
                    viewer = activity.viewModel.state.value.viewer as? PagerViewer ?: return@await false
                    val adapter = viewer.pager.adapter as PagerViewerAdapter
                    val slot = adapter.slots.getOrNull(viewer.pager.currentItem) as? PagerSlot.Pages
                        ?: return@await false
                    viewer.pager.children.filterIsInstance<PagerPageHolder>()
                        .firstOrNull { it.slot == slot }?.isTransitionTargetReady() == true
                }
                test(scenario, viewer)
            }
        } finally {
            mangaId?.let { repository.deleteMangaById(it) }
            restores.asReversed().forEach { it() }
            connections.setProfiles(profiles)
            connections.activeConnectionId.set(active)
            check(directory.canonicalFile.parentFile == root.canonicalFile)
            directory.deleteRecursively()
        }
    }

    private fun await(
        scenario: ActivityScenario<ReaderActivity>,
        name: String,
        check: (ReaderActivity) -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { ready = check(it) }
            if (ready) return
            SystemClock.sleep(25)
        }
        error("Timed out: $name")
    }

    private fun swipe(
        pager: View,
        mode: ReadingMode,
        distance: Float = 0.6f,
        duration: Long = 240,
        beforeRelease: () -> Unit = {},
    ) {
        val now = SystemClock.uptimeMillis()
        for (step in 0..12) {
            val fraction = if (mode == ReadingMode.RIGHT_TO_LEFT) {
                0.2f + step * distance / 12f
            } else {
                0.8f - step * distance / 12f
            }
            val action = when (step) {
                0 -> MotionEvent.ACTION_DOWN
                12 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(
                now,
                now + step * duration / 12L,
                action,
                pager.width * if (mode == ReadingMode.VERTICAL) 0.5f else fraction,
                pager.height * if (mode == ReadingMode.VERTICAL) fraction else 0.5f,
                0,
            )
            try {
                pager.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
            if (step == 11) beforeRelease()
        }
    }
}
