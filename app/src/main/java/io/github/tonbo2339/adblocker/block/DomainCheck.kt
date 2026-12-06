package io.github.tonbo2339.adblocker.block

import android.content.Context
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.vpn.Pause
import io.github.tonbo2339.adblocker.vpn.WifiNetworks

/**
 * 「このドメインはなぜブロックされる (されない) のか」を調べる。
 * 問い合わせのたびには使わない。調べるときだけ、ダウンロードしたリストのファイルを読み直して当たる行を探す
 * (リストごとの集合を常に持つと、メモリが増えるため)。ファイルを読むのでメインスレッドで呼ばない。
 * 本体のメモリの状態で決まる部分 (live) は本体のプロセスで調べ、ファイルを読む部分 (check) は画面のプロセスで行う
 * (読むときに増えるメモリを、VPN のプロセスに残さないため)。
 */
object DomainCheck {
    /** リストの 1 行が当たった。domain は当たったドメイン (調べた名前そのものか、その親)。 */
    class Hit(val source: String, val domain: String, val allow: Boolean)

    /** 本体のプロセスの今の状態から決まる部分。 */
    class Live(
        /** 実際に今ブロックされるか (一時停止や Wi-Fi の設定も含めた結果)。 */
        val blocked: Boolean,
        val paused: Boolean,
        val wifiUnblocked: Boolean,
        val userRule: Pair<UserRules.Kind, String>?,
    )

    class Result(
        val name: String,
        val live: Live,
        /** どのリストでも止めないドメインに当たったとき、そのドメイン。 */
        val builtinAllowed: String?,
        val hits: List<Hit>,
    ) {
        val blocked: Boolean get() = live.blocked
    }

    /** 本体のプロセスで呼ぶ (ブロックリストを読み込んであること)。 */
    fun live(name: String) = Live(
        blocked = Filter.decide(name).blocked,
        paused = Pause.isPaused(),
        wifiUnblocked = WifiNetworks.isUnblocked(),
        userRule = UserRules.ruleOwner(name),
    )

    /** live に、リストのファイルで当たる行を足す。どのプロセスで呼んでもよい。 */
    fun check(context: Context, name: String, live: Live): Result {
        val candidates = UserRules.selfAndParents(name).toSet()
        val hits = mutableListOf<Hit>()
        eachList(context) { source, lines -> hits += scan(lines, candidates, source) }
        return Result(
            name = name,
            live = live,
            builtinAllowed = candidates.firstOrNull { it in BlockList.ALWAYS_ALLOWED },
            hits = hits,
        )
    }

    /** 正規化済みの行 (ドメイン、"@@ドメイン"、"#" コメント) のうち、candidates に当たるもの。 */
    internal fun scan(lines: Sequence<String>, candidates: Set<String>, source: String): List<Hit> {
        val hits = mutableListOf<Hit>()
        for (raw in lines) {
            val rule = RuleParser.readNormalized(raw) ?: continue
            if (rule.domain in candidates) hits += Hit(source, rule.domain, rule is Rule.Allow)
        }
        return hits
    }

    /**
     * 使っているリストを 1 つずつ、(リストの名前, 正規化済みの行) で渡す。ファイルを読むのでメインスレッドで呼ばない。
     * 一覧を取ったあとに消されたファイルは飛ばす。
     */
    internal fun eachList(context: Context, action: (source: String, lines: Sequence<String>) -> Unit) {
        val files = BlockList.downloadedFiles(context)
        for (file in files) {
            BlockList.readLinesIfPresent(file) { action(sourceName(context, file.name.removeSuffix(".txt")), it) }
        }
        if (BlockList.bundledInUse(context, files)) {
            BlockList.openBundled(context).bufferedReader().useLines { action(sourceName(context, BlockList.BUNDLED_SOURCE_ID), it) }
        }
    }

    private fun sourceName(context: Context, id: String): String =
        BlockListUpdater.BUILT_IN.firstOrNull { it.id == id }?.name
            ?: Prefs.customSourceUrls(context).map { BlockListUpdater.custom(it) }.firstOrNull { it.id == id }?.name
            ?: id
}
