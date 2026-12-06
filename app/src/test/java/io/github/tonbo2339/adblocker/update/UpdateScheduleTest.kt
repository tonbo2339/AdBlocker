package io.github.tonbo2339.adblocker.update

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class UpdateScheduleTest {

    private val hour = 60 * 60 * 1000L

    private fun at(hour: Int, minute: Int) = Calendar.getInstance().apply {
        set(2026, Calendar.OCTOBER, 5, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }

    @Test
    fun delayUntilNextOccurrence() {
        // 22:00 から見た 4:00 は翌日なので 6 時間後
        assertEquals(6 * hour, UpdateSchedule.delayUntil(4 * 60, at(22, 0)))
        // 3:30 から見た 4:00 は 30 分後
        assertEquals(hour / 2, UpdateSchedule.delayUntil(4 * 60, at(3, 30)))
        // ちょうどその時刻なら、次は 24 時間後
        assertEquals(24 * hour, UpdateSchedule.delayUntil(4 * 60, at(4, 0)))
    }

    @Test
    fun keepsThePendingRunUnlessRetimed() {
        val now = at(10, 0)
        val pending = now.timeInMillis + 5 * hour
        // 回線の条件だけ変えたときや、プロセスの開始のたび: 予約してある回の時刻を保つ
        assertEquals(pending, UpdateSchedule.dueAt(4 * 60, now, 0, pending, retime = false))
        assertEquals(pending, UpdateSchedule.dueAt(null, now, 0, pending, retime = false))
        // 時刻を変えたとき: 新しい時刻で作り直す
        assertEquals(now.timeInMillis + 18 * hour, UpdateSchedule.dueAt(4 * 60, now, 0, pending, retime = true))
    }

    @Test
    fun withoutATimeRunsADayAfterTheLastRun() {
        val now = at(10, 0)
        // 前回が 3 時間前なら、21 時間後
        val last = now.timeInMillis - 3 * hour
        assertEquals(now.timeInMillis + 21 * hour, UpdateSchedule.dueAt(null, now, last, null, retime = false))
        // まだ一度も実行していない・前回から 1 日以上たっている: すぐ
        assertEquals(now.timeInMillis, UpdateSchedule.dueAt(null, now, 0, null, retime = false))
        assertEquals(now.timeInMillis, UpdateSchedule.dueAt(null, now, now.timeInMillis - 30 * hour, null, retime = false))
    }

    @Test
    fun nextRunAfterFinishing() {
        val now = at(4, 0)
        // 時刻の指定あり: 次のその時刻 (4:00 に終わったら翌日の 4:00)
        assertEquals(now.timeInMillis + 24 * hour, UpdateSchedule.nextDueAt(4 * 60, now))
        assertEquals(now.timeInMillis + 2 * hour, UpdateSchedule.nextDueAt(6 * 60, now))
        // 指定なし: 24 時間後
        assertEquals(now.timeInMillis + 24 * hour, UpdateSchedule.nextDueAt(null, now))
    }

    @Test
    fun retryBacksOffExponentially() {
        assertEquals(30_000L, UpdateSchedule.retryDelayMs(1))
        assertEquals(60_000L, UpdateSchedule.retryDelayMs(2))
        assertEquals(120_000L, UpdateSchedule.retryDelayMs(3))
    }
}
