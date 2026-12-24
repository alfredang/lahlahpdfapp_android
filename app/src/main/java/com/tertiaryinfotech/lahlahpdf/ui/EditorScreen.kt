package com.tertiaryinfotech.lahlahpdf.ui

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.tertiaryinfotech.lahlahpdf.data.SignatureStore
import com.tertiaryinfotech.lahlahpdf.editor.pageBitmap
import com.tertiaryinfotech.lahlahpdf.editor.EditorSession
import com.tertiaryinfotech.lahlahpdf.editor.PdfPageView
import com.tertiaryinfotech.lahlahpdf.editor.TextRequest
import com.tertiaryinfotech.lahlahpdf.editor.Tool
import com.tertiaryinfotech.lahlahpdf.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val palette = listOf("Ember" to EditorSession.EMBER, "Red" to Rgb(1f, 0.231f, 0.188f), "Blue" to Rgb(0f, 0.478f, 1f),
    "Black" to Rgb(0.11f, 0.106f, 0.098f), "Green" to Rgb(0.2f, 0.65f, 0.33f), "Purple" to Rgb(0.55f, 0.27f, 0.85f))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(session: EditorSession, signatures: SignatureStore, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val name = session.file.nameWithoutExtension
    var menu by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var showPages by remember { mutableStateOf(false) }
    var signing by remember { mutableStateOf(false) }

    if (signing) {
        SignaturesScreen(signatures, onPick = { signing = false; session.tool = Tool.Sign(it) }, onClose = { signing = false })
        return
    }

    /** Writes a copy to hand to another app. */
    fun export(flatten: Boolean, then: suspend (File) -> Unit) {
        scope.launch {
            try {
                val dir = File(context.cacheDir, "shared/" + newId()).apply { mkdirs() }
                val out = File(dir, if (flatten) "$name (signed, flattened).pdf" else "$name.pdf")
                session.export(out, flatten)
                then(out)
            } catch (e: Exception) { session.message = "The copy couldn't be created: ${e.message}" }
        }
    }
    val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) export(false) { f -> withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")!!.use { o -> f.inputStream().use { it.copyTo(o) } } } }
    }

    BackHandler {
        when {
            session.tool != Tool.Select -> session.tool = Tool.Select
            session.selectedId != null || session.selection != null -> { session.selectedId = null; session.selection = null }
            searching -> { searching = false; session.clearSearch() }
            else -> onClose()
        }
    }

    val ready = session.status == EditorSession.Status.READY
    Scaffold(
        containerColor = Brand.stage,
        topBar = {
            TopAppBar({ Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (ready) {
                        IconButton(session::undo, enabled = session.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                        IconButton({ searching = true }) { Icon(Icons.Filled.Search, "Find") }
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                            DropdownMenu(menu, { menu = false }) {
                                @Composable fun Item(label: String, icon: ImageVector, enabled: Boolean = true, action: () -> Unit) =
                                    DropdownMenuItem({ Text(label) }, { menu = false; action() }, leadingIcon = { Icon(icon, null) }, enabled = enabled)
                                Item("Redo", Icons.AutoMirrored.Filled.Redo, session.canRedo, session::redo)
                                Item("Pages", Icons.Filled.GridView) { showPages = true }
                                HorizontalDivider()
                                Item("Share PDF", Icons.Filled.Share) { export(false) { sharePdf(context, it) } }
                                Item("Share flattened copy", Icons.Filled.Lock, !session.readOnly) { export(true) { sharePdf(context, it) } }
                                Item("Save a copy", Icons.Filled.SaveAlt) { saveCopy.launch("$name.pdf") }
                                Item("Print", Icons.Filled.Print, !session.readOnly) { export(true) { print(context, it, name) } }
                            }
                        }
                    }
                }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Brand.panel))
        },
        bottomBar = { if (ready && !session.readOnly) BottomBar(session) { signing = true } },
    ) { p ->
        Box(Modifier.fillMaxSize().padding(p)) {
            when (session.status) {
                EditorSession.Status.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                EditorSession.Status.FAILED -> Text("This PDF couldn't be opened. It may be damaged.", Modifier.align(Alignment.Center).padding(32.dp))
                EditorSession.Status.LOCKED -> Unlock(session)
                EditorSession.Status.READY -> {
                    // Read here so the view redraws when any of them changes.
                    val state = listOf(session.content, session.selectedId, session.selection, session.hits, session.hitIndex, session.tool, session.scrollRequest, session.inkColor, session.lineWidth)
                    AndroidView({ PdfPageView(it, session) }, Modifier.fillMaxSize().testTag("pdfCanvas"), update = { state.size; it.update() })
                    if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                    Banner(session, searching, Modifier.align(Alignment.TopCenter)) { searching = false; session.clearSearch() }
                }
            }
        }
    }
    session.textRequest?.let { r -> TextDialog(session, r) }
    if (showPages) PagesSheet(session) { showPages = false }
    session.message?.let { text ->
        AlertDialog({ session.message = null }, text = { Text(text) }, confirmButton = { TextButton({ session.message = null }) { Text("OK") } })
    }
}

