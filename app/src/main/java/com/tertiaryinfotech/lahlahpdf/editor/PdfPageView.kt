package com.tertiaryinfotech.lahlahpdf.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.tertiaryinfotech.lahlahpdf.model.*
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The document: a vertical strip of pages with scrolling and zooming, the annotations on top, and touch
 * editing. One finger edits while a drawing or markup tool is on; two fingers always scroll and zoom.
 */
@SuppressLint("ViewConstructor")
class PdfPageView(context: Context, private val session: EditorSession) : View(context) {
    private val dp = resources.displayMetrics.density
    private val gap = 10 * dp
    private val margin = 8 * dp

    // Layout at zoom 1. Screen position = content × zoom − scroll.
    private var content: EditorSession.Content? = null
    private var scale = 1f // pixels per PDF point
    private var tops = FloatArray(0)
    private var contentHeight = 0f
    private var zoom = 1f
    private var scrollPx = 0f
    private var scrollPy = 0f

    // ---------- Page images ----------

    private val executor = Executors.newSingleThreadExecutor()
    private var renderer: Pair<File, PdfRenderer>? = null // used on the executor only
    private val pages = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pending = HashSet<String>()

    /** A sharp image of the visible part of a page while zoomed in, positioned in points on that page. */
    private class Tile(val key: String, val rect: RectF, val bitmap: Bitmap)
    private var tiles: List<Tile> = emptyList()
    private var closed = false

    private fun key(c: EditorSession.Content, index: Int) = "${c.render.name}/${c.pages[index].id}"

