package io.github.tonbo2339.adblocker.ipc

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.core.os.BundleCompat
import io.github.tonbo2339.adblocker.block.BlockList
import io.github.tonbo2339.adblocker.block.BlockListUpdater
import io.github.tonbo2339.adblocker.block.DomainCheck
import io.github.tonbo2339.adblocker.block.UserRules
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.data.SettingsBackup
import io.github.tonbo2339.adblocker.data.StatsStore
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_FD
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_HAS
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_KIND
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_LIST
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_LIST2
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_VALUE
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_VALUE2
import io.github.tonbo2339.adblocker.log.DebugLog
import io.github.tonbo2339.adblocker.log.Diagnostics
import io.github.tonbo2339.adblocker.log.QueryLog
import io.github.tonbo2339.adblocker.log.QueryLogFiles
import io.github.tonbo2339.adblocker.log.SessionStats
import io.github.tonbo2339.adblocker.update.UpdateJobs
import io.github.tonbo2339.adblocker.vpn.AdBlockVpnService
import io.github.tonbo2339.adblocker.vpn.Pause
import io.github.tonbo2339.adblocker.vpn.WifiNetworks
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 本体のプロセスで、画面からの呼び出しを実行する (CoreProvider から呼ばれる。呼ばれるのは binder のスレッド)。
 * 多くは本体のメインスレッドで実行する (画面が 1 つのプロセスだったときに、メインスレッドから呼んでいたもの。
 * メインスレッドに並ぶので、プロセスの開始直後でも AdBlockerApp.onCreate が済んでから実行される)。
 * ファイルを読み書きするものは、onCreate を待ってから binder のスレッドで実行する (afterStart)。
 */
internal object CoreHandlers {

    private const val DEBUG_WAIT_S = 10L

