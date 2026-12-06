package io.github.tonbo2339.adblocker.ipc

import android.content.ContentProviderClient
import android.content.Context
import android.database.ContentObserver
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import io.github.tonbo2339.adblocker.block.DomainCheck
import io.github.tonbo2339.adblocker.block.UserRules
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_FD
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_HAS
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_KIND
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_LIST
import io.github.tonbo2339.adblocker.ipc.CoreApi.K_VALUE
import io.github.tonbo2339.adblocker.log.QueryLog
import io.github.tonbo2339.adblocker.update.UpdateJobs
import io.github.tonbo2339.adblocker.vpn.AdBlockVpnService
import java.io.IOException

/**
 * 画面のプロセスから、本体のプロセス (VPN・ルール・ログ・統計・更新のジョブ) を使う窓口。中身は CoreProvider → CoreHandlers。
 * 画面のプロセスでは、本体のオブジェクト (AdBlockVpnService の状態・UserRules・QueryLog など) は空のままなので、
 * 直接使わずに必ずここを通す (ProcessBoundaryTest で確かめている)。
 * 本体のプロセスが動いていなければ、呼んだときに起動する。待つ時間は短いが、ファイルを読み書きするものは別のスレッドから呼ぶ。
 */
internal object Core {

    /** ホームの表示に使う、本体の今の状態。 */
    class Status(
        /** ユーザーがオンにしているか (Prefs.isEnabled)。 */
        val enabled: Boolean,
        val state: AdBlockVpnService.State,
        /** 一時停止の期限 (していなければ 0)。 */
        val pausedUntil: Long,
        val wifiUnblocked: Boolean,
        val todayBlocked: Long,
        val todayQueries: Long,
    ) {
        val running: Boolean get() = state == AdBlockVpnService.State.RUNNING

        fun paused(now: Long = System.currentTimeMillis()) = enabled && now < pausedUntil

        fun remaining(now: Long = System.currentTimeMillis()) = (pausedUntil - now).coerceAtLeast(0)
    }

    /** ログのタブに出すもの。entries はログが knownVersion から変わったときだけ入る。 */
    class LogSnapshot(val version: Long, val enabled: Boolean, val retentionDays: Int, val entries: List<QueryLog.Entry>?)

    /** ルールの 1 回の件数 (ルールは最長 253 文字ほど。1 回の受け渡しを数百 KB に収める)。 */
    private const val RULES_PAGE = 500

    /** blockedCounts の 1 回の件数 (ドメイン名は最長 253 文字。1 回の受け渡しを数百 KB に収める)。 */
    private const val COUNTS_PAGE = 500

    fun status(context: Context): Status {
        val b = call(context, CoreApi.STATUS)
        return Status(
            enabled = b.getBoolean(K_VALUE),
            state = AdBlockVpnService.State.valueOf(b.getString(CoreApi.K_STATE) ?: AdBlockVpnService.State.STOPPED.name),
            pausedUntil = b.getLong(CoreApi.K_PAUSED_UNTIL),
            wifiUnblocked = b.getBoolean(CoreApi.K_WIFI_UNBLOCKED),
            todayBlocked = b.getLong(CoreApi.K_TODAY_BLOCKED),
            todayQueries = b.getLong(CoreApi.K_TODAY_QUERIES),
        )
    }

    // ---- VPN ----

    /** 開始する (先に VpnService.prepare() が済んでいること)。 */
    fun vpnStart(context: Context) {
        call(context, CoreApi.VPN_START)
    }

    fun vpnStop(context: Context) {
        call(context, CoreApi.VPN_STOP)
    }

    /** VPN を作るときに読む設定を変えたあとに呼ぶ。動いていれば作り直して true。 */
    fun vpnRebuild(context: Context): Boolean = call(context, CoreApi.VPN_REBUILD).getBoolean(K_VALUE)

    fun vpnRefreshNotification(context: Context) {
        call(context, CoreApi.VPN_REFRESH_NOTIFICATION)
    }

    fun vpnRefreshWifi(context: Context) {
        call(context, CoreApi.VPN_REFRESH_WIFI)
    }

    // ---- 一時停止 ----

