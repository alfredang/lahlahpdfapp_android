package com.tertiaryinfotech.lahlahpdf.editor

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tertiaryinfotech.lahlahpdf.data.Previews
import com.tertiaryinfotech.lahlahpdf.model.*
import com.tertiaryinfotech.lahlahpdf.pdf.PageText
import com.tertiaryinfotech.lahlahpdf.pdf.PdfFiles
import com.tertiaryinfotech.lahlahpdf.pdf.TextMetrics
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

sealed interface Tool {
    data object Select : Tool
    data class Markup(val kind: MarkupKind) : Tool
    data object Text : Tool
    data object Note : Tool
    data object Draw : Tool
    data object Rectangle : Tool
    data class Sign(val signature: Signature) : Tool

    /** Tools used by dragging one finger across the page. */
    val drags get() = this is Markup || this == Draw || this == Rectangle
    val hint: String? get() = when (this) {
        Select -> null
        is Markup -> "Drag across text to " + when (kind) { MarkupKind.HIGHLIGHT -> "highlight it"; MarkupKind.UNDERLINE -> "underline it"; MarkupKind.STRIKEOUT -> "strike it through" }
        Text -> "Tap the page to add text"
        Note -> "Tap the page to add a note"
        Draw -> "Drag to draw"
        Rectangle -> "Drag to draw a box"
        is Sign -> "Tap where your signature should go"
    }
}

data class TextSelection(val page: String, val range: IntRange, val quads: List<List<Pt>>, val text: String, val fontSize: Float)
data class SearchHit(val pageIndex: Int, val quads: List<List<Pt>>)

sealed interface TextRequest {
    val title: String
    val text: String
    data class AddText(val page: PageInfo, val at: Pt) : TextRequest { override val title = "Add text"; override val text = "" }
    data class AddNote(val page: PageInfo, val at: Pt) : TextRequest { override val title = "Add note"; override val text = "" }
    data class Edit(val ann: Ann) : TextRequest {
        override val title = if (ann is NoteAnn) "Edit note" else "Edit text"
        override val text = (ann as? TextAnn)?.text ?: (ann as? NoteAnn)?.text ?: ""
    }
    data class Replace(val page: PageInfo, val selection: TextSelection) : TextRequest {
        override val title = "Edit text"
        override val text = selection.text.replace('\n', ' ')
    }
    val isNote get() = this is AddNote || (this is Edit && ann is NoteAnn)
}

