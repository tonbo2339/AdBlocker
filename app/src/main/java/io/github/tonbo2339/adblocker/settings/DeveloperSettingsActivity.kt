package io.github.tonbo2339.adblocker.settings

import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import io.github.tonbo2339.adblocker.R
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.ipc.Core
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 開発者向け (アップデートの画面でバージョンを 5 回タップすると、設定に出る): デバッグログ。
 * ログは本体のプロセスが書くので、オン / オフ・大きさ・削除・書き出しは Core を通す (先頭に付ける状態は log/Diagnostics)。
 */
class DeveloperSettingsActivity : SettingsPageActivity() {
    private companion object {
        const val TAG = "DeveloperSettings"
    }

    override val pageTitle = R.string.title_developer

    private lateinit var exportRow: SettingRow
    private lateinit var sizeFooter: TextView

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportTo(uri)
    }

    override fun SettingsBuilder.build(savedInstanceState: Bundle?) {
        val context = this@DeveloperSettingsActivity
        card(spaced = true) {
            toggle(R.string.row_debug_log, R.drawable.ic_g_doc, R.color.sys_gray, Prefs.debugLog(context)) {
                // オンにしたときの最初の書き込みも、オフにしたときの削除も、別のスレッドで後から行われる。
                // すぐに表示し直すと、オンで「0 B」、オフで消す前の大きさが出てしまうので、終わってからの大きさを表示する
                inBackground({ Core.debugSet(applicationContext, it) }) { showSize(it) }
            }
        }
        footer(R.string.debug_log_footer)

        card(spaced = true) {
            exportRow = action(R.string.row_export_debug_log, R.drawable.ic_g_download, R.color.sys_gray) {
                exportLauncher.launch("AdBlocker-debug-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".txt")
            }
            action(R.string.row_clear_debug_log, R.drawable.ic_g_refresh, R.color.sys_gray) {
                inBackground({ Core.debugClear(applicationContext) }) { refresh() }
            }
        }
        sizeFooter = footer()

        card(spaced = true) {
            action(R.string.row_developer_off) {
                Prefs.setDeveloperMode(context, false)
                Toast.makeText(context, R.string.developer_off, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        footer(R.string.developer_off_footer)
    }

    override fun refresh() {
        showSize(Core.debugSize(this))
    }

    private fun showSize(bytes: Long) {
        sizeFooter.text = getString(R.string.debug_log_size, Formatter.formatShortFileSize(this, bytes))
    }

    /** work を別のスレッドで行い、終わったら (画面が残っていれば) done をメインスレッドで呼ぶ。本体のプロセスにつながらなければ何もしない。 */
    private fun <T> inBackground(work: () -> T, done: (T) -> Unit) {
        thread {
            val result = try {
                work()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "main process call failed", e)
                return@thread
            }
            runOnUiThread { if (!isDestroyed) done(result) }
        }
    }

    private fun exportTo(uri: Uri) {
        val app = applicationContext
        exportRow.busy = true
        transferFile(uri, "wt", Core::debugExport) { ok ->
            if (!isDestroyed) exportRow.busy = false
            Toast.makeText(app, if (ok) R.string.export_debug_log_done else R.string.export_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