@Composable
private fun Banner(session: EditorSession, searching: Boolean, modifier: Modifier, onCloseSearch: () -> Unit) {
    val hint = session.tool.hint
    if (!searching && hint == null && !session.readOnly) return
    Surface(modifier.padding(12.dp), RoundedCornerShape(20.dp), Color.White, shadowElevation = 4.dp) {
        if (searching) {
            var query by remember { mutableStateOf("") }
            Row(Modifier.padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(query, { query = it }, Modifier.weight(1f).testTag("searchField"), placeholder = { Text("Find in PDF") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { session.search(query); defaultKeyboardAction(ImeAction.Done) }),
                    colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                if (session.hits.isNotEmpty()) {
                    Text("${session.hitIndex + 1}/${session.hits.size}", color = Brand.muted, fontSize = 14.sp)
                    IconButton({ session.showHit(session.hitIndex - 1) }) { Icon(Icons.Filled.KeyboardArrowUp, "Previous") }
                    IconButton({ session.showHit(session.hitIndex + 1) }) { Icon(Icons.Filled.KeyboardArrowDown, "Next") }
                } else if (session.searched) Text("No matches", color = Brand.muted, fontSize = 14.sp)
                IconButton(onCloseSearch) { Icon(Icons.Filled.Close, "Close search") }
            }
        } else Row(Modifier.padding(horizontal = 16.dp, vertical = if (hint == null) 10.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            if (hint != null) {
                Box(Modifier.size(8.dp).background(Brand.ember, CircleShape))
                Text(hint, Modifier.padding(start = 10.dp).weight(1f, fill = false), fontSize = 14.sp)
                TextButton({ session.tool = Tool.Select }) { Text("Done", fontWeight = FontWeight.Bold) }
            } else Text("This PDF is protected by its author. You can read it but not change it.", fontSize = 14.sp)
        }
    }
}

@Composable
private fun BarButton(label: String, icon: ImageVector, active: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(10.dp)).background(if (active) Brand.emberSoft else Color.Transparent).clickable(onClick = onClick)
        .semantics { selected = active }.widthIn(min = 62.dp).heightIn(min = 52.dp).padding(horizontal = 4.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        val color = if (active) Brand.emberInk else Brand.ink
        Icon(icon, null, Modifier.size(22.dp), color)
        Text(label, color = color, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun BottomBar(session: EditorSession, onSign: () -> Unit) {
    Surface(color = Brand.panel, shadowElevation = 6.dp) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val ann = session.selected
            val selection = session.selection
            when {
                ann != null -> {
                    if (ann is TextAnn || ann is NoteAnn) BarButton("Edit", Icons.Filled.Edit) { session.textRequest = TextRequest.Edit(ann) }
                    BarButton("Delete", Icons.Filled.Delete, onClick = session::deleteSelected)
                    Spacer(Modifier.weight(1f))
                    if (ann.movable) Text("Drag to move", color = Brand.muted, fontSize = 13.sp)
                    TextButton({ session.selectedId = null }) { Text("Done", fontWeight = FontWeight.Bold) }
                }
                selection != null && session.tool == Tool.Select -> {
                    val clipboard = LocalClipboardManager.current
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                        BarButton("Highlight", Icons.Filled.BorderColor) { session.markup(MarkupKind.HIGHLIGHT) }
                        BarButton("Underline", Icons.Filled.FormatUnderlined) { session.markup(MarkupKind.UNDERLINE) }
                        BarButton("Strike", Icons.Filled.FormatStrikethrough) { session.markup(MarkupKind.STRIKEOUT) }
                        BarButton("Edit text", Icons.Filled.EditNote) { session.pages.firstOrNull { it.id == selection.page }?.let { session.textRequest = TextRequest.Replace(it, selection) } }
                        BarButton("Copy", Icons.Filled.ContentCopy) { clipboard.setText(AnnotatedString(selection.text)); session.selection = null }
                    }
                }
                else -> {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                        @Composable fun T(label: String, icon: ImageVector, tool: Tool) =
                            BarButton(label, icon, session.tool == tool) { session.tool = if (session.tool == tool) Tool.Select else tool }
                        T("Highlight", Icons.Filled.BorderColor, Tool.Markup(MarkupKind.HIGHLIGHT))
                        T("Text", Icons.Filled.TextFields, Tool.Text)
                        T("Draw", Icons.Filled.Gesture, Tool.Draw)
                        T("Underline", Icons.Filled.FormatUnderlined, Tool.Markup(MarkupKind.UNDERLINE))
                        T("Strike", Icons.Filled.FormatStrikethrough, Tool.Markup(MarkupKind.STRIKEOUT))
                        T("Note", Icons.AutoMirrored.Filled.StickyNote2, Tool.Note)
                        T("Box", Icons.Filled.CropSquare, Tool.Rectangle)
                        StyleButton(session)
                    }
                    Spacer(Modifier.width(8.dp))
                    InkButton(onSign) { Icon(Icons.Filled.Draw, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Sign") }
                }
            }
        }
    }
}

@Composable
private fun Swatches(selected: Rgb, onPick: (Rgb) -> Unit) = Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), Arrangement.spacedBy(4.dp)) {
    palette.forEach { (name, color) ->
        IconButton({ onPick(color) }, Modifier.size(40.dp)) {
            Box(Modifier.size(30.dp).background(Color(color.argb()), CircleShape), Alignment.Center) { if (color == selected) Icon(Icons.Filled.Check, "$name, selected", Modifier.size(18.dp), Color.White) }
        }
    }
}