    fun handle(app: Context, method: String, arg: String?, x: Bundle): Bundle? = when (method) {
        CoreApi.STATUS -> onMain {
            val today = StatsStore.today(app)
            Bundle().apply {
                putBoolean(K_VALUE, Prefs.isEnabled(app))
                putString(CoreApi.K_STATE, AdBlockVpnService.state.name)
                putLong(CoreApi.K_PAUSED_UNTIL, Pause.resumesAt)
                putBoolean(CoreApi.K_WIFI_UNBLOCKED, WifiNetworks.isUnblocked())
                putLong(CoreApi.K_TODAY_BLOCKED, today.blocked)
                putLong(CoreApi.K_TODAY_QUERIES, today.queries)
            }
        }

        CoreApi.VPN_START -> onMain { AdBlockVpnService.start(app); null }
        CoreApi.VPN_STOP -> onMain { AdBlockVpnService.stop(app); null }
        CoreApi.VPN_REBUILD -> onMain { bool(AdBlockVpnService.rebuildIfActive(app)) }
        CoreApi.VPN_REFRESH_NOTIFICATION -> onMain { AdBlockVpnService.refreshNotification(app); null }
        CoreApi.VPN_REFRESH_WIFI -> onMain { AdBlockVpnService.refreshWifi(app); null }

        CoreApi.PAUSE_START -> onMain { Pause.start(app, x.getLong(K_VALUE)); null }
        CoreApi.PAUSE_RESUME -> onMain { Pause.resume(app); null }

        CoreApi.WIFI_LIST -> onMain { Bundle().apply { putStringArrayList(K_LIST, ArrayList(WifiNetworks.list)) } }
        CoreApi.WIFI_ADD -> onMain { WifiNetworks.add(app, requireNotNull(arg)); null }
        CoreApi.WIFI_REMOVE -> onMain { WifiNetworks.remove(app, requireNotNull(arg)); null }
        CoreApi.WIFI_KNOWS_CURRENT -> onMain { bool(WifiNetworks.knowsCurrent()) }

        CoreApi.RULES_LIST -> onMain {
            val all = UserRules.list(kind(x))
            val from = x.getInt(CoreApi.K_OFFSET).coerceIn(0, all.size)
            val to = (from + x.getInt(CoreApi.K_LIMIT)).coerceIn(from, all.size)
            Bundle().apply { putStringArrayList(K_LIST, ArrayList(all.subList(from, to))) }
        }
        CoreApi.RULES_SIZE -> onMain { Bundle().apply { putInt(K_VALUE, UserRules.size) } }
        CoreApi.RULES_ADD -> onMain { UserRules.add(app, kind(x), requireNotNull(arg)); null }
        CoreApi.RULES_REMOVE -> onMain { UserRules.remove(app, kind(x), requireNotNull(arg)); null }
        CoreApi.RULES_OWNER -> onMain { Bundle().apply { CoreCodec.putOwner(this, UserRules.ruleOwner(requireNotNull(arg))) } }
        // 画面が 1 つのプロセスだったときも、別のスレッドで呼んでいた
        CoreApi.RULES_MERGE -> afterStart {
            val block = x.getStringArrayList(K_LIST).orEmpty().toSet()
            val allow = x.getStringArrayList(K_LIST2).orEmpty().toSet()
            val (blocked, allowed) = UserRules.merge(app, block, allow)
            Bundle().apply {
                putInt(K_VALUE, blocked)
                putInt(K_VALUE2, allowed)
            }
        }

        // ログのタブは 1 秒ごとに最大 500 件を受け取るので、VPN のプロセスのメインスレッドを使わない (QueryLog は別のスレッドから読める)
        CoreApi.LOG_SNAPSHOT -> afterStart {
            val version = QueryLog.version
            Bundle().apply {
                putLong(CoreApi.K_VERSION, version)
                putBoolean(CoreApi.K_LOG_ENABLED, QueryLog.enabled)
                putInt(CoreApi.K_RETENTION, QueryLogFiles.retentionDays)
                if (version != x.getLong(CoreApi.K_VERSION, -1)) CoreCodec.putEntries(this, QueryLog.snapshot())
            }
        }
        CoreApi.LOG_HAS_SAVED -> onMain { bool(QueryLogFiles.hasSavedLog()) }
        CoreApi.LOG_EXPORT -> afterStart {
            ParcelFileDescriptor.AutoCloseOutputStream(fd(x)).use { QueryLogFiles.exportCsv(it, QueryLog.snapshot()) }
            null
        }

        CoreApi.STATS -> onMain {
            val n = x.getInt(CoreApi.K_TOP)
            // リスト別は画面のプロセスで数える (ListBreakdown)。ここでは数え直しの判断に使う version だけ返す
            val stats = CoreCodec.Stats(
                week = StatsStore.days(app, 7),
                totals = StatsStore.totals(app),
                top = SessionStats.top(n),
                topApps = SessionStats.topApps(n),
                blockedVersion = SessionStats.version(),
                latency = SessionStats.latency(),
                logEnabled = QueryLog.enabled,
            )
            Bundle().apply { CoreCodec.putStats(this, stats) }
        }
        CoreApi.STATS_RESET -> onMain {
            StatsStore.clear(app)
            SessionStats.reset()
            null
        }
        CoreApi.BLOCKED_COUNTS -> afterStart {
            // ドメインごとのブロック回数を、名前の順に K_AFTER の次から K_LIMIT 件ずつ (数千件になると 1 回の受け渡しの上限を超えうるため)
            val after = x.getString(CoreApi.K_AFTER)
            val page = SessionStats.domainCounts().entries.asSequence()
                .filter { after == null || it.key > after }
                .sortedBy { it.key }
                .take(x.getInt(CoreApi.K_LIMIT))
                .map { it.key to it.value }
                .toList()
            Bundle().apply { CoreCodec.putCounts(this, K_LIST, page) }
        }

        // ブロックリストの読み込み (ファイル) は、binder のスレッドで行う
        CoreApi.BLOCKLIST_SIZE -> afterStart {
            BlockList.load(app)
            Bundle().apply { putInt(K_VALUE, BlockList.size) }
        }
        CoreApi.BLOCKLIST_SELECTION_CHANGED -> afterStart {
            BlockListUpdater.applySelection(app)
            BlockListUpdater.updateFiles(app) // 端末のファイルは通信が要らないので、すぐ読む
            if (BlockListUpdater.hasMissing(app)) UpdateJobs.runNow(app, UpdateJobs.Kind.BLOCKLIST)
            null
        }
        CoreApi.DOMAIN_LIVE -> afterStart {
            BlockList.load(app)
            onMain { Bundle().apply { CoreCodec.putLive(this, DomainCheck.live(requireNotNull(arg))) } }
        }

        CoreApi.JOBS_STATUS -> onMain {
            Bundle().apply { CoreCodec.putJobStatus(this, UpdateJobs.status(app, jobKind(x))) }
        }
        CoreApi.JOBS_RUN -> onMain { UpdateJobs.runNow(app, jobKind(x)); null }
        CoreApi.JOBS_SCHEDULE -> onMain { UpdateJobs.scheduleDaily(app, x.getBoolean(CoreApi.K_RETIME)); null }

        CoreApi.DEBUG_SET -> afterStart {
            val enabled = x.getBoolean(K_VALUE)
            onMain {
                Prefs.setDebugLog(app, enabled)
                if (enabled) DebugLog.i("Developer", "debug log on\n" + Diagnostics.text(app))
            }
            // オンにしたときの最初の書き込みも、オフにしたときの削除も、別のスレッドで後から行われる。終わってから大きさを返す
            awaitDebugLog { DebugLog.afterPending(it) }
            Bundle().apply { putLong(K_VALUE, DebugLog.size()) }
        }
        CoreApi.DEBUG_SIZE -> afterStart { Bundle().apply { putLong(K_VALUE, DebugLog.size()) } }
        CoreApi.DEBUG_CLEAR -> afterStart {
            awaitDebugLog { DebugLog.clear(it) }
            null
        }
        CoreApi.DEBUG_EXPORT -> afterStart {
            ParcelFileDescriptor.AutoCloseOutputStream(fd(x)).use { DebugLog.export(it, Diagnostics.text(app)) }
            null
        }

        CoreApi.BACKUP_EXPORT -> afterStart {
            val text = onMain { SettingsBackup.export(app) }
            ParcelFileDescriptor.AutoCloseOutputStream(fd(x)).use { it.write(text.toByteArray()) }
            null
        }
        CoreApi.BACKUP_IMPORT -> afterStart {
            val text = ParcelFileDescriptor.AutoCloseInputStream(fd(x)).use { readLimited(it) }
            onMain { SettingsBackup.import(app, text) }
            null
        }

        CoreApi.PREFS_GET -> onMain { prefsGet(store(app, arg), x) }
        CoreApi.PREFS_EDIT -> onMain { prefsEdit(store(app, arg), x); null }
        CoreApi.PREFS_SETTER -> onMain {
            when (arg) {
                CoreApi.SET_ENABLED -> Prefs.setEnabled(app, x.getBoolean(K_VALUE))
                CoreApi.SET_QUERY_LOG -> Prefs.setQueryLogEnabled(app, x.getBoolean(K_VALUE))
                CoreApi.SET_LOG_RETENTION -> Prefs.setLogRetentionDays(app, x.getInt(K_VALUE))
                CoreApi.SET_DEVELOPER_MODE -> Prefs.setDeveloperMode(app, x.getBoolean(K_VALUE))
                CoreApi.SET_DEBUG_LOG -> Prefs.setDebugLog(app, x.getBoolean(K_VALUE))
                else -> throw IllegalArgumentException("unknown setter $arg")
            }
            null
        }

        else -> throw IllegalArgumentException("unknown method $method")
    }

