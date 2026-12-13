package io.github.tonbo2339.adblocker.log

import io.github.tonbo2339.adblocker.block.Verdict
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** ログのファイルの大きさの上限・末尾だけの読み込み・CSV の書き出し。 */
class QueryLogFilesTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("querylog").toFile()
        // 前のテストで開いたままのファイルを閉じる (0 日 = 残さない)
        QueryLogFiles.configure(dir, 0)
    }

    @After
    fun tearDown() {
        QueryLogFiles.configure(dir, 0)
        QueryLogFiles.recent(1) // 書き込みのスレッドの片付けを待つ
        dir.deleteRecursively()
    }

    @Test
    fun tailReadsOnlyTheEndAndDropsTheCutLine() {
        val file = File(dir, "tail.tsv")
        file.writeText((1..1000).joinToString("") { "line$it\n" })
        val tail = QueryLogFiles.tailLines(file, 100)
        assertTrue(tail.cut)
        assertEquals("line1000", tail.lines.last())
        // 途中から読んだ最初の行 (欠けている) は捨てる
        assertTrue(tail.lines.all { it.startsWith("line") && it.removePrefix("line").toInt() in 900..1000 })
        assertTrue(tail.lines.sumOf { it.length + 1 } <= 100)

        val whole = QueryLogFiles.tailLines(file, 1_000_000)
        assertFalse(whole.cut)
        assertEquals(1000, whole.lines.size)
    }

    @Test
    fun dayFileStopsGrowingAtTheLimit() {
        QueryLogFiles.configure(dir, 1)
        // 今日の正午 (書いている途中で日付が変わって、ファイルが 2 つにならないように)
        val now = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0) }.timeInMillis
        val domain = "a".repeat(240) + ".example.com"
        // 1 行は約 270 バイト。上限を少し超える分だけ書く
        val n = (QueryLogFiles.MAX_DAY_BYTES / 250).toInt()
        repeat(n) { QueryLogFiles.append(QueryLog.Entry(domain, Verdict.LIST, now + it, 1)) }
        val recent = QueryLogFiles.recent(500) // 書き終わるのを待つ
        val files = dir.listFiles()!!.filter { it.name.endsWith(".tsv") }
        assertEquals(1, files.size)
        assertTrue("${files[0].length()}", files[0].length() <= QueryLogFiles.MAX_DAY_BYTES)
        assertTrue(files[0].length() > QueryLogFiles.MAX_DAY_BYTES - 1000)
        // 起動時の読み戻しは末尾だけを読み、最新の 500 件を古い順に返す
        assertEquals(500, recent.size)
        assertTrue(recent.zipWithNext().all { (a, b) -> a.time < b.time })
    }

    @Test
    fun csvFromMemoryNeutralizesControlCharactersAndFormulas() {
        val out = ByteArrayOutputStream()
        val entries = listOf(
            QueryLog.Entry("\t=HYPERLINK(\"http://x\")", Verdict.LIST, 0L, 1),
            QueryLog.Entry("\r=1+1", Verdict.LIST, 0L, 1, via = "=cmd", app = "-app"),
        )
        // ファイルに残していない (0 日) ので、メモリ上のログから書く
        QueryLogFiles.exportCsv(out, entries)
        val rows = out.toString(Charsets.UTF_8.name()).trimEnd('\n').split('\n').drop(1)
        assertEquals(2, rows.size)
        // 制御文字は「?」に置き換わり、行や列を崩さない
        assertFalse(rows.any { r -> r.any { it.isISOControl() } })
        // メモリ上のログは新しい順なので、書き出しでは後ろの行が先になる
        assertTrue(rows[1], rows[1].contains(",\"?=HYPERLINK(\"\"http://x\"\")\","))
        assertTrue(rows[0], rows[0].contains(",?=1+1,'=cmd,'-app,"))
    }
}
