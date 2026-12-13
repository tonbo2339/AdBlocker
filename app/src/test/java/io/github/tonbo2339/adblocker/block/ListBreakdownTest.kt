package io.github.tonbo2339.adblocker.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListBreakdownTest {

    private val counts = mapOf("ads.example.com" to 3, "tracker.net" to 2, "sub.tracker.net" to 4, "other.org" to 5)

    @Test
    fun countsDomainsListedDirectlyOrByParent() {
        val lines = sequenceOf("# comment", "ads.example.com", "tracker.net", "", "unrelated.io")
        // ads.example.com (3) + tracker.net (2) + 親の tracker.net に当たる sub.tracker.net (4)
        assertEquals(9, ListBreakdown.count(lines, ListBreakdown.index(counts), counts))
    }

    @Test
    fun ignoresAllowLinesAndCountsEachNameOnce() {
        val lines = sequenceOf("@@other.org", "ads.example.com", "example.com")
        assertEquals(3, ListBreakdown.count(lines, ListBreakdown.index(counts), counts))
    }

    @Test
    fun indexOfManyLongNamesStaysWithinTheLimit() {
        // 1 文字のラベル約 120 個 + ランダムな部分 + リストのドメイン、の名前を 5000 個。親の名前を全部残すと約 1 億文字になる
        val long = (0 until 5000).associate { i -> ("x.".repeat(120) + "r$i.doubleclick.net") to 1 }
        val index = ListBreakdown.index(long)
        assertTrue(index.keys.sumOf { it.length.toLong() } <= ListBreakdown.MAX_INDEX_CHARS + 120L * 260)
        // ふつうの名前は全部数える (上の counts は上限よりずっと小さい)
        assertEquals(counts.keys.flatMap { UserRules.selfAndParents(it).toList() }.toSet(), ListBreakdown.index(counts).keys)
    }

    @Test
    fun emptyListCountsNothing() {
        assertEquals(0, ListBreakdown.count(emptySequence(), ListBreakdown.index(counts), counts))
    }
}
