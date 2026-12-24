package com.tertiaryinfotech.lahlahpdf.pdf

import com.tertiaryinfotech.lahlahpdf.model.*
import com.tom_roush.harmony.awt.geom.AffineTransform
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.IOException
import java.util.Calendar
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max

/**
 * Reads and writes PDFs. Opening a file splits it in two: [Loaded.base], the PDF without the annotations
 * LahLah PDF can edit, and [Loaded.anns], those annotations as plain objects. Saving puts them back as
 * standard annotations with appearance streams, so other PDF apps show them. A flattened copy draws
 * them into the page content instead.
 */
object PdfFiles {
    class Loaded(val base: File, val pages: List<PageInfo>, val anns: List<Ann>, val encrypted: Boolean)
    class PageEdit(val base: File, val pages: List<PageInfo>)

    fun load(file: File, password: String = ""): PDDocument =
        PDDocument.load(file, password, MemoryUsageSetting.setupMixed(48L * 1024 * 1024))

    private fun temp(dir: File) = File.createTempFile("pdf", ".pdf", dir.apply { mkdirs() })

    private fun PDDocument.saveTo(dir: File): File = temp(dir).also { save(it) }

    private fun info(page: PDPage, id: String): PageInfo {
        val c = page.cropBox
        return PageInfo(id, Box(c.lowerLeftX, c.lowerLeftY, c.width, c.height), norm(page.rotation))
    }

    // ---------- Reading ----------

    /** Throws InvalidPasswordException when the PDF needs a (different) password. */
    fun import(file: File, password: String, dir: File): Loaded = load(file, password).use { doc ->
        val encrypted = doc.isEncrypted
        doc.isAllSecurityToBeRemoved = true
        val pages = mutableListOf<PageInfo>()
        val anns = mutableListOf<Ann>()
        for (page in doc.pages) {
            val info = info(page, newId("p"))
            pages += info
            val array = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: continue
            val popups = HashSet<COSBase>()
            val keep = COSArray()
            for (i in 0 until array.size()) {
                val d = array.getObject(i) as? COSDictionary
                val ann = d?.let { runCatching { parse(it, info) }.getOrNull() }
                if (ann != null) {
                    anns += ann
                    d.getDictionaryObject(COSName.getPDFName("Popup"))?.let { popups += it }
                } else keep.add(array.get(i))
            }
            if (keep.size() == array.size()) continue
            val kept = COSArray()
            for (i in 0 until keep.size()) if (keep.getObject(i) !in popups) kept.add(keep.get(i))
            if (kept.size() > 0) page.cosObject.setItem(COSName.ANNOTS, kept) else page.cosObject.removeItem(COSName.ANNOTS)
        }
        Loaded(doc.saveTo(dir), pages, anns, encrypted)
    }

    private fun nums(b: COSBase?): List<Float> {
        val a = b as? COSArray ?: return emptyList()
        return (0 until a.size()).map { (a.getObject(it) as? COSNumber)?.floatValue() ?: Float.NaN }
    }

    private fun COSDictionary.nums(key: String) = nums(getDictionaryObject(COSName.getPDFName(key)))

    private fun COSDictionary.color(key: String): Rgb? = nums(key).let { c ->
        when (c.size) {
            1 -> Rgb(c[0], c[0], c[0])
            3 -> Rgb(c[0], c[1], c[2])
            4 -> (1 - c[3]).let { k -> Rgb((1 - c[0]) * k, (1 - c[1]) * k, (1 - c[2]) * k) }
            else -> null
        }
    }

    private fun COSDictionary.rect(): Box? = nums("Rect").takeIf { r -> r.size == 4 && r.all { it.isFinite() } }
        ?.let { Box.corners(Pt(it[0], it[1]), Pt(it[2], it[3])) }

    private fun COSDictionary.borderWidth(): Float {
        (getDictionaryObject(COSName.getPDFName("BS")) as? COSDictionary)?.let { bs ->
            if (bs.containsKey(COSName.W)) return bs.getFloat(COSName.W)
        }
        return nums("Border").getOrNull(2)?.takeIf { it.isFinite() } ?: 1f
    }

