package com.nico.tikload

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lädt TikTok-Sounds (Links der Form tiktok.com/music/...-1234567890) direkt als
 * Original-Audiodatei. Die Sound-Seite enthält eine "playUrl", die auf die Datei zeigt.
 */
object TikTokSound {

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    data class Info(val title: String, val author: String, val playUrl: String)

    init {
        // Cookies über Weiterleitungen hinweg behalten (TikTok setzt beim ersten Aufruf welche).
        if (java.net.CookieHandler.getDefault() == null) {
            java.net.CookieHandler.setDefault(java.net.CookieManager())
        }
    }

    fun isMusicUrl(url: String) = url.contains("tiktok.com/music/", ignoreCase = true)

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.8")
            setRequestProperty("Referer", "https://www.tiktok.com/")
        }

    /** Folgt Weiterleitungen (z. B. vm.tiktok.com) und liefert Ziel-URL und HTML. */
    fun fetchPage(url: String): Pair<String, String> {
        val conn = open(url)
        try {
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            return conn.url.toString() to html
        } finally {
            conn.disconnect()
        }
    }

    fun parse(html: String): Info? {
        val script = Regex(
            "<script[^>]*id=\"__UNIVERSAL_DATA_FOR_REHYDRATION__\"[^>]*>(.*?)</script>",
            RegexOption.DOT_MATCHES_ALL
        ).find(html)?.groupValues?.get(1)

        if (script != null) {
            try {
                val music = JSONObject(script)
                    .optJSONObject("__DEFAULT_SCOPE__")
                    ?.optJSONObject("webapp.music-detail")
                    ?.optJSONObject("musicInfo")
                    ?.optJSONObject("music")
                val play = music?.optString("playUrl").orEmpty()
                if (music != null && play.startsWith("http")) {
                    return Info(
                        music.optString("title", "TikTok-Sound"),
                        music.optString("authorName", ""),
                        play
                    )
                }
            } catch (_: Exception) {
                // weiter mit Fallback
            }
        }

        // Fallback: erste playUrl irgendwo auf der Seite
        val raw = Regex("\"playUrl\"\\s*:\\s*\"(https?:[^\"]+)\"").find(html)?.groupValues?.get(1)
            ?: return null
        val play = try {
            JSONObject("{\"u\":\"$raw\"}").getString("u")
        } catch (_: Exception) {
            raw.replace("\\u002F", "/")
        }
        return Info("TikTok-Sound", "", play)
    }

    fun download(info: Info, dir: File, onProgress: (Int) -> Unit): File {
        val conn = open(info.playUrl)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Sound-Server antwortet mit $code")

            val type = conn.contentType.orEmpty().lowercase()
            val ext = when {
                "mp4" in type || "m4a" in type || "aac" in type -> "m4a"
                "ogg" in type || "opus" in type -> "ogg"
                else -> "mp3"
            }
            val base = sanitize(listOf(info.title, info.author).filter { it.isNotBlank() }.joinToString(" - "))
                .ifBlank { "TikTok-Sound" }
            val out = File(dir, "$base.$ext")

            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done * 100 / total).toInt())
                    }
                }
            }

            if (out.length() < 2048) {
                out.delete()
                throw IllegalStateException("TikTok liefert für diesen Sound keine Datei.")
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    private fun sanitize(s: String) =
        s.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
}
