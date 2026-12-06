package dev.vis.booru.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException

/** The "Private connections" settings. */
data class NetConfig(
    val on: Boolean = false,
    val provider: DnsProvider = DnsProvider.CLOUDFLARE,
    /** Send everything through a SOCKS5 proxy: Tor (Orbot) unless the address is changed. */
    val proxy: Boolean = false,
    val proxyAddress: String = PrivateNet.TOR_ADDRESS,
) {
    val usesProxy: Boolean get() = on && proxy

    /** Host and port of the proxy; an unusable address falls back to Orbot's. */
    val proxyHostPort: Pair<String, Int> get() {
        val text = proxyAddress.trim().ifEmpty { PrivateNet.TOR_ADDRESS }
        val port = text.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 }
        val host = text.substringBeforeLast(':').removePrefix("[").removeSuffix("]").trim()
        return if (port == null || host.isEmpty()) "127.0.0.1" to 9050 else host to port
    }
}

/** One server's standing in "Check protection". [hidden] is null when it couldn't be looked up. */
data class HostProtection(val host: String, val hidden: Boolean?)

data class Protection(
    val summary: String,
    val hosts: List<HostProtection> = emptyList(),
    val ok: Boolean = true,
)

/**
 * Private connections: when on, nothing the app does on the network goes through Android's own
 * network services or is readable by the network it travels over.
 *
 *  - Names are looked up over encrypted DNS inside the app ([DohResolver]), never by Android's resolver.
 *  - The site's name inside the TLS handshake is encrypted where the site supports it ([PrivateTls]).
 *  - Downloads, update checks and the in-app browser use the same connections instead of Android's
 *    download manager and WebView's own networking ([PrivateDownloads], [WebPrivacy]).
 *  - Optionally everything goes through Tor or another SOCKS5 proxy, which also hides the servers'
 *    addresses from the network.
 *
 * It fails closed: if the encrypted route doesn't work, the request fails rather than going out the
 * ordinary way.
 *
 * The settings live in SharedPreferences rather than DataStore so they are known before the first
 * request of a cold start.
 */
object PrivateNet {
    const val TOR_ADDRESS = "127.0.0.1:9050"

    private var prefs: SharedPreferences? = null
    private val _config = MutableStateFlow(NetConfig())
    val config: StateFlow<NetConfig> = _config.asStateFlow()

    val on: Boolean get() = _config.value.on

    /** The resolver of the current private client; null when off or when the proxy resolves names. */
    @Volatile var resolver: DohResolver? = null
        private set

    private var onChange: ((NetConfig) -> Unit)? = null

    fun init(context: Context) {
        val p = context.getSharedPreferences("network", Context.MODE_PRIVATE)
        prefs = p
        _config.value = NetConfig(
            on = p.getBoolean("private", false),
            provider = runCatching { DnsProvider.valueOf(p.getString("provider", null).orEmpty()) }.getOrDefault(DnsProvider.CLOUDFLARE),
            proxy = p.getBoolean("proxy", false),
            proxyAddress = p.getString("proxy_address", null) ?: TOR_ADDRESS,
        )
    }

    /** Called with the settings now and after every change. */
    fun attach(listener: (NetConfig) -> Unit) {
        onChange = listener
        listener(_config.value)
    }

    fun update(transform: (NetConfig) -> NetConfig) {
        val next = transform(_config.value)
        if (next == _config.value) return
        // commit, not apply: the setting must survive the app being killed right after the tap.
        prefs?.edit()
            ?.putBoolean("private", next.on)
            ?.putString("provider", next.provider.name)
            ?.putBoolean("proxy", next.proxy)
            ?.putString("proxy_address", next.proxyAddress)
            ?.commit()
        _config.value = next
        onChange?.invoke(next)
    }

