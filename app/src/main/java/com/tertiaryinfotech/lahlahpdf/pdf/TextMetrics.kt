package com.tertiaryinfotech.lahlahpdf.pdf

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Typeface
import com.tertiaryinfotech.lahlahpdf.model.LINE_HEIGHT
import com.tertiaryinfotech.lahlahpdf.model.Pt
import com.tertiaryinfotech.lahlahpdf.model.TEXT_PAD_X
import com.tertiaryinfotech.lahlahpdf.model.TEXT_PAD_Y
import com.tertiaryinfotech.lahlahpdf.model.TextAnn
import com.tertiaryinfotech.lahlahpdf.model.screenTopLeft
import com.tertiaryinfotech.lahlahpdf.model.textBounds
import com.tertiaryinfotech.lahlahpdf.model.textLines
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlin.math.ceil
import kotlin.math.max

/**
 * Text box measurements and outlines. Latin text is written with the standard Helvetica font and shown
 * with Liberation Sans, which has the same widths. Other scripts (Chinese, Tamil, ...) are written as outlines.
 */
object TextMetrics {
    private var helvetica: Typeface = Typeface.SANS_SERIF

    fun init(context: Context) {
        helvetica = runCatching {
            Typeface.createFromAsset(context.assets, "com/tom_roush/pdfbox/resources/ttf/LiberationSans-Regular.ttf")
        }.getOrDefault(Typeface.SANS_SERIF)
    }

    fun isStandard(line: String) = runCatching { PDType1Font.HELVETICA.encode(line) }.isSuccess

    fun paint(line: String, size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = if (isStandard(line)) helvetica else Typeface.DEFAULT
        textSize = size
        isLinearText = true
    }

    /** Upright size (as read on screen) of a text box. */
    fun measure(text: String, size: Float): Pt {
        val lines = textLines(text)
        // Measured large, then scaled, so hinting at small sizes doesn't matter.
        val w = max(lines.maxOf { paint(it, 100f).measureText(it) } * size / 100, size * 0.5f)
        return Pt(ceil(w) + 2 * TEXT_PAD_X, ceil(lines.size * size * LINE_HEIGHT) + 2 * TEXT_PAD_Y)
    }

    /** Re-lays out a text box after its text or size changed, keeping its on-screen top-left corner. */
    fun refit(a: TextAnn): TextAnn {
        val s = measure(a.text, a.size)
        return a.copy(box = textBounds(s.x, s.y, screenTopLeft(a.box, a.rotation), a.rotation))
    }

    /** The glyph outlines of a line as closed polygons, y down, starting at (0, 0) on the baseline. */
    fun outlines(line: String, size: Float): List<List<Pt>> {
        val path = Path()
        paint(line, 200f).getTextPath(line, 0, line.length, 0f, 0f, path)
        val k = size / 200
        val measure = PathMeasure(path, true)
        val pos = FloatArray(2)
        val out = mutableListOf<List<Pt>>()
        do {
            val length = measure.length
            if (length <= 0) continue
            val steps = (length / 4f).toInt().coerceIn(8, 1200)
            out += (0 until steps).map { i ->
                measure.getPosTan(length * i / steps, pos, null)
                Pt(pos[0] * k, pos[1] * k)
            }
        } while (measure.nextContour())
        return out
    }
}
