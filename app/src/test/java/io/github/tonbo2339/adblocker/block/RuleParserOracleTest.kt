package io.github.tonbo2339.adblocker.block

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 正規表現を使わない RuleParser が、以前の正規表現の版と同じ結果を返すか。
 * 以前の版 (OldParser) を正解として残し、作った行とランダムな行で比べる。
 * 環境変数 RULE_PARSER_CORPUS に生のリストのファイル (改行区切りで複数可) を渡すと、その全行でも比べる。
 */
class RuleParserOracleTest {

    /** 2026-12-06 まで使っていた版 (RuleParser.parse の正規表現の部分をそのまま写したもの)。 */
    private object OldParser {
        private val SINK_ADDRESSES = setOf("0.0.0.0", "127.0.0.1", "::", "::1")
        private val NOT_DOMAINS = setOf("localhost", "localhost.localdomain", "local", "broadcasthost", "0.0.0.0")
        private val DOMAIN = Regex("^(?=.{1,253}$)([a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?\\.)+[a-z0-9-]{2,63}$")
        private val WHITESPACE = Regex("\\s+")
        private val TRAILING_COMMENT = Regex("\\s#.*$")

        fun parse(rawLine: String): Rule? {
            val line = rawLine.trim()
            if (line.isEmpty() || line[0] == '#' || line[0] == '!' || line[0] == '[') return null
            if (line.startsWith("@@||")) return adblock(line.substring(4))?.let { Rule.Allow(it) }
            if (line.startsWith("@@")) return domainOrNull(line.substring(2))?.let { Rule.Allow(it) }
            if (line.startsWith("||")) return adblock(line.substring(2))?.let { Rule.Block(it) }
            val tokens = line.replace(TRAILING_COMMENT, "").trim().split(WHITESPACE)
            return when {
                tokens.size >= 2 && tokens[0] in SINK_ADDRESSES -> domainOrNull(tokens[1])?.let { Rule.Block(it) }
                tokens.size == 1 -> domainOrNull(tokens[0].removePrefix("*."))?.let { Rule.Block(it) }
                else -> null
            }
        }

        private fun adblock(body: String): String? {
            val caret = body.indexOf('^')
            if (caret <= 0) return null
            val rest = body.substring(caret + 1)
            if (rest.isNotEmpty() && rest != "|" && rest != "\$important") return null
            return domainOrNull(body.substring(0, caret))
        }

        private fun domainOrNull(s: String): String? {
            val d = s.lowercase().trimEnd('.')
            if (d in NOT_DOMAINS || !DOMAIN.matches(d)) return null
            return d
        }
    }

    private fun check(line: String) = assertEquals("line: \"$line\"", OldParser.parse(line), RuleParser.parse(line))

    @Test
    fun craftedLinesMatchTheOldParser() {
        val labels = listOf(
            "a", "ab", "a-b", "-a", "a-", "_a", "a_", "a_b", "1", "12", "x".repeat(63), "x".repeat(64), "A", "Ab", "a.b", "",
            "xn--abc", "Kads", "é", "a b", "a\tb", "*", "a*", "^", "#",
        )
        val tlds = listOf("com", "c", "co", "c-", "-c", "c_m", "1a", "x".repeat(63), "x".repeat(64), "COM", "")
        val domains = buildList {
            for (l in labels) for (t in tlds) add("$l.$t")
            for (l in labels) add("$l.$l.com")
            add("x".repeat(60) + "." + "y".repeat(60) + "." + "z".repeat(60) + "." + "w".repeat(60) + ".com") // 253 文字を超える
            add(List(63) { "ab" }.joinToString(".") + ".com")
            addAll(listOf("example.com.", "example.com..", ".example.com", "example..com", "localhost", "local", "0.0.0.0", "nodot", ""))
        }
        val forms = listOf<(String) -> String>(
            { it }, { "0.0.0.0 $it" }, { "127.0.0.1\t$it" }, { "::1 $it" }, { "192.168.1.1 $it" }, { "0.0.0.0 $it extra" },
            { "||$it^" }, { "||$it^|" }, { "||$it^\$important" }, { "||$it^\$third-party" }, { "@@||$it^" }, { "@@$it" },
            { "*.$it" }, { "$it # comment" }, { "$it\t#comment" }, { "$it#notacomment" }, { "  $it  " }, { "$it\u000B# x" },
            { "0.0.0.0 $it #c" }, { "$it " }, { "0.0.0.0 $it" }, { "# $it" }, { "! $it" }, { "[$it]" },
        )
        for (d in domains) for (f in forms) check(f(d))
    }

    @Test
    fun randomLinesMatchTheOldParser() {
        // 改行の文字 (リストの 1 行には入らない) を除いた、ルールに出てくる文字
        val alphabet = "abcxyzABZ0189-_.*^|@#!$[] \t\u000B\u000C é".toList()
        val random = Random(20261206)
        repeat(200_000) {
            val len = random.nextInt(0, 24)
            check(String(CharArray(len) { alphabet[random.nextInt(alphabet.size)] }))
        }
    }

    @Test
    fun realListsMatchTheOldParser() {
        val paths = System.getenv("RULE_PARSER_CORPUS") ?: return
        for (path in paths.lines().filter { it.isNotBlank() }) {
            val count = File(path.trim()).useLines { lines -> lines.onEach(::check).count() }
            // パスを間違えて、何も比べずに通るのを防ぐ
            assertTrue("no lines in $path", count > 1000)
            println("RuleParserOracleTest: $count lines match in $path")
        }
    }

    @Test
    fun wordsSplitsOnAsciiWhitespaceOnly() {
        assertEquals(listOf("a", "b", "c"), RuleParser.words("a \t b\u000Bc d e"))
        assertEquals(listOf("a b"), RuleParser.words("a b"))
        assertEquals(emptyList<String>(), RuleParser.words(""))
    }
}
