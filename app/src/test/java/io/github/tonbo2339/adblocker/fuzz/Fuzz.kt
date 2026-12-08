package io.github.tonbo2339.adblocker.fuzz

import org.junit.Assert.fail
import java.io.File
import kotlin.random.Random

/**
 * 小さな自作のファザー。正しい入力 (種) を少しずつ壊して関数に流し、落ちないこと・遅すぎないことを確かめる。外部の道具は使わない。
 *
 * - 普段のテスト: 種を固定して、1 つの対象につき 1 秒 (毎回同じ入力になる)。
 * - 長く回すとき: `./gradlew testDebugUnitTest --tests '*Fuzz*' -Pfuzz.seconds=600` (種は毎回変わり、表示する。
 *   同じ入力を再現するには `-Pfuzz.seed=<表示された種>`)。
 * - 失敗: 対象ごとに許した例外以外の例外 (AssertionError = 性質の破れも含む)、1 件が `fuzz.slowMs` (既定 1000 ms) を超えたとき、
 *   1 件が 10 秒以上返らない (無限ループ) とき。
 *   失敗した入力は `build/fuzz-failures/` に書く。直したら `src/test/resources/fuzz/regress/<対象>/` に入れると、毎回流す。
 */
object Fuzz {
    private val longRun = System.getProperty("fuzz.seconds") != null
    val seconds: Double = System.getProperty("fuzz.seconds")?.toDoubleOrNull() ?: 1.0
    val seed: Long = System.getProperty("fuzz.seed")?.toLongOrNull() ?: if (longRun) System.nanoTime() else 20261208L
    private val slowMs: Long = System.getProperty("fuzz.slowMs")?.toLongOrNull() ?: 1000L

    /** 1 件がこれより長く返らなければ、止まった (無限ループ) とみなす。遅すぎる (slowMs) と違い、返ってくるのを待てない */
    private const val HANG_MS = 10_000L
    private val NL = System.lineSeparator()

    /** 試している入力 (止まったときに、別のスレッドから読んで書き出す) */
    private class Progress {
        @Volatile var input: Any? = null
        @Volatile var n = -1
        @Volatile var startNs = 0L
    }

    fun bytes(target: String, seeds: List<ByteArray>, allowed: (Throwable) -> Boolean = { false }, check: (ByteArray) -> Unit) =
        run(target, seeds, ::mutateBytes, readRegress(target).map { it.readText().trim().hexToBytes() }, { it.toHex() }, allowed, check)

    fun strings(target: String, seeds: List<String>, allowed: (Throwable) -> Boolean = { false }, check: (String) -> Unit) =
        run(target, seeds, ::mutateString, readRegress(target).map { it.readText(Charsets.UTF_8) }, { it }, allowed, check)

    private fun <T> run(
        target: String,
        seeds: List<T>,
        mutate: (T, Random) -> T,
        regress: List<T>,
        show: (T) -> String,
        allowed: (Throwable) -> Boolean,
        check: (T) -> Unit,
    ) {
        // 入力を試すのは別のスレッド。止まった (返ってこない) 入力を、こちらで見つけて書き出す
        val progress = Progress()
        var error: Throwable? = null
        val worker = Thread({
            try {
                loop(target, seeds, mutate, regress, show, allowed, check, progress)
            } catch (t: Throwable) {
                error = t
            }
        }, "fuzz-$target")
        worker.isDaemon = true // 止まったままでも、テストの JVM は終われる
        worker.start()
        while (worker.isAlive) {
            worker.join(200)
            val input = progress.input
            if (worker.isAlive && input != null && System.nanoTime() - progress.startNs > HANG_MS * 1_000_000) {
                @Suppress("UNCHECKED_CAST")
                val file = save(target, progress.n, show(input as T))
                val where = worker.stackTrace.take(6).joinToString(NL) { "  at $it" }
                fail("fuzz $target で止まった入力 (${HANG_MS / 1000} 秒以上返らない。種 $seed・${progress.n} 件目・入力 $file)$NL$where")
            }
        }
        error?.let { throw it }
    }

    private fun <T> loop(
        target: String,
        seeds: List<T>,
        mutate: (T, Random) -> T,
        regress: List<T>,
        show: (T) -> String,
        allowed: (Throwable) -> Boolean,
        check: (T) -> Unit,
        progress: Progress,
    ) {
        val rnd = Random(seed xor target.hashCode().toLong())
        // 残してある失敗の入力と、種そのものは、毎回流す
        for (x in regress + seeds) runOne(target, x, -1, show, allowed, check, progress)
        val pool = seeds.toMutableList()
        val end = System.nanoTime() + (seconds * 1e9).toLong()
        var n = 0
        while (System.nanoTime() < end) {
            var x = pool[rnd.nextInt(pool.size)]
            repeat(1 + rnd.nextInt(4)) { x = mutate(x, rnd) }
            runOne(target, x, n, show, allowed, check, progress)
            // 壊した入力の一部も次の種にする (深い所に届きやすくする)
            if (rnd.nextInt(16) == 0) {
                if (pool.size < 256) pool += x else pool[seeds.size + rnd.nextInt(256 - seeds.size)] = x
            }
            n++
        }
        println("fuzz $target: $n 件 (種 $seed・$seconds 秒)")
    }

