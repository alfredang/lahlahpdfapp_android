package com.tertiaryinfotech.lahlahpdf.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tertiaryinfotech.lahlahpdf.AppModel
import com.tertiaryinfotech.lahlahpdf.BuildConfig
import com.tertiaryinfotech.lahlahpdf.R
import java.net.URLEncoder

@Composable
fun RootScreen(model: AppModel) {
    val session = model.session
    if (session != null) {
        // A fresh screen for each document.
        key(session) { EditorScreen(session, model.signatures, onClose = model::closeSession) }
    } else {
        Tabs(model)
    }
    model.message?.let { text ->
        AlertDialog(onDismissRequest = { model.message = null }, text = { Text(text) },
            confirmButton = { TextButton({ model.message = null }) { Text("OK") } })
    }
}

@Composable
private fun Tabs(model: AppModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        containerColor = Brand.sand,
        bottomBar = {
            NavigationBar(containerColor = Brand.panel) {
                listOf("Documents" to Icons.Filled.PictureAsPdf, "Signatures" to Icons.Filled.Draw,
                    "Feedback" to Icons.AutoMirrored.Filled.Chat, "About" to Icons.Filled.Info).forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(tab == i, { tab = i }, { Icon(icon, null) }, label = { Text(label, fontSize = 12.sp, maxLines = 1) })
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding()).consumeWindowInsets(WindowInsets.navigationBars)) {
            when (tab) {
                0 -> LibraryScreen(model)
                1 -> SignaturesScreen(model.signatures, onPick = null, onClose = null)
                2 -> FeedbackScreen()
                else -> AboutScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Titled(title: String, navigation: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (PaddingValues) -> Unit) = Scaffold(
    containerColor = Brand.sand,
    topBar = { TopAppBar({ Text(title, fontWeight = FontWeight.Bold) }, navigationIcon = navigation, actions = actions, colors = TopAppBarDefaults.topAppBarColors(containerColor = Brand.sand)) },
    content = content,
)

@Composable
private fun FeedbackScreen() {
    val uri = LocalUriHandler.current
    var title by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    Titled("Feedback") { p ->
        Column(Modifier.fillMaxSize().padding(p).imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("We'd love your feedback", fontWeight = FontWeight.Bold, fontSize = 22.sp)
            OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true)
            OutlinedTextField(message, { message = it }, Modifier.fillMaxWidth(), label = { Text("Message") }, minLines = 5)
            InkButton({
                val body = (if (title.isNotBlank()) "*${title.trim()}*\n" else "") + message.trim()
                runCatching { uri.openUri("https://wa.me/6588666375?text=" + URLEncoder.encode(body, "UTF-8")) }
            }, enabled = title.isNotBlank() || message.isNotBlank()) {
                Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Send via WhatsApp")
            }
            Text("Opens WhatsApp with your message ready to send. Your documents are never attached.", color = Brand.muted, fontSize = 14.sp)
        }
    }
}

@Composable
private fun AboutScreen() {
    val uri = LocalUriHandler.current
    @Composable fun Section(content: @Composable ColumnScope.() -> Unit) =
        Card(colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.White)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    @Composable fun Link(label: String, url: String) = TextButton({ runCatching { uri.openUri(url) } }, Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) { Text(label, Modifier.fillMaxWidth()) }
    Titled("About") { p ->
        Column(Modifier.fillMaxSize().padding(p).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Section {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(72.dp))
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("LahLah PDF", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        Text("Read, edit, combine and sign PDFs.", color = Brand.muted)
                    }
                }
                Text("Your PDFs and signatures stay on this device. There is no account, and nothing is uploaded.", color = Brand.muted, fontSize = 14.sp)
            }
            Section {
                Text("Developer", fontWeight = FontWeight.Bold)
                Text("Tertiary Infotech Academy Pte. Ltd.")
                Link("tertiaryinfotech.com", "https://www.tertiaryinfotech.com")
            }
            Section {
                Link("Privacy Policy", "https://www.tertiaryinfotech.com/privacy")
                Link("Terms", "https://www.tertiaryinfotech.com/terms")
                Row { Text("Version", Modifier.weight(1f)); Text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = Brand.muted) }
            }
        }
    }
}