    fun pauseStart(context: Context, durationMs: Long) {
        call(context, CoreApi.PAUSE_START, extras = Bundle().apply { putLong(K_VALUE, durationMs) })
    }

    fun pauseResume(context: Context) {
        call(context, CoreApi.PAUSE_RESUME)
    }

    // ---- ブロックしない Wi-Fi ----

    fun wifiList(context: Context): Set<String> = call(context, CoreApi.WIFI_LIST).getStringArrayList(K_LIST).orEmpty().toSet()

    fun wifiAdd(context: Context, ssid: String) {
        call(context, CoreApi.WIFI_ADD, ssid)
    }

    fun wifiRemove(context: Context, ssid: String) {
        call(context, CoreApi.WIFI_REMOVE, ssid)
    }

    /** VPN が今の Wi-Fi の名前を読めているか。 */
    fun wifiKnowsCurrent(context: Context): Boolean = call(context, CoreApi.WIFI_KNOWS_CURRENT).getBoolean(K_VALUE)

    // ---- 自分のルール ----

    /** 並べ替えたルール。多くても 1 回の受け渡しの上限を超えないように、少しずつ受け取る。 */
    fun rulesList(context: Context, kind: UserRules.Kind): List<String> {
        val all = ArrayList<String>()
        while (true) {
            val page = call(context, CoreApi.RULES_LIST, extras = kindExtras(kind).apply {
                putInt(CoreApi.K_OFFSET, all.size)
                putInt(CoreApi.K_LIMIT, RULES_PAGE)
            }).getStringArrayList(K_LIST).orEmpty()
            all += page
            if (page.size < RULES_PAGE) return all
        }
    }

    fun rulesSize(context: Context): Int = call(context, CoreApi.RULES_SIZE).getInt(K_VALUE)

    fun rulesAdd(context: Context, kind: UserRules.Kind, rule: String) {
        call(context, CoreApi.RULES_ADD, rule, kindExtras(kind))
    }

    fun rulesRemove(context: Context, kind: UserRules.Kind, rule: String) {
        call(context, CoreApi.RULES_REMOVE, rule, kindExtras(kind))
    }

    /** name に効いているルール (親ドメインのルールのこともある)。 */
    fun rulesOwner(context: Context, name: String): Pair<UserRules.Kind, String>? =
        CoreCodec.owner(call(context, CoreApi.RULES_OWNER, name))

    /** ファイルから読んだルールを足す (RuleText.MAX_RULES 件まで)。足した数 (ブロック, 許可)。 */
    fun rulesMerge(context: Context, block: Set<String>, allow: Set<String>): Pair<Int, Int> {
        // 1 回の受け渡しの上限 (約 1 MB) を超えないよう、RULES_PAGE 件ずつ送る
        // (ブロックと許可の両方に同じルールがあるという、ありえないファイルのときだけ、まとめて送るのと結果が変わる)
        val blocks = block.chunked(RULES_PAGE)
        val allows = allow.chunked(RULES_PAGE)
        var added = 0 to 0
        for (i in 0 until maxOf(blocks.size, allows.size, 1)) {
            val b = call(context, CoreApi.RULES_MERGE, extras = Bundle().apply {
                putStringArrayList(K_LIST, ArrayList(blocks.getOrElse(i) { emptyList() }))
                putStringArrayList(CoreApi.K_LIST2, ArrayList(allows.getOrElse(i) { emptyList() }))
            })
            added = (added.first + b.getInt(K_VALUE)) to (added.second + b.getInt(CoreApi.K_VALUE2))
        }
        return added
    }

    // ---- ログ・統計 ----

    fun log(context: Context, knownVersion: Long): LogSnapshot {
        val b = call(context, CoreApi.LOG_SNAPSHOT, extras = Bundle().apply { putLong(CoreApi.K_VERSION, knownVersion) })
        return LogSnapshot(
            version = b.getLong(CoreApi.K_VERSION),
            enabled = b.getBoolean(CoreApi.K_LOG_ENABLED),
            retentionDays = b.getInt(CoreApi.K_RETENTION),
            entries = CoreCodec.entries(b),
        )
    }

    fun logHasSaved(context: Context): Boolean = call(context, CoreApi.LOG_HAS_SAVED).getBoolean(K_VALUE)

