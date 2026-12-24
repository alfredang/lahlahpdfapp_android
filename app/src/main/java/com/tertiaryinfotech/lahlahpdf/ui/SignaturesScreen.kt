package com.tertiaryinfotech.lahlahpdf.ui

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tertiaryinfotech.lahlahpdf.data.SignatureStore
import com.tertiaryinfotech.lahlahpdf.model.Pt
import com.tertiaryinfotech.lahlahpdf.model.SIGNATURE_INK
import com.tertiaryinfotech.lahlahpdf.model.Signature
import com.tertiaryinfotech.lahlahpdf.model.smooth
import com.tertiaryinfotech.lahlahpdf.model.thin
import java.util.Date

private val inkColor = Color(SIGNATURE_INK.argb())

private fun DrawScope.stroke(points: List<Pt>, width: Float) {
    val p = points.firstOrNull() ?: return
    val path = Path().apply { moveTo(p.x, p.y); if (points.size == 1) lineTo(p.x + 0.1f, p.y); points.drop(1).forEach { lineTo(it.x, it.y) } }
    drawPath(path, inkColor, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun SignaturePreview(s: Signature, modifier: Modifier) = Canvas(modifier) {
    val w = minOf(size.width, size.height * s.aspectRatio)
    val h = w / s.aspectRatio
    val o = Offset((size.width - w) / 2, (size.height - h) / 2)
    s.strokes.forEach { st -> stroke(st.map { Pt(o.x + it.x * w, o.y + it.y * h) }, 2.dp.toPx()) }
}

/** Saved signatures. With [onPick] (from a document's Sign button) tapping one starts placing it. */
@Composable
fun SignaturesScreen(store: SignatureStore, onPick: ((Signature) -> Unit)?, onClose: (() -> Unit)?) {
    var drawing by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Signature?>(null) }
    val context = LocalContext.current
    if (drawing) {
        SignaturePad(onCancel = { drawing = false }) { s -> store.save(s); drawing = false; onPick?.invoke(s) }
        return
    }
    if (onClose != null) BackHandler(onBack = onClose)
    Titled(if (onPick == null) "Signatures" else "Choose a signature",
        navigation = { if (onClose != null) IconButton(onClose) { Icon(Icons.Filled.Close, "Close") } },
        actions = { IconButton({ drawing = true }) { Icon(Icons.Filled.Add, "New signature") } }) { p ->
        if (store.signatures.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(p).padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Text("No signatures yet", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.height(6.dp))
                Text("Draw your signature once, then place it on any PDF.", color = Brand.muted, textAlign = TextAlign.Center)
                Spacer(Modifier.height(18.dp))
                InkButton({ drawing = true }) { Text("Draw signature") }
            }
        } else LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize().padding(p), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(store.signatures, key = { it.id }) { s ->
                var menu by remember { mutableStateOf(false) }
                val shape = RoundedCornerShape(12.dp)
                Column(Modifier.clip(shape).clickable(enabled = onPick != null) { onPick?.invoke(s) }) {
                    SignaturePreview(s, Modifier.fillMaxWidth().height(96.dp).background(Color.White, shape).border(1.dp, Brand.hairline, shape).padding(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(4.dp)) {
                            Text(s.name, fontWeight = FontWeight.Medium, maxLines = 1)
                            Text(DateFormat.getMediumDateFormat(context).format(Date(s.createdMillis)), color = Brand.muted, fontSize = 12.sp)
                        }
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "Options for ${s.name}", tint = Brand.muted) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = s })
                                DropdownMenuItem({ Text("Delete") }, { menu = false; store.delete(s) })
                            }
                        }
                    }
                }
            }
        }
    }
    renaming?.let { s -> NameDialog("Rename signature", s.name, { renaming = null }) { store.save(s.copy(name = it.trim())); renaming = null } }
}

@OptIn(ExperimentalComposeUiApi::class) // historical points, for smooth strokes
@Composable
private fun SignaturePad(onCancel: () -> Unit, onSave: (Signature) -> Unit) {
    val strokes = remember { mutableStateListOf<List<Pt>>() }
    var current by remember { mutableStateOf<List<Pt>>(emptyList()) }
    var name by remember { mutableStateOf("My signature") }
    BackHandler(onBack = onCancel)
    Titled("Draw your signature", navigation = { IconButton(onCancel) { Icon(Icons.Filled.Close, "Cancel") } },
        actions = { TextButton({ Signature.make(name, strokes.toList())?.let(onSave) }, enabled = strokes.isNotEmpty()) { Text("Save", fontWeight = FontWeight.Bold) } }) { p ->
        Column(Modifier.fillMaxSize().padding(p).imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val shape = RoundedCornerShape(16.dp)
            Box(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp).fillMaxHeight().clip(shape).background(Color.White).border(1.dp, Brand.hairline, shape)
                .testTag("signaturePad").semantics { contentDescription = "Signature area" }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        var points = listOf(Pt(down.position.x, down.position.y))
                        current = points
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            points = points + change.historical.map { Pt(it.position.x, it.position.y) } + Pt(change.position.x, change.position.y)
                            current = points
                            change.consume()
                            if (!change.pressed) break
                        }
                        strokes += points
                        current = emptyList()
                    }
                }) {
                Canvas(Modifier.fillMaxSize()) {
                    val y = size.height - 64.dp.toPx()
                    drawLine(Color.LightGray, Offset(32.dp.toPx(), y), Offset(size.width - 32.dp.toPx(), y), 1.dp.toPx())
                    (strokes + listOf(current)).forEach { stroke(smooth(thin(it, 2f)), 3.dp.toPx()) }
                }
                if (strokes.isEmpty() && current.isEmpty()) Text("Sign here", Modifier.align(Alignment.BottomCenter).padding(bottom = 74.dp), Color.Gray, 18.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it }, Modifier.weight(1f), label = { Text("Name") }, singleLine = true)
                CardButton({ strokes.removeAt(strokes.lastIndex) }, enabled = strokes.isNotEmpty()) { Text("Undo") }
                CardButton({ strokes.clear() }, enabled = strokes.isNotEmpty()) { Text("Clear") }
            }
        }
    }
}
