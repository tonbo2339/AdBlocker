package io.github.tonbo2339.adblocker.surface

import android.content.Context
import android.content.Intent

/**
 * 本体のプロセスのコード (通知・タイル・VPN・ショートカット) から、画面 (":ui" のプロセス) を開く Intent。
 * `MainActivity::class.java` と書くと、画面のクラス (AppCompat を含む) が VPN のプロセスに読み込まれて残るので、名前で指す。
 */
internal object UiIntents {
    /** ui/MainActivity の名前 (manifest に書いた Activity は R8 でも名前が変わらない。ProcessSplitTest が実在を確かめる)。 */
    const val MAIN_ACTIVITY = "io.github.tonbo2339.adblocker.ui.MainActivity"

    /** 「新しいバージョンがあります」の通知から MainActivity を開いたときのアクション (インストールを始める)。 */
    const val ACTION_INSTALL_UPDATE = "io.github.tonbo2339.adblocker.INSTALL_UPDATE"

    fun main(context: Context): Intent = Intent().setClassName(context, MAIN_ACTIVITY)
}
