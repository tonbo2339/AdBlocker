package io.github.tonbo2339.adblocker.data

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.core.content.edit
import io.github.tonbo2339.adblocker.Proc
import io.github.tonbo2339.adblocker.block.BlockListSource
import io.github.tonbo2339.adblocker.dns.CustomDns
import io.github.tonbo2339.adblocker.dns.EncryptedDns
import io.github.tonbo2339.adblocker.dns.EncryptedDnsMode
import io.github.tonbo2339.adblocker.ipc.Core
import io.github.tonbo2339.adblocker.ipc.CoreApi
import io.github.tonbo2339.adblocker.log.DebugLog
import io.github.tonbo2339.adblocker.log.QueryLog
import io.github.tonbo2339.adblocker.log.QueryLogFiles
import io.github.tonbo2339.adblocker.surface.StatusSurfaces
import io.github.tonbo2339.adblocker.vpn.Pause

/** 設定の保存先。 */
object Prefs {
    private const val NAME = "settings"
    private const val STATE_NAME = "state"
    private const val KEY_EXCLUDED = "excluded_packages"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_BLOCKLIST_CHECKED_AT = "blocklist_checked_at"
    private const val KEY_APP_UPDATE_CHECKED_AT = "app_update_checked_at"
    private const val KEY_AUTO_INSTALL = "auto_install_updates"
    private const val KEY_WIFI_ONLY = "update_on_wifi_only"
    private const val KEY_NOTIFICATION_PERMISSION_ASKED = "notification_permission_asked"
    private const val KEY_QUERY_LOG = "query_log"
    private const val KEY_PAUSED_UNTIL = "paused_until"
    private const val KEY_ENCRYPTED_DNS = "encrypted_dns"
    private const val KEY_ENCRYPTED_DNS_MODE = "encrypted_dns_mode"
    private const val KEY_CUSTOM_DNS_HOST = "custom_dns_host"
    private const val KEY_CUSTOM_DNS_ADDRESS = "custom_dns_address"
    private const val KEY_CUSTOM_DNS_PATH = "custom_dns_path"
    private const val KEY_CAPTURE_DNS = "capture_hardcoded_dns"
    private const val KEY_EXTERNAL_CONTROL = "external_control"
    private const val KEY_LOG_RETENTION_DAYS = "log_retention_days"
    private const val KEY_UPDATE_TIME = "update_time_minutes"
    private const val KEY_SOURCE_ON = "source_on_"
    private const val KEY_CUSTOM_SOURCES = "custom_sources"
    private const val KEY_ETAG = "etag_"
    private const val KEY_LAST_MODIFIED = "last_modified_"
    private const val KEY_UNBLOCKED_WIFI = "unblocked_wifi"
    private const val KEY_UNBLOCKED_WIFI_KEYED = "unblocked_wifi_keyed"
    private const val KEY_DEVELOPER_MODE = "developer_mode"
    private const val KEY_DEBUG_LOG = "debug_log"
    private val STATE_KEYS = setOf(KEY_ENABLED, KEY_NOTIFICATION_PERMISSION_ASKED, KEY_PAUSED_UNTIL, KEY_BLOCKLIST_CHECKED_AT)

    /** 例外アプリ (VPN を通さないアプリ) のパッケージ名。 */
    fun excluded(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_EXCLUDED, null)?.toSet() ?: emptySet()

    /** 自分自身は外せない (外すと DNS の転送などの通信まで VPN から外れる意味の無い設定になる)。 */
    fun setExcluded(context: Context, packages: Set<String>) {
        prefs(context).edit { putStringSet(KEY_EXCLUDED, HashSet(packages - context.packageName)) }
    }

