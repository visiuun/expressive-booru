package dev.vis.booru.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.IDN
import java.net.InetAddress

/**
 * Just enough of the DNS wire format (RFC 1035) for the app's own encrypted lookups: it asks for
 * A, AAAA and HTTPS records and reads the addresses and the Encrypted Client Hello keys out of the
 * answer (RFC 9460).
 */
object DnsWire {
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_HTTPS = 65

    private const val TYPE_OPT = 41
    private const val OPTION_PADDING = 12
    private const val HTTPS_KEY_ECH = 5
    /** Queries are padded to a multiple of this, so their length doesn't hint at the name (RFC 8467). */
    private const val PAD_BLOCK = 128

    class Answer(
        /** 0 is success; 3 means the name doesn't exist. */
        val rcode: Int,
        val addresses: List<InetAddress>,
        /** The site's ECHConfigList, when it publishes one. */
        val ech: ByteArray?,
        /** Seconds the answer may be kept; null when it carried no records. */
        val ttl: Long?,
    )

    fun query(host: String, type: Int): ByteArray {
        val out = ByteArrayOutputStream(PAD_BLOCK)
        fun u16(v: Int) { out.write(v ushr 8 and 0xFF); out.write(v and 0xFF) }
        u16(0)      // ID: 0, as DNS over HTTPS asks for (it keeps answers cacheable and unlinkable)
        u16(0x0100) // a standard query, recursion wanted
        u16(1); u16(0); u16(0); u16(1) // one question, one additional record (the padding)
        for (label in IDN.toASCII(host.trimEnd('.'), IDN.ALLOW_UNASSIGNED).split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.size in 1..63) { "Not a host name: $host" }
            out.write(bytes.size); out.write(bytes)
        }
        out.write(0)
        u16(type); u16(1) // class IN
        // The EDNS record: root name, type OPT, 4096-byte answers, no flags, one padding option.
        val unpadded = out.size() + 11 + 4
        val padding = (PAD_BLOCK - unpadded % PAD_BLOCK) % PAD_BLOCK
        out.write(0); u16(TYPE_OPT); u16(4096); u16(0); u16(0)
        u16(4 + padding); u16(OPTION_PADDING); u16(padding)
        repeat(padding) { out.write(0) }
        return out.toByteArray()
    }

    fun parse(message: ByteArray): Answer {
        val r = Reader(message)
        try {
            r.u16() // ID
            val flags = r.u16()
            if (flags and 0x8000 == 0) throw IOException("Not a DNS answer")
            val questions = r.u16()
            val answers = r.u16()
            r.skip(4) // authority and additional counts: not read
            repeat(questions) { r.skipName(); r.skip(4) }
            val addresses = mutableListOf<InetAddress>()
            var ech: ByteArray? = null
            var echPriority = Int.MAX_VALUE
            var ttl: Long? = null
            repeat(answers) {
                r.skipName()
                val type = r.u16()
                r.skip(2) // class
                val recordTtl = r.u32()
                val length = r.u16()
                val end = r.pos + length
                if (end > message.size) throw IOException("Truncated DNS answer")
                when (type) {
                    TYPE_A -> if (length == 4) addresses += InetAddress.getByAddress(r.bytes(4))
                    TYPE_AAAA -> if (length == 16) addresses += InetAddress.getByAddress(r.bytes(16))
                    TYPE_HTTPS -> {
                        val priority = r.u16()
                        val target = r.name()
                        // Only the site's own record counts: priority 0 is an alias, and a record for
                        // another target or port describes a different server than the one we dial.
                        var usable = priority > 0 && target.isEmpty()
                        var found: ByteArray? = null
                        while (r.pos + 4 <= end) {
                            val key = r.u16()
                            val size = r.u16()
                            if (r.pos + size > end) throw IOException("Truncated DNS answer")
                            when (key) {
                                3 -> { if (size != 2 || r.u16() != 443) usable = false; if (size != 2) r.skip(size) }
                                HTTPS_KEY_ECH -> found = r.bytes(size)
                                else -> r.skip(size)
                            }
                        }
                        if (usable && found != null && priority < echPriority) { ech = found; echPriority = priority }
                    }
                }
                r.pos = end
                ttl = minOf(ttl ?: recordTtl, recordTtl)
            }
            return Answer(flags and 0xF, addresses, ech, ttl)
        } catch (e: IndexOutOfBoundsException) {
            throw IOException("Truncated DNS answer")
        }
    }

    private class Reader(val b: ByteArray) {
        var pos = 0
        fun u8(): Int = b[pos++].toInt() and 0xFF
        fun u16(): Int = (u8() shl 8) or u8()
        fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
        fun skip(n: Int) { pos += n; if (pos > b.size) throw IndexOutOfBoundsException() }
        fun bytes(n: Int): ByteArray = b.copyOfRange(pos, pos + n).also { skip(n) }

        fun skipName() {
            while (true) {
                val len = u8()
                when {
                    len == 0 -> return
                    len and 0xC0 == 0xC0 -> { skip(1); return } // a pointer ends the name
                    else -> skip(len)
                }
            }
        }

        /** A name as dotted text ("" for the root), following compression pointers. */
        fun name(): String {
            val labels = mutableListOf<String>()
            var at = pos
            var jumped = false
            var hops = 0
            while (true) {
                val len = b[at].toInt() and 0xFF
                when {
                    len == 0 -> { if (!jumped) pos = at + 1; break }
                    len and 0xC0 == 0xC0 -> {
                        if (++hops > 16) throw IOException("Looping DNS name")
                        val to = ((len and 0x3F) shl 8) or (b[at + 1].toInt() and 0xFF)
                        if (!jumped) pos = at + 2
                        jumped = true
                        at = to
                    }
                    else -> { labels += String(b, at + 1, len, Charsets.US_ASCII); at += 1 + len }
                }
            }
            return labels.joinToString(".")
        }
    }
}
