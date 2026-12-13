package io.github.tonbo2339.adblocker.dns

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 受け取れる UDP の大きさ・キャッシュのキー・読めない問い合わせへの応答。 */
class DnsLimitsTest {

    @Test
    fun tcpFrameStartsWithLength() {
        assertEquals(listOf<Byte>(0, 3, 1, 2, 3), Dns.tcpFrame(byteArrayOf(1, 2, 3)).toList())
    }

    private fun name(vararg labels: String): ByteArray =
        labels.flatMap { listOf(it.length.toByte()) + it.toByteArray().toList() }.toByteArray() + byteArrayOf(0)

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    /** EDNS なしの A の問い合わせ。 */
    private fun plain(id: Int = 0x1234): ByteArray =
        u16(id) + u16(0x0100) + u16(1) + u16(0) + u16(0) + u16(0) + name("a", "example", "com") + u16(1) + u16(1)

    /** EDNS (OPT) 付きの問い合わせ。udp = UDP payload size、dnssecOk = DO ビット。 */
    private fun withOpt(udp: Int, dnssecOk: Boolean = false, id: Int = 0x1234): ByteArray =
        u16(id) + u16(0x0100) + u16(1) + u16(0) + u16(0) + u16(1) + name("a", "example", "com") + u16(1) + u16(1) +
            byteArrayOf(0) + u16(41) + u16(udp) + byteArrayOf(0, 0, if (dnssecOk) 0x80.toByte() else 0, 0) + u16(0)

    @Test
    fun maxUdpSizeWithoutEdnsIs512() {
        assertEquals(512, Dns.maxUdpSize(plain()))
    }

    @Test
    fun maxUdpSizeReadsOptClass() {
        assertEquals(1232, Dns.maxUdpSize(withOpt(1232)))
        assertEquals(4096, Dns.maxUdpSize(withOpt(4096)))
    }

    @Test
    fun maxUdpSizeBelow512IsRaisedTo512() {
        assertEquals(512, Dns.maxUdpSize(withOpt(100)))
    }

    @Test
    fun maxUdpSizeOfBrokenQueryIs512() {
        assertEquals(512, Dns.maxUdpSize(byteArrayOf(1, 2, 3)))
    }

    private fun key(q: ByteArray) = Dns.cacheKey(q, Dns.parseQuestion(q)!!)

    @Test
    fun cacheKeySeparatesEdnsDoAndSize() {
        val keys = listOf(plain(), withOpt(1232), withOpt(4096), withOpt(1232, dnssecOk = true)).map(::key)
        assertEquals(keys.size, keys.toSet().size)
        // ID が違うだけの問い合わせは同じキー (キャッシュに当たる)
        assertEquals(key(withOpt(1232, id = 1)), key(withOpt(1232, id = 2)))
    }

    @Test
    fun formerrKeepsIdAndSetsRcode() {
        val q = plain(0xBEEF)
        val r = Dns.formerr(q)!!
        assertEquals(12, r.size)
        assertEquals(0xBE, r[0].toInt() and 0xFF)
        assertEquals(0xEF, r[1].toInt() and 0xFF)
        assertEquals(0x80, r[2].toInt() and 0x80) // QR=1
        assertEquals(Dns.RCODE_FORMERR, Dns.rcode(r))
        assertArrayEquals(ByteArray(8), r.copyOfRange(4, 12)) // 件数はすべて 0
        assertEquals(0x01, r[2].toInt() and 0x01) // RD は問い合わせのまま
    }

    @Test
    fun formerrIsNotSentForResponsesOrTooShort() {
        assertNull(Dns.formerr(byteArrayOf(1, 2, 3)))
        val response = plain().also { it[2] = (it[2].toInt() or 0x80).toByte() }
        assertNull(Dns.formerr(response)) // 応答に応答しない
    }

    @Test
    fun differentSizesGiveDifferentKeys() {
        assertNotEquals(key(withOpt(512)), key(withOpt(4096)))
    }

    /** 名前だけを変えた A の問い合わせ (名前は長さのバイト付きの形で渡す)。 */
    private fun queryWithName(wireName: ByteArray): ByteArray =
        u16(0x1234) + u16(0x0100) + u16(1) + u16(0) + u16(0) + u16(0) + wireName + u16(1) + u16(1)

    @Test
    fun questionNameIsLimitedTo255Bytes() {
        val a63 = "a".repeat(63)
        // 64 × 3 + 62 + 最後の 0 = 255 バイトまでは読む
        assertEquals(253, Dns.parseQuestion(queryWithName(name(a63, a63, a63, "b".repeat(61))))!!.name.length)
        // 256 バイトは読まない (FORMERR)
        assertNull(Dns.parseQuestion(queryWithName(name(a63, a63, a63, "b".repeat(62)))))
        // MTU までの長い名前 (1 文字のラベル 8000 個) も読まない
        assertNull(Dns.parseQuestion(queryWithName(name(*Array(8000) { "x" }))))
    }