/** An open PDF: its pages and annotations, undo history, text and saving back to the library file. */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorSession(val file: File, private val cacheDir: File, private val scope: CoroutineScope) {
    enum class Status { LOADING, LOCKED, READY, FAILED }

    /** Everything undo restores. The base files are never rewritten, so snapshots are cheap. */
    data class Content(val base: File, val render: File, val pages: List<PageInfo>, val anns: List<Ann>)

    private val dir = File(cacheDir, "editing/" + newId("s"))
    private val worker = Dispatchers.IO.limitedParallelism(1)

    var status by mutableStateOf(Status.LOADING); private set
    var wrongPassword by mutableStateOf(false); private set
    var readOnly by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)
    var content by mutableStateOf<Content?>(null); private set
    val pages get() = content?.pages.orEmpty()
    val anns get() = content?.anns.orEmpty()

    private val undoStack = ArrayDeque<Content>()
    private val redoStack = ArrayDeque<Content>()
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set

    private var toolState by mutableStateOf<Tool>(Tool.Select)
    var tool: Tool
        get() = toolState
        set(value) { toolState = value; selection = null; if (value != Tool.Select) selectedId = null }
    var selectedId by mutableStateOf<String?>(null)
    val selected get() = anns.firstOrNull { it.id == selectedId }
    var selection by mutableStateOf<TextSelection?>(null)
    var textRequest by mutableStateOf<TextRequest?>(null)
    var inkColor by mutableStateOf(EMBER)
    var lineWidth by mutableFloatStateOf(2f)
    var textColor = BLACK
    var fontSize = 14f

    var currentPage by mutableIntStateOf(0)
    /** Set to scroll the page view: page index and, for a search result, the place on it. */
    var scrollRequest by mutableStateOf<Pair<Int, Box?>?>(null)
    var hits by mutableStateOf<List<SearchHit>>(emptyList()); private set
    var hitIndex by mutableIntStateOf(0); private set
    var searched by mutableStateOf(false); private set
    private var searchJob: Job? = null

    private var password: String? = null
    private var savedContent: Content? = null
    private var saveJob: Job? = null

    init { open("") }

    fun open(password: String) {
        status = Status.LOADING
        scope.launch {
            try {
                val (loaded, render) = withContext(worker) {
                    val l = PdfFiles.import(file, password, dir)
                    l to runCatching { PdfFiles.renderCopy(l.base, dir) }.getOrDefault(l.base)
                }
                this@EditorSession.password = password.ifEmpty { null }
                // Protected by its author without a password to open it: show it, but respect the protection.
                readOnly = loaded.encrypted && password.isEmpty()
                content = Content(loaded.base, render, loaded.pages, loaded.anns).also { savedContent = it }
                status = if (loaded.pages.isEmpty()) Status.FAILED else Status.READY
            } catch (e: InvalidPasswordException) {
                wrongPassword = password.isNotEmpty()
                status = Status.LOCKED
            } catch (e: Exception) { status = Status.FAILED }
            catch (e: OutOfMemoryError) { status = Status.FAILED }
        }
    }

    // ---------- Changes ----------

    private fun show(new: Content) {
        if (new.base != content?.base) { selection = null; clearSearch(); synchronized(texts) { texts.clear() } }
        content = new
        if (new.anns.none { it.id == selectedId }) selectedId = null
        currentPage = currentPage.coerceIn(0, (new.pages.size - 1).coerceAtLeast(0))
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
        scheduleSave()
    }

    private fun commit(new: Content, before: Content? = content) {
        before?.let { undoStack.addLast(it) }
        while (undoStack.size > 60) undoStack.removeFirst()
        redoStack.clear()
        show(new)
    }

    fun undo() { val c = content ?: return; undoStack.removeLastOrNull()?.let { redoStack.addLast(c); show(it) } }
    fun redo() { val c = content ?: return; redoStack.removeLastOrNull()?.let { undoStack.addLast(c); show(it) } }

    fun add(vararg new: Ann) { val c = content ?: return; if (!readOnly) commit(c.copy(anns = c.anns + new)) }

    private fun replaced(c: Content, ann: Ann) = c.copy(anns = c.anns.map { if (it.id == ann.id) ann else it })

    /** While a finger moves or resizes an annotation: shown, but not in the undo history yet. */
    fun preview(ann: Ann) { content?.let { content = replaced(it, ann) } }

    /** The finger lifted: one undo step back to [before]. */
    fun finishDrag(before: Ann) {
        val c = content ?: return
        if (selected == before) return
        commit(c, replaced(c, before))
    }

    fun deleteSelected() { val c = content ?: return; commit(c.copy(anns = c.anns.filter { it.id != selectedId })) }

    fun markup(kind: MarkupKind, s: TextSelection? = selection) {
        s ?: return
        val color = if (kind == MarkupKind.HIGHLIGHT) HIGHLIGHT else inkColor
        add(MarkupAnn(newId(), s.page, color, kind, s.quads, if (kind == MarkupKind.HIGHLIGHT) HIGHLIGHT_OPACITY else 1f))
        selection = null
    }

    fun place(signature: Signature, page: PageInfo, at: Pt) {
        val ink = signature.toInk(page, at, minOf(170f, page.displayWidth * 0.4f))
        add(ink)
        tool = Tool.Select
        selectedId = ink.id
    }

    fun commitText(request: TextRequest, text: String, size: Float, color: Rgb) {
        textRequest = null
        val body = text.trimEnd()
        if (body.isBlank()) return
        fun box(page: PageInfo, at: Pt) = TextMetrics.measure(body, size).let { TextAnn(newId(), page.id, color, textBounds(it.x, it.y, at, page.rotation), body, size, page.rotation) }
        when (request) {
            is TextRequest.AddText -> { fontSize = size; textColor = color; finish(box(request.page, request.at)) }
            is TextRequest.AddNote -> finish(NoteAnn(newId(), request.page.id, NOTE_YELLOW, Box(request.at.x - NOTE_SIZE / 2, request.at.y - NOTE_SIZE / 2, NOTE_SIZE, NOTE_SIZE), body))
            is TextRequest.Edit -> {
                val c = content ?: return
                when (val a = request.ann) {
                    is TextAnn -> commit(replaced(c, TextMetrics.refit(a.copy(text = body, size = size, color = color))))
                    is NoteAnn -> commit(replaced(c, a.copy(text = body)))
                    else -> Unit
                }
            }
            is TextRequest.Replace -> {
                val area = Box.of(request.selection.quads.flatten()) ?: return
                val corner = screenTopLeft(area, request.page.rotation)
                // The text box has padding inside, so shift it out to line up with the words it replaces.
                val out = rotateCcw(Pt(-TEXT_PAD_X, TEXT_PAD_Y), request.page.rotation)
                val new = box(request.page, corner + out)
                add(RectAnn(newId(), request.page.id, WHITE, area.inset(-0.5f), 0f, WHITE, whiteout = true), new)
                selection = null
                selectedId = new.id
            }
        }
    }

    private fun finish(ann: Ann) { add(ann); tool = Tool.Select; selectedId = ann.id }

    // ---------- Pages ----------

    private fun editPages(block: (Content) -> Pair<PdfFiles.PageEdit, List<Ann>>) {
        val c = content ?: return
        if (busy || readOnly) return
        busy = true
        scope.launch {
            try {
                val new = withContext(worker) {
                    val (edit, anns) = block(c)
                    Content(edit.base, runCatching { PdfFiles.renderCopy(edit.base, dir) }.getOrDefault(edit.base), edit.pages, anns)
                }
                commit(new)
            } catch (e: Exception) { message = "The pages couldn't be changed: ${e.message}" }
            finally { busy = false }
        }
    }

    fun movePage(from: Int, to: Int) = editPages { c ->
        val order = c.pages.indices.toMutableList().apply { add(to, removeAt(from)) }
        PdfFiles.arrange(c.base, c.pages, order, dir) to c.anns
    }

    fun deletePage(index: Int) = editPages { c ->
        val gone = c.pages[index].id
        PdfFiles.arrange(c.base, c.pages, c.pages.indices.filter { it != index }, dir) to c.anns.filter { it.page != gone }
    }

    fun rotatePage(index: Int, delta: Int) = editPages { c -> PdfFiles.rotate(c.base, c.pages, index, delta, dir) to c.anns }
    fun insertBlank(at: Int) = editPages { c -> PdfFiles.insertBlank(c.base, c.pages, at, dir) to c.anns }
    fun insertPdf(at: Int, other: File) = editPages { c ->
        val loaded = try { PdfFiles.import(other, "", dir) } catch (e: InvalidPasswordException) { throw IOException("that PDF is password-protected.") }
        if (loaded.encrypted) throw IOException("that PDF is protected by its author.")
        PdfFiles.insert(c.base, c.pages, at, loaded, dir) to c.anns + loaded.anns
    }

    // ---------- Text ----------

    private val texts = LinkedHashMap<String, PageText>()
    private var textDoc: Pair<File, PDDocument>? = null // used on the worker only

    private fun readText(c: Content, index: Int): PageText? {
        if (textDoc?.first != c.base) {
            textDoc?.second?.close()
            textDoc = c.base to PdfFiles.load(c.base)
        }
        return runCatching { PageText.read(textDoc!!.second, index, c.pages[index]) }.getOrNull()
    }

    /** The page's text if it has been read; otherwise starts reading it. */
    fun text(index: Int): PageText? {
        val c = content ?: return null
        val page = c.pages.getOrNull(index) ?: return null
        synchronized(texts) { texts[page.id] }?.let { return it }
        scope.launch(worker) {
            if (synchronized(texts) { page.id in texts }) return@launch
            val t = readText(c, index) ?: return@launch
            synchronized(texts) {
                if (content?.base == c.base) { texts[page.id] = t; while (texts.size > 8) texts.remove(texts.keys.first()) }
            }
        }
        return null
    }

    fun select(index: Int, range: IntRange) {
        val t = text(index) ?: return
        val quads = t.quads(range)
        selection = if (quads.isEmpty()) null else TextSelection(pages[index].id, range, quads, t.text.substring(range), t.fontSize(range))
    }

    fun search(query: String) {
        clearSearch()
        val c = content ?: return
        if (query.isBlank()) return
        searchJob = scope.launch {
            c.pages.indices.forEach { i ->
                val found = withContext(worker) { readText(c, i)?.let { t -> t.find(query.trim()).map { SearchHit(i, t.quads(it)) } } }.orEmpty().filter { it.quads.isNotEmpty() }
                if (found.isNotEmpty()) {
                    val first = hits.isEmpty()
                    hits = hits + found
                    if (first) showHit(0)
                }
            }
            searched = true
        }
    }

    fun showHit(index: Int) {
        if (hits.isEmpty()) return
        hitIndex = (index + hits.size) % hits.size
        hits[hitIndex].let { scrollRequest = it.pageIndex to Box.of(it.quads.flatten()) }
    }

    fun clearSearch() { searchJob?.cancel(); hits = emptyList(); hitIndex = 0; searched = false }

    // ---------- Saving ----------

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch { delay(1500); save() }
    }

    /** Writes the changes to the library file. Safe to call at any time. */
    suspend fun save(): Boolean {
        val c = content ?: return true
        if (readOnly || c == savedContent) return true
        return try {
            withContext(worker) {
                val temp = File(file.parentFile, ".${file.name}.saving")
                try {
                    PdfFiles.export(c.base, c.pages, c.anns, temp, password = password)
                    if (!temp.renameTo(file)) throw IOException("the file couldn't be replaced.")
                } finally { temp.delete() }
                writePreview(c)
            }
            savedContent = c
            true
        } catch (e: Exception) { message = "Your changes couldn't be saved: ${e.message}"; false }
    }

    /** The picture for the document list. Not made for a PDF with a password: it would show what the password hides. */
    private fun writePreview(c: Content) {
        val page = c.pages.firstOrNull() ?: return
        if (password != null || c.anns.none { it.page == page.id }) return
        val image = pageBitmap(c.render, 0, c.anns, page, Previews.WIDTH) ?: return
        val out = Previews.file(cacheDir, file).apply { parentFile?.mkdirs() }
        runCatching { out.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }.onFailure { out.delete() }
    }

    suspend fun export(out: File, flatten: Boolean) {
        val c = content ?: return
        withContext(worker) {
            if (!flatten && readOnly) file.copyTo(out, overwrite = true)
            else PdfFiles.export(c.base, c.pages, c.anns, out, flatten, if (flatten) null else password)
        }
    }

    /** Saves, then removes the working files. */
    suspend fun close() {
        saveJob?.cancel()
        clearSearch()
        save()
        withContext(worker) {
            content?.let { if (!Previews.file(cacheDir, file).exists()) writePreview(it) }
            textDoc?.second?.close(); textDoc = null; dir.deleteRecursively()
        }
    }

    companion object { val EMBER = Rgb(0.91f, 0.455f, 0.231f) }
}
