package io.github.tonbo2339.adblocker.settings

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import io.github.tonbo2339.adblocker.R
import io.github.tonbo2339.adblocker.ipc.Core

/** バックアップ: 設定の書き出しと読み込み。 */
class BackupSettingsActivity : SettingsPageActivity() {
    override val pageTitle = R.string.section_backup

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) exportTo(uri)
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFrom(uri)
    }

    override fun SettingsBuilder.build(savedInstanceState: Bundle?) {
        card(spaced = true) {
            action(R.string.row_export, R.drawable.ic_g_doc, R.color.sys_gray) {
                exportLauncher.launch("AdBlocker-settings-" + fileDate() + ".json")
            }
            action(R.string.row_import, R.drawable.ic_g_download, R.color.sys_gray) {
                importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
        }
        footer(R.string.backup_footer)
    }

    /** 書き出し・読み込みは本体のプロセスが行う (ルールや設定を持っているのは本体)。 */
    private fun exportTo(uri: Uri) {
        val app = applicationContext
        transferFile(uri, "wt", Core::backupExport) { ok ->
            Toast.makeText(app, if (ok) R.string.export_done else R.string.export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** このアプリの書き出したファイルでない・大きすぎる (SettingsBackup.MAX_BYTES) ときは失敗。 */
    private fun importFrom(uri: Uri) {
        val app = applicationContext
        transferFile(uri, "r", Core::backupImport) { ok ->
            if (ok) {
                Toast.makeText(app, R.string.import_done, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(app, R.string.import_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
}
