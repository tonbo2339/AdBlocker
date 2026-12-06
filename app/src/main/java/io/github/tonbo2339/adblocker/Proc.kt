package io.github.tonbo2339.adblocker

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.io.IOException

/**
 * どのプロセスで動いているか。画面 (アクティビティ) は ":ui" のプロセスで動き、VPN・受信・ジョブ・ウィジェットなどは本体
 * (既定のプロセス) で動く。本体は VPN のあいだ終わらないので、画面のメモリを本体に残さないために分けている (2026-12-06)。
 * 画面から本体の状態を使うときは、ipc/Core を通す。本体から画面を開くときは、surface/UiIntents を使う (画面のクラスを本体に読み込まない)。
 * 例外: surface/ShortcutActivity は画面を出さず VPN を直接操作するので、本体のプロセスで動く (":ui" にすると、空の状態を読んでしまう)。
 * 決まりは ProcessSplitTest が確かめている。
 */
object Proc {
    /** 画面のプロセスの名前の後ろ (AndroidManifest.xml の android:process と同じ。ProcessSplitTest で確かめている)。 */
    const val UI_SUFFIX = ":ui"

    @Volatile
    private var main: Boolean? = null

    /** 本体のプロセスか。 */
    fun isMain(context: Context): Boolean = main ?: (name() == context.packageName).also { main = it }

    /** アプリの画面が 1 つでも表示されているか (本体のプロセスから、画面のプロセスの様子を見る)。 */
    fun uiVisible(context: Context): Boolean {
        val ui = context.packageName + UI_SUFFIX
        val processes = context.getSystemService(ActivityManager::class.java)?.runningAppProcesses ?: return false
        return processes.any { it.processName == ui && it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE }
    }

    private fun name(): String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Application.getProcessName()
    } else {
        try {
            File("/proc/self/cmdline").readText().substringBefore('\u0000')
        } catch (_: IOException) {
            null
        }
    }
}
