package io.github.tonbo2339.adblocker.surface

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import io.github.tonbo2339.adblocker.R
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.vpn.BlockingControl
import io.github.tonbo2339.adblocker.vpn.Pause
import io.github.tonbo2339.adblocker.vpn.WifiNetworks

/** クイック設定パネルのタイル。タップで広告ブロックを ON / OFF する。 */
class AdBlockTileService : TileService() {

    companion object {
        private const val TAG = "AdBlockTile"

        /** ON / OFF が変わったときに呼ぶ。パネルが開いていればタイルの表示が更新される。 */
        fun refresh(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, AdBlockTileService::class.java))
            } catch (e: Exception) {
                // タイルが追加されていない場合など
                Log.d(TAG, "requestListeningState failed: $e")
            }
        }
    }

    override fun onStartListening() {
        updateTile()
    }

    override fun onClick() {
        // オフにするのは、ロックを解除してから (クイック設定はロック画面からも開けるので、PIN を知らない人が端末全体のブロックを
        // 止められないように)。オンにする・一時停止からの再開は、ブロックを弱めないので、ロック中でもそのまま行う
        if (isLocked && Prefs.isEnabled(this) && !Pause.isPaused()) {
            unlockAndRun { toggle() }
            return
        }
        toggle()
    }

    private fun toggle() {
        // 一時停止中のタップは再開、それ以外はオン / オフ (操作そのものはショートカット・ウィジェットと共通)
        val outcome = if (Prefs.isEnabled(this) && Pause.isPaused()) BlockingControl.resume(this) else BlockingControl.toggle(this)
        if (outcome == BlockingControl.Outcome.NEEDS_APP) {
            // VPN の許可ダイアログはアクティビティからしか出せない (バックグラウンドから開始できなかったときも) のでアプリを開く
            openApp()
            return
        }
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val enabled = Prefs.isEnabled(this)
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                when {
                    !enabled -> R.string.tile_off
                    Pause.isPaused() -> R.string.tile_paused
                    WifiNetworks.isUnblocked() -> R.string.tile_wifi_unblocked
                    else -> R.string.tile_on
                }
            )
        }
        tile.updateTile()
    }

    /** アプリを開く。ロック中ならロック解除してから開く。 */
    private fun openApp() {
        if (isLocked) unlockAndRun { launchMainActivity() } else launchMainActivity()
    }

    private fun launchMainActivity() {
        val intent = UiIntents.main(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}
