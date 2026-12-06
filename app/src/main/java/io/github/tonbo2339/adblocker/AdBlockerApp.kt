package io.github.tonbo2339.adblocker

import android.app.Application
import io.github.tonbo2339.adblocker.block.BlockListUpdater
import io.github.tonbo2339.adblocker.block.UserRules
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.log.DebugLog
import io.github.tonbo2339.adblocker.log.QueryLog
import io.github.tonbo2339.adblocker.log.QueryLogFiles
import io.github.tonbo2339.adblocker.update.UpdateJobs
import io.github.tonbo2339.adblocker.vpn.Pause
import io.github.tonbo2339.adblocker.vpn.WifiNetworks
import kotlin.concurrent.thread

class AdBlockerApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // 画面のプロセス (":ui") では何も読み込まない。本体の状態は ipc/Core を通して使う
        if (!Proc.isMain(this)) return
        Prefs.migrate(this)
        // VPN と画面の両方から使うので、プロセスの開始時に読み込む
        UserRules.load(this)
        Pause.load(this)
        WifiNetworks.load(this)
        DebugLog.configure(this, Prefs.debugLog(this))
        DebugLog.i("AdBlockerApp", "process started: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        QueryLog.enabled = Prefs.queryLogEnabled(this)
        val retention = if (QueryLog.enabled) Prefs.logRetentionDays(this) else 0
        QueryLogFiles.configure(this, retention)
        // ファイルに残したログがあれば、画面のログに戻す (プロセスが作り直されても続きから見られるように)
        if (retention > 0) thread(name = "QueryLogLoad") { QueryLog.prepend(QueryLogFiles.recent(QueryLog.CAPACITY)) }
        UpdateJobs.scheduleDaily(this)
        // 選んでいるのにまだ無いリスト (アプリの更新で既定オンのリストが増えたときなど) は、毎日の更新を待たずに取りに行く
        thread(name = "BlockListCheck") {
            UpdateJobs.removeLegacyWork(this)
            if (BlockListUpdater.hasMissing(this)) UpdateJobs.runNow(this, UpdateJobs.Kind.BLOCKLIST)
        }
    }
}
