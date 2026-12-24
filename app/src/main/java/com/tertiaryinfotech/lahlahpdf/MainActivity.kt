package com.tertiaryinfotech.lahlahpdf

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tertiaryinfotech.lahlahpdf.data.Library
import com.tertiaryinfotech.lahlahpdf.data.SignatureStore
import com.tertiaryinfotech.lahlahpdf.editor.EditorSession
import com.tertiaryinfotech.lahlahpdf.pdf.PdfFiles
import com.tertiaryinfotech.lahlahpdf.pdf.TextMetrics
import com.tertiaryinfotech.lahlahpdf.ui.LahLahTheme
import com.tertiaryinfotech.lahlahpdf.ui.RootScreen
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class LahLahPdfApp : Application() {
    /** Outlives the screens, so a save that has started always finishes. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(this)
        TextMetrics.init(this)
        // Working files from a session that didn't close cleanly.
        File(cacheDir, "editing").deleteRecursively()
        File(cacheDir, "shared").deleteRecursively()
    }
}

class AppModel(app: Application) : AndroidViewModel(app) {
    private val appScope = (app as LahLahPdfApp).scope
    val library = Library(app)
    val signatures = SignatureStore(app)
    var session by mutableStateOf<EditorSession?>(null); private set
    var message by mutableStateOf<String?>(null)

    fun open(file: File) {
        session?.let { old -> appScope.launch { old.close() } }
        session = EditorSession(file, getApplication<Application>().cacheDir, appScope)
    }

    fun closeSession() {
        val old = session ?: return
        session = null
        appScope.launch {
            old.close()
            old.message?.let { message = it }
            library.refresh()
        }
    }

    fun saveNow() { session?.let { s -> appScope.launch { s.save() } } }

    fun importAndOpen(uri: Uri) {
        viewModelScope.launch {
            try { open(withContext(Dispatchers.IO) { library.import(uri) }) }
            catch (e: Exception) { message = "That file couldn't be opened. ${e.message ?: ""}".trim() }
        }
    }

    fun newBlank() {
        viewModelScope.launch {
            val file = library.freeFile("Untitled")
            withContext(Dispatchers.IO) { PdfFiles.blank(file) }
            library.refresh()
            open(file)
        }
    }

    override fun onCleared() { closeSession() }
}

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        setContent { LahLahTheme { RootScreen(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStop() {
        super.onStop()
        model.saveNow()
    }

    /** A PDF opened or shared from another app. */
    private fun handle(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        } ?: return
        // Only files another app chose to share, never a path inside this app.
        if (uri.scheme == "content" && uri.authority != "$packageName.fileprovider") model.importAndOpen(uri)
    }
}