    /** OPT の RDATA に options を入れ、バージョンを version にした問い合わせ。 */
    private fun withOptions(options: ByteArray, version: Int = 0): ByteArray =
        u16(0x1234) + u16(0x0100) + u16(1) + u16(0) + u16(0) + u16(1) + name("a", "example", "com") + u16(1) + u16(1) +
            byteArrayOf(0) + u16(41) + u16(1232) + byteArrayOf(0, version.toByte(), 0, 0) + u16(options.size) + options

    private fun option(code: Int, data: ByteArray) = u16(code) + u16(data.size) + data

    @Test
    fun unusualQueriesDoNotUseTheSharedCache() {
        val q = plain()
        assertNotNull(Dns.cacheKey(q, Dns.parseQuestion(q)!!))
        fun keyOrNull(b: ByteArray) = Dns.cacheKey(b, Dns.parseQuestion(b)!!)
        // RD=0 (上流によっては、再帰しない答え (referral など) が返る)
        assertNull(keyOrNull(plain().also { it[2] = 0 }))
        // Opcode が QUERY 以外
        assertNull(keyOrNull(plain().also { it[2] = (0x01 or (2 shl 3)).toByte() }))
        // 質問が 2 つ (2 つ目の質問はキーに入らない)
        val two = u16(0x1234) + u16(0x0100) + u16(2) + u16(0) + u16(0) + u16(0) +
            name("a", "example", "com") + u16(1) + u16(1) + name("b", "example", "com") + u16(1) + u16(1)
        assertNull(keyOrNull(two))
        // EDNS Client Subnet (8) 付き: 上流はその地域向けの答えを返すので、ほかのアプリに返さない
        assertNull(keyOrNull(withOptions(option(8, byteArrayOf(0, 1, 24, 0, 192.toByte(), 0, 2)))))
        // EDNS のバージョンが 0 以外
        assertNull(keyOrNull(withOptions(ByteArray(0), version = 1)))
        // 壊れたオプション (長さが RDATA の外まで)
        assertNull(keyOrNull(withOptions(u16(12) + u16(10) + ByteArray(2))))
        // cookie (10) と padding (12) は答えを変えないので、キャッシュを使う
        assertNotNull(keyOrNull(withOptions(option(10, ByteArray(8)) + option(12, ByteArray(20)))))
        assertEquals(key(withOpt(1232)), keyOrNull(withOptions(option(12, ByteArray(20)))))
    }

    /** a.example.com の A への答え (rcode・質問の件数を変えられる)。 */
    private fun answer(qname: ByteArray = name("a", "example", "com"), type: Int = 1, rcode: Int = 0, questions: Int = 1): ByteArray =
        u16(0x1234) + u16(0x8180 or rcode) + u16(questions) + u16(0) + u16(0) + u16(0) +
            (if (questions > 0) qname + u16(type) + u16(1) else ByteArray(0))

    @Test
    fun answerMustCarryTheSameQuestion() {
        val q = plain()
        assertTrue(Dns.answersQuery(q, answer()))
        // 名前の大文字小文字だけが違うのは同じ質問
        assertTrue(Dns.answersQuery(q, answer(qname = name("A", "Example", "COM"))))
        // 名前・種類が違う答えは受け取らない (偽の答えで別の名前のキャッシュを書き換えられないように)
        assertFalse(Dns.answersQuery(q, answer(qname = name("b", "example", "com"))))
        assertFalse(Dns.answersQuery(q, answer(qname = name("a", "example", "org"))))
        assertFalse(Dns.answersQuery(q, answer(type = 28)))
        // 種類の数値が英字のバイトと重なっても (65 = 'A' と 97 = 'a')、大文字小文字としてそろえない
        val https = u16(0x1234) + u16(0x0100) + u16(1) + u16(0) + u16(0) + u16(0) + name("a", "example", "com") + u16(65) + u16(1)
        assertFalse(Dns.answersQuery(https, answer(type = 97)))
        // 質問の無い答えは、エラーだけ受け取る
        assertTrue(Dns.answersQuery(q, answer(rcode = Dns.RCODE_SERVFAIL, questions = 0)))
        assertFalse(Dns.answersQuery(q, answer(rcode = Dns.RCODE_NOERROR, questions = 0)))
        assertFalse(Dns.answersQuery(q, answer(rcode = Dns.RCODE_NXDOMAIN, questions = 0)))
        // 途中で切れた答え
        assertFalse(Dns.answersQuery(q, answer().copyOf(20)))
    }
}
