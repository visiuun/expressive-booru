package dev.vis.booru.data

import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Keeps the in-app browser ("See page") on private connections. WebView does its own networking and
 * asks Android to look names up; while a page is open it is pointed at a small proxy inside the app
 * instead, which looks names up over encrypted DNS (or passes everything on to Tor).
 *
 * The proxy only listens on the phone itself and only while a page is open.
 */
object WebPrivacy {
    private var server: ServerSocket? = null
    private var workers: ExecutorService? = null
    private var overridden = false

    /**
     * Call before loading a page. Returns false when private connections are on but this phone's
     * WebView can't be routed through the app, in which case the page must not be loaded.
     */
    suspend fun enter(): Boolean {
        if (!PrivateNet.on) return true
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return false
        val port = start()
        val config = ProxyConfig.Builder().addProxyRule("127.0.0.1:$port").build()
        return suspendCancellableCoroutine { c ->
            runCatching {
                overridden = true
                ProxyController.getInstance().setProxyOverride(config, { it.run() }) { if (c.isActive) c.resume(true) }
            }.onFailure { if (c.isActive) c.resume(false) }
        }
    }

    /** Call when the page closes. */
    fun exit() {
        // Only when it was set: touching the proxy controller starts WebView up, which is slow.
        if (overridden) {
            overridden = false
            runCatching { ProxyController.getInstance().clearProxyOverride({ it.run() }) { } }
        }
        synchronized(this) {
            runCatching { server?.close() }
            workers?.shutdownNow()
            server = null
            workers = null
        }
    }

    /** Starts the proxy if it isn't running; returns its port. */
    @Synchronized
    internal fun start(): Int {
        server?.let { return it.localPort }
        val s = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val pool = Executors.newCachedThreadPool()
        server = s
        workers = pool
        pool.execute {
            while (!s.isClosed) {
                val client = try { s.accept() } catch (e: IOException) { break }
                runCatching { pool.execute { serve(client, pool) } }.onFailure { runCatching { client.close() } }
            }
        }
        return s.localPort
    }

    /** One browser connection: "CONNECT host:port", then bytes both ways. Plain http is refused, as in the rest of the app. */
    private fun serve(client: Socket, pool: ExecutorService) {
        var upstream: Socket? = null
        try {
            client.soTimeout = 30_000
            val input = client.getInputStream()
            val head = readHead(input) ?: return
            val parts = head.lineSequence().first().split(' ')
            val out = client.getOutputStream()
            if (parts.size < 2 || !parts[0].equals("CONNECT", ignoreCase = true)) {
                out.write("HTTP/1.1 403 Forbidden\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
                return
            }
            val host = parts[1].substringBeforeLast(':').removePrefix("[").removeSuffix("]")
            val port = parts[1].substringAfterLast(':').toIntOrNull() ?: 443
            upstream = try {
                dial(host, port)
            } catch (e: IOException) {
                out.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
                return
            }
            out.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
            out.flush()
            client.soTimeout = 0
            val up = upstream
            pool.execute { pump(up.getInputStream(), out); runCatching { client.close() }; runCatching { up.close() } }
            pump(input, up.getOutputStream())
        } catch (_: Exception) {
        } finally {
            runCatching { client.close() }
            runCatching { upstream?.close() }
        }
    }

    private fun dial(host: String, port: Int): Socket {
        val c = PrivateNet.config.value
        if (c.usesProxy) {
            val (proxyHost, proxyPort) = c.proxyHostPort
            return Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(proxyHost, proxyPort)))
                .apply { connect(InetSocketAddress.createUnresolved(host, port), 20_000) }
        }
        val resolver = PrivateNet.resolver ?: throw IOException("Private connections aren't ready")
        var last: IOException? = null
        for (address in resolver.lookup(host)) {
            try {
                return Socket().apply { connect(InetSocketAddress(address, port), 10_000) }
            } catch (e: IOException) {
                last = e
            }
        }
        throw last ?: UnknownHostException(host)
    }

    /** The request line and headers, up to the blank line; null if the browser sent something else. */
    private fun readHead(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 16 * 1024) {
            val b = input.read()
            if (b < 0) return null
            sb.append(b.toChar())
            if (sb.endsWith("\r\n\r\n")) return sb.toString()
        }
        return null
    }

    private fun pump(from: InputStream, to: OutputStream) {
        runCatching {
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                to.write(buf, 0, n)
                to.flush()
            }
        }
    }
}
