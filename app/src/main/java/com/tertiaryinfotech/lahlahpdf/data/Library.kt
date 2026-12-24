package com.tertiaryinfotech.lahlahpdf.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tertiaryinfotech.lahlahpdf.model.Signature
import java.io.File
import java.io.IOException

/** The PDFs in the app's private storage. Opening a PDF copies it here, so the original is never changed. */
class Library(private val context: Context) {
    private val folder = File(context.filesDir, "documents").apply { mkdirs() }
    var files by mutableStateOf<List<File>>(emptyList())
        private set
    /** Goes up on every refresh: a saved PDF keeps its name, so the list alone can look unchanged. */
    var version by mutableIntStateOf(0)
        private set

    init {
        val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("addedSample", false)) {
            runCatching { SampleDocument.write(freeFile("Sample Agreement")) }
            prefs.edit().putBoolean("addedSample", true).apply()
        }
        refresh()
    }

    fun refresh() {
        files = folder.listFiles { f -> f.extension.equals("pdf", true) }.orEmpty().sortedByDescending { it.lastModified() }
        val current = files.map { Previews.file(context.cacheDir, it) }.toSet()
        Previews.folder(context.cacheDir).listFiles()?.forEach { if (it !in current) it.delete() }
        version++
    }

    /** "Name.pdf", or "Name 2.pdf" and so on when that is taken. */
    fun freeFile(name: String): File = freeFile(folder, name)

    /** Copies a PDF from another app into the library. */
    fun import(uri: Uri): File {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "Document"
        val out = freeFile(name.removeSuffix(".pdf").removeSuffix(".PDF"))
        val temp = File.createTempFile("import", ".pdf", context.cacheDir)
        try {
            (context.contentResolver.openInputStream(uri) ?: throw IOException("The file can't be read.")).use { input ->
                temp.outputStream().use { input.copyTo(it) }
            }
            val head = ByteArray(1024)
            val n = temp.inputStream().use { it.read(head) }
            if (n <= 0 || !String(head, 0, n, Charsets.ISO_8859_1).contains("%PDF-")) throw IOException("“$name” isn't a PDF.")
            temp.copyTo(out)
        } finally { temp.delete() }
        refresh()
        return out
    }

    fun rename(file: File, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed == file.nameWithoutExtension) return true
        return file.renameTo(freeFile(trimmed)).also { refresh() }
    }

    fun duplicate(file: File) { file.copyTo(freeFile(file.nameWithoutExtension + " copy")); refresh() }

    fun delete(file: File) { file.delete(); refresh() }

    /** First page for the document list. Null for a PDF that is locked or can't be drawn. */
    fun thumbnail(file: File, width: Int): Bitmap? = BitmapFactory.decodeFile(Previews.file(context.cacheDir, file).path) ?: runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                r.openPage(0).use { p ->
                    val h = (width.toFloat() * p.height / p.width).toInt().coerceIn(1, width * 3)
                    Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(Color.WHITE)
                        p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
    }.getOrNull()

    companion object {
        fun freeFile(folder: File, name: String): File {
            val base = name.replace(Regex("""[/\\:*?"<>|\u0000-\u001f]"""), "-").trim().trimStart('.').take(120).ifEmpty { "Document" }
            var file = File(folder, "$base.pdf")
            var n = 2
            while (file.exists()) file = File(folder, "$base ${n++}.pdf")
            return file
        }
    }
}

/**
 * Pictures of first pages with their annotations, made by the editor when it saves: Android's PDF renderer
 * leaves annotations out, so a signed PDF would look unsigned in the list. Matched to a file by date and size.
 */
object Previews {
    const val WIDTH = 420
    fun folder(cacheDir: File) = File(cacheDir, "previews")
    fun file(cacheDir: File, pdf: File) = File(folder(cacheDir), "${pdf.lastModified()}-${pdf.length()}.png")
}

class SignatureStore(context: Context) {
    private val folder = File(context.filesDir, "signatures").apply { mkdirs() }
    var signatures by mutableStateOf(load())
        private set

    private fun load() = folder.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { f -> runCatching { Signature.parse(f.readText()) }.getOrNull() }.sortedByDescending { it.createdAt }

    private fun file(s: Signature) = File(folder, s.id.filter { it.isLetterOrDigit() || it == '-' } + ".json")

    fun save(s: Signature) { file(s).writeText(s.toJson()); signatures = load() }
    fun delete(s: Signature) { file(s).delete(); signatures = load() }
}

/** A short agreement to try the tools on, added to the library the first time the app opens. */
object SampleDocument {
    fun write(out: File) {
        val doc = PdfDocument()
        val ink = Color.rgb(28, 27, 25)
        fun paint(size: Float, bold: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink; textSize = size; typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        fun page(n: Int, draw: (android.graphics.Canvas) -> Unit) {
            val p = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, n).create())
            draw(p.canvas)
            doc.finishPage(p)
        }
        page(1) { c ->
            c.drawText("Sample Service Agreement", 56f, 90f, paint(26f, true))
            c.drawText("This is a sample document for trying out LahLah PDF. It is not a real agreement.", 56f, 126f, paint(12f, false))
            var y = 180f
            for ((heading, lines) in listOf(
                "1. Services" to listOf("The Provider will deliver the training sessions described in the schedule,", "on the dates agreed with the Client."),
                "2. Fees" to listOf("Payment is due within 30 days of the invoice date. Fees include course", "materials and exclude travel."),
                "3. Changes" to listOf("Either party may ask to move a session by giving at least seven days of", "written notice."),
                "4. Confidentiality" to listOf("Each party keeps the other's information private and uses it only to carry", "out this agreement."),
            )) {
                c.drawText(heading, 56f, y, paint(15f, true))
                lines.forEachIndexed { i, l -> c.drawText(l, 56f, y + 24 + i * 19, paint(13f, false)) }
                y += 96
            }
            c.drawText("Signed for the Client", 56f, 612f, paint(13f, true))
            c.drawText("Date", 360f, 612f, paint(13f, true))
            val line = Paint().apply { color = Color.GRAY; strokeWidth = 1f }
            c.drawLine(56f, 690f, 300f, 690f, line)
            c.drawLine(360f, 690f, 539f, 690f, line)
        }
        page(2) { c ->
            c.drawText("Schedule", 56f, 90f, paint(26f, true))
            listOf("Session 1: Getting started", "Session 2: Working with documents", "Session 3: Review and questions")
                .forEachIndexed { i, l -> c.drawText(l, 56f, 134f + i * 24, paint(14f, false)) }
        }
        out.outputStream().use { doc.writeTo(it) }
        doc.close()
    }
}