    private fun <T> runOne(
        target: String,
        x: T,
        n: Int,
        show: (T) -> String,
        allowed: (Throwable) -> Boolean,
        check: (T) -> Unit,
        progress: Progress,
    ) {
        val t0 = System.nanoTime()
        progress.startNs = t0
        progress.n = n
        progress.input = x
        try {
            check(x)
        } catch (e: Throwable) {
            if (e is AssertionError || !allowed(e)) {
                val file = save(target, n, show(x))
                val where = e.stackTrace.take(6).joinToString(NL) { "  at $it" }
                fail("fuzz $target で失敗 (種 $seed・$n 件目・入力 $file): $e$NL$where")
            }
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        if (ms > slowMs) fail("fuzz $target で遅すぎる入力 ($ms ms > $slowMs ms。種 $seed・$n 件目・入力 ${save(target, n, show(x))})")
    }

    private fun save(target: String, n: Int, text: String): String {
        val dir = File("build/fuzz-failures").apply { mkdirs() }
        val f = File(dir, "$target-$seed-$n.txt")
        f.writeText(text, Charsets.UTF_8)
        return f.path
    }

    private fun readRegress(target: String): List<File> =
        File("src/test/resources/fuzz/regress/$target").listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()

    // ---- 壊し方 (バイト列) ----
    private val INTERESTING8 = intArrayOf(0, 1, 0x3F, 0x40, 0x7F, 0x80, 0xC0, 0xFE, 0xFF)
    private val INTERESTING16 = intArrayOf(0, 1, 0x7F, 0x80, 0xFF, 0x100, 0x3FFF, 0x7FFF, 0x8000, 0xFFFF)

    fun mutateBytes(input: ByteArray, r: Random): ByteArray {
        val b = input
        if (b.isEmpty()) return ByteArray(1 + r.nextInt(16)) { r.nextInt(256).toByte() }
        return when (r.nextInt(9)) {
            0 -> b.copyOf().also { val i = r.nextInt(it.size); it[i] = (it[i].toInt() xor (1 shl r.nextInt(8))).toByte() }
            1 -> b.copyOf().also { it[r.nextInt(it.size)] = r.nextInt(256).toByte() }
            2 -> b.copyOf().also { it[r.nextInt(it.size)] = INTERESTING8[r.nextInt(INTERESTING8.size)].toByte() }
            3 -> if (b.size < 2) b else b.copyOf().also {
                // 長さ・数の欄 (16 ビット) を極端な値にする
                val i = r.nextInt(it.size - 1)
                val v = INTERESTING16[r.nextInt(INTERESTING16.size)]
                it[i] = (v shr 8).toByte()
                it[i + 1] = v.toByte()
            }
            4 -> {
                val at = r.nextInt(b.size + 1)
                b.copyOfRange(0, at) + ByteArray(1 + r.nextInt(8)) { r.nextInt(256).toByte() } + b.copyOfRange(at, b.size)
            }
            5 -> {
                val at = r.nextInt(b.size)
                val len = 1 + r.nextInt(minOf(16, b.size - at))
                b.copyOfRange(0, at) + b.copyOfRange(at + len, b.size)
            }
            6 -> b.copyOf(r.nextInt(b.size + 1))
            7 -> {
                val at = r.nextInt(b.size)
                val len = 1 + r.nextInt(minOf(32, b.size - at))
                val ins = r.nextInt(b.size + 1)
                b.copyOfRange(0, ins) + b.copyOfRange(at, at + len) + b.copyOfRange(ins, b.size)
            }
            else -> if (b.size < 2) b else b.copyOf().also {
                // DNS の名前の圧縮ポインタ (自分や前を指す = ループを作りうる)
                val i = r.nextInt(it.size - 1)
                val to = r.nextInt(i + 1)
                it[i] = (0xC0 or ((to shr 8) and 0x3F)).toByte()
                it[i + 1] = to.toByte()
            }
        }
    }

    // ---- 壊し方 (文字列) ----
    // 記号と、タブ・改行・NUL・全角の空白・バックスラッシュ・引用符 (コードで書く)
    private val SPECIAL = "*.@|^#!/:[] é-_0%~,='" + charArrayOf(9.toChar(), 13.toChar(), 10.toChar(), 0.toChar(), 0x3000.toChar(), 92.toChar(), 34.toChar(), '$').concatToString()
    private val PIECES = listOf(
        "@@", "||", "^", "0.0.0.0 ", "127.0.0.1" + 9.toChar(), "::1 ", "*.", "$" + "third-party", "##.ad", "/", "/24", "/129",
        "xn--", "..", "[::ffff:1.2.3.4]", "255.255.255.256",
    )

    fun mutateString(input: String, r: Random): String {
        val s = input
        return when (r.nextInt(8)) {
            0 -> { val at = r.nextInt(s.length + 1); s.substring(0, at) + SPECIAL[r.nextInt(SPECIAL.length)] + s.substring(at) }
            1 -> if (s.isEmpty()) s else { val at = r.nextInt(s.length); s.removeRange(at, at + 1) }
            2 -> { val at = r.nextInt(s.length + 1); s.substring(0, at) + PIECES[r.nextInt(PIECES.size)] + s.substring(at) }
            3 -> if (s.isEmpty()) s else { val at = r.nextInt(s.length); s.substring(0, at) + s[at].toString().repeat(2 + r.nextInt(300)) + s.substring(at + 1) }
            4 -> if (s.isEmpty()) s else { val a = r.nextInt(s.length); val len = 1 + r.nextInt(minOf(20, s.length - a)); s + s.substring(a, a + len) }
            5 -> s.uppercase()
            6 -> s.take(r.nextInt(s.length + 1))
            else -> if (s.isEmpty()) s else { val at = r.nextInt(s.length); s.substring(0, at) + (0x20 + r.nextInt(0x3000)).toChar() + s.substring(at + 1) }
        }
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
fun String.hexToBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
