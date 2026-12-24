package com.tertiaryinfotech.lahlahpdf

import com.tertiaryinfotech.lahlahpdf.data.Library
import com.tertiaryinfotech.lahlahpdf.model.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ModelTest {
    private val view = Box(10f, 20f, 600f, 800f)
    private fun page(rotation: Int) = PageInfo("p", view, rotation)
    private val drawn = listOf(listOf(Pt(10f, 60f), Pt(60f, 10f), Pt(110f, 70f), Pt(160f, 30f)))

    @Test fun displayMappingRoundTripsAtEveryRotation() {
        for (r in listOf(0, 90, 180, 270)) {
            val p = Pt(130f, 520f)
            val back = page(r).fromDisplay(page(r).toDisplay(p))
            assertEquals("x at $r", p.x, back.x, 0.01f)
            assertEquals("y at $r", p.y, back.y, 0.01f)
            val m = page(r).displayMatrix()
            val d = page(r).toDisplay(p)
            assertEquals(d.x, m[0] * p.x + m[2] * p.y + m[4], 0.01f)
            assertEquals(d.y, m[1] * p.x + m[3] * p.y + m[5], 0.01f)
        }
        // Rotated 90 degrees clockwise, the bottom-left corner of the page shows top-left.
        assertEquals(Pt(0f, 0f), page(90).toDisplay(Pt(10f, 20f)))
    }

    @Test fun textBoxCornerIsKeptAtEveryRotation() {
        for (r in listOf(0, 90, 180, 270)) assertEquals(Pt(100f, 200f), screenTopLeft(textBounds(80f, 20f, Pt(100f, 200f), r), r))
    }

    @Test fun signatureIsUprightAndInsideThePage() {
        val s = Signature.make("Me", drawn)!!
        for (r in listOf(0, 90, 180, 270)) {
            val ink = s.toInk(page(r), Pt(0f, 0f), 170f)
            assertTrue(ink.signature)
            assertTrue("inside at $r", ink.paths.flatten().all { view.contains(it, 0.5f) })
            // The first point is left of and below the second on screen, as it was drawn.
            val a = page(r).toDisplay(ink.paths[0].first())
            val b = page(r).toDisplay(ink.paths[0].last())
            assertTrue("reads left to right at $r", a.x < b.x)
            assertTrue("upright at $r", a.y > b.y)
        }
    }

    @Test fun signatureJsonRoundTripsAndReadsTheMacFormat() {
        val s = Signature.make(" Alfred ", drawn)!!
        assertEquals("Alfred", s.name)
        assertEquals(s, Signature.parse(s.toJson()))
        val mac = """{"id":"A-1","name":"Mac","createdAt":800000000,"source":"mac","strokes":[[[0.1,0.2],[0.9,0.8]]],"aspectRatio":2.5}"""
        assertEquals(2, Signature.parse(mac)!!.strokes[0].size)
        assertNull(Signature.parse("{}"))
        assertNull(Signature.parse("nonsense"))
        assertNull(Signature.make("x", emptyList()))
    }

    @Test fun moveAndScale() {
        val rect = RectAnn("a", "p", BLACK, Box(10f, 10f, 20f, 40f), 2f)
        assertEquals(Box(15f, 7f, 20f, 40f), rect.moved(5f, -3f).box)
        assertEquals(Box(10f, -30f, 40f, 80f), rect.scaled(Pt(10f, 50f), 2f, 2f).box)
    }

    @Test fun fileNamesAreSafeAndUnique() {
        val dir = Files.createTempDirectory("lib").toFile()
        val first = Library.freeFile(dir, "A/B").also { it.createNewFile() }
        assertEquals("A-B.pdf", first.name)
        assertEquals("A-B 2.pdf", Library.freeFile(dir, "A/B").name)
        assertEquals(dir, Library.freeFile(dir, "../../etc").parentFile)
        dir.deleteRecursively()
    }
}
