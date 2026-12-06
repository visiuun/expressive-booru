package dev.vis.booru.data

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Private connections against the real internet, on a device:
 *   ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.vis.booru.data.PrivateNetTest
 * Cloudflare's trace page reports how the site's name arrived ("sni=encrypted" with ECH).
 */
@RunWith(AndroidJUnit4::class)
class PrivateNetTest {
    private val plain = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    private fun get(client: OkHttpClient, url: String): Pair<Int, String> =
        client.newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body!!.string() }

    @Test
    fun siteNameIsEncryptedWithEveryProvider() {
        for (provider in DnsProvider.entries) {
            val client = PrivateNet.client(plain, NetConfig(on = true, provider = provider))
            val (code, trace) = get(client, "https://cloudflare-ech.com/cdn-cgi/trace")
            assertEquals(200, code)
            assertTrue("${provider.label}: the site name wasn't encrypted:\n$trace", "sni=encrypted" in trace)
            assertNotNull(PrivateNet.resolver!!.ech("cloudflare-ech.com"))
        }
    }

    @Test
    fun sitesWithoutEchKeysStillWork() {
        val client = PrivateNet.client(plain, NetConfig(on = true))
        for (url in listOf("https://safebooru.org/index.php?page=dapi&s=post&q=index&json=1&limit=1", "https://yande.re/post.json?limit=1", "https://api.github.com/zen")) {
            val (code, body) = get(client, url)
            assertTrue("$url answered HTTP $code", code in 200..299)
            assertTrue(body.isNotBlank())
        }
    }

    @Test
    fun wrongKeysAreRejectedNotBypassed() {
        val doh = DohResolver(DnsProvider.CLOUDFLARE, PrivateTls.socketFactory { null }, PrivateTls.trustManager)
        doh.lookup("cloudflare-ech.com")
        // Flip a byte inside the public key: the site can no longer read the hidden name.
        val wrong = doh.ech("cloudflare-ech.com")!!.clone().also { it[20] = (it[20].toInt() xor 0x55).toByte() }
        val client = plain.newBuilder().dns(doh).sslSocketFactory(PrivateTls.socketFactory { wrong }, PrivateTls.trustManager).build()
        val failure = runCatching { get(client, "https://cloudflare-ech.com/cdn-cgi/trace") }.exceptionOrNull()
        assertTrue("expected an ECH rejection, got $failure", PrivateTls.isEchRejected(failure))
    }

    @Test
    fun inAppBrowserProxyUsesEncryptedLookups() {
        PrivateNet.client(plain, NetConfig(on = true)) // sets the resolver the proxy uses
        val port = WebPrivacy.start()
        try {
            val browser = plain.newBuilder().proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port))).build()
            val (code, body) = get(browser, "https://yande.re/post.json?limit=1")
            assertEquals(200, code)
            assertTrue(body.startsWith("["))
            assertTrue("the proxy must have looked the name up itself", PrivateNet.resolver!!.seen().containsKey("yande.re"))
        } finally {
            WebPrivacy.exit()
        }
    }

    /** The self-update download, over private connections: the whole APK of the latest release must arrive. */
    @Test
    fun updateDownloadsPrivately() = updateDownloads(private = true)

    /** And the ordinary way, as before, when private connections are off. */
    @Test
    fun updateDownloadsOrdinarily() = updateDownloads(private = false)

    private fun updateDownloads(private: Boolean): Unit = runBlocking {
        val before = PrivateNet.config.value
        PrivateNet.update { it.copy(on = private, proxy = false) }
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val (code, body) = get(dev.vis.booru.Graph.api.client, "https://api.github.com/repos/${Updater.REPO}/releases/latest")
            assertEquals(200, code)
            val asset = org.json.JSONObject(body).getJSONArray("assets").getJSONObject(0)
            val release = Release("0.0.0-test", "", asset.getString("browser_download_url"), asset.getLong("size"), "")
            var last = 0f
            val apk = Updater.download(context, release) { last = it }
            assertEquals(release.size, apk.length())
            assertEquals(1f, last, 0.001f)
            if (private) assertTrue(PrivateNet.resolver!!.seen().containsKey("github.com")) else assertEquals(null, PrivateNet.resolver)
            apk.delete()
        } finally {
            PrivateNet.update { before }
        }
    }

    /** The real WebView, pointed at the app: the page's host must show up in the app's own resolver. */
    @Test
    fun webViewLoadsThroughTheApp() {
        val before = PrivateNet.config.value
        PrivateNet.update { it.copy(on = true, proxy = false) }
        try {
            dev.vis.booru.Graph.api.client // builds the private client, and with it the resolver
            val done = CountDownLatch(1)
            var entered = false
            var title: String? = null
            var page: WebView? = null
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            GlobalScope.launch(Dispatchers.Main) {
                entered = WebPrivacy.enter()
                val web = WebView(context)
                page = web // held until the test ends: a WebView nothing refers to is collected mid-load
                web.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) { title = view.title; done.countDown() }
                }
                web.loadUrl("https://example.org/")
            }
            assertTrue("the page never finished loading", done.await(40, TimeUnit.SECONDS))
            assertTrue(entered)
            assertEquals("Example Domain", title)
            assertTrue("WebView didn't go through the app's proxy", PrivateNet.resolver!!.seen().containsKey("example.org"))
            InstrumentationRegistry.getInstrumentation().runOnMainSync { page?.destroy() }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { WebPrivacy.exit() }
            PrivateNet.update { before }
        }
    }

    /** With a proxy, the site's name must travel to the proxy as a name: nothing is looked up on the phone. */
    @Test
    fun proxyGetsNamesNotAddresses() {
        val asked = CopyOnWriteArrayList<String>()
        val server = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val c = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socks5(c, asked) } }
            }
        }
        try {
            val client = PrivateNet.client(plain, NetConfig(on = true, proxy = true, proxyAddress = "127.0.0.1:${server.localPort}"))
            val (code, body) = get(client, "https://yande.re/post.json?limit=1")
            assertEquals(200, code)
            assertTrue(body.startsWith("["))
            assertEquals(listOf("name:yande.re"), asked.distinct())
        } finally {
            server.close()
        }
    }

    /** A minimal SOCKS5 server; records whether it was asked for a name or an address. */
    private fun socks5(c: Socket, asked: MutableList<String>) {
        val i = DataInputStream(c.getInputStream()); val o = c.getOutputStream()
        i.readByte(); val methods = i.readUnsignedByte(); i.skipBytes(methods)
        o.write(byteArrayOf(5, 0))
        i.readByte(); i.readByte(); i.readByte()
        val target = when (val type = i.readUnsignedByte()) {
            3 -> { val name = ByteArray(i.readUnsignedByte()).also(i::readFully).decodeToString(); asked += "name:$name"; name }
            1 -> { val a = ByteArray(4).also(i::readFully); asked += "address"; InetAddress.getByAddress(a).hostAddress!! }
            else -> { asked += "type$type"; return }
        }
        val up = Socket(target, i.readUnsignedShort())
        o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        thread(isDaemon = true) { runCatching { up.getInputStream().copyTo(o) }; runCatching { c.close() } }
        runCatching { i.copyTo(up.getOutputStream()) }
        runCatching { up.close() }
    }
}
