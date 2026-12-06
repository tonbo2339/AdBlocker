package io.github.tonbo2339.adblocker.settings

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** 書き出すファイルの名前に付ける日付 (例: AdBlocker-settings-20261005.json)。 */
internal fun fileDate(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

/**
 * 選ばれたファイルを開いて、本体のプロセスに読み書きさせる (transfer に ipc/Core の書き出し・読み込みを渡す)。
 * 別のスレッドで行い (ファイルの提供元や本体の処理を画面のスレッドで待たない)、終わったら画面のスレッドで done(成功したか) を呼ぶ。
 * mode は "wt" (書き出し) か "r" (読み込み)。開けない・読み書きに失敗した・本体につながらないときは false。
 * done は画面を閉じたあとにも呼ぶので、画面の部品に触るときは isDestroyed を見る。
 */
internal fun Activity.transferFile(uri: Uri, mode: String, transfer: (Context, ParcelFileDescriptor) -> Unit, done: (Boolean) -> Unit) {
    val app = applicationContext
    thread {
        val ok = try {
            app.contentResolver.openFileDescriptor(uri, mode)?.use { transfer(app, it); true } ?: false
        } catch (e: IOException) {
            false
        } catch (e: IllegalStateException) {
            // 本体のプロセスに続けてつながらなかった等 (ipc/Core)
            false
        }
        runOnUiThread { done(ok) }
    }
}
