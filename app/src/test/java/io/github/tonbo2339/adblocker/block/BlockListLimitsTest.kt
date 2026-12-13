package io.github.tonbo2339.adblocker.block

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

/** ブロックリストの取得で読む大きさ・行の長さ・ルールの数の上限。 */
class BlockListLimitsTest {

    private fun stream(text: String) = ByteArrayInputStream(text.toByteArray())

    @Test
    fun splitsLinesAndSkipsOverlongOnes() {
        val text = "a.example.com\r\n" + "x".repeat(5000) + "\n0.0.0.0 b.example.com\rc.example.com"
        assertEquals(
            listOf("a.example.com", "0.0.0.0 b.example.com", "c.example.com"),
            BlockListUpdater.listLines(stream(text), maxLine = 100).toList(),
        )
    }

    @Test
    fun stopsReadingPastTheByteLimit() {
        // 改行の無い、終わらない本文 (1 行をメモリに溜め続けない)
        val endless = object : InputStream() {
            override fun read(): Int = 'a'.code
        }
        try {
            BlockListUpdater.listLines(endless, maxBytes = 1_000_000).count()
            fail("should stop")
        } catch (_: IOException) {
        }
    }

    @Test
    fun tooManyRulesFailsAndDeletesTheTemporaryFile() {
        val tmp = File.createTempFile("list", ".tmp")
        val lines = (1..11).asSequence().map { "host$it.example.com" }
        try {
            BlockListUpdater.writeRules(lines, tmp, maxRules = 10)
            fail("should refuse")
        } catch (_: IOException) {
        }
        assertFalse(tmp.exists())
        // 上限ちょうどまでは書く
        assertEquals(10, BlockListUpdater.writeRules(lines.take(10), tmp, maxRules = 10))
        assertEquals(10, tmp.readLines().size)
        tmp.delete()
    }
}
