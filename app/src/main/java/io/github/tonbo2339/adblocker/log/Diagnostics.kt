package io.github.tonbo2339.adblocker.log

import android.content.Context
import android.os.Build
import io.github.tonbo2339.adblocker.BuildConfig
import io.github.tonbo2339.adblocker.block.BlockList
import io.github.tonbo2339.adblocker.block.BlockListUpdater
import io.github.tonbo2339.adblocker.block.UserRules
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.vpn.AdBlockVpnService
import io.github.tonbo2339.adblocker.vpn.Pause
import io.github.tonbo2339.adblocker.vpn.WifiNetworks
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** デバッグログの先頭に付ける、アプリと端末の状態 (ドメイン名や Wi-Fi の名前は含めない)。本体のプロセスで呼ぶ。 */
object Diagnostics {
    fun text(context: Context): String = buildString {
        appendLine("AdBlocker v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Time: " + SimpleDateFormat("yyyy/MM/dd HH:mm:ss Z", Locale.US).format(Date()))
        appendLine("Enabled: ${Prefs.isEnabled(context)}, state: ${AdBlockVpnService.state}, paused: ${Pause.isPaused()}, unblocked Wi-Fi now: ${WifiNetworks.isUnblocked()}")
        appendLine("Blocklists: ${BlockListUpdater.sources(context).joinToString { if (it.builtIn) it.id else "custom" }}; domains: ${BlockList.size}")
        appendLine("Rules: block ${UserRules.list(UserRules.Kind.BLOCK).size}, allow ${UserRules.list(UserRules.Kind.ALLOW).size}; excluded apps: ${Prefs.installedExcluded(context).size}")
        appendLine("Unblocked Wi-Fi networks: ${WifiNetworks.list.size}; location permission: ${WifiNetworks.permission(context)}, location on: ${WifiNetworks.locationEnabled(context)}")
        appendLine("Encrypted DNS: ${Prefs.encryptedDns(context)?.id ?: "off"}; capture public DNS: ${Prefs.captureHardcodedDns(context)}")
        appendLine("Query log: ${Prefs.queryLogEnabled(context)} (keep ${Prefs.logRetentionDays(context)} days)")
    }
}
