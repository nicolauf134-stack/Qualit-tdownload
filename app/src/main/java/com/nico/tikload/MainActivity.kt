package com.nico.tikload

import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioGroup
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
import java.net.URL

class MainActivity : AppCompatActivity() {

    private enum class Mode { VIDEO, AUDIO, SOUND }

    private data class Outcome(val names: List<String>, val folder: String, val note: String? = null)

    private lateinit var linkInput: EditText
    private lateinit var pasteButton: Button
    private lateinit var downloadButton: Button
    private lateinit var instaButton: Button
    private lateinit var modeGroup: RadioGroup
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView

    private var ready = false
    private var busy = false

    private val urlRegex = Regex("https?://\\S+")
    private val videoExtensions = setOf("mp4", "mkv", "webm", "mov")
    private val audioExtensions = setOf("m4a", "mp3", "opus", "ogg", "aac", "flac", "wav", "mka")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        linkInput = findViewById(R.id.linkInput)
        pasteButton = findViewById(R.id.pasteButton)
        downloadButton = findViewById(R.id.downloadButton)
        instaButton = findViewById(R.id.instaButton)
        modeGroup = findViewById(R.id.modeGroup)
        progressBar = findViewById(R.id.progressBar)
        statusText = findViewById(R.id.statusText)

        pasteButton.setOnClickListener { pasteFromClipboard() }
        downloadButton.setOnClickListener { startDownload() }
        instaButton.setOnClickListener { onInstagramButton() }

