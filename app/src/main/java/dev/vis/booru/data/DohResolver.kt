package dev.vis.booru.data

import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** Who answers the app's encrypted lookups. Reached by address, so finding them needs no lookup either. */
enum class DnsProvider(val label: String, val host: String, val addresses: List<String>) {
    CLOUDFLARE("Cloudflare", "cloudflare-dns.com", listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")),
    QUAD9("Quad9", "dns.quad9.net", listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe", "2620:fe::9")),
    MULLVAD("Mullvad", "dns.mullvad.net", listOf("194.242.2.2", "2a07:e340::2")),
}

/** An encrypted lookup that didn't work. The app never falls back to the phone's own DNS. */
class PrivateDnsException(message: String) : UnknownHostException(message)

/**
 * Looks names up over DNS over HTTPS (RFC 8484), inside the app. Android's resolver, its DNS
 * cache and the network's DNS server never see the names. Next to the addresses it fetches each
 * site's HTTPS record, which carries the keys for Encrypted Client Hello ([ech]).
 */
class DohResolver(
    val provider: DnsProvider,
    sslSocketFactory: SSLSocketFactory? = null,
    trustManager: X509TrustManager? = null,
) : Dns {

    private class Entry(val addresses: List<InetAddress>, val ech: ByteArray?, val expires: Long) {
        val fresh: Boolean get() = System.nanoTime() - expires < 0
    }

    private val cache = ConcurrentHashMap<String, Entry>()
    private val locks = ConcurrentHashMap<String, Any>()

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                if (hostname == provider.host) provider.addresses.map { InetAddress.getByAddress(hostname, InetAddress.getByName(it).address) }
                else throw UnknownHostException(hostname)
        })
        .apply { if (sslSocketFactory != null && trustManager != null) sslSocketFactory(sslSocketFactory, trustManager) }
        .build()

    private val url = "https://${provider.host}/dns-query"

    override fun lookup(hostname: String): List<InetAddress> {
        literal(hostname)?.let { return listOf(it) }
        val found = resolve(hostname.lowercase().trimEnd('.'))
        if (found.addresses.isEmpty()) throw UnknownHostException("$hostname has no address")
        return found.addresses
    }

    /** The ECH keys of [host] from its last lookup, or null when it publishes none. */
    fun ech(host: String): ByteArray? = cache[host.lowercase().trimEnd('.')]?.ech

    /** Forgets [host], so the next connection asks again (its ECH keys may have changed). */
    fun forget(host: String) { cache.remove(host.lowercase().trimEnd('.')) }

    /** Every name looked up so far, with whether the site hides its name (publishes ECH keys). */
    fun seen(): Map<String, Boolean> = cache.mapValues { it.value.ech != null }

    private fun resolve(host: String): Entry {
        cache[host]?.takeIf { it.fresh }?.let { return it }
        synchronized(locks.getOrPut(host) { Any() }) {
            cache[host]?.takeIf { it.fresh }?.let { return it }
            // All three ride one HTTP/2 connection, so asking in parallel costs a single round trip.
            val a = ask(host, DnsWire.TYPE_A)
            val aaaa = ask(host, DnsWire.TYPE_AAAA)
            val https = ask(host, DnsWire.TYPE_HTTPS)
            val v4 = await(a)
            val v6 = await(aaaa)
            val keys = await(https)
            // IPv4 first: a network with half-working IPv6 would otherwise stall every connection.
            val addresses = (v4.addresses + v6.addresses).map { InetAddress.getByAddress(host, it.address) }
            val ttl = listOfNotNull(v4.ttl, v6.ttl, keys.ttl.takeIf { keys.ech != null }).minOrNull() ?: NEGATIVE_TTL
            val entry = Entry(
                addresses, keys.ech,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(if (addresses.isEmpty()) NEGATIVE_TTL else ttl.coerceIn(MIN_TTL, MAX_TTL)),
            )
            cache[host] = entry
            return entry
        }
    }

    private fun await(f: CompletableFuture<DnsWire.Answer>): DnsWire.Answer = try {
        f.get()
    } catch (e: ExecutionException) {
        throw PrivateDnsException("Encrypted DNS (${provider.label}) can't be reached. Check your connection, or pick another provider in Settings.")
            .apply { initCause(e.cause) }
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw java.io.InterruptedIOException("interrupted")
    }

    private fun ask(host: String, type: Int): CompletableFuture<DnsWire.Answer> {
        val future = CompletableFuture<DnsWire.Answer>()
        val request = try {
            Request.Builder().url(url)
                .header("Accept", DNS_MESSAGE)
                .post(DnsWire.query(host, type).toRequestBody(DNS_MESSAGE.toMediaType()))
                .build()
        } catch (e: IllegalArgumentException) {
            future.completeExceptionally(IOException(e.message))
            return future
        }
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { future.completeExceptionally(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { r ->
                        if (!r.isSuccessful) throw IOException("${provider.label} answered HTTP ${r.code}")
                        future.complete(DnsWire.parse(r.body!!.bytes()))
                    }
                } catch (e: Exception) {
                    future.completeExceptionally(e)
                }
            }
        })
        return future
    }

    companion object {
        private const val DNS_MESSAGE = "application/dns-message"
        private const val MIN_TTL = 60L
        private const val MAX_TTL = 1800L
        private const val NEGATIVE_TTL = 30L

        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        /** An address written out as numbers needs no lookup (and [InetAddress.getByName] does none for it). */
        fun literal(host: String): InetAddress? =
            if (host.matches(IPV4) || ':' in host) runCatching { InetAddress.getByName(host) }.getOrNull() else null
    }
}
