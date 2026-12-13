package io.github.tonbo2339.adblocker.ipc

import android.os.Bundle
import io.github.tonbo2339.adblocker.block.DomainCheck
import io.github.tonbo2339.adblocker.block.UserRules
import io.github.tonbo2339.adblocker.block.Verdict
import io.github.tonbo2339.adblocker.data.StatsStore
import io.github.tonbo2339.adblocker.log.QueryLog
import io.github.tonbo2339.adblocker.log.SessionStats
import io.github.tonbo2339.adblocker.update.AppUpdater
import io.github.tonbo2339.adblocker.update.UpdateJobs
import java.util.Date

/** プロセスの間で渡す値と Bundle の変換。書く側 (put〜) と読む側を並べて、食い違わないようにする。 */
internal object CoreCodec {

    // ---- ログ ----

    /** 1 回の受け渡しに入れるログの文字数の上限 (文字列は 1 文字 2 バイト。受け渡しの上限 (約 1 MB) に余裕を残す)。 */
    private const val MAX_LOG_CHARS = 200_000

    /**
     * 新しい順の entries のうち、文字数の合計が MAX_LOG_CHARS に収まる分だけ。ふつうは 500 件でも数万文字で、全部入る。
     * 名前の長い問い合わせが多いと、全部では受け渡しの上限を超え、画面のプロセスが開くたびに落ちるため。
     */
    fun fitForTransfer(entries: List<QueryLog.Entry>): List<QueryLog.Entry> {
        var chars = 0
        for ((i, e) in entries.withIndex()) {
            chars += e.domain.length + (e.via?.length ?: 0) + (e.app?.length ?: 0)
            if (chars > MAX_LOG_CHARS) return entries.subList(0, i)
        }
        return entries
    }

    fun putEntries(b: Bundle, all: List<QueryLog.Entry>) {
        val entries = fitForTransfer(all)
        val n = entries.size
        b.putStringArray("e.domain", Array(n) { entries[it].domain })
        b.putIntArray("e.verdict", IntArray(n) { entries[it].verdict.ordinal })
        b.putLongArray("e.time", LongArray(n) { entries[it].time })
        b.putIntArray("e.count", IntArray(n) { entries[it].count })
        b.putStringArray("e.via", Array(n) { entries[it].via })
        b.putStringArray("e.app", Array(n) { entries[it].app })
        b.putIntArray("e.ms", IntArray(n) { entries[it].ms })
    }

    /** 入っていなければ (ログが変わっていなければ) null。 */
    fun entries(b: Bundle): List<QueryLog.Entry>? {
        val domains = b.getStringArray("e.domain") ?: return null
        val verdicts = b.getIntArray("e.verdict") ?: return null
        val times = b.getLongArray("e.time") ?: return null
        val counts = b.getIntArray("e.count") ?: return null
        val via = b.getStringArray("e.via") ?: return null
        val apps = b.getStringArray("e.app") ?: return null
        val ms = b.getIntArray("e.ms") ?: return null
        val all = Verdict.entries
        return List(domains.size) {
            QueryLog.Entry(domains[it].orEmpty(), all[verdicts[it]], times[it], counts[it], via[it], apps[it], ms[it])
        }
    }

    // ---- ルール ----

    fun putOwner(b: Bundle, owner: Pair<UserRules.Kind, String>?) {
        if (owner == null) return
        b.putString("o.kind", owner.first.name)
        b.putString("o.rule", owner.second)
    }

    fun owner(b: Bundle): Pair<UserRules.Kind, String>? {
        val kind = b.getString("o.kind") ?: return null
        val rule = b.getString("o.rule") ?: return null
        return UserRules.Kind.valueOf(kind) to rule
    }

    // ---- ドメインの判定 (本体のメモリの状態から決まる部分) ----

    fun putLive(b: Bundle, live: DomainCheck.Live) {
        b.putBoolean("l.blocked", live.blocked)
        b.putBoolean("l.paused", live.paused)
        b.putBoolean("l.wifi", live.wifiUnblocked)
        putOwner(b, live.userRule)
    }

    fun live(b: Bundle) = DomainCheck.Live(
        blocked = b.getBoolean("l.blocked"),
        paused = b.getBoolean("l.paused"),
        wifiUnblocked = b.getBoolean("l.wifi"),
        userRule = owner(b),
    )

    // ---- 更新のジョブ ----