@Composable
private fun StyleButton(session: EditorSession) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarButton("Style", Icons.Filled.Palette) { open = true }
        DropdownMenu(open, { open = false }) {
            Swatches(session.inkColor) { session.inkColor = it }
            Text("Line width: ${session.lineWidth.toInt()} pt", Modifier.padding(horizontal = 16.dp), fontSize = 14.sp)
            Slider(session.lineWidth, { session.lineWidth = it }, Modifier.width(270.dp).padding(horizontal = 16.dp), valueRange = 1f..8f, steps = 6)
        }
    }
}

@Composable
private fun TextDialog(session: EditorSession, r: TextRequest) {
    var text by remember(r) { mutableStateOf(r.text) }
    val edited = (r as? TextRequest.Edit)?.ann as? TextAnn
    var size by remember(r) { mutableFloatStateOf(edited?.size ?: (r as? TextRequest.Replace)?.selection?.fontSize ?: session.fontSize) }
    var color by remember(r) { mutableStateOf(edited?.color ?: if (r is TextRequest.Replace) BLACK else session.textColor) }
    AlertDialog({ session.textRequest = null }, title = { Text(r.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().testTag("textField"), minLines = 3, maxLines = 8)
                if (!r.isNote) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Size ${size.toInt()} pt", Modifier.weight(1f))
                        IconButton({ size = (size - 1).coerceAtLeast(6f) }) { Icon(Icons.Filled.Remove, "Smaller") }
                        IconButton({ size = (size + 1).coerceAtMost(96f) }) { Icon(Icons.Filled.Add, "Larger") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) { Swatches(if (color == BLACK) palette[3].second else color) { color = it } }
                }
                if (r is TextRequest.Replace) Text("The selected words are covered with white and your text goes on top. This works best on a plain white background.", color = Brand.muted, fontSize = 13.sp)
            }
        },
        confirmButton = { TextButton({ session.commitText(r, text, size, color) }, enabled = text.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton({ session.textRequest = null }) { Text("Cancel") } })
}

