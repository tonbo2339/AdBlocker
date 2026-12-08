package io.github.tonbo2339.adblocker.fuzz

import io.github.tonbo2339.adblocker.dns.Dns
import io.github.tonbo2339.adblocker.dns.Doh
import io.github.tonbo2339.adblocker.dns.Packets
import io.github.tonbo2339.adblocker.dns.u16
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException

/**
 * DNS のパケット処理を、壊した入力で叩く (Fuzz.kt)。VPN は端末のすべての DNS の問い合わせを、ここで読んで返すので、
 * どんな入力でも例外で落ちないこと・長さの外を読まないことを確かめる。
 */
class DnsFuzzTest {

    // ---- 種を作る道具 ----
    private fun u16b(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun u32b(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun name(n: String): ByteArray =
        n.split('.').filter { it.isNotEmpty() }.fold(ByteArray(0)) { acc, l -> acc + l.length.toByte() + l.toByteArray() } + 0.toByte()
    private fun header(flags: Int, qd: Int, an: Int, ns: Int, ar: Int) =
        u16b(0x1234) + u16b(flags) + u16b(qd) + u16b(an) + u16b(ns) + u16b(ar)
    private fun question(n: String, type: Int) = name(n) + u16b(type) + u16b(1)
    private fun rr(owner: ByteArray, type: Int, ttl: Int, rdata: ByteArray) = owner + u16b(type) + u16b(1) + u32b(ttl) + u16b(rdata.size) + rdata
    private val ptrQuestion = u16b(0xC00C)
    private val opt = byteArrayOf(0) + u16b(41) + u16b(4096) + u32b(0) + u16b(0)

    private fun query(n: String, type: Int = 1, edns: Boolean = false) =
        header(0x0100, 1, 0, 0, if (edns) 1 else 0) + question(n, type) + (if (edns) opt else ByteArray(0))

    private val dnsSeeds: List<ByteArray> = listOf(
        query("ads.example.com"),
        query("tracker.example.net", type = 28, edns = true),
        query("Mixed.Case.Example.ORG", type = 65),
        // CNAME と A の答え
        header(0x8180, 1, 2, 0, 0) + question("ads.example.com", 1) +
            rr(ptrQuestion, 5, 300, name("cdn.tracker.net")) + rr(u16b(0xC000 or 45), 1, 60, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
        // AAAA の答えと OPT
        header(0x8180, 1, 1, 0, 1) + question("v6.example.com", 28) + rr(ptrQuestion, 28, 120, ByteArray(16) { it.toByte() }) + opt,
        // NXDOMAIN と SOA (否定応答の TTL)
        header(0x8183, 1, 0, 1, 0) + question("none.example.com", 1) +
            rr(u16b(0xC000 or 18), 6, 900, name("ns.example.com") + name("host.example.com") + u32b(1) + u32b(2) + u32b(3) + u32b(4) + u32b(60)),
    )

    private fun ipv4Udp(dns: ByteArray, proto: Int = 17): ByteArray {
        val p = ByteArray(28 + dns.size)
        p[0] = 0x45; p[8] = 64; p[9] = proto.toByte()
        u16b(p.size).copyInto(p, 2)
        byteArrayOf(10, 111, 222.toByte(), 1).copyInto(p, 12)
        byteArrayOf(10, 111, 222.toByte(), 2).copyInto(p, 16)
        u16b(40000).copyInto(p, 20); u16b(53).copyInto(p, 22); u16b(8 + dns.size).copyInto(p, 24)
        dns.copyInto(p, 28)
        return p
    }

    private fun ipv6Udp(dns: ByteArray): ByteArray {
        val p = ByteArray(48 + dns.size)
        p[0] = 0x60; p[6] = 17; p[7] = 64
        u16b(8 + dns.size).copyInto(p, 4)
        p[23] = 1; p[39] = 2
        u16b(40000).copyInto(p, 40); u16b(53).copyInto(p, 42); u16b(8 + dns.size).copyInto(p, 44)
        dns.copyInto(p, 48)
        return p
    }

    /** TCP の接続要求 (SYN) */
    private fun ipv4Syn(): ByteArray {
        val p = ByteArray(40)
        p[0] = 0x45; p[8] = 64; p[9] = 6
        u16b(40).copyInto(p, 2)
        byteArrayOf(10, 111, 222.toByte(), 1).copyInto(p, 12)
        byteArrayOf(8, 8, 8, 8).copyInto(p, 16)
        u16b(50000).copyInto(p, 20); u16b(443).copyInto(p, 22)
        u32b(12345).copyInto(p, 24)
        p[32] = 0x50; p[33] = 0x02
        return p
    }

    private fun ipv6Syn(): ByteArray {
        val p = ByteArray(60)
        p[0] = 0x60; p[6] = 6; p[7] = 64
        u16b(20).copyInto(p, 4)
        p[23] = 1; p[39] = 2
        u16b(50000).copyInto(p, 40); u16b(853).copyInto(p, 42)
        p[52] = 0x50; p[53] = 0x02
        return p
    }

    /** 種が正しく読めること (読めない種だと、壊す前から入口で弾かれ、奥まで届かない) */
    @Test fun seedsAreValid() {
        for (d in dnsSeeds) {
            assertNotNull(Packets.parse(ipv4Udp(d), 28 + d.size))
            assertNotNull(Packets.parse(ipv6Udp(d), 48 + d.size))
            assertNotNull(Dns.records(d))
        }
        for (d in dnsSeeds.take(3)) assertNotNull(Dns.parseQuestion(d))
        assertEquals(listOf(Dns.TYPE_CNAME, Dns.TYPE_A), Dns.records(dnsSeeds[3])!!.filter { it.section == 1 }.map { it.type })
        assertTrue(Dns.cacheTtl(dnsSeeds[5]) > 0)
        assertNotNull(Packets.tcpReset(ipv4Syn(), 40))
        assertNotNull(Packets.tcpReset(ipv6Syn(), 60))
    }

    // ---- 対象 ----

    @Test fun packetsParse() = Fuzz.bytes("packets-parse", dnsSeeds.map { ipv4Udp(it) } + dnsSeeds.map { ipv6Udp(it) }) { b ->
        for (len in intArrayOf(b.size, b.size / 2)) {
            val q = Packets.parse(b, len) ?: continue
            assertTrue(q.dns.size <= len)
            // 応答は、アドレスとポートを入れ替えたもの
            val r = Packets.buildResponse(q, q.dns)
            val (srcAt, dstAt, addrLen, udpAt) = if (q.ipVersion == 4) listOf(12, 16, 4, 20) else listOf(8, 24, 16, 40)
            assertArrayEquals(q.dstAddr, r.copyOfRange(srcAt, srcAt + addrLen))
            assertArrayEquals(q.srcAddr, r.copyOfRange(dstAt, dstAt + addrLen))
            assertEquals(q.dstPort, u16(r, udpAt))
            assertEquals(q.srcPort, u16(r, udpAt + 2))
            assertArrayEquals(q.dns, r.copyOfRange(udpAt + 8, r.size))
        }
    }

    @Test fun tcpReset() = Fuzz.bytes("tcp-reset", listOf(ipv4Syn(), ipv6Syn())) { b ->
        for (len in intArrayOf(b.size, b.size / 2)) {
            val r = Packets.tcpReset(b, len) ?: continue
            assertTrue(r.size >= 40)
        }
    }

    @Test fun dnsMessage() = Fuzz.bytes("dns-message", dnsSeeds) { b ->
        val records = Dns.records(b)
        records?.forEach {
            assertTrue("レコードが長さの外を指す", it.rdAt + it.rdLength <= b.size && it.ttlAt + 4 <= b.size && it.ttlAt >= 2)
        }
        Dns.cnameTargets(b)
        Dns.answerAddresses(b)
        Dns.formerr(b)?.let { assertEquals(12, it.size) }
        assertTrue(Dns.maxUdpSize(b) >= 512)
        assertTrue(Dns.cacheTtl(b) >= 0)
        if (b.size >= 12) { Dns.rcode(b); Dns.isTruncated(b) } // 呼び出し元は 12 バイト以上をチェックしてから呼ぶ
        val q = Dns.parseQuestion(b) ?: return@bytes
        assertTrue(q.end <= b.size)
        // ブロックの応答: 質問はそのまま、SOA が 1 つ (読めること)
        val blocked = Dns.blocked(b, q)
        assertArrayEquals(b.copyOfRange(12, q.end), blocked.copyOfRange(12, q.end))
        val blockedRecords = Dns.records(blocked)
        assertNotNull("ブロックの応答が読めない", blockedRecords)
        assertEquals(listOf(Dns.TYPE_SOA), blockedRecords!!.map { it.type })
        Dns.servfail(b, q)
        Dns.reuse(b, b, q, 30)
        Dns.cacheKey(b, q)
    }

    @Test fun dohResponse() {
        val crlf = "" + 13.toChar() + 10.toChar()
        fun http(vararg lines: String, body: ByteArray) = (lines.joinToString(crlf) + crlf + crlf).toByteArray(Charsets.ISO_8859_1) + body
        val body = dnsSeeds[3]
        val seeds = listOf(
            http("HTTP/1.1 200 OK", "Content-Type: application/dns-message", "Content-Length: ${body.size}", body = body),
            http("HTTP/1.1 200 OK", "Transfer-Encoding: chunked", body = ("%x".format(body.size) + crlf).toByteArray() + body + (crlf + "0" + crlf + crlf).toByteArray()),
            http("HTTP/1.0 200 OK", "Connection: close", body = body),
        )
        // 読めない形は IOException (EOFException を含む) で知らせる決まり
        Fuzz.bytes("doh-response", seeds, allowed = { it is IOException }) { b ->
            val reply = Doh.readResponse(DataInputStream(ByteArrayInputStream(b)))
            assertTrue(reply.body.size <= 65535)
        }
    }
}