        handleShareIntent(intent)
        initEngine()
    }

    override fun onResume() {
        super.onResume()
        updateInstaButton()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    // ---------- Eingabe ----------

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            setLink(text)
        }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) {
            statusText.text = "Zwischenablage ist leer."
            return
        }
        setLink(text)
    }

    private fun setLink(text: String) {
        val link = urlRegex.find(text)?.value ?: text.trim()
        linkInput.setText(link)
        if (TikTokSound.isMusicUrl(link)) modeGroup.check(R.id.modeSound)
    }

    private fun currentMode() = when (modeGroup.checkedRadioButtonId) {
        R.id.modeAudio -> Mode.AUDIO
        R.id.modeSound -> Mode.SOUND
        else -> Mode.VIDEO
    }

    // ---------- Instagram ----------

    private fun updateInstaButton() {
        instaButton.text = if (InstagramCookies.isLoggedIn(this)) {
            "Instagram: angemeldet ✓ (tippen zum Abmelden)"
        } else {
            "Bei Instagram anmelden"
        }
    }

    private fun onInstagramButton() {
        if (InstagramCookies.isLoggedIn(this)) {
            InstagramCookies.logout(this)
            updateInstaButton()
            statusText.text = "Von Instagram abgemeldet."
        } else {
            startActivity(Intent(this, InstagramLoginActivity::class.java))
        }
    }

    // ---------- Engine ----------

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
            if (error != null) {
                statusText.text = "Engine konnte nicht starten: $error"
                return@launch
            }

            statusText.text = "yt-dlp wird aktualisiert …"
            val updateInfo = withContext(Dispatchers.IO) {
                try {
                    YoutubeDL.getInstance().updateYoutubeDL(
                        applicationContext,
                        YoutubeDL.UpdateChannel.STABLE
                    )
                    null
                } catch (e: Exception) {
                    "Update nicht möglich (${e.message ?: e}), nutze vorhandene Version."
                }
            }

            ready = true
            downloadButton.isEnabled = true
            statusText.text = updateInfo ?: getString(R.string.status_idle)
        }
    }

    // ---------- Download ----------

    private fun startDownload() {
        if (!ready || busy) return
        val url = urlRegex.find(linkInput.text.toString())?.value
        if (url == null) {
            statusText.text = "Bitte einen gültigen Link einfügen."
            return
        }
        val mode = currentMode()

        busy = true
        downloadButton.isEnabled = false
        progressBar.progress = 0
        statusText.text = "Lade herunter …"

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { download(url, mode) } }
            busy = false
            downloadButton.isEnabled = true
            result.fold(
                onSuccess = { o ->
                    progressBar.progress = 100
                    val head = if (o.names.size == 1) "Fertig!" else "Fertig! ${o.names.size} Dateien"
                    statusText.text = buildString {
                        append("$head Gespeichert in ${o.folder}:\n")
                        append(o.names.joinToString("\n"))
                        o.note?.let { append("\n\n").append(it) }
                    }
                },
                onFailure = { statusText.text = friendlyError(url, it) }
            )
        }
    }

    private fun download(url: String, mode: Mode): Outcome {
        val dir = File(cacheDir, "dl")
        dir.deleteRecursively()
        dir.mkdirs()
        try {
            // Kurzlinks (vm.tiktok.com) auflösen, um Sound-Links zu erkennen
            var target = url
            var page: String? = null
            if (isTikTok(url) && (mode == Mode.SOUND || isShortTikTok(url) || TikTokSound.isMusicUrl(url))) {
                try {
                    val (finalUrl, html) = TikTokSound.fetchPage(url)
                    target = finalUrl
                    page = html
                } catch (_: Exception) {
                    // yt-dlp löst den Link notfalls selbst auf
                }
            }

            if (TikTokSound.isMusicUrl(target)) return downloadSound(target, page, dir)

            return when (mode) {
                Mode.VIDEO -> Outcome(runYtDlp(target, audio = false, dir = dir).map { saveVideo(it) }, "Movies/TikLoad")
                Mode.AUDIO -> Outcome(runYtDlp(target, audio = true, dir = dir).map { saveAudio(it) }, "Music/TikLoad")
                Mode.SOUND -> Outcome(
                    runYtDlp(target, audio = true, dir = dir).map { saveAudio(it) },
                    "Music/TikLoad",
                    "Hinweis: Das war ein Video-Link, deshalb wurde der Ton des Videos gespeichert."
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun downloadSound(musicUrl: String, page: String?, dir: File): Outcome {
        showStatus("TikTok-Sound wird geladen …")
        val html = page ?: try {
            TikTokSound.fetchPage(musicUrl).second
        } catch (_: Exception) {
            null
        }
        val info = html?.let { TikTokSound.parse(it) }
        if (info != null) {
            try {
                val file = TikTokSound.download(info, dir) { showProgress(it) }
                return Outcome(listOf(saveAudio(file)), "Music/TikLoad")
            } catch (_: Exception) {
                // weiter mit Fallback
            }
        }

        // Fallback: Ton aus dem ersten Video, das diesen Sound nutzt
        dir.listFiles()?.forEach { it.delete() }
        showStatus("Sound-Datei nicht direkt verfügbar, nehme den Ton aus einem Video mit diesem Sound …")
        val files = runYtDlp(musicUrl, audio = true, dir = dir, firstOnly = true)
        return Outcome(
            files.map { saveAudio(it) },
            "Music/TikLoad",
            "Hinweis: TikTok hat die Sound-Datei nicht direkt herausgegeben. Der Ton stammt aus einem " +
                "Video mit diesem Sound und kann zusätzliche Geräusche enthalten."
        )
    }

    private fun runYtDlp(url: String, audio: Boolean, dir: File, firstOnly: Boolean = false): List<File> {
        val request = YoutubeDLRequest(url)
        if (audio) {
            // Beste Tonspur, ohne Neu-Kodierung extrahiert ("best" behält das Originalformat)
            request.addOption("-f", "ba/b")
            request.addOption("-x")
            request.addOption("--audio-format", "best")
            request.addOption("--audio-quality", "0")
        } else {
            // Höchste Auflösung, dann FPS, dann Bitrate; Bild und Ton nur zusammenfügen
            request.addOption("-f", "bv*+ba/b")
            request.addOption("-S", "res,fps,br")
            request.addOption("--merge-output-format", "mp4")
        }
        if (firstOnly) request.addOption("--playlist-items", "1") else request.addOption("--no-playlist")
        request.addOption("--no-mtime")
        request.addOption("-o", dir.absolutePath + "/%(title).60B [%(id)s].%(ext)s")

        if (isInstagram(url)) {
            val cookies = InstagramCookies.file(this)
            if (cookies.exists()) request.addOption("--cookies", cookies.absolutePath)
        }

        YoutubeDL.getInstance().execute(request, null) { progress, _, _ ->
            showProgress(progress.toInt())
        }

        val exts = if (audio) audioExtensions else videoExtensions
        val files = dir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in exts }
            ?.sortedBy { it.name }
            .orEmpty()
        if (files.isEmpty()) throw IllegalStateException("Keine Datei gefunden.")
        return files
    }

    // ---------- Speichern ----------

    private fun saveVideo(file: File): String {
        val mime = when (file.extension.lowercase()) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            else -> "video/mp4"
        }
        return saveToMedia(file, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/TikLoad", mime, isAudio = false)
    }

    private fun saveAudio(file: File): String {
        val mime = when (file.extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "opus", "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "mka" -> "audio/x-matroska"
            else -> "audio/mpeg"
        }
        return saveToMedia(file, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "Music/TikLoad", mime, isAudio = true)
    }

    private fun saveToMedia(file: File, collection: Uri, relPath: String, mime: String, isAudio: Boolean): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (isAudio) put(MediaStore.Audio.AudioColumns.IS_MUSIC, 1)
        }
        val resolver = contentResolver
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("Speichern fehlgeschlagen.")
        resolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out) }
        } ?: throw IllegalStateException("Datei konnte nicht geschrieben werden.")

        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return file.name
    }

    // ---------- Hilfen ----------

    private fun showStatus(text: String) = runOnUiThread { statusText.text = text }

    private fun showProgress(p: Int) = runOnUiThread { progressBar.progress = p.coerceIn(0, 100) }

    private fun hostOf(url: String) = try {
        URL(url).host.orEmpty().lowercase()
    } catch (_: Exception) {
        ""
    }

    private fun isInstagram(url: String) = hostOf(url).endsWith("instagram.com")

    private fun isTikTok(url: String) = hostOf(url).endsWith("tiktok.com")

    private fun isShortTikTok(url: String) = hostOf(url).let { it.startsWith("vm.") || it.startsWith("vt.") } && isTikTok(url)

    private fun friendlyError(url: String, e: Throwable): String {
        val msg = e.message ?: e.toString()
        val lower = msg.lowercase()
        val instaBlocked = listOf("login", "cookies", "rate-limit", "impersonat", "401").any { it in lower }
        if (isInstagram(url) && instaBlocked) {
            return if (InstagramCookies.isLoggedIn(this)) {
                "Instagram hat den Download blockiert. Die Anmeldung ist evtl. abgelaufen: " +
                    "unten abmelden, neu anmelden und nochmal versuchen."
            } else {
                "Instagram verlangt eine Anmeldung. Tippe unten auf „Bei Instagram anmelden“ " +
                    "und versuch es dann nochmal."
            }
        }
        if ("unsupported url" in lower) return "Dieser Link wird nicht unterstützt."
        return "Fehler: " + (msg.lines().lastOrNull { it.isNotBlank() } ?: msg)
    }
}