    /** [base] as it is, or rebuilt for private connections. */
    fun client(base: OkHttpClient, c: NetConfig): OkHttpClient {
        if (!c.on) { resolver = null; return base }
        val b = base.newBuilder()
        if (c.proxy) {
            resolver = null
            val (host, port) = c.proxyHostPort
            // A SOCKS5 proxy is handed the site's name and looks it up itself, so no lookup happens here at all.
            b.proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(host, port)))
            b.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    throw UnknownHostException("Lookups go through the proxy")
            })
            b.sslSocketFactory(PrivateTls.socketFactory { null }, PrivateTls.trustManager)
        } else {
            val doh = DohResolver(c.provider, PrivateTls.socketFactory { null }, PrivateTls.trustManager)
            resolver = doh
            b.dns(doh)
            b.sslSocketFactory(PrivateTls.socketFactory(doh::ech), PrivateTls.trustManager)
            b.addInterceptor(EchRetry(doh))
        }
        return b.build()
    }

    /**
     * A site answers "ECH rejected" when the keys it was sent are out of date. Ask for its current
     * keys and try once more; if it still refuses, the request fails. It is never retried with the
     * site's name in the clear.
     */
    private class EchRetry(private val doh: DohResolver) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            return try {
                chain.proceed(request)
            } catch (e: IOException) {
                if (!PrivateTls.isEchRejected(e)) throw e
                doh.forget(request.url.host)
                try {
                    chain.proceed(request)
                } catch (again: IOException) {
                    if (PrivateTls.isEchRejected(again)) throw IOException("${request.url.host} refused the private connection. Try again in a minute.", again)
                    throw again
                }
            }
        }
    }

    /** What is and isn't hidden right now, for "Check protection" in Settings. */
    suspend fun check(client: OkHttpClient, sites: List<Source>): Protection = withContext(Dispatchers.IO) {
        val c = _config.value
        if (!c.on) return@withContext Protection("Private connections are off.", ok = false)
        if (c.proxy) return@withContext checkProxy(client, c)
        val doh = resolver ?: return@withContext Protection("Private connections are still starting. Try again.", ok = false)
        val siteHosts = sites.flatMap { s -> listOf(s.apiUrl, s.web).mapNotNull { hostOf(it) } }.distinct()
        val failures = coroutineScope {
            siteHosts.map { host -> async { runCatching { doh.lookup(host) }.exceptionOrNull() } }.awaitAll().filterNotNull()
        }
        val seen = doh.seen()
        val checked = siteHosts.map { HostProtection(it, seen[it]) }
        if (checked.isNotEmpty() && checked.all { it.hidden == null }) {
            return@withContext Protection(
                failures.firstOrNull { it is PrivateDnsException }?.message ?: "Couldn't look up any site. Check your connection.",
                ok = false,
            )
        }
        // Image and video servers the app has talked to since it started.
        val others = doh.seen().filterKeys { it !in siteHosts }.map { HostProtection(it.key, it.value) }.sortedBy { it.host }
        val all = checked + others
        val hidden = all.count { it.hidden == true }
        Protection("Lookups are encrypted through ${c.provider.label}. $hidden of ${all.size} servers also hide their name from your network.", all)
    }

    private fun checkProxy(client: OkHttpClient, c: NetConfig): Protection {
        val (host, port) = c.proxyHostPort
        return try {
            client.newCall(Request.Builder().url("https://check.torproject.org/api/ip").build()).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                if (Regex(""""IsTor"\s*:\s*true""").containsMatchIn(body)) {
                    Protection("Connected through Tor. Your network only sees that you use Tor, not which sites or servers.")
                } else {
                    Protection("Connected through the proxy at $host:$port, which is not Tor. Your network sees a connection to the proxy; the proxy sees the servers you use.")
                }
            }
        } catch (e: IOException) {
            Protection(proxyDown(c), ok = false)
        }
    }

    fun proxyDown(c: NetConfig): String {
        val (host, port) = c.proxyHostPort
        return if (c.proxyAddress.trim() == TOR_ADDRESS) "Can't reach Tor. Open Orbot and start it, or turn off \"Route through Tor\" in Settings."
        else "Can't reach the proxy at $host:$port."
    }

    private fun hostOf(url: String): String? = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase()?.takeIf { it.isNotBlank() }
}
