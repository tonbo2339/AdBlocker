package io.github.tonbo2339.adblocker.ipc

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri

/** 画面のプロセス (Core) と本体のプロセス (CoreHandlers) の間の呼び出しの名前とキー。両側でここだけを使う。 */
internal object CoreApi {
    fun authority(context: Context) = context.packageName + ".core"

    /** 更新のジョブの様子が変わったときに知らせる URI。 */
    fun jobsUri(context: Context): Uri = "content://${authority(context)}/jobs".toUri()

    // 呼び出しの名前
    const val STATUS = "status"
    const val VPN_START = "vpn.start"
    const val VPN_STOP = "vpn.stop"
    const val VPN_REBUILD = "vpn.rebuild"
    const val VPN_REFRESH_NOTIFICATION = "vpn.refreshNotification"
    const val VPN_REFRESH_WIFI = "vpn.refreshWifi"
    const val PAUSE_START = "pause.start"
    const val PAUSE_RESUME = "pause.resume"
    const val WIFI_LIST = "wifi.list"
    const val WIFI_ADD = "wifi.add"
    const val WIFI_REMOVE = "wifi.remove"
    const val WIFI_KNOWS_CURRENT = "wifi.knowsCurrent"
    const val RULES_LIST = "rules.list"
    const val RULES_SIZE = "rules.size"
    const val RULES_ADD = "rules.add"
    const val RULES_REMOVE = "rules.remove"
    const val RULES_MERGE = "rules.merge"
    const val RULES_OWNER = "rules.owner"
    const val LOG_SNAPSHOT = "log.snapshot"
    const val LOG_HAS_SAVED = "log.hasSaved"
    const val LOG_EXPORT = "log.export"
    const val STATS = "stats"
    const val STATS_RESET = "stats.reset"
    const val BLOCKED_COUNTS = "stats.blockedCounts"
    const val BLOCKLIST_SIZE = "blocklist.size"
    const val BLOCKLIST_SELECTION_CHANGED = "blocklist.selectionChanged"
    const val DOMAIN_LIVE = "domain.live"
    const val JOBS_STATUS = "jobs.status"
    const val JOBS_RUN = "jobs.run"
    const val JOBS_SCHEDULE = "jobs.schedule"
    const val DEBUG_SET = "debug.set"
    const val DEBUG_SIZE = "debug.size"
    const val DEBUG_CLEAR = "debug.clear"
    const val DEBUG_EXPORT = "debug.export"
    const val BACKUP_EXPORT = "backup.export"
    const val BACKUP_IMPORT = "backup.import"
    const val PREFS_GET = "prefs.get"
    const val PREFS_EDIT = "prefs.edit"
    const val PREFS_SETTER = "prefs.setter"

    // キー
    const val K_VALUE = "v"
    const val K_VALUE2 = "v2"
    const val K_HAS = "has"
    const val K_KIND = "kind"
    const val K_TEXT = "text"
    const val K_FD = "fd"
    const val K_LIST = "list"
    const val K_LIST2 = "list2"
    const val K_OFFSET = "offset"
    const val K_AFTER = "after"
    const val K_LIMIT = "limit"
    const val K_STATE = "state"
    const val K_PAUSED_UNTIL = "pausedUntil"
    const val K_WIFI_UNBLOCKED = "wifiUnblocked"
    const val K_PAUSED = "paused"
    const val K_TODAY_BLOCKED = "todayBlocked"
    const val K_TODAY_QUERIES = "todayQueries"
    const val K_LOG_ENABLED = "logEnabled"
    const val K_VERSION = "version"
    const val K_RETENTION = "retention"
    const val K_KEY = "key"
    const val K_TYPE = "type"
    const val K_OPS = "ops"
    const val K_KEYS = "keys"
    const val K_TYPES = "types"
    const val K_VALUES = "values"
    const val K_COMMIT = "commit"
    const val K_RETIME = "retime"
    const val K_TOP = "top"
    const val K_ERROR = "error"
    const val K_ERROR_IO = "errorIo"

    // 設定の値の型 (RemotePrefs)
    const val T_BOOLEAN = "b"
    const val T_INT = "i"
    const val T_LONG = "l"
    const val T_FLOAT = "f"
    const val T_STRING = "s"
    const val T_STRING_SET = "set"
    const val T_CONTAINS = "contains"

    // 設定の書き換えの種類 (RemotePrefs)
    const val OP_PUT = "put"
    const val OP_REMOVE = "remove"
    const val OP_CLEAR = "clear"

    // 本体のプロセスで呼び直す Prefs の setter (書くだけでなく、本体のメモリ上の状態も変えるもの)
    const val SET_ENABLED = "setEnabled"
    const val SET_QUERY_LOG = "setQueryLogEnabled"
    const val SET_LOG_RETENTION = "setLogRetentionDays"
    const val SET_DEVELOPER_MODE = "setDeveloperMode"
    const val SET_DEBUG_LOG = "setDebugLog"
}