@Composable
private fun Unlock(session: EditorSession) {
    var password by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Icon(Icons.Filled.Lock, null, Modifier.size(40.dp), Brand.emberInk)
        Text("This PDF is password-protected", fontWeight = FontWeight.Bold)
        OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { session.open(password) })
        if (session.wrongPassword) Text("That password didn't work.", color = MaterialTheme.colorScheme.error)
        InkButton({ session.open(password) }, enabled = password.isNotEmpty()) { Text("Unlock") }
    }
}

/** Page list: jump, reorder, rotate, delete, insert. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PagesSheet(session: EditorSession, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var insertAt by remember { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val temp = withContext(Dispatchers.IO) {
                runCatching { File.createTempFile("insert", ".pdf", context.cacheDir).also { f -> context.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } } } }.getOrNull()
            }
            if (temp != null) session.insertPdf(insertAt, temp) else session.message = "That file can't be read."
        }
    }
    ModalBottomSheet(onClose, containerColor = Brand.panel, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("Pages", Modifier.padding(horizontal = 20.dp), fontWeight = FontWeight.Bold, fontSize = 20.sp)
        if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            itemsIndexed(session.pages, key = { _, p -> p.id }) { i, page ->
                var menu by remember { mutableStateOf(false) }
                val enabled = !session.busy && !session.readOnly
                Row(Modifier.fillMaxWidth().clickable { session.scrollRequest = i to null; onClose() }.padding(horizontal = 20.dp, vertical = 6.dp).animateItem(), verticalAlignment = Alignment.CenterVertically) {
                    PageThumbnail(session, i, page)
                    Text("Page ${i + 1}", Modifier.weight(1f).padding(start = 16.dp))
                    IconButton({ session.movePage(i, i - 1) }, enabled = enabled && i > 0) { Icon(Icons.Filled.KeyboardArrowUp, "Move page ${i + 1} up") }
                    IconButton({ session.movePage(i, i + 1) }, enabled = enabled && i < session.pages.size - 1) { Icon(Icons.Filled.KeyboardArrowDown, "Move page ${i + 1} down") }
                    Box {
                        IconButton({ menu = true }, enabled = enabled) { Icon(Icons.Filled.MoreVert, "Page ${i + 1} options") }
                        DropdownMenu(menu, { menu = false }) {
                            @Composable fun Item(label: String, on: Boolean = true, action: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; action() }, enabled = on)
                            Item("Rotate left") { session.rotatePage(i, -90) }
                            Item("Rotate right") { session.rotatePage(i, 90) }
                            Item("Insert blank page after") { session.insertBlank(i + 1) }
                            Item("Insert PDF after") { insertAt = i + 1; picker.launch(arrayOf("application/pdf")) }
                            Item("Delete page", session.pages.size > 1) { session.deletePage(i) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageThumbnail(session: EditorSession, index: Int, page: PageInfo) {
    val render = session.content?.render
    val image by produceState<ImageBitmap?>(null, render, page) {
        value = render?.let { f -> withContext(Dispatchers.IO) { pageBitmap(f, index, session.anns, page, 160)?.asImageBitmap() } }
    }
    Box(Modifier.size(64.dp, 86.dp), Alignment.Center) {
        image?.let { Image(it, null, Modifier.fillMaxSize().testTag("pageThumbnail")) }
    }
}

private fun print(context: Context, file: File, name: String) {
    val adapter = object : PrintDocumentAdapter() {
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?) {
            if (cancel.isCanceled) callback.onLayoutCancelled()
            else callback.onLayoutFinished(PrintDocumentInfo.Builder("$name.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), old != new)
        }
        override fun onWrite(pages: Array<out PageRange>, out: ParcelFileDescriptor, cancel: CancellationSignal, callback: WriteResultCallback) {
            try {
                file.inputStream().use { i -> ParcelFileDescriptor.AutoCloseOutputStream(out).use { i.copyTo(it) } }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) { callback.onWriteFailed(e.message) }
        }
    }
    (context.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(name, adapter, null)
}
