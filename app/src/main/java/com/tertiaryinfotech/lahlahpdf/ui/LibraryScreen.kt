package com.tertiaryinfotech.lahlahpdf.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.tertiaryinfotech.lahlahpdf.AppModel
import com.tertiaryinfotech.lahlahpdf.pdf.PdfFiles
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

fun sharePdf(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(send, "Share PDF"))
}

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismiss, title = { Text(title) }, text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton({ onDone(name) }, enabled = name.isNotBlank()) { Text("Rename") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
fun LibraryScreen(model: AppModel) {
    val library = model.library
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importAndOpen) }
    var combining by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<File?>(null) }
    var deleting by remember { mutableStateOf<File?>(null) }

    Titled("LahLah PDF", actions = { IconButton(model::newBlank) { Icon(Icons.Filled.Add, "New blank PDF") } }) { p ->
        LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize().padding(p), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    InkButton({ picker.launch(arrayOf("application/pdf")) }, Modifier.weight(1f)) { Icon(Icons.Filled.FolderOpen, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Open PDF") }
                    CardButton({ combining = true }, Modifier.weight(1f)) { Icon(Icons.AutoMirrored.Filled.MergeType, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Combine") }
                }
            }
            if (library.files.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(vertical = 64.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No PDFs yet", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("Open a PDF to read, edit or sign it. The original file isn't changed.", color = Brand.muted, textAlign = TextAlign.Center)
                }
            }
            items(library.files, key = { it.path }) { file ->
                DocumentCard(model, file, onRename = { renaming = file }, onDelete = { deleting = file })
            }
        }
    }
    renaming?.let { f -> NameDialog("Rename", f.nameWithoutExtension, { renaming = null }) { library.rename(f, it); renaming = null } }
    deleting?.let { f ->
        AlertDialog({ deleting = null }, title = { Text("Delete “${f.nameWithoutExtension}”?") }, text = { Text("It is removed from LahLah PDF on this device.") },
            confirmButton = { TextButton({ library.delete(f); deleting = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
    if (combining) CombineDialog(model) { combining = false }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentCard(model: AppModel, file: File, onRename: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val version = model.library.version
    val modified = remember(file, version) { file.lastModified() }
    var menu by remember { mutableStateOf(false) }
    val image by produceState<ImageBitmap?>(null, file, version) { value = withContext(Dispatchers.IO) { model.library.thumbnail(file, 420) }?.asImageBitmap() }
    Column(Modifier.clip(RoundedCornerShape(12.dp)).combinedClickable(onLongClick = { menu = true }, onLongClickLabel = "Options") { model.open(file) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.77f).clip(RoundedCornerShape(12.dp)).background(Color.White).border(1.dp, Brand.hairline, RoundedCornerShape(12.dp)), Alignment.Center) {
            image?.let { Image(it, null, Modifier.fillMaxSize().testTag("thumbnail"), contentScale = ContentScale.Fit) } ?: Icon(Icons.Filled.PictureAsPdf, null, Modifier.size(40.dp), Brand.muted.copy(alpha = 0.4f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 8.dp, start = 4.dp)) {
                Text(file.nameWithoutExtension, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${DateFormat.getMediumDateFormat(context).format(Date(modified))} · ${Formatter.formatShortFileSize(context, file.length())}", color = Brand.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "Options for ${file.nameWithoutExtension}", tint = Brand.muted) }
                DropdownMenu(menu, { menu = false }) {
                    @Composable fun Item(label: String, action: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; action() })
                    Item("Share") { sharePdf(context, file) }
                    Item("Rename", onRename)
                    Item("Duplicate") { model.library.duplicate(file) }
                    Item("Delete", onDelete)
                }
            }
        }
    }
}

/** Merge several PDFs into one, in the order shown. */
@Composable
private fun CombineDialog(model: AppModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chosen = remember { mutableStateListOf<Pair<String, File>>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val temp = remember { File(context.cacheDir, "combine").apply { mkdirs() } }
    val close = { temp.deleteRecursively(); onClose() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch {
            uris.forEach { uri ->
                runCatching {
                    withContext(Dispatchers.IO) {
                        val out = File.createTempFile("in", ".pdf", temp)
                        context.contentResolver.openInputStream(uri)!!.use { i -> out.outputStream().use { i.copyTo(it) } }
                        val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                        (name ?: "PDF").removeSuffix(".pdf") to out
                    }
                }.onSuccess { chosen += it }.onFailure { error = "One of the files couldn't be read." }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Combine PDFs") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (chosen.isEmpty()) item { Text("Add two or more PDFs. They are combined in the order you add them.", color = Brand.muted) }
                itemsIndexed(chosen) { i, item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. ${item.first}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton({ chosen.add(i - 1, chosen.removeAt(i)) }, enabled = i > 0) { Icon(Icons.Filled.KeyboardArrowUp, "Move up") }
                        IconButton({ chosen.removeAt(i) }) { Icon(Icons.Filled.Close, "Remove") }
                    }
                }
                item { HorizontalDivider(Modifier.padding(vertical = 8.dp)); TextButton({ picker.launch(arrayOf("application/pdf")) }) { Icon(Icons.Filled.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("Add from files") } }
                itemsIndexed(model.library.files) { _, f ->
                    TextButton({ chosen += f.nameWithoutExtension to f }) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text(f.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            }
        },
        confirmButton = {
            TextButton({
                busy = true; error = null
                scope.launch {
                    val out = model.library.freeFile("Combined")
                    try {
                        withContext(Dispatchers.IO) { PdfFiles.merge(chosen.map { it.second }, out) }
                        model.library.refresh()
                        close()
                        model.open(out)
                    } catch (e: Exception) {
                        out.delete()
                        error = if (e is InvalidPasswordException) "One of the PDFs is password-protected." else "The PDFs couldn't be combined."
                    } finally { busy = false }
                }
            }, enabled = chosen.size > 1 && !busy) { Text(if (busy) "Combining…" else "Combine") }
        },
        dismissButton = { TextButton({ close() }, enabled = !busy) { Text("Cancel") } },
    )
}