    private fun parse(d: COSDictionary, page: PageInfo): Ann? {
        if (d.getInt(COSName.F, 0) and 2 != 0) return null // hidden: leave it alone
        val id = newId()
        val title = d.getString(COSName.T) ?: ""
        val contents = d.getString(COSName.CONTENTS) ?: ""
        val opacity = d.getFloat(COSName.CA, 1f)
        fun points(n: List<Float>) = (0 until n.size / 2).map { Pt(n[2 * it], n[2 * it + 1]) }.filter { it.x.isFinite() && it.y.isFinite() }
        when (val subtype = d.getNameAsString(COSName.SUBTYPE)) {
            "Ink" -> {
                val list = d.getDictionaryObject(COSName.getPDFName("InkList")) as? COSArray ?: return null
                val paths = (0 until list.size()).map { points(nums(list.getObject(it))) }.filter { it.isNotEmpty() }
                if (paths.isEmpty()) return null
                return InkAnn(id, page.id, d.color("C") ?: BLACK, paths, d.borderWidth(), opacity, title == SIGNATURE_MARKER)
            }
            "Highlight", "Underline", "StrikeOut" -> {
                var quads = points(d.nums("QuadPoints")).chunked(4).filter { it.size == 4 }
                if (quads.isEmpty()) {
                    val r = d.rect() ?: return null
                    quads = listOf(listOf(Pt(r.x, r.top), Pt(r.right, r.top), Pt(r.x, r.y), Pt(r.right, r.y)))
                }
                val kind = when (subtype) { "Highlight" -> MarkupKind.HIGHLIGHT; "Underline" -> MarkupKind.UNDERLINE; else -> MarkupKind.STRIKEOUT }
                return MarkupAnn(id, page.id, d.color("C") ?: HIGHLIGHT, kind, quads, opacity)
            }
            "FreeText" -> {
                val box = d.rect() ?: return null
                val da = d.getString(COSName.DA) ?: ""
                val size = Regex("""([\d.]+)\s+Tf""").find(da)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0 } ?: 12f
                val rg = Regex("""([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+rg""").find(da)?.groupValues?.drop(1)?.mapNotNull { it.toFloatOrNull() }
                val g = Regex("""([\d.]+)\s+g\b""").find(da)?.groupValues?.get(1)?.toFloatOrNull()
                val color = if (rg?.size == 3) Rgb(rg[0], rg[1], rg[2]) else if (g != null) Rgb(g, g, g) else BLACK
                // PDFKit (Mac, iPhone) writes no /Rotate: it shows the text upright on the page as displayed.
                return TextAnn(id, page.id, color, box, contents, size, norm(d.getInt(COSName.ROTATE, page.rotation)))
            }
            "Text" -> {
                val r = d.rect() ?: return null
                return NoteAnn(id, page.id, d.color("C") ?: NOTE_YELLOW, Box(r.x, r.top - NOTE_SIZE, NOTE_SIZE, NOTE_SIZE), contents)
            }
            "Square" -> {
                val box = d.rect() ?: return null
                val stroke = d.color("C")
                val fill = d.color("IC")
                val width = if (stroke == null) 0f else d.borderWidth()
                val white = fill != null && fill.r > 0.99f && fill.g > 0.99f && fill.b > 0.99f
                return RectAnn(id, page.id, stroke ?: fill ?: BLACK, box, width, fill, title == WHITEOUT_MARKER || (white && width == 0f))
            }
            else -> return null
        }
    }

    // ---------- Writing ----------

    private class Appearance(val bbox: Box, val ops: String, val rotation: Int = 0, val font: Boolean = false,
                             val opacity: Float = 1f, val multiply: Boolean = false)

    private fun f(v: Float): String = String.format(Locale.US, "%.3f", v).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }
    private fun rgb(c: Rgb) = "${f(c.r.coerceIn(0f, 1f))} ${f(c.g.coerceIn(0f, 1f))} ${f(c.b.coerceIn(0f, 1f))}"

    private fun polyline(path: List<Pt>): String {
        val s = path.first()
        if (path.size == 1) return "${f(s.x)} ${f(s.y)} m ${f(s.x + 0.01f)} ${f(s.y)} l"
        return "${f(s.x)} ${f(s.y)} m " + path.drop(1).joinToString(" ") { "${f(it.x)} ${f(it.y)} l" }
    }

    private fun appearance(a: Ann): Appearance = when (a) {
        is InkAnn -> Appearance(a.box, "/GS0 gs ${rgb(a.color)} RG ${f(a.width)} w 1 J 1 j ${a.paths.joinToString(" ", transform = ::polyline)} S", opacity = a.opacity)
        is MarkupAnn -> if (a.kind == MarkupKind.HIGHLIGHT) {
            val body = a.quads.joinToString(" ") { q -> polyline(listOf(q[0], q[1], q[3], q[2])) + " h" }
            Appearance(a.box, "/GS0 gs ${rgb(a.color)} rg $body f", opacity = a.opacity, multiply = true)
        } else {
            val lines = a.quads.joinToString(" ") { q -> markupLine(a.kind, q).let { (t, from, to) -> "${f(t)} w ${polyline(listOf(from, to))} S" } }
            Appearance(a.box.let { Box(it.x - 2, it.y - 2, it.w + 4, it.h + 4) }, "/GS0 gs ${rgb(a.color)} RG 0 J $lines", opacity = a.opacity)
        }
        is TextAnn -> {
            val quarter = a.rotation % 180 != 0
            val w = if (quarter) a.box.h else a.box.w
            val h = if (quarter) a.box.w else a.box.h
            val body = textLines(a.text).mapIndexed { i, line ->
                val y = h - TEXT_PAD_Y - (i * LINE_HEIGHT + BASELINE) * a.size
                val bytes = runCatching { PDType1Font.HELVETICA.encode(line) }.getOrNull()
                if (bytes != null) {
                    "BT /Helv ${f(a.size)} Tf 1 0 0 1 ${f(TEXT_PAD_X)} ${f(y)} Tm <${bytes.joinToString("") { "%02X".format(it) }}> Tj ET"
                } else {
                    TextMetrics.outlines(line, a.size).joinToString(" ") { c -> polyline(c.map { Pt(TEXT_PAD_X + it.x, y - it.y) }) + " h" } + " f"
                }
            }.joinToString(" ")
            Appearance(Box(0f, 0f, w, h), "0 0 ${f(w)} ${f(h)} re W n ${rgb(a.color)} rg $body", a.rotation, font = true)
        }
        is NoteAnn -> {
            val s = NOTE_SIZE
            Appearance(Box(0f, 0f, s, s), listOf(
                "${rgb(a.color)} rg 0.35 0.3 0.15 RG 1 w 1 j",
                "1.5 1.5 m ${f(s - 7)} 1.5 l ${f(s - 1.5f)} 7 l ${f(s - 1.5f)} ${f(s - 1.5f)} l 1.5 ${f(s - 1.5f)} l h B",
                "${f(s - 7)} 1.5 m ${f(s - 7)} 7 l ${f(s - 1.5f)} 7 l S",
                "0.8 w 5 ${f(s - 6)} m ${f(s - 5)} ${f(s - 6)} l 5 ${f(s - 10)} m ${f(s - 5)} ${f(s - 10)} l 5 ${f(s - 14)} m ${f(s - 9)} ${f(s - 14)} l S",
            ).joinToString(" "))
        }
        is RectAnn -> {
            val i = a.box.inset(a.width / 2)
            val paint = if (a.fill != null && a.width > 0) "B" else if (a.fill != null) "f" else "S"
            Appearance(a.box, (a.fill?.let { "${rgb(it)} rg " } ?: "") + (if (a.width > 0) "${rgb(a.color)} RG ${f(a.width)} w 0 j " else "") +
                "${f(i.x)} ${f(i.y)} ${f(i.w)} ${f(i.h)} re $paint")
        }
    }

    /** Thickness and ends of an underline or strikethrough for one quad. */
    fun markupLine(kind: MarkupKind, q: List<Pt>): Triple<Float, Pt, Pt> {
        val height = hypot(q[0].x - q[2].x, q[0].y - q[2].y)
        val t = max(0.5f, height * 0.07f)
        val up = (q[0] - q[2]) * (1 / (if (height > 0) height else 1f)) * (if (kind == MarkupKind.UNDERLINE) t * 1.2f else height * 0.45f)
        return Triple(t, q[2] + up, q[3] + up)
    }

    private fun PDDocument.form(ap: Appearance): PDAppearanceStream {
        val stream = PDAppearanceStream(this)
        stream.bBox = PDRectangle(ap.bbox.x, ap.bbox.y, ap.bbox.w, ap.bbox.h)
        when (ap.rotation) {
            90 -> stream.setMatrix(AffineTransform(0.0, 1.0, -1.0, 0.0, 0.0, 0.0))
            180 -> stream.setMatrix(AffineTransform(-1.0, 0.0, 0.0, -1.0, 0.0, 0.0))
            270 -> stream.setMatrix(AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, 0.0))
        }
        val res = PDResources()
        if (ap.font) res.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
        res.put(COSName.getPDFName("GS0"), PDExtendedGraphicsState().apply {
            strokingAlphaConstant = ap.opacity
            nonStrokingAlphaConstant = ap.opacity
            if (ap.multiply) blendMode = BlendMode.MULTIPLY
        })
        stream.resources = res
        stream.cosObject.createOutputStream(COSName.FLATE_DECODE).use { it.write(ap.ops.toByteArray(Charsets.US_ASCII)) }
        return stream
    }

    private fun array(values: List<Float>) = COSArray().apply { values.forEach { add(COSFloat(it)) } }
    private fun array(c: Rgb) = array(listOf(c.r, c.g, c.b))

    private fun dictionary(a: Ann, form: PDAppearanceStream, page: PDPage): COSDictionary = COSDictionary().apply {
        val b = a.box
        setItem(COSName.TYPE, COSName.ANNOT)
        setItem(COSName.RECT, array(listOf(b.x, b.y, b.right, b.top)))
        setInt(COSName.F, 4)
        setItem(COSName.P, page)
        setString(COSName.NM, a.id)
        setDate(COSName.M, Calendar.getInstance())
        setItem(COSName.AP, COSDictionary().apply { setItem(COSName.N, form) })
        fun border(w: Float) = setItem("BS", COSDictionary().apply { setFloat(COSName.W, w); setName(COSName.S, "S") })
        when (a) {
            is InkAnn -> {
                setName(COSName.SUBTYPE, "Ink")
                setItem("InkList", COSArray().apply { a.paths.forEach { p -> add(array(p.flatMap { listOf(it.x, it.y) })) } })
                setItem(COSName.C, array(a.color))
                border(a.width)
                if (a.opacity < 1) setFloat(COSName.CA, a.opacity)
                if (a.signature) { setString(COSName.T, SIGNATURE_MARKER); setString(COSName.CONTENTS, "Signature") }
            }
            is MarkupAnn -> {
                setName(COSName.SUBTYPE, when (a.kind) { MarkupKind.HIGHLIGHT -> "Highlight"; MarkupKind.UNDERLINE -> "Underline"; MarkupKind.STRIKEOUT -> "StrikeOut" })
                setItem("QuadPoints", array(a.quads.flatten().flatMap { listOf(it.x, it.y) }))
                setItem(COSName.C, array(a.color))
                if (a.opacity < 1) setFloat(COSName.CA, a.opacity)
            }
            is TextAnn -> {
                setName(COSName.SUBTYPE, "FreeText")
                setString(COSName.CONTENTS, a.text)
                setString(COSName.DA, "/Helv ${f(a.size)} Tf ${rgb(a.color)} rg")
                setString("DS", "font: Helvetica ${f(a.size)}pt; color: #%06x".format(a.color.argb() and 0xFFFFFF))
                setInt(COSName.ROTATE, a.rotation)
                setInt(COSName.Q, 0)
                border(0f)
            }
            is NoteAnn -> {
                setName(COSName.SUBTYPE, "Text")
                setString(COSName.CONTENTS, a.text)
                setItem(COSName.C, array(a.color))
                setName(COSName.NAME, "Note")
                setBoolean("Open", false)
            }
            is RectAnn -> {
                setName(COSName.SUBTYPE, "Square")
                setItem(COSName.C, if (a.width > 0) array(a.color) else COSArray())
                a.fill?.let { setItem("IC", array(it)) }
                border(a.width)
                if (a.whiteout) setString(COSName.T, WHITEOUT_MARKER)
            }
        }
    }

    private fun PDPage.annotsArray(): COSArray =
        cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: COSArray().also { cosObject.setItem(COSName.ANNOTS, it) }

    private fun addAnnotations(doc: PDDocument, pages: List<PageInfo>, anns: List<Ann>) {
        val byPage = anns.groupBy { it.page }
        pages.forEachIndexed { i, info ->
            val list = byPage[info.id] ?: return@forEachIndexed
            val page = doc.getPage(i)
            val array = page.annotsArray()
            list.forEach { array.add(dictionary(it, doc.form(appearance(it)), page)) }
        }
    }

    /** Draws every visible annotation (form fields too) into the page content. Links stay links. */
    private fun burn(doc: PDDocument) {
        val form = runCatching { doc.documentCatalog.acroForm }.getOrNull()
        if (form != null && form.needAppearances) runCatching { form.refreshAppearances() }
        for (page in doc.pages) {
            val annots: List<PDAnnotation> = runCatching { page.annotations.toList() }.getOrDefault(emptyList())
            if (annots.isEmpty()) continue
            val drawable = annots.filter { it !is PDAnnotationLink && it !is PDAnnotationPopup && !it.isHidden && !it.isNoView }
                .mapNotNull { a -> runCatching { a.normalAppearanceStream }.getOrNull()?.let { a to it } }
            if (drawable.isNotEmpty()) {
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    for ((a, ap) in drawable) {
                        val m = appearanceToRect(ap, a.rectangle ?: continue) ?: continue
                        cs.saveGraphicsState()
                        cs.transform(m)
                        cs.drawForm(ap)
                        cs.restoreGraphicsState()
                    }
                }
            }
            page.annotations = annots.filterIsInstance<PDAnnotationLink>()
        }
        doc.documentCatalog.cosObject.removeItem(COSName.ACRO_FORM)
    }

    /**
     * The matrix that fits an appearance into its annotation rectangle (PDF 2.0, 12.5.5, Algorithm 1).
     * Drawing the form applies its own /Matrix, so this is the A part alone.
     */
    private fun appearanceToRect(ap: PDAppearanceStream, r: PDRectangle): Matrix? {
        val b = ap.bBox ?: return null
        val m = ap.matrix
        val t = Box.of(listOf(b.lowerLeftX to b.lowerLeftY, b.upperRightX to b.lowerLeftY, b.lowerLeftX to b.upperRightY, b.upperRightX to b.upperRightY)
            .map { (x, y) -> m.transformPoint(x, y).let { Pt(it.x, it.y) } }) ?: return null
        if (t.w <= 0 || t.h <= 0 || r.width <= 0 || r.height <= 0) return null
        val sx = r.width / t.w
        val sy = r.height / t.h
        return Matrix(sx, 0f, 0f, sy, r.lowerLeftX - t.x * sx, r.lowerLeftY - t.y * sy)
    }

    private fun PDDocument.stamp() {
        documentInformation.modificationDate = Calendar.getInstance()
        documentInformation.producer = "$CREATOR (PDFBox)"
    }

    /** Writes the PDF to share or save. [password] puts the original password back on. */
    fun export(base: File, pages: List<PageInfo>, anns: List<Ann>, out: File, flatten: Boolean = false, password: String? = null) {
        load(base).use { doc ->
            addAnnotations(doc, pages, anns)
            if (flatten) { burn(doc); doc.documentInformation.creator = CREATOR }
            doc.stamp()
            if (!password.isNullOrEmpty()) {
                doc.protect(StandardProtectionPolicy(password, password, AccessPermission()).apply { encryptionKeyLength = 256 })
            }
            doc.save(out)
        }
        // Never hand back a file that can't be opened again.
        load(out, password ?: "").use { if (it.numberOfPages != pages.size) throw IOException("The saved file is incomplete.") }
    }

    /**
     * Android's PdfRenderer leaves out annotations and form fields, so what it shows is a copy with the
     * remaining ones (stamps, form fields) drawn in. Returns [base] itself when there are none.
     */
    fun renderCopy(base: File, dir: File): File = load(base).use { doc ->
        val any = doc.pages.any { p -> (p.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { it.size() > 0 } == true }
        if (!any) base else { burn(doc); doc.saveTo(dir) }
    }

    // ---------- Pages ----------

    /** Values a page inherits from the page tree are lost when it is moved, so write them on the page itself. */
    private fun pin(page: PDPage) {
        val d = page.cosObject
        page.resources?.let { d.setItem(COSName.RESOURCES, it) }
        val media = page.mediaBox
        val crop = page.cropBox
        val rotation = page.rotation
        page.mediaBox = media
        page.cropBox = crop
        page.rotation = rotation
    }

    private fun PDDocument.reorder(order: List<Int>) {
        val all = pages.toList()
        all.forEach(::pin)
        all.forEach { pages.remove(it) }
        order.forEach { pages.add(all[it]) }
    }

    private fun edit(base: File, dir: File, block: (PDDocument) -> List<String>): PageEdit = load(base).use { doc ->
        val ids = block(doc)
        PageEdit(doc.saveTo(dir), doc.pages.mapIndexed { i, p -> info(p, ids[i]) })
    }

    /** Keeps the pages in [order] (indices into [pages]) and drops the rest. */
    fun arrange(base: File, pages: List<PageInfo>, order: List<Int>, dir: File) = edit(base, dir) { doc ->
        doc.reorder(order)
        order.map { pages[it].id }
    }

    fun rotate(base: File, pages: List<PageInfo>, index: Int, delta: Int, dir: File) = edit(base, dir) { doc ->
        doc.getPage(index).let { it.rotation = norm(it.rotation + delta) }
        pages.map { it.id }
    }

    fun insertBlank(base: File, pages: List<PageInfo>, at: Int, dir: File) = edit(base, dir) { doc ->
        // The same size as its neighbour, so the document stays uniform.
        val like = pages[(at - 1).coerceIn(pages.indices)]
        val page = PDPage(PDRectangle(like.displayWidth, like.displayHeight))
        if (at >= doc.numberOfPages) doc.addPage(page) else doc.pages.insertBefore(page, doc.getPage(at))
        pages.take(at).map { it.id } + newId("p") + pages.drop(at).map { it.id }
    }

    /** Inserts every page of [other] at [at]. Its annotations keep their page ids. */
    fun insert(base: File, pages: List<PageInfo>, at: Int, other: Loaded, dir: File): PageEdit = load(other.base).use { src ->
        edit(base, dir) { doc ->
            PDFMergerUtility().appendDocument(doc, src)
            val n = pages.size
            val added = (n until n + other.pages.size).toList()
            doc.reorder((0 until at).toList() + added + (at until n))
            pages.take(at).map { it.id } + other.pages.map { it.id } + pages.drop(at).map { it.id }
        }
    }

    /** Combines whole PDFs, in order. Annotations, links and form fields come along with their pages. */
    fun merge(files: List<File>, out: File) {
        val sources = mutableListOf<PDDocument>()
        try {
            PDDocument().use { doc ->
                val merger = PDFMergerUtility()
                files.forEach { file -> merger.appendDocument(doc, load(file).also { sources += it }) }
                doc.documentInformation.creator = CREATOR
                doc.stamp()
                doc.save(out)
            }
        } finally {
            sources.forEach { runCatching { it.close() } }
        }
    }

    fun blank(out: File) = PDDocument().use { it.addPage(PDPage(PDRectangle.A4)); it.save(out) }
}
