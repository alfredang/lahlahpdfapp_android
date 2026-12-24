package com.tertiaryinfotech.lahlahpdf.pdf

import com.tertiaryinfotech.lahlahpdf.model.PageInfo
import com.tertiaryinfotech.lahlahpdf.model.Pt
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.StringWriter
import kotlin.math.hypot

/** One character on the page: its box as origin (baseline start), advance and height vectors, in page space. */
class Glyph(val origin: Pt, val advance: Pt, val up: Pt, val size: Float, val line: Int) {
    val center get() = origin + advance * 0.5f + up * (size * 0.3f)
}

/** The text of one page with the position of every character, in reading order. */
class PageText(val text: String, private val glyphs: List<Glyph>, private val glyphOf: IntArray) {
    val isEmpty get() = glyphs.isEmpty()

    /** Index into [text] of the character nearest to [p]. */
    fun nearest(p: Pt): Int? {
        var best = -1
        var bestDistance = Float.MAX_VALUE
        for (i in glyphOf.indices) {
            val g = glyphs.getOrNull(glyphOf[i]) ?: continue
            val c = g.center
            // Distance across lines counts more, so a drag stays on the line under the finger.
            val dx = p.x - c.x
            val dy = p.y - c.y
            val across = dx * g.up.x + dy * g.up.y
            val along = dx * g.up.y - dy * g.up.x
            val d = hypot(along, across * 4)
            if (d < bestDistance) { bestDistance = d; best = i }
        }
        return best.takeIf { it >= 0 }
    }

    fun wordAt(index: Int): IntRange {
        var a = index
        var b = index
        while (a > 0 && !text[a - 1].isWhitespace()) a--
        while (b < text.length - 1 && !text[b + 1].isWhitespace()) b++
        return a..b
    }

    /** One quad per line: upper-left, upper-right, lower-left, lower-right. */
    fun quads(range: IntRange): List<List<Pt>> = range.mapNotNull { i -> glyphOf.getOrNull(i)?.takeIf { it >= 0 } }.distinct()
        .map { glyphs[it] }.groupBy { it.line }.values.map { line ->
            val first = line.first()
            val last = line.last()
            val size = line.maxOf { it.size }
            val top = first.up * (size * 0.86f)
            val bottom = first.up * (size * -0.22f)
            val end = last.origin + last.advance
            listOf(first.origin + top, end + top, first.origin + bottom, end + bottom)
        }

    fun fontSize(range: IntRange): Float = range.mapNotNull { i -> glyphOf.getOrNull(i)?.takeIf { it >= 0 } }.maxOfOrNull { glyphs[it].size } ?: 14f

    fun find(query: String): List<IntRange> {
        if (query.isBlank()) return emptyList()
        val flat = text.replace('\n', ' ')
        val out = mutableListOf<IntRange>()
        var i = flat.indexOf(query, 0, ignoreCase = true)
        while (i >= 0) {
            out += i until i + query.length
            i = flat.indexOf(query, i + query.length, ignoreCase = true)
        }
        return out
    }

    companion object {
        fun read(doc: PDDocument, index: Int, page: PageInfo): PageText {
            val text = StringBuilder()
            val glyphs = mutableListOf<Glyph>()
            val glyphOf = mutableListOf<Int>()
            var line = 0
            val stripper = object : PDFTextStripper() {
                override fun writeString(ignored: String, positions: List<TextPosition>) {
                    for (t in positions) {
                        val m = t.textMatrix
                        val a = m.getValue(0, 0); val b = m.getValue(0, 1)
                        val scale = hypot(a, b).takeIf { it > 0 } ?: continue
                        val u = Pt(a / scale, b / scale)
                        val size = hypot(m.getValue(1, 0), m.getValue(1, 1)).takeIf { it > 0 } ?: continue
                        val v = Pt(m.getValue(1, 0) / size, m.getValue(1, 1) / size)
                        val origin = Pt(m.translateX + page.view.x, m.translateY + page.view.y)
                        val width = if (kotlin.math.abs(u.x) >= kotlin.math.abs(u.y)) t.width / kotlin.math.abs(u.x).coerceAtLeast(0.01f) else t.widthDirAdj
                        glyphs += Glyph(origin, u * width, v, size, line)
                        t.unicode.forEach { text.append(it); glyphOf += glyphs.size - 1 }
                    }
                }
                override fun writeWordSeparator() { text.append(' '); glyphOf += -1 }
                override fun writeLineSeparator() { text.append('\n'); glyphOf += -1; line++ }
            }
            stripper.startPage = index + 1
            stripper.endPage = index + 1
            // The stripper breaks words apart on pages with /Rotate. Positions are in unrotated page space, so leave it out.
            val pdPage = doc.getPage(index)
            val rotation = pdPage.rotation
            pdPage.rotation = 0
            try { stripper.writeText(doc, StringWriter()) } finally { pdPage.rotation = rotation }
            return PageText(text.toString(), glyphs, glyphOf.toIntArray())
        }
    }
}