    /** 本体のメインスレッドで実行する。 */
    private fun <T> onMain(block: () -> T): T = MainThread.call(block)

    /** AdBlockerApp.onCreate が済むのを待ってから、このスレッド (binder) で実行する。 */
    private fun <T> afterStart(block: () -> T): T {
        MainThread.call {}
        return block()
    }

    private fun bool(value: Boolean) = Bundle().apply { putBoolean(K_VALUE, value) }

    private fun kind(x: Bundle) = UserRules.Kind.valueOf(requireNotNull(x.getString(K_KIND)))

    private fun jobKind(x: Bundle) = UpdateJobs.Kind.valueOf(requireNotNull(x.getString(K_KIND)))

    private fun fd(x: Bundle): ParcelFileDescriptor =
        requireNotNull(BundleCompat.getParcelable(x, K_FD, ParcelFileDescriptor::class.java)) { "no file" }

    /** DebugLog の書き込み用のスレッドで done が呼ばれるまで待つ。 */
    private fun awaitDebugLog(start: (done: () -> Unit) -> Unit) {
        val latch = CountDownLatch(1)
        start { latch.countDown() }
        latch.await(DEBUG_WAIT_S, TimeUnit.SECONDS)
    }

    /** 設定のファイルは小さい。大きすぎるものは別のファイルとみなす (上限の少し先までしか読まない)。 */
    private fun readLimited(input: java.io.InputStream): String {
        val limit = SettingsBackup.MAX_BYTES
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > limit) throw IOException("too large")
        }
        return out.toString(Charsets.UTF_8.name())
    }

    // ---- 設定 (RemotePrefs) ----

    private fun store(app: Context, name: String?): SharedPreferences {
        require(name != null && name in Prefs.SHARED_STORES) { "unknown store $name" }
        return app.getSharedPreferences(name, Context.MODE_PRIVATE)
    }

    private fun prefsGet(prefs: SharedPreferences, x: Bundle): Bundle {
        val key = requireNotNull(x.getString(CoreApi.K_KEY))
        val out = Bundle()
        val has = prefs.contains(key)
        out.putBoolean(K_HAS, has)
        if (!has) return out
        when (x.getString(CoreApi.K_TYPE)) {
            CoreApi.T_BOOLEAN -> out.putBoolean(K_VALUE, prefs.getBoolean(key, false))
            CoreApi.T_INT -> out.putInt(K_VALUE, prefs.getInt(key, 0))
            CoreApi.T_LONG -> out.putLong(K_VALUE, prefs.getLong(key, 0))
            CoreApi.T_FLOAT -> out.putFloat(K_VALUE, prefs.getFloat(key, 0f))
            CoreApi.T_STRING -> out.putString(K_VALUE, prefs.getString(key, null))
            CoreApi.T_STRING_SET -> out.putStringArrayList(K_VALUE, prefs.getStringSet(key, null)?.let { ArrayList(it) })
            CoreApi.T_CONTAINS -> {}
            else -> throw IllegalArgumentException("unknown type")
        }
        return out
    }

    /** RemotePrefs.Editor が記録した書き換えを、同じ順で実行する。画面の側が commit() を呼んだときは、ここでも commit する。 */
    @SuppressLint("ApplySharedPref")
    private fun prefsEdit(prefs: SharedPreferences, x: Bundle) {
        val ops = x.getStringArrayList(CoreApi.K_OPS).orEmpty()
        val keys = x.getStringArrayList(CoreApi.K_KEYS).orEmpty()
        val types = x.getStringArrayList(CoreApi.K_TYPES).orEmpty()
        val values = x.getBundle(CoreApi.K_VALUES) ?: Bundle.EMPTY
        val editor = prefs.edit()
        for (i in ops.indices) {
            val key = keys[i]
            val v = i.toString()
            when (ops[i]) {
                CoreApi.OP_CLEAR -> editor.clear()
                CoreApi.OP_REMOVE -> editor.remove(key)
                CoreApi.OP_PUT -> when (types[i]) {
                    CoreApi.T_BOOLEAN -> editor.putBoolean(key, values.getBoolean(v))
                    CoreApi.T_INT -> editor.putInt(key, values.getInt(v))
                    CoreApi.T_LONG -> editor.putLong(key, values.getLong(v))
                    CoreApi.T_FLOAT -> editor.putFloat(key, values.getFloat(v))
                    CoreApi.T_STRING -> editor.putString(key, values.getString(v))
                    CoreApi.T_STRING_SET -> editor.putStringSet(key, values.getStringArrayList(v)?.toSet())
                    else -> throw IllegalArgumentException("unknown type")
                }
            }
        }
        if (x.getBoolean(CoreApi.K_COMMIT)) editor.commit() else editor.apply()
    }
}
