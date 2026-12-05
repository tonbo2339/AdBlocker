package io.github.tonbo2339.adblocker.block

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** リストのファイルの読み込み (BlockList.readLinesIfPresent)。一覧を取ったあとに消されたファイルで落ちないこと。 */
class BlockListReadTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun readsExistingFile() {
        val f = File(tmp.root, "a.txt").apply { writeText("# c\nads.example.com\n@@ok.example.org\n") }
        assertEquals(3, BlockList.readLinesIfPresent(f) { it.count() })
    }

    @Test
    fun removedFileIsTreatedAsMissing() {
        val f = File(tmp.root, "gone.txt").apply { writeText("ads.example.com\n") }
        f.delete()
        assertNull(BlockList.readLinesIfPresent(f) { it.count() })
    }
}
