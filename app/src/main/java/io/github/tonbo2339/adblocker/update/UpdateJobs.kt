package io.github.tonbo2339.adblocker.update

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.log.DebugLog
import java.io.File
import java.util.Calendar
import java.util.Date
import java.util.concurrent.CopyOnWriteArraySet

/**
 * ブロックリストとアプリの更新を、Android の JobScheduler で予約する
 * (WorkManager は使わない。APK と常駐するプロセスのメモリを減らすため。2026-12-06)。
 * - 毎日の自動更新: 1 回きりのジョブで予約し、終わるたびに次の回を予約し直す (時刻の指定を守るため。計算は UpdateSchedule)。
 * - 今すぐ: 画面のボタンと、足したリストのダウンロード。進み具合と結果は status() で見られ、変わると listener に知らせる。
 * ジョブは端末を再起動しても残る (setPersisted)。実行するのは UpdateJobService。
 */
object UpdateJobs {

    /** 更新の種類と、そのジョブの ID (毎日の回・今すぐ)。ID は端末に保存されるので変えない。 */
    enum class Kind(val dailyId: Int, val nowId: Int) {
        BLOCKLIST(1, 2),
        APP_UPDATE(3, 4),
    }

    enum class Phase { IDLE, WAITING_NETWORK, RUNNING }

    /** 実行の結果。app はアプリの更新の確認のときだけ。 */
    data class Outcome(val ok: Boolean, val app: AppUpdater.Result? = null)

    /** 「今すぐ」の様子。seq は終わるたびに増える (画面は、タップしたときより増えたら結果を表示する)。 */
    data class Status(val phase: Phase, val seq: Int, val outcome: Outcome?)

    internal const val KEY_ATTEMPT = "attempt"
    private const val KEY_DUE_AT = "due_at"
    private const val TAG = "UpdateJobs"

    /** 「今すぐ」の実行の様子 (このプロセスの中だけ)。running を立てるのは実行スレッド、結果を書くのはメインスレッド (afterRun)。 */
    private class NowState {
        @Volatile var running = false
        @Volatile var seq = 0
        @Volatile var outcome: Outcome? = null
    }

    private val states = Kind.entries.associateWith { NowState() }
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    private fun scheduler(context: Context): JobScheduler = context.getSystemService(JobScheduler::class.java)

    private fun component(context: Context) = ComponentName(context, UpdateJobService::class.java)

    /**
     * 毎日の自動更新を、2 種類とも予約する (プロセスの開始と、設定を変えたとき)。
     * retime: 時刻を変えたとき true (予定を作り直す)。それ以外は、予約してある回の時刻を保ったまま、回線の条件だけ新しくする。
     */
    fun scheduleDaily(context: Context, retime: Boolean = false) {
        val scheduler = scheduler(context)
        val now = Calendar.getInstance()
        for (kind in Kind.entries) {
            val pending = scheduler.getPendingJob(kind.dailyId)?.extras
            val dueAt = UpdateSchedule.dueAt(
                Prefs.updateTimeMinutes(context), now, lastRunAt(context, kind),
                pending?.getLong(KEY_DUE_AT)?.takeIf { it > 0 }, retime,
            )
            // 再試行を待っている回は、その回数を引き継ぐ
            scheduleDailyAt(context, kind, dueAt, if (retime) 0 else pending?.getInt(KEY_ATTEMPT) ?: 0)
        }
    }

    /** 今すぐ実行する。すでに待っている・実行中なら、何もしない。 */
    fun runNow(context: Context, kind: Kind) {
        if (states.getValue(kind).running || scheduler(context).getPendingJob(kind.nowId) != null) return
        scheduleNow(context, kind, attempt = 0, delayMs = 0)
        changed()
    }

    /** 「今すぐ」の様子。 */
    fun status(context: Context, kind: Kind): Status {
        val state = states.getValue(kind)
        val pending = if (state.running) null else scheduler(context).getPendingJob(kind.nowId)
        val phase = when {
            state.running -> Phase.RUNNING
            pending == null -> Phase.IDLE
            // 再試行の待ちは「更新中」と見せる。初めの待ちは、ネットワークを待っている
            pending.extras.getInt(KEY_ATTEMPT) > 0 -> Phase.RUNNING
            else -> Phase.WAITING_NETWORK
        }
        return Status(phase, state.seq, state.outcome)
    }

