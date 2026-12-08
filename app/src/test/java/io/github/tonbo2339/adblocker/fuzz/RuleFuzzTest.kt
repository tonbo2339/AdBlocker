package io.github.tonbo2339.adblocker.fuzz

import io.github.tonbo2339.adblocker.block.IpRule
import io.github.tonbo2339.adblocker.block.RuleParser
import io.github.tonbo2339.adblocker.block.RuleText
import io.github.tonbo2339.adblocker.block.UserRules
import io.github.tonbo2339.adblocker.dns.CustomDns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ブロックリストの行・自分のルール・IP のルール・自分で指定する DNS の入力の解析を、壊した入力で叩く (Fuzz.kt)。
 * ブロックリストはネットから取るので、どんな行でも落ちないこと・遅すぎないことを確かめる。
 */
class RuleFuzzTest {
    private val nl = 10.toChar().toString()
    private val tab = 9.toChar().toString()

    private val lines = listOf(
        "0.0.0.0 ads.example.com",
        "127.0.0.1${tab}tracker.example.net # コメント",
        "||ads.example.org^",
        "@@||good.example.org^",
        "||x.example.com^\$third-party",
        "ads.example.com",
        "::1 v6.example.com",
        "! comment",
        "*.ads.example.com",
        "example.com##.ad",
    )

    /** 種の多くが読めること (読めない種ばかりだと、奥まで届かない) */
    @Test fun seedsAreValid() {
        assertTrue(lines.count { RuleParser.parse(it) != null } >= 6)
        assertEquals(2, RuleText.parse("ads.example.com$nl@@good.example.org").let { it.block.size + it.allow.size })
        assertNotNull(UserRules.normalize("*.example.org"))
        assertNotNull(IpRule.normalize("2001:db8::/32"))
        assertNotNull(CustomDns.parse("https://dns.example.com/dns-query", "203.0.113.1"))
    }

    @Test fun ruleParser() = Fuzz.strings("rule-parser", lines) { line ->
        val rule = RuleParser.parse(line) ?: return@strings
        // 読めた行は、ドメインとして正しく、保存の形を通しても同じ
        assertTrue("ドメインではない: ${rule.domain}", RuleParser.isDomain(rule.domain))
        assertEquals(rule, RuleParser.readNormalized(RuleParser.format(rule)))
        RuleParser.words(line)
    }

    @Test fun ruleText() = Fuzz.strings("rule-text", listOf(lines.joinToString(nl), "# AdBlocker rules${nl}ads.example.com$nl@@good.example.org$nl")) { text ->
        val parsed = RuleText.parse(text)
        assertTrue(parsed.skipped >= 0)
        // 書き出して読み直しても、同じルールになる
        if (!parsed.tooMany) {
            val again = RuleText.parse(RuleText.format(parsed.block, parsed.allow))
            assertEquals(parsed.block, again.block)
            assertEquals(parsed.allow, again.allow)
        }
    }

    @Test fun userRuleNormalize() = Fuzz.strings(
        "user-rule-normalize",
        listOf("Ads.Example.com", "https://user@tracker.example.net:8443/path?q=1#f", "*.example.org", "*tracker*", "ads.*", "203.0.113.0/24", "[2001:db8::1]", "@@||a.example^"),
    ) { input ->
        for (allowIp in listOf(true, false)) {
            val n = UserRules.normalize(input, allowIp) ?: continue
            // 整えた結果をもう一度整えても変わらない (同じルールが 2 つの文字列にならない)
            assertEquals("normalize が冪等でない", n, UserRules.normalize(n, allowIp))
        }
    }

    @Test fun wildcard() = Fuzz.strings(
        "wildcard",
        listOf("*tracker* ads.tracker.example.com", "ads.* ads.example.net", "*.a.*.b x.a.y.b", "a*b*c*d*e*f*g aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.example"),
    ) { s ->
        // 「パターン 名前」の形 (壊れて空白が無くなれば、名前は空)
        UserRules.wildcardMatches(s.substringBefore(' '), s.substringAfter(' ', ""))
    }

    @Test fun ipRule() = Fuzz.strings("ip-rule", listOf("203.0.113.7", "203.0.113.0/24", "2001:db8::/32", "::ffff:192.0.2.1", "10.0.0.0/8", "fe80::1%wlan0")) { s ->
        IpRule.literal(s.substringBefore('/'))
        val n = IpRule.normalize(s) ?: return@strings
        val rule = IpRule.parse(n)
        assertNotNull("normalize の結果を parse できない: $n", rule)
        rule!!.contains(ByteArray(4))
        rule.contains(ByteArray(16))
    }

    @Test fun customDns() = Fuzz.strings(
        "custom-dns",
        listOf("https://dns.example.com/dns-query|203.0.113.1", "tls://dot.example.net|2001:db8::53", "dns.example.org|192.0.2.53, 192.0.2.54"),
    ) { s ->
        CustomDns.parse(s.substringBefore('|'), s.substringAfter('|', ""))
    }
}