    /**
     * 例外アプリのうち、今インストールされているもの。アンインストールしたアプリの名前も残しておく
     * (入れ直したら例外に戻る) が、画面の件数には数えない。
     */
    fun installedExcluded(context: Context): Set<String> =
        excluded(context).filterTo(HashSet()) {
            try {
                context.packageManager.getApplicationInfo(it, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

    /** ユーザーが広告ブロックを ON にしているか (実際に動作中かどうかは AdBlockVpnService.state)。 */
    fun isEnabled(context: Context): Boolean = state(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        if (!Proc.isMain(context)) return Core.prefsSetter(context, CoreApi.SET_ENABLED, enabled)
        val prefs = state(context)
        if (prefs.getBoolean(KEY_ENABLED, false) == enabled) return
        prefs.edit { putBoolean(KEY_ENABLED, enabled) }
        // 次にオンにしたとき、前の一時停止の続きにならないようにする
        if (!enabled && Pause.isPaused()) Pause.resume(context)
        StatusSurfaces.refresh(context)
    }

    /** 通知の許可をもう尋ねたか (断られても毎回は尋ねない)。 */
    fun notificationPermissionAsked(context: Context): Boolean =
        state(context).getBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, false)

    fun setNotificationPermissionAsked(context: Context) {
        state(context).edit { putBoolean(KEY_NOTIFICATION_PERMISSION_ASKED, true) }
    }

    /** 一時停止の期限 (ミリ秒)。一時停止していなければ 0。普段は Pause を通して使う。 */
    fun pausedUntil(context: Context): Long = state(context).getLong(KEY_PAUSED_UNTIL, 0)

    fun setPausedUntil(context: Context, time: Long) {
        state(context).edit { putLong(KEY_PAUSED_UNTIL, time) }
    }

    /** 問い合わせのログ (メモリ上だけ) を取るか。 */
    fun queryLogEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_QUERY_LOG, true)

    fun setQueryLogEnabled(context: Context, enabled: Boolean) {
        if (!Proc.isMain(context)) return Core.prefsSetter(context, CoreApi.SET_QUERY_LOG, enabled)
        prefs(context).edit { putBoolean(KEY_QUERY_LOG, enabled) }
        QueryLog.enabled = enabled
        // オフにしたら、ファイルに残したログも消す (オンに戻したら、選んである期間で残し始める)
        QueryLogFiles.configure(context, if (enabled) logRetentionDays(context) else 0)
    }

    /** 自動更新 (ブロックリスト・アプリ) を Wi-Fi などの従量制でない回線のときだけ行うか。手動の更新には効かない。 */
    fun updateOnWifiOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_WIFI_ONLY, true)

