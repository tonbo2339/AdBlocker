package io.github.tonbo2339.adblocker.block

import android.content.Context
import io.github.tonbo2339.adblocker.log.DebugLog

/**
 * 今回ブロックしたドメインが、どのリストに載っているかの内訳 (統計の「リスト別」)。
 * ブロックのたびには調べない。統計を開いたとき、ダウンロードしたリストのファイルを読み直して数える
 * (リストごとの集合を常に持つと、メモリが増えるため)。同じドメインが複数のリストに載っていれば、それぞれに数える。
 * **画面のプロセスで数える** (ファイルを読むときに増えるメモリが、VPN のプロセスに残らないように。2026-12-06)。
 * ドメインごとの回数は、本体のプロセスから受け取る (ipc/Core.blockedCounts)。
 */
object ListBreakdown {
    private const val TAG = "ListBreakdown"

    /** 再計算の最短の間隔 (ファイルを読むので、統計を開いている間も頻繁には行わない)。 */
    private const val MIN_INTERVAL_MS = 15_000L

    class Row(val source: String, val blocked: Int)

    @Volatile
    var rows: List<Row> = emptyList()
        private set

    /** rows を作ったときの SessionStats.version (変わっていなければ作り直さない)。 */
    private var computedVersion = -1L
    private var computedAt = 0L
    private var running = false

    /** clear() のたびに増える。数えている間に集計が消されたら、その結果は捨てる。 */
    private var epoch = 0

    /** 統計をリセットしたとき、内訳も消す。 */
    @Synchronized
    fun clear() {
        epoch++
        rows = emptyList()
        computedVersion = -1L
        computedAt = 0L
    }

    /**
     * version (本体の SessionStats.version。統計の画面が 1 秒ごとに受け取る) が変わっていて、前に数えてから間隔が空いていれば、
     * 別のスレッドで counts (ドメインごとのブロック回数) を受け取って数え直し、終わったら onDone (そのスレッドで呼ぶ)。
     * 数え直すときだけ true を返す。
     */
    @Synchronized
    fun refreshIfStale(
        context: Context,
        version: Long,
        counts: () -> Map<String, Int>,
        now: Long = System.currentTimeMillis(),
        onDone: () -> Unit,
    ): Boolean {
        // 統計の画面は 1 秒ごとに呼ぶので、軽い確認 (実行中・変化・間隔) だけで済ませる
        if (running || version == computedVersion || now - computedAt < MIN_INTERVAL_MS) return false
        running = true
        val startedEpoch = epoch
        val app = context.applicationContext
        Thread({
            try {
                val map = counts()
                val result = if (map.isEmpty()) emptyList() else compute(app, map)
                synchronized(this) {
                    if (epoch == startedEpoch) {
                        rows = result
                        computedVersion = version
                        computedAt = System.currentTimeMillis()
                    }
                }
                onDone()
            } catch (e: Exception) {
                // ファイルを読めなかった等。ここで落ちるとアプリごと終わるので、記録して、次の間隔まで数え直さない
                DebugLog.w(TAG, "breakdown failed", e)
                synchronized(this) { computedAt = System.currentTimeMillis() }
            } finally {
                synchronized(this) { running = false }
            }
        }, "ListBreakdown").start()
        return true
    }

    private fun compute(context: Context, counts: Map<String, Int>): List<Row> {
        val index = index(counts)
        val totals = LinkedHashMap<String, Int>()
        DomainCheck.eachList(context) { source, lines -> totals[source] = count(lines, index, counts) }
        return totals.filter { it.value > 0 }.map { Row(it.key, it.value) }.sortedByDescending { it.blocked }
    }

    /**
     * index() に残す親の名前の文字数の合計の上限。ふつうは数千件でも数十万文字。
     * ラベルの多い長い名前では、親の名前の文字数が名前の長さの 2 乗で増え、画面のプロセスのメモリを使い切るので、
     * 超えたら残りの名前は数えない (内訳が少なめに出るだけ)。
     */
    internal const val MAX_INDEX_CHARS = 4_000_000

    /** リストの行に書かれうるドメイン (問い合わせた名前そのものと、その親) → それで止まる問い合わせ名、を引けるようにする。 */
    internal fun index(counts: Map<String, Int>): Map<String, List<String>> {
        val byListed = HashMap<String, MutableList<String>>()
        var chars = 0L
        for (name in counts.keys) {
            if (chars > MAX_INDEX_CHARS) break
            for (listed in UserRules.selfAndParents(name)) {
                byListed.getOrPut(listed) { chars += listed.length; mutableListOf() } += name
            }
        }
        return byListed
    }

    /** lines (正規化済みのリストの行) に載っているドメインについて、counts のブロック回数を合計する。同じ名前は 1 回だけ数える。 */
    internal fun count(lines: Sequence<String>, index: Map<String, List<String>>, counts: Map<String, Int>): Int {
        val matched = HashSet<String>()
        for (raw in lines) {
            val rule = RuleParser.readNormalized(raw) as? Rule.Block ?: continue
            index[rule.domain]?.let { matched += it }
        }
        return matched.sumOf { counts.getValue(it) }
    }
}
