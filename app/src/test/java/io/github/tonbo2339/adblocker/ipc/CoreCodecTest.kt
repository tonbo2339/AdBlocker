package io.github.tonbo2339.adblocker.ipc

import io.github.tonbo2339.adblocker.block.Verdict
import io.github.tonbo2339.adblocker.log.QueryLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** ログを画面のプロセスに渡すときの大きさの上限。 */
class CoreCodecTest {

    @Test
    fun usualLogIsSentWhole() {
        val entries = List(QueryLog.CAPACITY) { QueryLog.Entry("host$it.example.com", Verdict.PASS, it.toLong(), 1, app = "com.example.app") }
        assertSame(entries, CoreCodec.fitForTransfer(entries))
    }

    @Test
    fun longNamesAreCutToStayUnderTheTransferLimit() {
        // 長い名前 (エスケープ込みで約 500 文字) と CNAME の行き先 (約 300 文字) が 500 件: 全部では約 1 MB になる
        val entries = List(QueryLog.CAPACITY) { QueryLog.Entry("x".repeat(500), Verdict.LIST, it.toLong(), 1, via = "y".repeat(300), app = "z".repeat(100)) }
        val sent = CoreCodec.fitForTransfer(entries)
        assertTrue(sent.size in 1 until entries.size)
        assertTrue(sent.sumOf { it.domain.length + it.via!!.length + it.app!!.length } <= 200_000)
        // 新しい順の先頭 (最新) から残す
        assertEquals(entries.take(sent.size), sent)
    }
}
