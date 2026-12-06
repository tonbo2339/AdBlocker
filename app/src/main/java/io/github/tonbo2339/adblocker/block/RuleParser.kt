package io.github.tonbo2339.adblocker.block

/** ブロックリストの 1 行を解釈した結果。 */
sealed interface Rule {
    val domain: String

    data class Block(override val domain: String) : Rule
    data class Allow(override val domain: String) : Rule
}

/**
 * hosts 形式 (`0.0.0.0 ads.example.com`)、ドメインだけの形式、AdGuard / Adblock の DNS 用ルール
 * (`||ads.example.com^`、例外 `@@||example.com^`) を読む。
 * それ以外 (正規表現、ワイルドカード、$client 等の修飾子付き) は DNS 単位で判定できないので無視する。
 */
object RuleParser {
    private val SINK_ADDRESSES = setOf("0.0.0.0", "127.0.0.1", "::", "::1")
    private val NOT_DOMAINS = setOf("localhost", "localhost.localdomain", "local", "broadcasthost", "0.0.0.0")

    // 正規表現は使わない。リストの数十万行を 1 行ずつ読むので、Android の正規表現 (ICU。照合のたびにネイティブのメモリを取る)
    // だと、毎日の更新でネイティブのメモリが十数 MB 増えたまま戻らず (VPN のプロセスは終わらないので返されない)、時間もかかった

    /** アプリが保存する正規化済みの形式 (1 行 1 ルール)。例外は "@@" を付ける。 */
    fun format(rule: Rule): String = when (rule) {
        is Rule.Block -> rule.domain
        is Rule.Allow -> "@@" + rule.domain
    }

    /**
     * format() で書いた行 (と同梱リストの行) を読む。空行と "#" のコメントは null。
     * 自分で書いたファイルなので、parse() のような検証はしない。
     */
    fun readNormalized(rawLine: String): Rule? {
        val line = rawLine.trim()
        return when {
            line.isEmpty() || line[0] == '#' -> null
            line.startsWith("@@") -> Rule.Allow(line.substring(2))
            else -> Rule.Block(line)
        }
    }

    fun parse(rawLine: String): Rule? {
        val line = rawLine.trim()
        if (line.isEmpty() || line[0] == '#' || line[0] == '!' || line[0] == '[') return null

        if (line.startsWith("@@||")) return adblock(line.substring(4))?.let { Rule.Allow(it) }
        if (line.startsWith("@@")) return domainOrNull(line.substring(2))?.let { Rule.Allow(it) }
        if (line.startsWith("||")) return adblock(line.substring(2))?.let { Rule.Block(it) }

        // 行末コメント (空白の後の #) を除いて空白で分割。
        // 空白の無い # は、Adblock 形式の要素を隠すルール (example.com##.ad) なので、ドメインとして読まない
        // (読むと、広告を出すサイトそのもの example.com を止めてしまう)
        val tokens = words(withoutTrailingComment(line).trim())
        return when {
            tokens.size >= 2 && tokens[0] in SINK_ADDRESSES -> domainOrNull(tokens[1])?.let { Rule.Block(it) }
            // "*.example.com" (ワイルドカード付きのドメインの形式。example.com とそのサブドメインを止めるのと同じ)
            tokens.size == 1 -> domainOrNull(tokens[0].removePrefix("*."))?.let { Rule.Block(it) }
            else -> null
        }
    }

    /** `ads.example.com^`、`ads.example.com^|`、`ads.example.com^$important` を受け付ける。 */
    private fun adblock(body: String): String? {
        val caret = body.indexOf('^')
        if (caret <= 0) return null
        val rest = body.substring(caret + 1)
        if (rest.isNotEmpty() && rest != "|" && rest != "\$important") return null
        return domainOrNull(body.substring(0, caret))
    }

    private fun domainOrNull(s: String): String? {
        val d = s.lowercase().trimEnd('.')
        if (d in NOT_DOMAINS || !isDomain(d)) return null
        return d
    }

    /**
     * 小文字にしたドメイン名として正しいか (全体で 253 文字まで・ドットで区切った 2 つ以上のラベル)。
     * 最後のラベル (TLD) 以外は 1〜63 文字の英小文字・数字・"_"・"-" で、先頭と末尾は "-" でない。
     * TLD は 2〜63 文字の英小文字・数字・"-"。
     */
    internal fun isDomain(d: String): Boolean {
        if (d.isEmpty() || d.length > 253) return false
        val lastDot = d.lastIndexOf('.')
        if (lastDot <= 0 || d.length - lastDot - 1 !in 2..63) return false
        for (i in lastDot + 1 until d.length) {
            val c = d[i]
            if (c !in 'a'..'z' && c !in '0'..'9' && c != '-') return false
        }
        var start = 0
        while (start <= lastDot) {
            val end = d.indexOf('.', start) // lastDot がドットなので、必ず lastDot 以下で見つかる
            if (end - start !in 1..63 || d[start] == '-' || d[end - 1] == '-') return false
            for (i in start until end) {
                val c = d[i]
                if (c !in 'a'..'z' && c !in '0'..'9' && c != '_' && c != '-') return false
            }
            start = end + 1
        }
        return true
    }

    /** 行末のコメント (空白の直後の "#" から後ろ) を除く。 */
    private fun withoutTrailingComment(line: String): String {
        for (i in 0 until line.length - 1) if (isSpace(line[i]) && line[i + 1] == '#') return line.substring(0, i)
        return line
    }

    /**
     * 空白で区切った語 (前後の空白は除いておくこと)。呼び出し側は 1 つか 2 つ以上かだけを見るので、3 つ目までしか取らない。
     * 空白は、正規表現の \s と同じ ASCII の空白だけ (以前は Regex("\\s+") で分けていた)。
     */
    internal fun words(s: String): List<String> {
        val out = ArrayList<String>(3)
        var i = 0
        while (i < s.length && out.size < 3) {
            while (i < s.length && isSpace(s[i])) i++
            if (i == s.length) break
            val start = i
            while (i < s.length && !isSpace(s[i])) i++
            out += s.substring(start, i)
        }
        return out
    }

    private fun isSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'
}
