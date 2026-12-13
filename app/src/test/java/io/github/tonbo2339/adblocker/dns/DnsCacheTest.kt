package io.github.tonbo2339.adblocker.dns

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DnsCacheTest {

    private fun name(vararg labels: String): ByteArray =
        labels.flatMap { listOf(it.length.toByte()) + it.toByteArray().toList() }.toByteArray() + byteArrayOf(0)

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    private fun query(id: Int, type: Int = 1) =
        u16(id) + u16(0x0100) + u16(1) + u16(0) + u16(0) + u16(0) + name("a", "example", "com") + u16(type) + u16(1)

    /** TTL 60 の A を 1 つ返す応答。 */
    private fun response(type: Int = 1): ByteArray =
        u16(0x1111) + u16(0x8180) + u16(1) + u16(1) + u16(0) + u16(0) + name("a", "example", "com") + u16(type) + u16(1) +
            byteArrayOf(0xC0.toByte(), 12) + u16(type) + u16(1) + byteArrayOf(0, 0, 0, 60) + u16(4) + byteArrayOf(1, 2, 3, 4)

    @Test
    fun truncatedResponseIsNotRemembered() {
        val cache = DnsCache(now = { 1_000_000L })
        val q = query(0x2222)
        val truncated = response().also { it[2] = (it[2].toInt() or 0x02).toByte() }
        assertEquals(true, Dns.isTruncated(truncated))
        cache.put(q, Dns.parseQuestion(q)!!, truncated)
        assertNull(cache.get(q, Dns.parseQuestion(q)!!))
    }

    @Test
    fun hitUntilTtlExpires() {
        var now = 1_000_000L
        val cache = DnsCache(now = { now })
        val q1 = query(0x2222)
        cache.put(q1, Dns.parseQuestion(q1)!!, response())

        now += 30_000
        val q2 = query(0x3333)
        val hit = cache.get(q2, Dns.parseQuestion(q2)!!)
        assertNotNull(hit)
        assertEquals(0x3333, u16(hit!!, 0))

        // 種類 (AAAA) が違う問い合わせには当たらない
        val q3 = query(0x4444, type = 28)
        assertNull(cache.get(q3, Dns.parseQuestion(q3)!!))

        now += 31_000
        assertNull(cache.get(q2, Dns.parseQuestion(q2)!!))
    }

    @Test
    fun answerToUnusualQueryIsNotSharedWithOthers() {
        val cache = DnsCache(now = { 1_000_000L })
        // RD=0 の問い合わせの答え (上流によっては referral や空の答え) を、ふつうの問い合わせに返さない
        val noRecursion = query(0x2222).also { it[2] = 0 }
        cache.put(noRecursion, Dns.parseQuestion(noRecursion)!!, response())
        assertEquals(0, cache.size)
        val normal = query(0x3333)
        assertNull(cache.get(normal, Dns.parseQuestion(normal)!!))
        // ふつうの問い合わせの答えも、RD=0 の問い合わせには返さない
        cache.put(normal, Dns.parseQuestion(normal)!!, response())
        assertNull(cache.get(noRecursion, Dns.parseQuestion(noRecursion)!!))
    }

    @Test
    fun oldestEntriesAreDropped() {
        val cache = DnsCache(maxEntries = 1)
        val q = query(1)
        cache.put(q, Dns.parseQuestion(q)!!, response())
        val other = query(2, type = 28)
        cache.put(other, Dns.parseQuestion(other)!!, response(type = 28))
        assertEquals(1, cache.size)
        assertNull(cache.get(q, Dns.parseQuestion(q)!!))
    }

    @Test
    fun answerFetchedBeforeClearIsNotRemembered() {
        val cache = DnsCache(now = { 1_000_000L })
        val q = query(0x2222)
        val question = Dns.parseQuestion(q)!!
        // 転送を始めたときの世代を覚えておき、転送の間に回線が替わって clear() された
        val generation = cache.generation
        cache.clear()
        cache.put(q, question, response(), generation = generation)
        assertNull(cache.get(q, question))
        assertEquals(0, cache.size)

        // clear() のあとに始めた転送の答えは覚える
        cache.put(q, question, response(), generation = cache.generation)
        assertNotNull(cache.get(q, question))
    }
}
