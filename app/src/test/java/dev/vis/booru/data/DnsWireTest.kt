package dev.vis.booru.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class DnsWireTest {

    private class Msg {
        val out = ByteArrayOutputStream()
        fun u8(v: Int) = apply { out.write(v) }
        fun u16(v: Int) = apply { out.write(v ushr 8); out.write(v and 0xFF) }
        fun u32(v: Long) = apply { u16((v ushr 16).toInt()); u16((v and 0xFFFF).toInt()) }
        fun raw(b: ByteArray) = apply { out.write(b) }
        fun name(n: String) = apply { if (n.isNotEmpty()) n.split('.').forEach { u8(it.length); raw(it.toByteArray()) }; u8(0) }
        /** A pointer back to the question's name at offset 12. */
        fun pointer() = apply { u16(0xC00C) }
        fun header(answers: Int, rcode: Int = 0) = apply { u16(0); u16(0x8180 or rcode); u16(1); u16(answers); u16(0); u16(0) }
        fun question(n: String, type: Int) = apply { name(n); u16(type); u16(1) }
        fun record(type: Int, ttl: Long, data: ByteArray) = apply { pointer(); u16(type); u16(1); u32(ttl); u16(data.size); raw(data) }
        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun https(priority: Int, target: String, vararg params: Pair<Int, ByteArray>): ByteArray =
        Msg().u16(priority).name(target).apply { params.forEach { (k, v) -> u16(k); u16(v.size); raw(v) } }.bytes()

    @Test
    fun queryIsPaddedAndNamesTheHost() {
        val q = DnsWire.query("gelbooru.com", DnsWire.TYPE_AAAA)
        assertEquals("padded to a fixed block so the length doesn't hint at the name", 0, q.size % 128)
        assertEquals("the ID is 0, as DNS over HTTPS asks", 0, q[0].toInt() or q[1].toInt())
        val name = byteArrayOf(8) + "gelbooru".toByteArray() + byteArrayOf(3) + "com".toByteArray() + byteArrayOf(0)
        assertArrayEquals(name, q.copyOfRange(12, 12 + name.size))
        assertEquals(DnsWire.TYPE_AAAA, q[12 + name.size + 1].toInt())
        // Long and short names give the same size.
        assertEquals(q.size, DnsWire.query("a.io", DnsWire.TYPE_A).size)
    }

    @Test
    fun readsAddressesAndTheShortestTtl() {
        val msg = Msg().header(3).question("example.org", DnsWire.TYPE_A)
            .record(5, 900, Msg().name("cdn.example.net").bytes()) // a CNAME on the way
            .record(DnsWire.TYPE_A, 300, byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34))
            .record(DnsWire.TYPE_A, 120, byteArrayOf(1, 2, 3, 4))
            .bytes()
        val a = DnsWire.parse(msg)
        assertEquals(0, a.rcode)
        assertEquals(listOf("93.184.216.34", "1.2.3.4"), a.addresses.map { it.hostAddress })
        assertEquals(120L, a.ttl)
        assertNull(a.ech)
    }

    @Test
    fun readsIpv6() {
        val v6 = ByteArray(16).also { it[0] = 0x26; it[1] = 0x06; it[15] = 1 }
        val a = DnsWire.parse(Msg().header(1).question("example.org", DnsWire.TYPE_AAAA).record(DnsWire.TYPE_AAAA, 60, v6).bytes())
        assertEquals(1, a.addresses.size)
        assertArrayEquals(v6, a.addresses[0].address)
    }

    @Test
    fun readsEchKeysFromTheSitesOwnRecord() {
        val keys = byteArrayOf(0, 5, 1, 2, 3, 4, 5)
        val msg = Msg().header(1).question("example.org", DnsWire.TYPE_HTTPS)
            .record(DnsWire.TYPE_HTTPS, 300, https(1, "", 1 to byteArrayOf(2, 'h'.code.toByte(), '2'.code.toByte()), 4 to byteArrayOf(1, 2, 3, 4), 5 to keys))
            .bytes()
        assertArrayEquals(keys, DnsWire.parse(msg).ech)
    }

    @Test
    fun ignoresKeysMeantForAnotherServer() {
        val keys = byteArrayOf(9, 9)
        fun ech(data: ByteArray) = DnsWire.parse(Msg().header(1).question("example.org", DnsWire.TYPE_HTTPS).record(DnsWire.TYPE_HTTPS, 300, data).bytes()).ech
        assertNull("an alias record carries no keys of its own", ech(https(0, "other.example.net")))
        assertNull("keys for another host", ech(https(1, "other.example.net", 5 to keys)))
        assertNull("keys for another port", ech(https(1, "", 3 to byteArrayOf(0x20, 0xFB.toByte()), 5 to keys)))
        assertArrayEquals("port 443 is the one we dial", keys, ech(https(1, "", 3 to byteArrayOf(0x01, 0xBB.toByte()), 5 to keys)))
    }

    @Test
    fun noSuchNameIsAnAnswerWithoutAddresses() {
        val a = DnsWire.parse(Msg().header(0, rcode = 3).question("nope.invalid", DnsWire.TYPE_A).bytes())
        assertEquals(3, a.rcode)
        assertTrue(a.addresses.isEmpty())
        assertNull(a.ttl)
    }

    @Test(expected = IOException::class)
    fun aCutOffAnswerIsAnError() {
        val whole = Msg().header(1).question("example.org", DnsWire.TYPE_A).record(DnsWire.TYPE_A, 300, byteArrayOf(1, 2, 3, 4)).bytes()
        DnsWire.parse(whole.copyOf(whole.size - 3))
    }

    /** Talks to the real DNS providers: LIVE_SITES=1 ./gradlew :app:testDebugUnitTest --tests '*DnsWireTest*' */
    @Test
    fun everyProviderAnswersOverHttps() {
        assumeTrue("set LIVE_SITES=1 to run against the real providers", System.getenv("LIVE_SITES") == "1")
        for (provider in DnsProvider.entries) {
            val doh = DohResolver(provider)
            val addresses = doh.lookup("danbooru.donmai.us")
            println("${provider.label}: danbooru.donmai.us -> ${addresses.map { it.hostAddress }}, ech=${doh.ech("danbooru.donmai.us")?.size}")
            assertTrue("${provider.label} found no address", addresses.isNotEmpty())
            doh.lookup("cloudflare-ech.com")
            assertTrue("${provider.label} returned no ECH keys for a site that publishes them", doh.ech("cloudflare-ech.com") != null)
            val missing = runCatching { doh.lookup("no-such-host-a8f3.invalid") }.exceptionOrNull()
            assertTrue("a missing name must fail, not fall back: $missing", missing is java.net.UnknownHostException)
        }
    }
}
