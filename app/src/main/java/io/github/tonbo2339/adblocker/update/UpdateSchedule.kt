package io.github.tonbo2339.adblocker.update

import java.util.Calendar

/**
 * 自動更新の予定の計算 (Android に依存しない。UpdateJobs が使う)。
 * 毎日の更新は 1 回きりのジョブで予約し、終わるたびに次の回を予約し直す。そのため「次はいつか」をここで決める。
 */
object UpdateSchedule {
    const val DAY_MS = 24 * 60 * 60 * 1000L

    /** 失敗したときに再試行する回数 (ブロックリストだけ。アプリの更新の確認は翌日に任せる)。 */
    const val MAX_RETRIES = 3

    private const val RETRY_BASE_MS = 30_000L

    /** 次に minutes (0 時からの分) になるまでのミリ秒。ちょうどその時刻なら 24 時間後。 */
    fun delayUntil(minutes: Int, now: Calendar = Calendar.getInstance()): Long {
        val target = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
        }
        return target.timeInMillis - now.timeInMillis
    }

    /**
     * 毎日の更新を予約するときの予定時刻 (エポックからのミリ秒)。
     * pendingDueAt: すでに予約してある回の予定時刻。retime (時刻の設定を変えた) でなければ、それを保つ
     * (回線の条件だけ変えたときや、プロセスの開始のたびに予約し直しても、予定がずれないように)。
     * lastRunAt: 前に実行した時刻 (0 = まだ)。時刻の指定が無いときは、その 24 時間後 (過ぎていればすぐ)。
     */
    fun dueAt(timeMinutes: Int?, now: Calendar, lastRunAt: Long, pendingDueAt: Long?, retime: Boolean): Long {
        if (pendingDueAt != null && !retime) return pendingDueAt
        val nowMs = now.timeInMillis
        return if (timeMinutes != null) nowMs + delayUntil(timeMinutes, now) else maxOf(nowMs, lastRunAt + DAY_MS)
    }

    /** 実行し終えたあとの、次の回の予定時刻。 */
    fun nextDueAt(timeMinutes: Int?, now: Calendar): Long =
        now.timeInMillis + if (timeMinutes != null) delayUntil(timeMinutes, now) else DAY_MS

    /** attempt 回目 (1 から) の再試行までの待ち時間。30 秒・1 分・2 分 (WorkManager の既定と同じ)。 */
    fun retryDelayMs(attempt: Int): Long = RETRY_BASE_MS shl (attempt - 1).coerceIn(0, 10)
}
