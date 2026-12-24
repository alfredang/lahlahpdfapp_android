package com.tertiaryinfotech.lahlahpdf.model

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// The document model. Coordinates are PDF user space of the page as stored (y grows up, before the
// page's /Rotate), the same space as an annotation's /Rect. Same rules as the Mac and Windows apps,
// so files move between them.

data class Pt(val x: Float, val y: Float) {
    operator fun plus(o: Pt) = Pt(x + o.x, y + o.y)
    operator fun minus(o: Pt) = Pt(x - o.x, y - o.y)
    operator fun times(k: Float) = Pt(x * k, y * k)
}

/** An axis-aligned box in page space; (x, y) is the bottom-left corner. */
data class Box(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right get() = x + w
    val top get() = y + h
    val center get() = Pt(x + w / 2, y + h / 2)

    fun inset(d: Float) = Box(x + d, y + d, max(0f, w - 2 * d), max(0f, h - 2 * d))
    fun contains(p: Pt, slack: Float = 0f) = p.x >= x - slack && p.x <= right + slack && p.y >= y - slack && p.y <= top + slack

    companion object {
        fun of(points: Iterable<Pt>): Box? {
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            var any = false
            for (p in points) {
                any = true
                x0 = min(x0, p.x); x1 = max(x1, p.x); y0 = min(y0, p.y); y1 = max(y1, p.y)
            }
            return if (any) Box(x0, y0, x1 - x0, y1 - y0) else null
        }

        fun corners(a: Pt, b: Pt) = Box(min(a.x, b.x), min(a.y, b.y), abs(a.x - b.x), abs(a.y - b.y))
    }
}

fun norm(degrees: Int): Int = (((degrees / 90f).roundToInt() * 90) % 360 + 360) % 360

/** A page: a stable id (kept while pages are reordered), its crop box and its clockwise rotation. */
data class PageInfo(val id: String, val view: Box, val rotation: Int) {
    val displayWidth get() = if (rotation % 180 == 0) view.w else view.h
    val displayHeight get() = if (rotation % 180 == 0) view.h else view.w

    /** Page space to the page as shown: points, y down, origin at the top left. */
    fun toDisplay(p: Pt): Pt {
        val x = p.x - view.x
        val y = p.y - view.y
        return when (rotation) {
            90 -> Pt(y, x)
            180 -> Pt(view.w - x, y)
            270 -> Pt(view.h - y, view.w - x)
            else -> Pt(x, view.h - y)
        }
    }

    fun fromDisplay(p: Pt): Pt {
        val local = when (rotation) {
            90 -> Pt(p.y, p.x)
            180 -> Pt(view.w - p.x, p.y)
            270 -> Pt(view.w - p.y, view.h - p.x)
            else -> Pt(p.x, view.h - p.y)
        }
        return Pt(local.x + view.x, local.y + view.y)
    }

    /** toDisplay as [a, b, c, d, e, f]: x' = a·x + c·y + e, y' = b·x + d·y + f. */
    fun displayMatrix(): FloatArray {
        val o = toDisplay(Pt(0f, 0f))
        val i = toDisplay(Pt(1f, 0f)) - o
        val j = toDisplay(Pt(0f, 1f)) - o
        return floatArrayOf(i.x, i.y, j.x, j.y, o.x, o.y)
    }
}

data class Rgb(val r: Float, val g: Float, val b: Float) {
    fun argb(alpha: Float = 1f): Int {
        fun c(v: Float) = (v.coerceIn(0f, 1f) * 255).roundToInt()
        return (c(alpha) shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }
}

const val SIGNATURE_MARKER = "LahLah PDF Signature"
const val WHITEOUT_MARKER = "LahLah PDF Whiteout"
const val CREATOR = "LahLah PDF"
val SIGNATURE_INK = Rgb(0.04f, 0.1f, 0.33f)
val HIGHLIGHT = Rgb(1f, 0.86f, 0.1f)
const val HIGHLIGHT_OPACITY = 0.55f
val NOTE_YELLOW = Rgb(1f, 0.84f, 0.2f)
val WHITE = Rgb(1f, 1f, 1f)
val BLACK = Rgb(0f, 0f, 0f)
const val NOTE_SIZE = 22f
const val TEXT_PAD_X = 6f
const val TEXT_PAD_Y = 4f
const val LINE_HEIGHT = 1.2f // × font size
const val BASELINE = 0.856f // first baseline below the top of a line box, × font size (Helvetica)

private var counter = 0L
@Synchronized
fun newId(prefix: String = "a"): String = prefix + System.currentTimeMillis().toString(36) + (counter++).toString(36)

enum class MarkupKind { HIGHLIGHT, UNDERLINE, STRIKEOUT }

sealed interface Ann {
    val id: String
    val page: String
    val color: Rgb

