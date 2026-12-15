package com.nico.tikload

import android.content.Context
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/** Speichert die Instagram-Sitzung als Cookie-Datei, die yt-dlp lesen kann. */
object InstagramCookies {

    fun file(ctx: Context) = File(ctx.filesDir, "instagram_cookies.txt")

    fun isLoggedIn(ctx: Context): Boolean {
        val f = file(ctx)
        return f.exists() && f.readText().contains("\tsessionid\t")
    }

    fun save(ctx: Context, cookieHeader: String?): Boolean {
        if (cookieHeader.isNullOrBlank()) return false
        val pairs = cookieHeader.split(";").map { it.trim() }.filter { it.contains("=") }
        if (pairs.none { it.startsWith("sessionid=") }) return false

        val expiry = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
        val text = buildString {
            append("# Netscape HTTP Cookie File\n")
            for (p in pairs) {
                val name = p.substringBefore("=")
                val value = p.substringAfter("=")
                append(".instagram.com\tTRUE\t/\tTRUE\t$expiry\t$name\t$value\n")
            }
        }
        file(ctx).writeText(text)
        return true
    }

    fun logout(ctx: Context) {
        file(ctx).delete()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}

class InstagramLoginActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        val info = TextView(this).apply {
            text = "Melde dich bei Instagram an. Danach schließt sich dieses Fenster automatisch, " +
                "sonst auf „Fertig“ tippen."
            setPadding(pad, pad, pad, pad / 2)
        }
        val done = Button(this).apply { text = "Fertig" }
        web = WebView(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(info, LinearLayout.LayoutParams(match, wrap))
            addView(done, LinearLayout.LayoutParams(match, wrap).apply { setMargins(pad, 0, pad, pad / 2) })
            addView(web, LinearLayout.LayoutParams(match, 0, 1f))
        }
        setContentView(root)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(web, true)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.userAgentString = web.settings.userAgentString.replace("; wv", "")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                tryFinish()
            }
        }

        done.setOnClickListener {
            if (!tryFinish()) {
                Toast.makeText(this, "Noch nicht angemeldet.", Toast.LENGTH_SHORT).show()
            }
        }

        web.loadUrl("https://www.instagram.com/accounts/login/")
    }

    private fun tryFinish(): Boolean {
        if (finished) return true
        val cm = CookieManager.getInstance()
        cm.flush()
        val ok = InstagramCookies.save(this, cm.getCookie("https://www.instagram.com"))
        if (ok) {
            finished = true
            Toast.makeText(this, "Instagram verbunden ✓", Toast.LENGTH_SHORT).show()
            finish()
        }
        return ok
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