    fun setUpdateOnWifiOnly(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_WIFI_ONLY, enabled) }
    }

    /** 自動更新を行う時刻 (0 時からの分)。null なら指定なし (前回の 24 時間後。UpdateSchedule)。 */
    fun updateTimeMinutes(context: Context): Int? =
        prefs(context).getInt(KEY_UPDATE_TIME, -1).takeIf { it in 0 until 24 * 60 }

    fun setUpdateTimeMinutes(context: Context, minutes: Int?) {
        prefs(context).edit { putInt(KEY_UPDATE_TIME, minutes ?: -1) }
    }

    /** 新しいバージョンを見つけたら自動でインストールするか (false なら通知だけ)。 */
    fun autoInstallUpdates(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_INSTALL, true)

    fun setAutoInstallUpdates(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AUTO_INSTALL, enabled) }
    }

    /** 通知の種類ごとのオン / オフ (既定はすべてオン)。 */
    enum class NotificationKind(val key: String, val default: Boolean = true) {
        APP_UPDATE("notify_app_update"),
        BLOCKLIST_UPDATE("notify_blocklist_update"),
        RUNNING("notify_running"),
        STOPPED("notify_stopped"),
    }

    fun isNotificationEnabled(context: Context, kind: NotificationKind): Boolean =
        prefs(context).getBoolean(kind.key, kind.default)

    fun setNotificationEnabled(context: Context, kind: NotificationKind, enabled: Boolean) {
        prefs(context).edit { putBoolean(kind.key, enabled) }
    }

    /** 暗号化 DNS の転送先 (null ならオフ = 回線の DNS を使う)。 */
    fun encryptedDns(context: Context): EncryptedDns? {
        val id = prefs(context).getString(KEY_ENCRYPTED_DNS, null)
        return if (id == EncryptedDns.CUSTOM_ID) customDns(context) else EncryptedDns.of(id)
    }

    fun setEncryptedDns(context: Context, server: EncryptedDns?) {
        prefs(context).edit { putString(KEY_ENCRYPTED_DNS, server?.id) }
    }

    /** 自分で指定した暗号化 DNS のサーバー (無ければ null)。選んでいるかどうかは encryptedDns。 */
    fun customDns(context: Context): EncryptedDns? {
        val prefs = prefs(context)
        val host = prefs.getString(KEY_CUSTOM_DNS_HOST, null) ?: return null
        val address = prefs.getString(KEY_CUSTOM_DNS_ADDRESS, null) ?: return null
        val path = prefs.getString(KEY_CUSTOM_DNS_PATH, EncryptedDns.DEFAULT_PATH).orEmpty()
        // 転送のたびに呼ばれる (VPN のスレッド) ので、同じ値なら検査し直さない
        customDnsCache?.let { if (it.host == host && it.address == address && it.path == path) return it.server }
        // 保存した値も、入力と同じ検査を通す (バックアップの読み込みなどで壊れた値が入っても、接続には使わない)
        val server = CustomDns.parse(host + path, address)
        customDnsCache = CustomDnsCache(host, address, path, server)
        return server
    }

    private class CustomDnsCache(val host: String, val address: String, val path: String, val server: EncryptedDns?)

    @Volatile
    private var customDnsCache: CustomDnsCache? = null

    /** server が null なら、指定を消す (選んでいたら暗号化 DNS をオフにする)。 */
    fun setCustomDns(context: Context, server: EncryptedDns?) {
        val selected = prefs(context).getString(KEY_ENCRYPTED_DNS, null) == EncryptedDns.CUSTOM_ID
        prefs(context).edit {
            if (server == null) {
                remove(KEY_CUSTOM_DNS_HOST).remove(KEY_CUSTOM_DNS_ADDRESS).remove(KEY_CUSTOM_DNS_PATH)
                if (selected) remove(KEY_ENCRYPTED_DNS)
            } else {
                putString(KEY_CUSTOM_DNS_HOST, server.host)
                putString(KEY_CUSTOM_DNS_ADDRESS, server.addresses.first())
                putString(KEY_CUSTOM_DNS_PATH, server.path)
            }
        }
    }

    /**
     * 外部のアプリ (Tasker など) からの、オン / オフ・一時停止の指示を受けるか (既定はオフ)。
     * 端末のどのアプリからでも送れてしまうので、設定のバックアップには入れず、この端末の状態として持つ (読み込んだ設定でオンにならない)。
     */
    fun externalControl(context: Context): Boolean = state(context).getBoolean(KEY_EXTERNAL_CONTROL, false)

    fun setExternalControl(context: Context, enabled: Boolean) {
        state(context).edit { putBoolean(KEY_EXTERNAL_CONTROL, enabled) }
    }

    /** 暗号化 DNS の方式 (既定は DNS over TLS)。転送先がオフのときは使わない。 */
    fun encryptedDnsMode(context: Context): EncryptedDnsMode =
        EncryptedDnsMode.of(prefs(context).getString(KEY_ENCRYPTED_DNS_MODE, null))

    fun setEncryptedDnsMode(context: Context, mode: EncryptedDnsMode) {
        prefs(context).edit { putString(KEY_ENCRYPTED_DNS_MODE, mode.id) }
    }

    /** DNS サーバーを直接指定しているアプリの問い合わせも捕まえるか (主な公開 DNS 宛てを VPN に通す)。既定はオフ。 */
    fun captureHardcodedDns(context: Context): Boolean = prefs(context).getBoolean(KEY_CAPTURE_DNS, false)

    fun setCaptureHardcodedDns(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_CAPTURE_DNS, enabled) }
    }

    /** ログをファイルに残す日数。0 ならメモリ上だけ (既定)。選べるのは LOG_RETENTION_CHOICES。 */
    fun logRetentionDays(context: Context): Int =
        prefs(context).getInt(KEY_LOG_RETENTION_DAYS, 0).takeIf { it in LOG_RETENTION_CHOICES } ?: 0

    fun setLogRetentionDays(context: Context, days: Int) {
        if (!Proc.isMain(context)) return Core.prefsSetter(context, CoreApi.SET_LOG_RETENTION, days)
        prefs(context).edit { putInt(KEY_LOG_RETENTION_DAYS, days) }
        if (queryLogEnabled(context)) QueryLogFiles.configure(context, days)
    }

    val LOG_RETENTION_CHOICES = listOf(0, 1, 7, 30)

    /** 組み込みのブロックリストを使うか。 */
    fun isSourceEnabled(context: Context, source: BlockListSource): Boolean =
        prefs(context).getBoolean(KEY_SOURCE_ON + source.id, source.enabledByDefault)

    fun setSourceEnabled(context: Context, source: BlockListSource, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_SOURCE_ON + source.id, enabled) }
    }

    /** 利用者が追加したブロックリストの URL。 */
    fun customSourceUrls(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_CUSTOM_SOURCES, null)?.toSet().orEmpty()

    fun setCustomSourceUrls(context: Context, urls: Set<String>) {
        prefs(context).edit { putStringSet(KEY_CUSTOM_SOURCES, HashSet(urls)) }
    }

    /** ブロックリストをすべての取得元で最後に確認できた日時 (ミリ秒)。未確認なら 0。 */
    fun blocklistCheckedAt(context: Context): Long = state(context).getLong(KEY_BLOCKLIST_CHECKED_AT, 0)

    fun setBlocklistCheckedAt(context: Context, time: Long) {
        state(context).edit { putLong(KEY_BLOCKLIST_CHECKED_AT, time) }
    }

    /** アプリの更新を最後に確認できた日時 (ミリ秒)。未確認なら 0。自動更新の時刻の指定が無いとき、毎日の確認をこの 24 時間後にする。 */
    fun appUpdateCheckedAt(context: Context): Long = state(context).getLong(KEY_APP_UPDATE_CHECKED_AT, 0)

    fun setAppUpdateCheckedAt(context: Context, time: Long) {
        state(context).edit { putLong(KEY_APP_UPDATE_CHECKED_AT, time) }
    }

    /** 広告ブロックをしない Wi-Fi の名前 (SSID)。 */
    fun unblockedWifi(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_UNBLOCKED_WIFI, null)?.toSet().orEmpty()

    fun setUnblockedWifi(context: Context, ssids: Set<String>) {
        prefs(context).edit { putStringSet(KEY_UNBLOCKED_WIFI, HashSet(ssids)) }
    }

    /** 広告ブロックをしない Wi-Fi のうち、鍵ありでつながったことがある名前 (WifiNetworks)。端末ごとの状態なのでバックアップしない。 */
    fun unblockedWifiKeyed(context: Context): Set<String> =
        state(context).getStringSet(KEY_UNBLOCKED_WIFI_KEYED, null)?.toSet().orEmpty()

    fun setUnblockedWifiKeyed(context: Context, ssids: Set<String>) {
        state(context).edit { putStringSet(KEY_UNBLOCKED_WIFI_KEYED, HashSet(ssids)) }
    }

    /** 開発者モード (アップデートの画面でバージョンを 5 回タップすると出る)。端末ごとの状態なのでバックアップしない。 */
    fun developerMode(context: Context): Boolean = state(context).getBoolean(KEY_DEVELOPER_MODE, false)

    fun setDeveloperMode(context: Context, enabled: Boolean) {
        if (!Proc.isMain(context)) return Core.prefsSetter(context, CoreApi.SET_DEVELOPER_MODE, enabled)
        state(context).edit { putBoolean(KEY_DEVELOPER_MODE, enabled) }
        if (!enabled) setDebugLog(context, false)
    }

    /** デバッグログを残すか (開発者モードのときだけ選べる)。 */
    fun debugLog(context: Context): Boolean = developerMode(context) && state(context).getBoolean(KEY_DEBUG_LOG, false)

    fun setDebugLog(context: Context, enabled: Boolean) {
        if (!Proc.isMain(context)) return Core.prefsSetter(context, CoreApi.SET_DEBUG_LOG, enabled)
        state(context).edit { putBoolean(KEY_DEBUG_LOG, enabled) }
        DebugLog.configure(context, debugLog(context))
    }

    /** 条件付きリクエスト (変更が無ければダウンロードしない) に使う、前回の応答ヘッダー。 */
    class SourceCache(val etag: String?, val lastModified: String?)

    fun sourceCache(context: Context, id: String): SourceCache? {
        val prefs = state(context)
        val etag = prefs.getString(KEY_ETAG + id, null)
        val lastModified = prefs.getString(KEY_LAST_MODIFIED + id, null)
        return if (etag == null && lastModified == null) null else SourceCache(etag, lastModified)
    }

    fun setSourceCache(context: Context, id: String, cache: SourceCache) {
        state(context).edit {
            putString(KEY_ETAG + id, cache.etag)
            putString(KEY_LAST_MODIFIED + id, cache.lastModified)
        }
    }

    private fun prefs(context: Context) = store(context, NAME)

    /**
     * 端末ごとの一時的な状態 (ON/OFF、通知の許可を尋ねたか、ETag など)。
     * 別の端末に復元されると食い違うので、バックアップの対象から外している (res/xml/backup_rules.xml)。
     */
    private fun state(context: Context) = store(context, STATE_NAME)

    /** 画面のプロセスから読み書きしてよい保存先 (CoreHandlers が確かめる)。 */
    internal val SHARED_STORES = setOf(NAME, STATE_NAME)

    /** 本体のプロセスではファイルそのもの、画面のプロセスでは本体に読み書きを送るもの (RemotePrefs)。 */
    private fun store(context: Context, name: String): SharedPreferences =
        if (Proc.isMain(context)) context.getSharedPreferences(name, Context.MODE_PRIVATE) else RemotePrefs(context.applicationContext, name)

    /** v0.1 までは状態も settings に入れていたので、state に移す。 */
    fun migrate(context: Context) {
        val old = prefs(context)
        val keys = old.all.keys.filter {
            it in STATE_KEYS || it.startsWith(KEY_ETAG) || it.startsWith(KEY_LAST_MODIFIED)
        }
        if (keys.isEmpty()) return
        val all = old.all
        state(context).edit {
            for (k in keys) {
                when (val v = all[k]) {
                    is Boolean -> putBoolean(k, v)
                    is Long -> putLong(k, v)
                    is String -> putString(k, v)
                }
            }
        }
        old.edit { keys.forEach { remove(it) } }
    }
}
