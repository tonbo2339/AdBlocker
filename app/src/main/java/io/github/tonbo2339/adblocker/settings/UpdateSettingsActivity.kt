package io.github.tonbo2339.adblocker.settings

import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import io.github.tonbo2339.adblocker.BuildConfig
import io.github.tonbo2339.adblocker.R
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.ipc.Core
import io.github.tonbo2339.adblocker.update.AppUpdater
import io.github.tonbo2339.adblocker.update.UpdateJobs

/** アップデート: ブロックリストとアプリの自動更新 (時刻・回線) と、アプリのバージョン・更新の確認。 */
class UpdateSettingsActivity : SettingsPageActivity() {

    companion object {
        /** 「新しいバージョンがあります」の通知から開いたときに、すぐ更新を確認する。 */
        private const val EXTRA_CHECK_UPDATE = "check_update"
        private const val KEY_AWAITING = "awaiting_app_update"
        private const val DEVELOPER_TAPS = 5

        fun intent(context: Context, checkUpdate: Boolean = false): Intent =
            Intent(context, UpdateSettingsActivity::class.java).putExtra(EXTRA_CHECK_UPDATE, checkUpdate)
    }

    override val pageTitle = R.string.title_updates

    private lateinit var timeRow: SettingRow
    private lateinit var checkRow: SettingRow

    /**
     * 「アップデートを確認」をタップしたときの UpdateJobs の seq (結果を待っていなければ -1)。これより増えたら結果を表示する
     * (回転などで作り直しても結果を知らせるため、保存する)。
     */
    private var awaitedSeq = -1

    /** 更新のジョブの様子を見張る (表示している間だけ)。 */
    private var jobWatcher: ContentObserver? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_AWAITING, awaitedSeq)
    }

    override fun SettingsBuilder.build(savedInstanceState: Bundle?) {
        val context = this@UpdateSettingsActivity
        awaitedSeq = savedInstanceState?.getInt(KEY_AWAITING, -1) ?: -1
        header(R.string.section_auto_update)
        card {
            timeRow = link(R.string.row_update_time, R.drawable.ic_g_clock, R.color.sys_indigo) { chooseUpdateTime() }
            toggle(R.string.row_wifi_only, R.drawable.ic_g_wifi, R.color.accent_blue, Prefs.updateOnWifiOnly(context)) {
                Prefs.setUpdateOnWifiOnly(context, it)
                // 毎日の回の条件を予約し直す (次回の予定は保たれる)
                Core.jobsScheduleDaily(context)
            }
        }
        footer(R.string.wifi_only_footer)

        header(R.string.section_app)
        card {
            info(R.string.row_version, R.drawable.ic_g_info, R.color.sys_gray).apply {
                value = getString(R.string.version_value, BuildConfig.VERSION_NAME)
                // 隠し機能: 5 回タップで開発者モード
                binding.row.setBackgroundResource(R.drawable.bg_row_pressed)
                binding.row.setOnClickListener { onVersionTapped() }
            }
            toggle(R.string.row_auto_install, R.drawable.ic_g_download, R.color.accent_blue, Prefs.autoInstallUpdates(context)) {
                Prefs.setAutoInstallUpdates(context, it)
            }
            checkRow = action(R.string.row_check_update, R.drawable.ic_g_refresh, R.color.accent_blue) { checkAppUpdate() }
        }
        footer(R.string.app_update_footer)

        // 画面の作り直し (回転など) では繰り返さない
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_CHECK_UPDATE, false)) checkAppUpdate()
    }

    override fun refresh() {
        timeRow.value = updateTimeLabel()
    }

    private var versionTaps = 0
    private var tapToast: Toast? = null

    /** バージョンを 5 回タップすると開発者モード (2 回目から残りの回数を出す)。 */
    private fun onVersionTapped() {
        val message = if (Prefs.developerMode(this)) {
            getString(R.string.developer_already_on)
        } else {
            versionTaps++
            val left = DEVELOPER_TAPS - versionTaps
            when {
                left <= 0 -> {
                    Prefs.setDeveloperMode(this, true)
                    getString(R.string.developer_on)
                }
                versionTaps >= 2 -> resources.getQuantityString(R.plurals.developer_taps_left, left, left)
                else -> return
            }
        }
        tapToast?.cancel()
        tapToast = Toast.makeText(this, message, Toast.LENGTH_SHORT).also { it.show() }
    }

    override fun onStart() {
        super.onStart()
        // 閉じている間に終わった確認の結果も、ここで反映する
        jobWatcher = Core.watchJobs(this) { onAppUpdateStatus() }
        onAppUpdateStatus()
    }

    override fun onStop() {
        jobWatcher?.let { Core.stopWatchingJobs(this, it) }
        jobWatcher = null
        super.onStop()
    }

    private fun checkAppUpdate() {
        awaitedSeq = Core.jobsStatus(this, UpdateJobs.Kind.APP_UPDATE).seq
        Core.jobsRunNow(this, UpdateJobs.Kind.APP_UPDATE)
    }

    /** 「アップデートを確認」の進み具合と、このタップで始めた確認の結果を表示する。 */
    private fun onAppUpdateStatus() {
        val status = Core.jobsStatus(this, UpdateJobs.Kind.APP_UPDATE)
        checkRow.busy = status.phase != UpdateJobs.Phase.IDLE
        checkRow.title = getString(
            when (status.phase) {
                UpdateJobs.Phase.WAITING_NETWORK -> R.string.update_waiting_network
                UpdateJobs.Phase.RUNNING -> R.string.checking_update
                UpdateJobs.Phase.IDLE -> R.string.row_check_update
            }
        )
        if (status.phase != UpdateJobs.Phase.IDLE || awaitedSeq < 0 || status.seq <= awaitedSeq) return
        awaitedSeq = -1
        val message = when (val result = status.outcome?.app) {
            AppUpdater.Result.UpToDate -> getString(R.string.update_up_to_date)
            is AppUpdater.Result.Installing -> getString(R.string.update_installing, result.version)
            else -> getString(R.string.update_check_failed)
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    /** 自動更新の時刻を選ぶ (指定なし、または時刻)。 */
    private fun chooseUpdateTime() {
        AlertDialog.Builder(this)
            .setTitle(R.string.row_update_time)
            .setItems(arrayOf(getString(R.string.update_time_any), getString(R.string.update_time_pick))) { _, which ->
                if (which == 0) setUpdateTime(null) else pickUpdateTime()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun pickUpdateTime() {
        val current = Prefs.updateTimeMinutes(this) ?: (4 * 60)
        // Android 標準の時刻の選択 (時計の文字盤)。Material の部品は使わない。見た目は Theme.AdBlocker.TimePicker で合わせる
        TimePickerDialog(
            this,
            R.style.Theme_AdBlocker_TimePicker,
            { _, hour, minute -> setUpdateTime(hour * 60 + minute) },
            current / 60,
            current % 60,
            android.text.format.DateFormat.is24HourFormat(this),
        ).apply { setTitle(R.string.row_update_time) }.show()
    }

    private fun setUpdateTime(minutes: Int?) {
        Prefs.setUpdateTimeMinutes(this, minutes)
        // 次回の予定を新しい時刻で作り直す
        Core.jobsScheduleDaily(this, retime = true)
        refresh()
    }
}
