package com.nico.tikload

import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var linkInput: EditText
    private lateinit var pasteButton: Button
    private lateinit var downloadButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView

    private var ready = false
    private var busy = false

    private val urlRegex = Regex("https?://\\S+")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        linkInput = findViewById(R.id.linkInput)
        pasteButton = findViewById(R.id.pasteButton)
        downloadButton = findViewById(R.id.downloadButton)
        progressBar = findViewById(R.id.progressBar)
        statusText = findViewById(R.id.statusText)

        pasteButton.setOnClickListener { pasteFromClipboard() }
        downloadButton.setOnClickListener { startDownload() }

        handleShareIntent(intent)
        initEngine()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val link = urlRegex.find(text)?.value ?: text
            linkInput.setText(link)
        }
    }

    private fun initEngine() {
        downloadButton.isEnabled = false
        statusText.text = "Download-Engine wird vorbereitet …"
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    YoutubeDL.getInstance().init(applicationContext)
                    FFmpeg.getInstance().init(applicationContext)
                    null
                } catch (e: Exception) {
                    e.message ?: e.toString()
                }
            }
            if (error == null) {
                ready = true
                downloadButton.isEnabled = true
                statusText.setText(R.string.status_idle)
            } else {
                statusText.text = "Engine konnte nicht starten: $error"
            }
        }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) {
            statusText.text = "Zwischenablage ist leer."
            return
        }
        linkInput.setText(urlRegex.find(text)?.value ?: text.trim())
    }

    private fun startDownload() {
        if (!ready || busy) return
        val raw = linkInput.text.toString()
        val url = urlRegex.find(raw)?.value
        if (url == null) {
            statusText.text = "Bitte einen gültigen Link einfügen."
            return
        }

        busy = true
        downloadButton.isEnabled = false
        progressBar.progress = 0
        statusText.text = "Lade herunter …"

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { download(url) }
            busy = false
            downloadButton.isEnabled = true
            result.fold(
                onSuccess = {
                    progressBar.progress = 100
                    statusText.text = "Fertig! Gespeichert in Movies/TikLoad:\n$it"
                },
                onFailure = {
                    statusText.text = "Fehler: ${it.message ?: it.toString()}"
                }
            )
        }
    }

    private fun download(url: String): Result<String> {
        return try {
            val dir = File(cacheDir, "dl")
            dir.deleteRecursively()
            dir.mkdirs()

            val request = YoutubeDLRequest(url)
            // Beste verfügbare Qualität (yt-dlp bevorzugt Streams ohne Wasserzeichen)
            request.addOption("-f", "bv*+ba/b")
            request.addOption("--merge-output-format", "mp4")
            request.addOption("--no-playlist")
            request.addOption("-o", dir.absolutePath + "/%(id)s.%(ext)s")

            YoutubeDL.getInstance().execute(request, null) { progress, _, _ ->
                runOnUiThread {
                    progressBar.progress = progress.toInt().coerceIn(0, 100)
                }
            }

            val file = dir.listFiles()
                ?.filter { it.isFile && it.extension.lowercase() in setOf("mp4", "mkv", "webm", "mov") }
                ?.maxByOrNull { it.length() }
                ?: return Result.failure(IllegalStateException("Keine Videodatei gefunden."))

            val name = saveToGallery(file)
            dir.deleteRecursively()
            Result.success(name)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun saveToGallery(file: File): String {
        val mime = when (file.extension.lowercase()) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            else -> "video/mp4"
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/TikLoad")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Speichern in die Galerie fehlgeschlagen.")
        resolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out) }
        } ?: throw IllegalStateException("Datei konnte nicht geschrieben werden.")

        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return file.name
    }
}
