package dev.vis.booru.data

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * Shares cookies between the app's HTTP client and the in-app browser ([android.webkit.WebView]),
 * so a bot check passed or a sign-in made in "See page" also lets the app's requests through.
 *
 * Only sites opened in "See page" take part, so ordinary browsing never wakes WebView up (it is slow
 * to start). WebView can be missing or updating; then this behaves as if there were no cookies.
 */
object WebCookies : CookieJar {

    private var prefs: SharedPreferences? = null
    @Volatile private var hosts: Set<String> = emptySet()

    private val manager: CookieManager? by lazy { runCatching { CookieManager.getInstance() }.getOrNull() }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("web_cookies", Context.MODE_PRIVATE)
        hosts = prefs?.getStringSet(KEY, null).orEmpty().toSet()
    }

    /** Called when "See page" opens [url]: from then on the app and the browser share that site's cookies. */
    fun remember(url: String) {
        val host = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase() ?: return
        if (host in hosts) return
        hosts = hosts + host
        prefs?.edit()?.putStringSet(KEY, hosts)?.apply()
    }

    private fun shared(url: HttpUrl): Boolean {
        val h = url.host
        return hosts.any { it == h || h.endsWith(".$it") || it.endsWith(".$h") }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!shared(url)) return emptyList()
        val header = runCatching { manager?.getCookie(url.toString()) }.getOrNull() ?: return emptyList()
        return header.split(';').mapNotNull { Cookie.parse(url, it.trim()) }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!shared(url)) return
        val m = manager ?: return
        runCatching { cookies.forEach { m.setCookie(url.toString(), it.toString()) } }
    }

    /** True once the browser holds a Cloudflare clearance for [url]; it only works with the browser's user agent. */
    fun hasClearance(url: HttpUrl): Boolean = shared(url) &&
        runCatching { manager?.getCookie(url.toString())?.contains("cf_clearance=") == true }.getOrDefault(false)

    fun flush() { runCatching { manager?.flush() } }

    private const val KEY = "hosts"
}
