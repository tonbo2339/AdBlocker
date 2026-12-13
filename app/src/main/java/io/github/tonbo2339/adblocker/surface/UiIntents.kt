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

    /** settings/SettingsActivity の名前 (export していない。ProcessSplitTest が実在をチェックする)。 */
    const val SETTINGS_ACTIVITY = "io.github.tonbo2339.adblocker.settings.SettingsActivity"

    /** SettingsActivity を開いたら、アップデートのページで更新を確認する (true のとき)。 */
    const val EXTRA_CHECK_UPDATE = "check_update"

    fun main(context: Context): Intent = Intent().setClassName(context, MAIN_ACTIVITY)

    /**
     * 「新しいバージョンがあります」の通知から開く画面 (MainActivity の上に設定、そこからアップデートのページで確認)。
     * export していない設定の画面を直接開く。export している MainActivity で受け付けると、ほかのアプリも同じ Intent を送って、
     * 自動インストールをオフにしていても、ダウンロードとインストールを始められたため。
     */
    fun checkUpdate(context: Context): Array<Intent> = arrayOf(
        main(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        Intent().setClassName(context, SETTINGS_ACTIVITY).putExtra(EXTRA_CHECK_UPDATE, true),
    )
}