    /** ログを CSV で書き出す (別のスレッドから呼ぶ)。 */
    fun logExport(context: Context, out: ParcelFileDescriptor) {
        call(context, CoreApi.LOG_EXPORT, extras = fdExtras(out))
    }

    fun stats(context: Context, top: Int): CoreCodec.Stats =
        CoreCodec.stats(call(context, CoreApi.STATS, extras = Bundle().apply { putInt(CoreApi.K_TOP, top) }))

    fun statsReset(context: Context) {
        call(context, CoreApi.STATS_RESET)
    }

    /** 今回ブロックしたドメインごとの回数 (リスト別の集計用。数千件になりうるので、分けて受け取る。別のスレッドから呼ぶ)。 */
    fun blockedCounts(context: Context): Map<String, Int> {
        val all = HashMap<String, Int>()
        var after: String? = null
        while (true) {
            val page = CoreCodec.counts(call(context, CoreApi.BLOCKED_COUNTS, extras = Bundle().apply {
                putString(CoreApi.K_AFTER, after)
                putInt(CoreApi.K_LIMIT, COUNTS_PAGE)
            }), K_LIST)
            for ((domain, n) in page) all[domain] = n
            if (page.size < COUNTS_PAGE) return all
            after = page.last().first
        }
    }

    // ---- ブロックリスト ----

    /** ブロックしているドメインの数 (読み込んでいなければ読み込む。別のスレッドから呼ぶ)。 */
    fun blocklistSize(context: Context): Int = call(context, CoreApi.BLOCKLIST_SIZE).getInt(K_VALUE)

    /** 使うリストを変えたあとに呼ぶ。外したリストはすぐ使わなくし、足したリストはダウンロードする (別のスレッドから呼ぶ)。 */
    fun blocklistSelectionChanged(context: Context) {
        call(context, CoreApi.BLOCKLIST_SELECTION_CHANGED)
    }

    /** ドメインの判定のうち、本体の今の状態で決まる部分 (別のスレッドから呼ぶ)。 */
    fun domainLive(context: Context, name: String): DomainCheck.Live = CoreCodec.live(call(context, CoreApi.DOMAIN_LIVE, name))

    // ---- 更新のジョブ ----

    fun jobsStatus(context: Context, kind: UpdateJobs.Kind): UpdateJobs.Status =
        CoreCodec.jobStatus(call(context, CoreApi.JOBS_STATUS, extras = jobExtras(kind)))

    fun jobsRunNow(context: Context, kind: UpdateJobs.Kind) {
        call(context, CoreApi.JOBS_RUN, extras = jobExtras(kind))
    }

    fun jobsScheduleDaily(context: Context, retime: Boolean = false) {
        call(context, CoreApi.JOBS_SCHEDULE, extras = Bundle().apply { putBoolean(CoreApi.K_RETIME, retime) })
    }