    fun putJobStatus(b: Bundle, status: UpdateJobs.Status) {
        b.putString("j.phase", status.phase.name)
        b.putInt("j.seq", status.seq)
        val outcome = status.outcome ?: return
        b.putBoolean("j.ok", outcome.ok)
        when (val app = outcome.app) {
            null -> {}
            AppUpdater.Result.UpToDate -> b.putString("j.app", "UpToDate")
            is AppUpdater.Result.Available -> b.putString("j.app", "Available").also { b.putString("j.appValue", app.version) }
            is AppUpdater.Result.Installing -> b.putString("j.app", "Installing").also { b.putString("j.appValue", app.version) }
            is AppUpdater.Result.Failed -> b.putString("j.app", "Failed").also { b.putString("j.appValue", app.message) }
        }
    }

    fun jobStatus(b: Bundle): UpdateJobs.Status {
        val outcome = if (b.containsKey("j.ok")) {
            val value = b.getString("j.appValue").orEmpty()
            val app = when (b.getString("j.app")) {
                "UpToDate" -> AppUpdater.Result.UpToDate
                "Available" -> AppUpdater.Result.Available(value)
                "Installing" -> AppUpdater.Result.Installing(value)
                "Failed" -> AppUpdater.Result.Failed(value)
                else -> null
            }
            UpdateJobs.Outcome(b.getBoolean("j.ok"), app)
        } else {
            null
        }
        val phase = UpdateJobs.Phase.valueOf(b.getString("j.phase") ?: UpdateJobs.Phase.IDLE.name)
        return UpdateJobs.Status(phase, b.getInt("j.seq"), outcome)
    }

    // ---- 統計 ----

    /** 統計のタブに出すもの (1 秒ごとに 1 回で受け取る)。 */
    class Stats(
        val week: List<StatsStore.Day>,
        val totals: StatsStore.Totals,
        val top: List<Pair<String, Int>>,
        val topApps: List<Pair<String, Int>>,
        /** 本体の SessionStats.version (ブロックが数えられるたびに変わる。リスト別の数え直しの判断に使う)。 */
        val blockedVersion: Long,
        val latency: SessionStats.Latency,
        val logEnabled: Boolean,
    )

    fun putStats(b: Bundle, s: Stats) {
        b.putLongArray("s.weekDate", LongArray(s.week.size) { s.week[it].date.time })
        b.putLongArray("s.weekBlocked", LongArray(s.week.size) { s.week[it].blocked })
        b.putLongArray("s.weekQueries", LongArray(s.week.size) { s.week[it].queries })
        b.putLongArray("s.totals", longArrayOf(s.totals.blocked, s.totals.queries, s.totals.since))
        putCounts(b, "s.top", s.top)
        putCounts(b, "s.apps", s.topApps)
        b.putLong("s.blockedVersion", s.blockedVersion)
        val l = s.latency
        b.putLongArray("s.latency", longArrayOf(l.forwarded.toLong(), l.averageMs, l.slowestMs, l.cacheHits.toLong(), l.noAnswers.toLong()))
        b.putBoolean("s.logEnabled", s.logEnabled)
    }

    fun stats(b: Bundle): Stats {
        val dates = b.getLongArray("s.weekDate") ?: LongArray(0)
        val blocked = b.getLongArray("s.weekBlocked") ?: LongArray(0)
        val queries = b.getLongArray("s.weekQueries") ?: LongArray(0)
        val t = b.getLongArray("s.totals") ?: LongArray(3)
        val l = b.getLongArray("s.latency") ?: LongArray(5)
        return Stats(
            week = List(dates.size) { StatsStore.Day(Date(dates[it]), blocked[it], queries[it]) },
            totals = StatsStore.Totals(t[0], t[1], t[2]),
            top = counts(b, "s.top"),
            topApps = counts(b, "s.apps"),
            blockedVersion = b.getLong("s.blockedVersion"),
            latency = SessionStats.Latency(l[0].toInt(), l[1], l[2], l[3].toInt(), l[4].toInt()),
            logEnabled = b.getBoolean("s.logEnabled"),
        )
    }

    fun putCounts(b: Bundle, key: String, list: List<Pair<String, Int>>) {
        b.putStringArray("$key.k", Array(list.size) { list[it].first })
        b.putIntArray("$key.v", IntArray(list.size) { list[it].second })
    }

    fun counts(b: Bundle, key: String): List<Pair<String, Int>> {
        val keys = b.getStringArray("$key.k") ?: return emptyList()
        val values = b.getIntArray("$key.v") ?: return emptyList()
        return List(keys.size) { keys[it].orEmpty() to values[it] }
    }
}
