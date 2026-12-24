package com.tertiaryinfotech.lahlahpdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tertiaryinfotech.lahlahpdf.data.SampleDocument
import com.tertiaryinfotech.lahlahpdf.model.*
import com.tertiaryinfotech.lahlahpdf.pdf.PageText
import com.tertiaryinfotech.lahlahpdf.pdf.PdfFiles
import com.tertiaryinfotech.lahlahpdf.pdf.TextMetrics
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The PDF engine, on a real Android runtime. */
@RunWith(AndroidJUnit4::class)
class PdfFilesTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "engine-test")
    private lateinit var sample: File
    private fun out(name: String) = File(dir, name)

    @Before fun setUp() { dir.deleteRecursively(); dir.mkdirs(); sample = out("sample.pdf").also(SampleDocument::write) }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun signature() = Signature.make("Test", listOf(listOf(Pt(10f, 60f), Pt(60f, 10f), Pt(160f, 70f))))!!

    private fun everyKind(page: PageInfo): List<Ann> {
        val quad = listOf(Pt(56f, 640f), Pt(300f, 640f), Pt(56f, 625f), Pt(300f, 625f))
        val size = TextMetrics.measure("Hello 你好\nline (2)", 14f)
        return listOf(
            signature().toInk(page, Pt(170f, 200f), 170f),
            InkAnn(newId(), page.id, BLACK, listOf(listOf(Pt(400f, 100f), Pt(450f, 150f))), 3f),
            MarkupAnn(newId(), page.id, HIGHLIGHT, MarkupKind.HIGHLIGHT, listOf(quad), HIGHLIGHT_OPACITY),
            MarkupAnn(newId(), page.id, BLACK, MarkupKind.UNDERLINE, listOf(quad)),
            MarkupAnn(newId(), page.id, BLACK, MarkupKind.STRIKEOUT, listOf(quad)),
            TextAnn(newId(), page.id, BLACK, textBounds(size.x, size.y, Pt(330f, 400f), page.rotation), "Hello 你好\nline (2)", 14f, page.rotation),
            NoteAnn(newId(), page.id, NOTE_YELLOW, Box(500f, 760f, NOTE_SIZE, NOTE_SIZE), "A note"),
            RectAnn(newId(), page.id, BLACK, Box(400f, 300f, 60f, 30f), 2f),
            RectAnn(newId(), page.id, WHITE, Box(56f, 690f, 30f, 10f), 0f, WHITE, whiteout = true),
        )
    }

    /** Share of dark pixels in a page-space box, as Android draws the page (annotations not included). */
    private fun dark(file: File, index: Int, page: PageInfo, box: Box): Double = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { r -> r.openPage(index).use { p ->
            val b = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val d = Box.corners(page.toDisplay(Pt(box.x, box.y)), page.toDisplay(Pt(box.right, box.top)))
            var n = 0; var all = 0
            for (x in d.x.toInt() until d.right.toInt()) for (y in d.y.toInt() until d.top.toInt()) if (x in 0 until b.width && y in 0 until b.height) {
                all++
                if (Color.luminance(b.getPixel(x, y)) < 0.6f) n++
            }
            n.toDouble() / all
        } }
    }

    @Test fun everyAnnotationSurvivesSaveAndReopen() {
        val a = PdfFiles.import(sample, "", dir)
        assertEquals(2, a.pages.size)
        val anns = everyKind(a.pages[0])
        PdfFiles.export(a.base, a.pages, anns, out("saved.pdf"))
        val b = PdfFiles.import(out("saved.pdf"), "", dir)
        assertEquals(anns.map { it::class }, b.anns.map { it::class })
        anns.zip(b.anns).forEach { (x, y) ->
            assertEquals(x.box.x, y.box.x, 0.1f); assertEquals(x.box.top, y.box.top, 0.1f)
            assertEquals(x.color.argb(), y.color.argb())
        }
        assertTrue((b.anns[0] as InkAnn).signature)
        assertEquals("Hello 你好\nline (2)", (b.anns[5] as TextAnn).text)
        assertEquals(14f, (b.anns[5] as TextAnn).size)
        assertEquals("A note", (b.anns[6] as NoteAnn).text)
        assertTrue((b.anns[8] as RectAnn).whiteout)
        // Saving twice must not duplicate anything.
        PdfFiles.export(b.base, b.pages, b.anns, out("again.pdf"))
        assertEquals(anns.size, PdfFiles.import(out("again.pdf"), "", dir).anns.size)
    }

    @Test fun flattenDrawsEverythingIntoThePage() {
        val a = PdfFiles.import(sample, "", dir)
        for (rotation in listOf(0, 90, 180, 270)) {
            val turned = if (rotation == 0) PdfFiles.PageEdit(a.base, a.pages) else PdfFiles.rotate(a.base, a.pages, 0, rotation, dir)
            val page = turned.pages[0]
            assertEquals(rotation, page.rotation)
            val anns = everyKind(page)
            PdfFiles.export(turned.base, turned.pages, anns, out("flat.pdf"), flatten = true)
            assertEquals(0, PdfFiles.import(out("flat.pdf"), "", dir).anns.size)
            for (i in listOf(0, 1, 5, 7)) {
                val box = anns[i].box
                assertTrue("$i drawn at $rotation", dark(out("flat.pdf"), 0, page, box) > dark(turned.base, 0, page, box) + 0.005)
            }
        }
    }

    @Test fun pagesMoveDeleteInsertAndKeepTheirAnnotations() {
        val a = PdfFiles.import(sample, "", dir)
        val moved = PdfFiles.arrange(a.base, a.pages, listOf(1, 0), dir)
        assertEquals(listOf(a.pages[1].id, a.pages[0].id), moved.pages.map { it.id })
        PdfFiles.load(moved.base).use { assertTrue(PageText.read(it, 0, moved.pages[0]).text.contains("Schedule")) }
        val blank = PdfFiles.insertBlank(moved.base, moved.pages, 1, dir)
        assertEquals(3, blank.pages.size)
        val other = PdfFiles.import(sample, "", dir)
        val joined = PdfFiles.insert(blank.base, blank.pages, 1, other, dir)
        assertEquals(5, joined.pages.size)
        assertEquals(other.pages[0].id, joined.pages[1].id)
        PdfFiles.load(joined.base).use { assertTrue(PageText.read(it, 1, joined.pages[1]).text.contains("Sample Service")) }
        assertEquals(1, PdfFiles.arrange(joined.base, joined.pages, listOf(4), dir).pages.size)
        PdfFiles.merge(listOf(sample, sample), out("merged.pdf"))
        assertEquals(4, PdfFiles.import(out("merged.pdf"), "", dir).pages.size)
    }

    @Test fun textIsFoundWhereItIsDrawn() {
        val a = PdfFiles.import(sample, "", dir)
        for (rotation in listOf(0, 90)) {
            val e = if (rotation == 0) PdfFiles.PageEdit(a.base, a.pages) else PdfFiles.rotate(a.base, a.pages, 0, rotation, dir)
            PdfFiles.load(e.base).use { doc ->
                val text = PageText.read(doc, 0, e.pages[0])
                val hits = text.find("payment is due")
                assertEquals("matches at $rotation in: ${text.text.take(300)}", 1, hits.size)
                val hit = hits.single()
                val box = Box.of(text.quads(hit).flatten())!!
                // Page 1 draws this line with its baseline at y = 842 - 300 = 542... check the ink is really there.
                assertTrue("ink under the match at $rotation", dark(e.base, 0, e.pages[0], box) > 0.05)
                val word = text.wordAt(text.nearest(Pt(box.x + 2, box.center.y))!!)
                assertEquals("Payment", text.text.substring(word))
            }
        }
    }

    @Test fun passwordIsAskedForAndKept() {
        val a = PdfFiles.import(sample, "", dir)
        PdfFiles.export(a.base, a.pages, emptyList(), out("locked.pdf"), password = "s3cret")
        assertThrows(InvalidPasswordException::class.java) { PdfFiles.import(out("locked.pdf"), "", dir) }
        val b = PdfFiles.import(out("locked.pdf"), "s3cret", dir)
        assertTrue(b.encrypted)
        assertEquals(2, b.pages.size)
    }
}