    private fun render(file: File, index: Int, width: Int, height: Int, matrix: Matrix?): Bitmap? = runCatching {
        if (renderer?.first != file) {
            renderer?.second?.close()
            renderer = file to PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
        }
        renderer!!.second.openPage(index).use { p ->
            Bitmap.createBitmap(max(1, width), max(1, height), Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
                val m = matrix ?: Matrix().apply { setScale(width.toFloat() / p.width, height.toFloat() / p.height) }
                p.render(it, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }.getOrNull()

    private fun requestPage(c: EditorSession.Content, index: Int) {
        val key = key(c, index)
        if (closed || key in pending) return
        pending += key
        val info = c.pages[index]
        val w = min(info.displayWidth * scale, 2000f)
        val h = min(w * info.displayHeight / info.displayWidth, 3000f)
        executor.execute {
            val bitmap = render(c.render, index, w.toInt(), h.toInt(), null)
            post { pending -= key; if (bitmap != null) { pages.put(key, bitmap); invalidate() } }
        }
    }

    private val sharpen = Runnable {
        val c = content ?: return@Runnable
        if (zoom < 1.05f) { tiles = emptyList(); return@Runnable }
        val z = scale * zoom
        val wanted = visible().map { i ->
            val left = pageLeft(i); val top = pageTop(i)
            val r = RectF(max(0f, -left), max(0f, -top), min(c.pages[i].displayWidth * z, width - left), min(c.pages[i].displayHeight * z, height - top))
            Triple(i, r, key(c, i))
        }.filter { it.second.width() > 1 && it.second.height() > 1 }
        executor.execute {
            val new = wanted.mapNotNull { (i, r, key) ->
                val m = Matrix().apply { setScale(z, z); postTranslate(-r.left, -r.top) }
                render(c.render, i, r.width().toInt(), r.height().toInt(), m)?.let { Tile(key, RectF(r.left / z, r.top / z, r.right / z, r.bottom / z), it) }
            }
            post { tiles = new; invalidate() }
        }
    }

    private fun moved() {
        removeCallbacks(sharpen)
        postDelayed(sharpen, 140)
        content?.let { c ->
            val y = (scrollPy + height * 0.4f) / zoom
            val index = tops.indexOfLast { it <= y }.coerceIn(0, max(0, c.pages.size - 1))
            if (session.currentPage != index) session.currentPage = index
            contentDescription = "Page ${index + 1} of ${c.pages.size}"
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        closed = true
        removeCallbacks(sharpen)
        executor.execute { renderer?.second?.close(); renderer = null }
        executor.shutdown()
    }

    // ---------- Layout ----------

    /** Called whenever the session's state changed. */
    fun update() {
        val c = session.content
        if (c != content) {
            val relayout = c?.pages != content?.pages || content == null
            content = c
            if (relayout) layoutPages()
        }
        session.scrollRequest?.let { (page, box) -> post { scrollToPage(page, box) }; session.scrollRequest = null }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val at = if (oldw > 0 && contentHeight > 0) scrollPy / (contentHeight * zoom) else 0f
        layoutPages()
        scrollPy = at * contentHeight * zoom
        pages.evictAll()
        clamp(); moved()
    }

    private fun layoutPages() {
        val c = content ?: return
        if (width == 0 || c.pages.isEmpty()) return
        // A page fills a phone's width; on a tablet it stays a comfortable reading size.
        scale = (min(width.toFloat(), 900 * dp) - 2 * margin) / c.pages.maxOf { it.displayWidth }
        var y = gap
        tops = FloatArray(c.pages.size) { i -> y.also { y += c.pages[i].displayHeight * scale + gap } }
        contentHeight = y
        clamp(); moved()
    }

    private fun clamp() {
        val extra = width * (zoom - 1)
        scrollPx = scrollPx.coerceIn(0f, max(0f, extra))
        scrollPy = scrollPy.coerceIn(0f, max(0f, contentHeight * zoom - height))
    }

    private fun pageLeft(i: Int) = (width - content!!.pages[i].displayWidth * scale) / 2 * zoom - scrollPx
    private fun pageTop(i: Int) = tops[i] * zoom - scrollPy
    private fun visible() = tops.indices.filter { i -> pageTop(i) < height && pageTop(i) + content!!.pages[i].displayHeight * scale * zoom > 0 }

    private fun toScreen(i: Int, p: Pt): Pt = content!!.pages[i].toDisplay(p).let { Pt(pageLeft(i) + it.x * scale * zoom, pageTop(i) + it.y * scale * zoom) }
    private fun toPage(i: Int, x: Float, y: Float): Pt = content!!.pages[i].fromDisplay(Pt((x - pageLeft(i)) / (scale * zoom), (y - pageTop(i)) / (scale * zoom)))

    private fun pageAt(x: Float, y: Float): Int? = visible().firstOrNull { i ->
        val p = content!!.pages[i]
        x >= pageLeft(i) && x <= pageLeft(i) + p.displayWidth * scale * zoom && y >= pageTop(i) && y <= pageTop(i) + p.displayHeight * scale * zoom
    }

    private fun screenRect(i: Int, b: Box): RectF {
        val a = toScreen(i, Pt(b.x, b.y)); val z = toScreen(i, Pt(b.right, b.top))
        return RectF(min(a.x, z.x), min(a.y, z.y), max(a.x, z.x), max(a.y, z.y))
    }

    private fun scrollToPage(i: Int, box: Box?) {
        if (i !in tops.indices || content == null) return
        scroller.forceFinished(true)
        scrollPy = tops[i] * zoom - gap
        clamp()
        box?.let { val r = screenRect(i, it); scrollPy += r.centerY() - height * 0.35f; scrollPx += r.centerX() - width / 2f }
        clamp(); moved()
    }

    private fun zoomTo(z: Float, fx: Float, fy: Float) {
        val new = z.coerceIn(1f, 6f)
        scrollPx = (scrollPx + fx) * new / zoom - fx
        scrollPy = (scrollPy + fy) * new / zoom - fy
        zoom = new
        clamp(); moved()
    }

    // ---------- Drawing ----------

    private val shadow = Paint().apply { color = Color.argb(28, 0, 0, 0) }
    private val white = Paint().apply { color = Color.WHITE }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ember = EditorSession.EMBER.argb()
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = ember; strokeWidth = 1.5f * dp; pathEffect = DashPathEffect(floatArrayOf(5 * dp, 3 * dp), 0f)
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = ember; strokeWidth = 2.5f * dp }

    override fun onDraw(canvas: Canvas) {
        val c = content ?: return
        if (tops.size != c.pages.size) return
        val shown = visible()
        for (i in shown) {
            val info = c.pages[i]
            val z = scale * zoom
            val r = RectF(pageLeft(i), pageTop(i), pageLeft(i) + info.displayWidth * z, pageTop(i) + info.displayHeight * z)
            canvas.drawRect(r.left - dp, r.top, r.right + dp, r.bottom + 2 * dp, shadow)
            canvas.drawRect(r, white)
            val key = key(c, i)
            pages.get(key)?.let { canvas.drawBitmap(it, null, r, bitmapPaint) } ?: requestPage(c, i)
            canvas.save()
            canvas.clipRect(r)
            canvas.translate(r.left, r.top)
            canvas.scale(z, z)
            tiles.forEach { if (it.key == key) canvas.drawBitmap(it.bitmap, null, it.rect, bitmapPaint) }
            canvas.concat(AnnPainter.displayMatrix(info))
            c.anns.forEach { if (it.page == info.id) AnnPainter.draw(canvas, it) }
            session.hits.forEachIndexed { n, hit -> if (hit.pageIndex == i) AnnPainter.highlight(canvas, hit.quads, if (n == session.hitIndex) EditorSession.EMBER else HIGHLIGHT, 0.5f) }
            session.selection?.let { if (it.page == info.id) AnnPainter.highlight(canvas, it.quads, SELECTION, 0.35f) }
            (drag as? Drag.Ink)?.let { if (it.page == i) AnnPainter.draw(canvas, InkAnn("", info.id, session.inkColor, listOf(it.points), session.lineWidth)) }
            (drag as? Drag.Rect)?.let { if (it.page == i) AnnPainter.draw(canvas, RectAnn("", info.id, session.inkColor, Box.corners(it.start, it.end), session.lineWidth)) }
            canvas.restore()
        }
        // Read the text of the pages on screen, so selecting works straight away.
        if (session.tool == Tool.Select || session.tool is Tool.Markup) shown.forEach { session.text(it) }

        session.selected?.let { a ->
            val i = c.pages.indexOfFirst { it.id == a.page }
            if (i !in shown) return@let
            val r = screenRect(i, a.box).apply { inset(-4 * dp, -4 * dp) }
            canvas.drawRect(r, outline)
            if (a.resizable) { canvas.drawCircle(r.right, r.bottom, 8 * dp, white); canvas.drawCircle(r.right, r.bottom, 8 * dp, ring) }
        }
    }

    // ---------- Touch ----------

    private sealed interface Drag {
        data class Scroll(var x: Float, var y: Float) : Drag
        data class Pinch(var x: Float, var y: Float, var span: Float) : Drag
        data class Move(val before: Ann, val page: Int, val start: Pt) : Drag
        data class Resize(val before: Ann, val page: Int, val startX: Float, val startY: Float) : Drag
        class Ink(val page: Int, val points: MutableList<Pt>) : Drag
        class Rect(val page: Int, val start: Pt, var end: Pt) : Drag
        class Mark(val page: Int, val from: Int?, val word: IntRange?) : Drag
    }

    private var drag: Drag? = null
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var beyondSlop = false
    private var longPressed = false
    private var lastTap = 0L
    private val longPress = Runnable { startSelection() }

    private fun selectedPage() = session.selected?.let { a -> content?.pages?.indexOfFirst { it.id == a.page } }?.takeIf { it >= 0 }

    private fun annotationAt(i: Int, p: Pt): Ann? {
        val id = content!!.pages[i].id
        return session.anns.lastOrNull { it.page == id && it.box.contains(p, 10 * dp / (scale * zoom)) }
    }

    private fun begin(x: Float, y: Float): Drag {
        val scroll = Drag.Scroll(x, y)
        if (session.readOnly) return scroll
        if (session.tool.drags) {
            val i = pageAt(x, y) ?: return scroll
            val p = toPage(i, x, y)
            return when (session.tool) {
                Tool.Draw -> Drag.Ink(i, mutableListOf(p))
                Tool.Rectangle -> Drag.Rect(i, p, p)
                else -> Drag.Mark(i, session.text(i)?.nearest(p), null)
            }
        }
        val a = session.selected ?: return scroll
        val i = selectedPage() ?: return scroll
        val r = screenRect(i, a.box).apply { inset(-4 * dp, -4 * dp) }
        if (a.resizable && hypot(x - r.right, y - r.bottom) < 26 * dp) return Drag.Resize(a, i, x, y)
        if (a.movable && r.apply { inset(-8 * dp, -8 * dp) }.contains(x, y)) return Drag.Move(a, i, toPage(i, x, y))
        return scroll
    }

    private fun startSelection() {
        if (session.tool != Tool.Select || drag !is Drag.Scroll) return
        val i = pageAt(downX, downY) ?: return
        val t = session.text(i) ?: return
        val word = t.nearest(toPage(i, downX, downY))?.let(t::wordAt) ?: return
        // Only when the finger is on (or right next to) the word.
        val area = Box.of(t.quads(word).flatten()) ?: return
        if (!area.contains(toPage(i, downX, downY), 12 * dp / (scale * zoom))) return
        longPressed = true
        session.selectedId = null
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        session.select(i, word)
        drag = Drag.Mark(i, null, word)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (content == null || tops.isEmpty()) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                scroller.forceFinished(true)
                velocity?.recycle()
                velocity = VelocityTracker.obtain().apply { addMovement(e) }
                downX = e.x; downY = e.y; beyondSlop = false; longPressed = false
                drag = begin(e.x, e.y)
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelDrag()
                beyondSlop = true
                drag = pinch(e)
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                if (!beyondSlop && hypot(e.x - downX, e.y - downY) > slop) { beyondSlop = true; removeCallbacks(longPress) }
                move(e)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val rest = if (e.actionIndex == 0) 1 else 0
                drag = Drag.Scroll(e.getX(rest), e.getY(rest))
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                end(e)
                velocity?.recycle(); velocity = null
            }
            MotionEvent.ACTION_CANCEL -> cancelDrag()
        }
        return true
    }

    private fun pinch(e: MotionEvent) = Drag.Pinch((e.getX(0) + e.getX(1)) / 2, (e.getY(0) + e.getY(1)) / 2, hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)))

    private fun move(e: MotionEvent) {
        when (val d = drag) {
            is Drag.Scroll -> if (beyondSlop) {
                scrollPx += d.x - e.x; scrollPy += d.y - e.y
                d.x = e.x; d.y = e.y
                clamp(); moved()
            } else Unit
            is Drag.Pinch -> if (e.pointerCount > 1) {
                val n = pinch(e)
                scrollPx += d.x - n.x; scrollPy += d.y - n.y
                if (d.span > 0) zoomTo(zoom * n.span / d.span, n.x, n.y)
                drag = n
            }
            is Drag.Move -> if (beyondSlop) toPage(d.page, e.x, e.y).let { session.preview(d.before.moved(it.x - d.start.x, it.y - d.start.y)) }
            is Drag.Resize -> if (beyondSlop) {
                val info = content!!.pages[d.page]
                val b = d.before.box
                val z = scale * zoom
                val quarter = info.rotation % 180 != 0
                val w = (if (quarter) b.h else b.w).coerceAtLeast(1f)
                val h = (if (quarter) b.w else b.h).coerceAtLeast(1f)
                val kx = max(12f, w + (e.x - d.startX) / z) / w
                val ky = if (d.before is InkAnn) kx else max(12f, h + (e.y - d.startY) / z) / h
                session.preview(d.before.scaled(screenTopLeft(b, info.rotation), if (quarter) ky else kx, if (quarter) kx else ky))
            }
            is Drag.Ink -> { for (n in 0 until e.historySize) d.points += toPage(d.page, e.getHistoricalX(n), e.getHistoricalY(n)); d.points += toPage(d.page, e.x, e.y); invalidate() }
            is Drag.Rect -> { d.end = toPage(d.page, e.x, e.y); invalidate() }
            is Drag.Mark -> if (beyondSlop) {
                val at = session.text(d.page)?.nearest(toPage(d.page, e.x, e.y)) ?: return
                val from = d.word ?: (d.from ?: return).let { it..it }
                session.select(d.page, min(from.first, at)..max(from.last, at))
            }
            null -> Unit
        }
    }

    private fun end(e: MotionEvent) {
        val d = drag
        drag = null
        if (!beyondSlop && !longPressed && d !is Drag.Ink) { tap(e.x, e.y); return }
        when (d) {
            is Drag.Scroll -> velocity?.let { v ->
                v.computeCurrentVelocity(1000, ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat())
                scroller.fling(scrollPx.toInt(), scrollPy.toInt(), -v.xVelocity.toInt(), -v.yVelocity.toInt(), 0, max(0f, width * (zoom - 1)).toInt(), 0, max(0f, contentHeight * zoom - height).toInt())
                postInvalidateOnAnimation()
            }
            is Drag.Move -> session.finishDrag(d.before)
            is Drag.Resize -> session.finishDrag(d.before)
            is Drag.Ink -> session.add(InkAnn(newId(), content!!.pages[d.page].id, session.inkColor, listOf(smooth(thin(d.points, 0.8f))), session.lineWidth))
            is Drag.Rect -> Box.corners(d.start, d.end).let { if (it.w > 3 && it.h > 3) session.add(RectAnn(newId(), content!!.pages[d.page].id, session.inkColor, it, session.lineWidth)) }
            is Drag.Mark -> (session.tool as? Tool.Markup)?.let { session.markup(it.kind) }
            else -> Unit
        }
        invalidate()
    }

    private fun cancelDrag() {
        removeCallbacks(longPress)
        when (val d = drag) {
            is Drag.Move -> session.preview(d.before)
            is Drag.Resize -> session.preview(d.before)
            is Drag.Mark -> session.selection = null
            else -> Unit
        }
        drag = null
        invalidate()
    }

    private fun tap(x: Float, y: Float) {
        performClick()
        val i = pageAt(x, y)
        val p = i?.let { toPage(it, x, y) }
        val info = i?.let { content!!.pages[it] }
        when (val tool = session.tool) {
            Tool.Select -> {
                val hit = if (i != null && !session.readOnly) annotationAt(i, p!!) else null
                val again = hit != null && hit.id == session.selectedId
                val now = System.currentTimeMillis()
                if (again && (hit is TextAnn || hit is NoteAnn)) session.textRequest = TextRequest.Edit(hit!!)
                else if (hit == null && session.selectedId == null && session.selection == null && now - lastTap < ViewConfiguration.getDoubleTapTimeout()) {
                    zoomTo(if (zoom > 1.2f) 1f else 2.5f, x, y)
                }
                lastTap = now
                session.selection = null
                session.selectedId = hit?.id
            }
            Tool.Text -> if (info != null) session.textRequest = TextRequest.AddText(info, p!!)
            Tool.Note -> if (info != null) session.textRequest = TextRequest.AddNote(info, p!!)
            is Tool.Sign -> if (info != null) session.place(tool.signature, info, p!!)
            else -> Unit
        }
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollPx = scroller.currX.toFloat(); scrollPy = scroller.currY.toFloat()
            clamp(); moved()
            postInvalidateOnAnimation()
        }
    }

    private companion object { val SELECTION = Rgb(0.25f, 0.45f, 0.95f) }
}