    /** 更新のジョブの様子が変わったら、メインスレッドで onChange を呼ぶ。やめるときは stopWatchingJobs。 */
    fun watchJobs(context: Context, onChange: () -> Unit): ContentObserver {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = onChange()
        }
        context.contentResolver.registerContentObserver(CoreApi.jobsUri(context), false, observer)
        return observer
    }

    fun stopWatchingJobs(context: Context, observer: ContentObserver) {
        context.contentResolver.unregisterContentObserver(observer)
    }

    // ---- デバッグログ ----

    /** デバッグログをオン / オフにする。書き込みが終わってからの大きさを返す (別のスレッドから呼ぶ)。 */
    fun debugSet(context: Context, enabled: Boolean): Long =
        call(context, CoreApi.DEBUG_SET, extras = Bundle().apply { putBoolean(K_VALUE, enabled) }).getLong(K_VALUE)

    fun debugSize(context: Context): Long = call(context, CoreApi.DEBUG_SIZE).getLong(K_VALUE)

    /** 消し終わるまで待つ (別のスレッドから呼ぶ)。 */
    fun debugClear(context: Context) {
        call(context, CoreApi.DEBUG_CLEAR)
    }

    fun debugExport(context: Context, out: ParcelFileDescriptor) {
        call(context, CoreApi.DEBUG_EXPORT, extras = fdExtras(out))
    }

    // ---- 設定のバックアップ ----

    fun backupExport(context: Context, out: ParcelFileDescriptor) {
        call(context, CoreApi.BACKUP_EXPORT, extras = fdExtras(out))
    }

    /** このアプリの書き出したファイルでなければ IOException。 */
    fun backupImport(context: Context, input: ParcelFileDescriptor) {
        call(context, CoreApi.BACKUP_IMPORT, extras = fdExtras(input))
    }

    // ---- 設定 (data/RemotePrefs・Prefs から使う) ----

    internal fun prefsGet(context: Context, store: String, key: String, type: String): Bundle? {
        val b = call(context, CoreApi.PREFS_GET, store, Bundle().apply {
            putString(CoreApi.K_KEY, key)
            putString(CoreApi.K_TYPE, type)
        })
        return if (b.getBoolean(K_HAS)) b else null
    }

    internal fun prefsEdit(context: Context, store: String, edit: Bundle) {
        call(context, CoreApi.PREFS_EDIT, store, edit)
    }

    internal fun prefsSetter(context: Context, setter: String, value: Boolean) {
        call(context, CoreApi.PREFS_SETTER, setter, Bundle().apply { putBoolean(K_VALUE, value) })
    }

    internal fun prefsSetter(context: Context, setter: String, value: Int) {
        call(context, CoreApi.PREFS_SETTER, setter, Bundle().apply { putInt(K_VALUE, value) })
    }

    // ---- 呼び出し ----

    private fun kindExtras(kind: UserRules.Kind) = Bundle().apply { putString(K_KIND, kind.name) }

    private fun jobExtras(kind: UpdateJobs.Kind) = Bundle().apply { putString(K_KIND, kind.name) }

    private fun fdExtras(fd: ParcelFileDescriptor) = Bundle().apply { putParcelable(K_FD, fd) }

    @Volatile
    private var client: ContentProviderClient? = null

    /**
     * 本体の CoreProvider を呼ぶ。本体のプロセスが終わっていたら (DeadObjectException)、もう 1 回だけ呼び直す (そのときに起動し直す)。
     * ただし、ファイル (K_FD) を渡す呼び出しは呼び直さず IOException にする (書きかけ・読みかけの位置から続きになり、壊れたファイルを成功と扱うため)。
     * 本体で起きた例外は、ここで投げ直す (IOException はそのまま、それ以外は IllegalStateException)。
     */
    private fun call(context: Context, method: String, arg: String? = null, extras: Bundle? = null): Bundle {
        val app = context.applicationContext
        val retry = extras?.containsKey(K_FD) != true
        var attempt = 0
        while (true) {
            // 本体のプロセスの起動が間に合わなかったとき (端末の起動直後など) は null。もう 1 回だけ試す
            val provider = client(app) ?: if (++attempt < 2) continue else throw IllegalStateException("$method: CoreProvider is not available")
            val result = try {
                provider.call(method, arg, extras)
            } catch (e: DeadObjectException) {
                drop(provider)
                if (!retry) throw IOException("$method: the main process ended", e)
                if (++attempt < 2) continue
                throw IllegalStateException("$method: the main process is not responding", e)
            } catch (e: RemoteException) {
                throw IllegalStateException("$method failed", e)
            } ?: return Bundle.EMPTY
            result.getString(CoreApi.K_ERROR)?.let { message ->
                if (result.getBoolean(CoreApi.K_ERROR_IO)) throw IOException(message)
                throw IllegalStateException("$method: $message")
            }
            return result
        }
    }

    /**
     * 本体のプロセスへのつながり。unstable にしている (stable だと、本体のプロセスが終わったときに、画面のプロセスも一緒に終わらされる)。
     */
    private fun client(app: Context): ContentProviderClient? {
        client?.let { return it }
        synchronized(this) {
            client?.let { return it }
            val acquired = app.contentResolver.acquireUnstableContentProviderClient(CoreApi.authority(app)) ?: return null
            client = acquired
            return acquired
        }
    }

    private fun drop(provider: ContentProviderClient) {
        synchronized(this) {
            if (client === provider) client = null
        }
        provider.close()
    }
}
