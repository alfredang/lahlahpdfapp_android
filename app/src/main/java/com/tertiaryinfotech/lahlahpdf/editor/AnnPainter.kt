package com.tertiaryinfotech.lahlahpdf.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tertiaryinfotech.lahlahpdf.model.*
import com.tertiaryinfotech.lahlahpdf.pdf.PdfFiles
import com.tertiaryinfotech.lahlahpdf.pdf.TextMetrics
import java.io.File

/** Draws annotations on a canvas whose units are page space (y up), the same way they are saved. */
object AnnPainter {
    /** Page space to the page as shown, as an Android matrix. */
    fun displayMatrix(page: PageInfo): Matrix = page.displayMatrix().let { m ->
        Matrix().apply { setValues(floatArrayOf(m[0], m[2], m[4], m[1], m[3], m[5], 0f, 0f, 1f)) }
    }

    fun path(points: List<Pt>, close: Boolean = false) = Path().apply {
        points.firstOrNull()?.let { moveTo(it.x, it.y); if (points.size == 1) lineTo(it.x + 0.01f, it.y) }
        points.drop(1).forEach { lineTo(it.x, it.y) }
        if (close) close()
    }

    private fun stroke(color: Rgb, width: Float, opacity: Float = 1f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; this.color = color.argb(opacity)
    }

    private fun fill(color: Rgb) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color.argb() }

    fun highlight(canvas: Canvas, quads: List<List<Pt>>, color: Rgb, opacity: Float) {
        // Multiply with the opacity folded into the colour, so the text under it stays dark.
        fun mix(v: Float) = 1 - opacity * (1 - v)
        val paint = fill(Rgb(mix(color.r), mix(color.g), mix(color.b))).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY) }
        quads.forEach { q -> canvas.drawPath(path(listOf(q[0], q[1], q[3], q[2]), close = true), paint) }
    }

    fun draw(canvas: Canvas, a: Ann) {
        when (a) {
            is InkAnn -> stroke(a.color, a.width, a.opacity).let { p -> a.paths.forEach { canvas.drawPath(path(it), p) } }
            is MarkupAnn -> if (a.kind == MarkupKind.HIGHLIGHT) highlight(canvas, a.quads, a.color, a.opacity) else a.quads.forEach { q ->
                val (t, from, to) = PdfFiles.markupLine(a.kind, q)
                canvas.drawLine(from.x, from.y, to.x, to.y, stroke(a.color, t, a.opacity).apply { strokeCap = Paint.Cap.BUTT })
            }
            is RectAnn -> {
                val r = a.box.inset(a.width / 2)
                a.fill?.let { canvas.drawRect(r.x, r.y, r.right, r.top, fill(it)) }
                if (a.width > 0) canvas.drawRect(r.x, r.y, r.right, r.top, stroke(a.color, a.width).apply { strokeJoin = Paint.Join.MITER })
            }
            is NoteAnn -> {
                canvas.save()
                canvas.translate(a.box.x, a.box.y)
                val s = NOTE_SIZE
                val dark = Rgb(0.35f, 0.3f, 0.15f)
                val sheet = path(listOf(Pt(1.5f, 1.5f), Pt(s - 7, 1.5f), Pt(s - 1.5f, 7f), Pt(s - 1.5f, s - 1.5f), Pt(1.5f, s - 1.5f)), close = true)
                canvas.drawPath(sheet, fill(a.color))
                canvas.drawPath(sheet, stroke(dark, 1f))
                canvas.drawPath(path(listOf(Pt(s - 7, 1.5f), Pt(s - 7, 7f), Pt(s - 1.5f, 7f))), stroke(dark, 1f))
                for ((y, x) in listOf(s - 6 to s - 5, s - 10 to s - 5, s - 14 to s - 9)) canvas.drawLine(5f, y, x, y, stroke(dark, 0.8f))
                canvas.restore()
            }
            is TextAnn -> {
                canvas.save()
                val corner = screenTopLeft(a.box, a.rotation)
                canvas.translate(corner.x, corner.y)
                canvas.rotate(a.rotation.toFloat())
                canvas.scale(1f, -1f) // now y down, from the box's top-left corner as read
                val upright = if (a.rotation % 180 == 0) Pt(a.box.w, a.box.h) else Pt(a.box.h, a.box.w)
                canvas.clipRect(0f, 0f, upright.x, upright.y)
                textLines(a.text).forEachIndexed { i, line ->
                    canvas.drawText(line, TEXT_PAD_X, TEXT_PAD_Y + (i * LINE_HEIGHT + BASELINE) * a.size, TextMetrics.paint(line, a.size).apply { color = a.color.argb() })
                }
                canvas.restore()
            }
        }
    }
}

/** One page with its annotations as a picture. Null when it can't be drawn. */
fun pageBitmap(file: File, index: Int, anns: List<Ann>, page: PageInfo, width: Int): Bitmap? = runCatching {
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { r ->
            r.openPage(index).use { p ->
                val b = Bitmap.createBitmap(width, (width.toFloat() * p.height / p.width).toInt().coerceIn(1, width * 3), Bitmap.Config.ARGB_8888)
                b.eraseColor(Color.WHITE)
                p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val canvas = Canvas(b)
                canvas.scale(width / page.displayWidth, width / page.displayWidth)
                canvas.concat(AnnPainter.displayMatrix(page))
                anns.filter { it.page == page.id }.forEach { AnnPainter.draw(canvas, it) }
                b
            }
        }
    }
}.getOrNull()
