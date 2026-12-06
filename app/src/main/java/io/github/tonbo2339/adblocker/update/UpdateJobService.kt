package io.github.tonbo2339.adblocker.update

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.os.Handler
import io.github.tonbo2339.adblocker.block.BlockList
import io.github.tonbo2339.adblocker.block.BlockListUpdater
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.log.DebugLog
import io.github.tonbo2339.adblocker.surface.Notifications
import io.github.tonbo2339.adblocker.update.UpdateJobs.Kind
import io.github.tonbo2339.adblocker.update.UpdateJobs.Outcome
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** UpdateJobs が予約したジョブ (ブロックリストの更新・アプリの更新の確認) を、別のスレッドで実行する。 */
class UpdateJobService : JobService() {

    private companion object {
        const val TAG = "UpdateJobService"
        const val IDLE_THREAD_KEEP_ALIVE_S = 30L

        /** 種類ごとに 1 本のスレッドで順に実行する (毎日の回と「今すぐ」が重ならないように)。使わない間はスレッドを止める。 */
        val executors = Kind.entries.associateWith {
            ThreadPoolExecutor(0, 1, IDLE_THREAD_KEEP_ALIVE_S, TimeUnit.SECONDS, LinkedBlockingQueue())
        }
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val (kind, daily) = UpdateJobs.jobOf(params.jobId) ?: return false
        val attempt = params.extras.getInt(UpdateJobs.KEY_ATTEMPT)
        val app = applicationContext
        executors.getValue(kind).execute {
            if (!daily) UpdateJobs.started(app, kind)
            val outcome = try {
                run(app, kind, daily)
            } catch (e: Exception) {
                DebugLog.i(TAG, "$kind failed: $e")
                Outcome(ok = false)
            }
            jobFinished(params, false)
            // jobFinished はメインスレッドで後から処理される。そのあとで次の回を予約する
            // (先に同じ ID を予約すると、まだ実行中のジョブを置き換えて止めてしまう)
            main.post { UpdateJobs.afterRun(app, kind, daily, attempt, outcome) }
        }
        return true
    }

    private val main by lazy { Handler(mainLooper) }

    // 回線が切れたなどで止められても、実行は続ける (失敗したら、UpdateJobs.afterRun が再試行・次の回を予約する)
    override fun onStopJob(params: JobParameters): Boolean = false

    // 回線が変わっても何もしない (Android 14 以上で呼ばれる。書かないと、呼ばれるたびに警告がログに出る)
    override fun onNetworkChanged(params: JobParameters) {}

    private fun run(context: Context, kind: Kind, daily: Boolean): Outcome = when (kind) {
        Kind.BLOCKLIST -> {
            // インストール直後の初回ダウンロードは「更新」ではないので通知しない
            val firstDownload = Prefs.blocklistCheckedAt(context) == 0L
            val result = BlockListUpdater.update(context)
            // 「今すぐ」は画面に結果を表示するので、通知は毎日の自動更新で中身が変わったときだけ
            if (result.updated > 0 && !firstDownload && daily) Notifications.blocklistUpdated(context, BlockList.size)
            Outcome(result.success)
        }
        Kind.APP_UPDATE -> {
            // 毎日の確認は設定 (自動でアップデート / 通知のみ) に従う。画面からの確認は、新しい版があればインストールする
            val install = if (daily) Prefs.autoInstallUpdates(context) else true
            val result = AppUpdater.check(context, install)
            DebugLog.i(TAG, "${if (daily) "daily" else "manual"} app update check: $result")
            if (result !is AppUpdater.Result.Failed) Prefs.setAppUpdateCheckedAt(context, System.currentTimeMillis())
            if (daily && result is AppUpdater.Result.Available) Notifications.updateAvailable(context, result.version)
            Outcome(result !is AppUpdater.Result.Failed, result)
        }
    }
}