    /** The annotation's /Rect: what it covers on the page. */
    val box: Box
}

/** Freehand drawing or a placed signature (/Ink). */
data class InkAnn(
    override val id: String, override val page: String, override val color: Rgb,
    val paths: List<List<Pt>>, val width: Float, val opacity: Float = 1f, val signature: Boolean = false,
) : Ann {
    override val box: Box by lazy { (Box.of(paths.asSequence().flatten().asIterable()) ?: Box(0f, 0f, 0f, 0f)).let { Box(it.x - width / 2 - 1, it.y - width / 2 - 1, it.w + width + 2, it.h + width + 2) } }
}

/** Text markup. Each quad is upper-left, upper-right, lower-left, lower-right (the /QuadPoints order). */
data class MarkupAnn(
    override val id: String, override val page: String, override val color: Rgb,
    val kind: MarkupKind, val quads: List<List<Pt>>, val opacity: Float = 1f,
) : Ann {
    override val box: Box by lazy { Box.of(quads.flatten()) ?: Box(0f, 0f, 0f, 0f) }
}

/** A text box (/FreeText). It reads upright on a page shown rotated clockwise by [rotation]. */
data class TextAnn(
    override val id: String, override val page: String, override val color: Rgb,
    override val box: Box, val text: String, val size: Float, val rotation: Int,
) : Ann

/** A sticky note (/Text). */
data class NoteAnn(
    override val id: String, override val page: String, override val color: Rgb, override val box: Box, val text: String,
) : Ann

/** A rectangle (/Square). A whiteout is a white-filled box with no border. */
data class RectAnn(
    override val id: String, override val page: String, override val color: Rgb,
    override val box: Box, val width: Float, val fill: Rgb? = null, val whiteout: Boolean = false,
) : Ann

val Ann.movable get() = this !is MarkupAnn
val Ann.resizable get() = this is InkAnn || this is RectAnn

fun Ann.moved(dx: Float, dy: Float): Ann {
    val d = Pt(dx, dy)
    fun Box.shift() = copy(x = x + dx, y = y + dy)
    return when (this) {
        is InkAnn -> copy(paths = paths.map { s -> s.map { it + d } })
        is MarkupAnn -> copy(quads = quads.map { q -> q.map { it + d } })
        is TextAnn -> copy(box = box.shift())
        is NoteAnn -> copy(box = box.shift())
        is RectAnn -> copy(box = box.shift())
    }
}

/** Scales about the page-space point [anchor]. */
fun Ann.scaled(anchor: Pt, kx: Float, ky: Float): Ann {
    fun sc(p: Pt) = Pt(anchor.x + (p.x - anchor.x) * kx, anchor.y + (p.y - anchor.y) * ky)
    return when (this) {
        is InkAnn -> copy(paths = paths.map { it.map(::sc) }, width = if (signature) width * sqrt(kx * ky) else width)
        is RectAnn -> copy(box = Box.corners(sc(Pt(box.x, box.y)), sc(Pt(box.right, box.top))))
        else -> this
    }
}

/** Drops points closer than [min] to the previous kept point (keeps the last point). */
fun thin(points: List<Pt>, min: Float): List<Pt> {
    if (points.isEmpty()) return points
    val out = mutableListOf(points.first())
    for (p in points.drop(1)) if (hypot(p.x - out.last().x, p.y - out.last().y) >= min) out += p
    if (out.size > 1 && out.last() != points.last()) out += points.last()
    return out
}

/** Quadratic midpoint smoothing, sampled into a dense polyline: /InkList stores points only. */
fun smooth(pts: List<Pt>, samples: Int = 5): List<Pt> {
    if (pts.size <= 2) return pts
    val out = mutableListOf(pts[0])
    var start = pts[0]
    for (i in 1 until pts.size - 1) {
        val c = pts[i]
        val end = Pt((pts[i].x + pts[i + 1].x) / 2, (pts[i].y + pts[i + 1].y) / 2)
        for (s in 1..samples) {
            val t = s.toFloat() / samples
            val u = 1 - t
            out += Pt(u * u * start.x + 2 * u * t * c.x + t * t * end.x, u * u * start.y + 2 * u * t * c.y + t * t * end.y)
        }
        start = end
    }
    out += pts.last()
    return out
}

/** Rotates p counter-clockwise (y up) about the origin. */
fun rotateCcw(p: Pt, degrees: Int): Pt = when (norm(degrees)) {
    90 -> Pt(-p.y, p.x)
    180 -> Pt(-p.x, -p.y)
    270 -> Pt(p.y, -p.x)
    else -> p
}

fun textLines(text: String): List<String> = text.ifEmpty { " " }.replace("\r\n", "\n").replace('\r', '\n').split("\n")

/** Page-space box for an upright w × h text box whose top-left corner, as seen on screen, is [anchor]. */
fun textBounds(w: Float, h: Float, anchor: Pt, rotation: Int): Box = when (norm(rotation)) {
    90 -> Box(anchor.x, anchor.y, h, w)
    180 -> Box(anchor.x - w, anchor.y, w, h)
    270 -> Box(anchor.x - h, anchor.y - w, h, w)
    else -> Box(anchor.x, anchor.y - h, w, h)
}

/** The page-space corner of [b] that shows top-left on screen. */
fun screenTopLeft(b: Box, rotation: Int): Pt = when (norm(rotation)) {
    90 -> Pt(b.x, b.y)
    180 -> Pt(b.right, b.y)
    270 -> Pt(b.right, b.top)
    else -> Pt(b.x, b.top)
}