    /** status() が変わったら、メインスレッドで呼ぶ。 */
    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    /**
     * 以前の版の WorkManager の名残を消す (別のスレッドから呼ぶ)。
     * WorkManager が予約したジョブ (このアプリにはもう無いサービスを呼ぶ) と、そのデータベース・設定のファイル。
     */
    fun removeLegacyWork(context: Context) {
        val scheduler = scheduler(context)
        val ours = component(context)
        for (job in scheduler.allPendingJobs) {
            if (job.service == ours) continue
            scheduler.cancel(job.id)
            DebugLog.i(TAG, "cancelled a stale job ${job.id} (${job.service.className})")
        }
        // Android 14 以上では、WorkManager は自分の名前空間にジョブを入れる (allPendingJobs には出てこない)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val work = scheduler.forNamespace(WORK_NAMESPACE)
            if (work.allPendingJobs.isNotEmpty()) {
                work.cancelAll()
                DebugLog.i(TAG, "cancelled the WorkManager jobs")
            }
        }
        context.deleteDatabase(WORK_DB)
        for (suffix in listOf("", "-shm", "-wal", "-journal")) File(context.noBackupFilesDir, WORK_DB + suffix).delete()
        context.deleteSharedPreferences("androidx.work.util.preferences")
    }

    private const val WORK_DB = "androidx.work.workdb"
    private const val WORK_NAMESPACE = "androidx.work.systemjobscheduler"

    /** ジョブ ID から、種類と、毎日の回かどうか。知らない ID は null。 */
    internal fun jobOf(id: Int): Pair<Kind, Boolean>? = Kind.entries.firstNotNullOfOrNull {
        when (id) {
            it.dailyId -> it to true
            it.nowId -> it to false
            else -> null
        }
    }

    /** UpdateJobService が「今すぐ」を始めるときに呼ぶ。 */
    internal fun started(kind: Kind) {
        states.getValue(kind).running = true
        changed()
    }

    /**
     * UpdateJobService が実行し終えて、ジョブを終わらせたあとに、メインスレッドで呼ぶ (同じ ID を実行中に予約すると、実行中のジョブが止められるため)。
     * 失敗したブロックリストは少し待って再試行し、毎日の回は次の回を予約する。
     */
    internal fun afterRun(context: Context, kind: Kind, daily: Boolean, attempt: Int, outcome: Outcome) {
        val retry = !outcome.ok && kind == Kind.BLOCKLIST && attempt < UpdateSchedule.MAX_RETRIES
        val now = Calendar.getInstance()
        if (daily) {
            val dueAt = if (retry) {
                now.timeInMillis + UpdateSchedule.retryDelayMs(attempt + 1)
            } else {
                UpdateSchedule.nextDueAt(Prefs.updateTimeMinutes(context), now)
            }
            scheduleDailyAt(context, kind, dueAt, if (retry) attempt + 1 else 0)
            return
        }
        val state = states.getValue(kind)
        if (retry) {
            scheduleNow(context, kind, attempt + 1, UpdateSchedule.retryDelayMs(attempt + 1))
        } else {
            state.outcome = outcome
            state.seq++
        }
        state.running = false
        changed()
    }

    /** 前に確認できた時刻 (時刻の指定が無いとき、その 24 時間後に次の回を予約する)。 */
    private fun lastRunAt(context: Context, kind: Kind): Long = when (kind) {
        Kind.BLOCKLIST -> Prefs.blocklistCheckedAt(context)
        Kind.APP_UPDATE -> Prefs.appUpdateCheckedAt(context)
    }

    /** 毎日の回を予約する。設定「Wi-Fi のときだけ自動更新」がオンなら、従量制でない回線に限る。 */
    private fun scheduleDailyAt(context: Context, kind: Kind, dueAt: Long, attempt: Int) {
        val network = if (Prefs.updateOnWifiOnly(context)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        val delay = (dueAt - System.currentTimeMillis()).coerceAtLeast(0)
        schedule(context, kind.dailyId, network, delay, PersistableBundle().apply {
            putInt(KEY_ATTEMPT, attempt)
            putLong(KEY_DUE_AT, dueAt)
        })
        DebugLog.i(TAG, "daily $kind: due ${Date(dueAt)}${if (attempt > 0) " (retry $attempt)" else ""}")
    }

    /** 「今すぐ」を予約する。ユーザーが自分で押したので、回線の種類は問わない。 */
    private fun scheduleNow(context: Context, kind: Kind, attempt: Int, delayMs: Long) {
        schedule(context, kind.nowId, JobInfo.NETWORK_TYPE_ANY, delayMs, PersistableBundle().apply { putInt(KEY_ATTEMPT, attempt) })
    }

    private fun schedule(context: Context, id: Int, network: Int, delayMs: Long, extras: PersistableBundle) {
        val job = JobInfo.Builder(id, component(context))
            .setRequiredNetworkType(network)
            .setMinimumLatency(delayMs)
            .setPersisted(true)
            .setExtras(extras)
            .build()
        if (scheduler(context).schedule(job) != JobScheduler.RESULT_SUCCESS) DebugLog.i(TAG, "failed to schedule job $id")
    }

    private fun changed() {
        main.post { for (listener in listeners) listener() }
    }
}
