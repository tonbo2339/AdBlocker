package io.github.tonbo2339.adblocker.vpn

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import io.github.tonbo2339.adblocker.R
import io.github.tonbo2339.adblocker.block.BlockList
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.data.Prefs.NotificationKind
import io.github.tonbo2339.adblocker.data.StatsStore
import io.github.tonbo2339.adblocker.dns.DnsCache
import io.github.tonbo2339.adblocker.dns.DnsDebugStats
import io.github.tonbo2339.adblocker.dns.PublicDns
import io.github.tonbo2339.adblocker.dns.UpstreamDns
import io.github.tonbo2339.adblocker.log.DebugLog
import io.github.tonbo2339.adblocker.log.QueryLogFiles
import io.github.tonbo2339.adblocker.log.SessionStats
import io.github.tonbo2339.adblocker.surface.Notifications
import io.github.tonbo2339.adblocker.ui.MainActivity
import java.io.FileDescriptor
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * DNS だけを通すローカル VPN。
 *
 * 偽の DNS サーバー (VPN_DNS4 / VPN_DNS6) を端末に設定し、そのアドレスだけを VPN にルーティングする。
 * 届いた DNS クエリのうち広告ドメインは NXDOMAIN を返し、それ以外は本物の DNS サーバーへ転送する。
 * それ以外の通信は VPN を通らないので速度に影響しない。
 * 例外アプリは addDisallowedApplication で VPN から外すので、通常の DNS をそのまま使う。
 */
class AdBlockVpnService : VpnService() {

    enum class State { STOPPED, STARTING, RUNNING }

    companion object {
        private const val ACTION_START = "io.github.tonbo2339.adblocker.START"
        private const val ACTION_REBUILD = "io.github.tonbo2339.adblocker.REBUILD"
        private const val ACTION_STOP = "io.github.tonbo2339.adblocker.STOP"
        private const val ACTION_REFRESH_NOTIFICATION = "io.github.tonbo2339.adblocker.REFRESH_NOTIFICATION"
        private const val ACTION_REFRESH_WIFI = "io.github.tonbo2339.adblocker.REFRESH_WIFI"

        private const val VPN_ADDR4 = "10.111.222.1"
        private const val VPN_DNS4 = "10.111.222.2"
        private const val VPN_ADDR6 = "fd00:6164:626c:6f63::1"
        private const val VPN_DNS6 = "fd00:6164:626c:6f63::2"

        private const val FORWARD_THREADS = 8

        /** 転送のスレッドが、問い合わせが無いまま残る時間 (秒)。 */
        private const val IDLE_THREAD_KEEP_ALIVE_S = 60L
        private const val STATS_FLUSH_INTERVAL_MS = 30_000L
        /** 何回目の保存ごとにデバッグログへ DNS の集計を書くか (30 秒 × 10 = 5 分)。 */
        private const val SUMMARY_EVERY = 10
        private const val PREVIOUS_WORKER_WAIT_MS = 3000L

        /** 転送待ちの問い合わせの上限。回線が切れている間に再送が積み上がってメモリを使い続けないようにする。 */
        private const val MAX_PENDING_QUERIES = 256

        /** 実際の動作状態。プロセスが落ちると STOPPED に戻る (ユーザーの ON/OFF は Prefs.isEnabled)。 */
        @Volatile
        var state = State.STOPPED
            private set

        val isRunning: Boolean get() = state == State.RUNNING

        /**
         * 開始する。開始中・動作中なら何もしない (rebuild なら例外設定を読み直して作り直す)。
         * 先に VpnService.prepare() が済んでいること。バックグラウンドからの開始が許されない場合は IllegalStateException。
         */
        fun start(context: Context, rebuild: Boolean = false) {
            context.startForegroundService(
                Intent(context, AdBlockVpnService::class.java).setAction(if (rebuild) ACTION_REBUILD else ACTION_START)
            )
            if (state == State.STOPPED) state = State.STARTING
        }

        /**
         * 例外アプリや公開 DNS の捕捉など、VPN を作るときに読む設定を変えたあとに呼ぶ。開始中・動作中なら作り直して true。
         * (止まっていれば何もしない。次に VPN を作るときに保存した設定が使われる)
         */
        fun rebuildIfActive(context: Context): Boolean {
            if (state == State.STOPPED) return false
            return try {
                start(context, rebuild = true)
                true
            } catch (e: IllegalStateException) {
                Log.w(VPN_TAG, "rebuild failed", e)
                false
            }
        }

        fun stop(context: Context) {
            if (state == State.STOPPED) return
            try {
                context.startService(
                    Intent(context, AdBlockVpnService::class.java).setAction(ACTION_STOP)
                )
            } catch (e: IllegalStateException) {
                Log.w(VPN_TAG, "stop failed", e)
            }
        }

        /** 「動作中の表示」の設定を変えたときに、常駐通知を差し替える。 */
        fun refreshNotification(context: Context) = send(context, ACTION_REFRESH_NOTIFICATION)

        /**
         * 位置情報の許可を変えたときに、Wi-Fi の名前を読み直す
         * (名前は見張りを登録したときの許可で伏せられるかが決まり、許可を変えても届き直さない)。
         */
        fun refreshWifi(context: Context) = send(context, ACTION_REFRESH_WIFI)

        private fun send(context: Context, action: String) {
            if (state == State.STOPPED) return
            try {
                context.startService(Intent(context, AdBlockVpnService::class.java).setAction(action))
            } catch (e: IllegalStateException) {
                Log.w(VPN_TAG, "$action failed", e)
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var upstream: UpstreamDns
    private lateinit var forwarder: DnsForwarder
    private lateinit var handler: QueryHandler

    /** 転送先の答えのキャッシュ。回線が変わったら消す。 */
    private val cache = DnsCache()

    /** 現在のワーカー。作り直しで置き換わった古いワーカーは、終了時に状態を書き換えない。 */
    @Volatile
    private var worker: Thread? = null

    /** 最後に停止を伝えたワーカー (次のワーカーは、これが終わるのを待ってから tun を作る)。 */
    private var stopping: Thread? = null

    /** 現在のワーカーへ停止を伝えるパイプの書き込み側。 */
    private var stopSignal: FileDescriptor? = null

    /** 常駐通知を出したときの言語。 */
    private lateinit var locales: LocaleList

    /** statsFlusher の実行回数 (SUMMARY_EVERY 回ごとにデバッグログへ集計を書く)。 */
    private var flushTicks = 0

    /** 日ごとの件数を定期的に保存する。 */
    private val statsFlusher = object : Runnable {
        override fun run() {
            StatsStore.flush(applicationContext)
            QueryLogFiles.flush()
            Pause.notifyIfExpired(applicationContext) // 端末が眠っている間に期限が過ぎた一時停止の表示を戻す
            if (++flushTicks % SUMMARY_EVERY == 0 && state == State.RUNNING) DnsDebugStats.summary("5 min", upstream.servers())
            mainHandler.postDelayed(this, STATS_FLUSH_INTERVAL_MS)
        }
    }

    /** 一時停止・再開したとき、広告ブロックをしない Wi-Fi に出入りしたときに、常駐通知の文言と「再開」ボタンを差し替える。 */
    private val statusListener: () -> Unit = {
        if (state == State.RUNNING && Prefs.isNotificationEnabled(this, NotificationKind.RUNNING)) {
            startForegroundWithNotification()
        }
    }

    /** つながっている Wi-Fi の名前 (広告ブロックをしない Wi-Fi の判定に使う)。 */
    private lateinit var ssidMonitor: SsidMonitor

    override fun onCreate() {
        super.onCreate()
        DebugLog.i(VPN_TAG, "service created")
        Pause.addListener(statusListener)
        WifiNetworks.addListener(statusListener)
        locales = resources.configuration.locales
        // 回線の DNS が変わったら、覚えている答えと、暗号化 DNS の使い回し接続 (古い回線のもの) を捨てる
        upstream = UpstreamDns(this) { cache.clear(); forwarder.resetEncrypted() }
        forwarder = DnsForwarder(this, upstream)
        handler = QueryHandler(forwarder, cache, upstream, QueryOwners(this))
        upstream.start() // 回線の DNS が変わった通知で forwarder を使うので、forwarder を作ったあとに始める
        // 前のサービスの終了と重なって届いた Wi-Fi の通知が、古い名前を残していることがある (Wi-Fi の無い回線だと、
        // 通知が来ないので、ずっと「ブロックしない Wi-Fi」のままになる)。始める前に消しておく
        WifiNetworks.setCurrent(this, null)
        ssidMonitor = SsidMonitor(this, logHidden = true) { WifiNetworks.setCurrent(this, it) }.apply { start() }
        mainHandler.postDelayed(statsFlusher, STATS_FLUSH_INTERVAL_MS)
        registerReceiver(packageAdded, IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") })
    }

    /**
     * 例外アプリは VPN を作るときにアプリの UID で外す。アンインストールして入れ直すと UID が変わり、
     * 作り直すまで VPN を通ってしまうので、例外アプリが入ったら作り直す (更新では UID が変わらないので何もしない)。
     */
    private val packageAdded = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            val pkg = intent.data?.schemeSpecificPart ?: return
            if (state != State.STOPPED && pkg in Prefs.excluded(context)) {
                DebugLog.i(VPN_TAG, "excluded app reinstalled: rebuilding")
                restart()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_REFRESH_WIFI) {
            ssidMonitor.stop()
            WifiNetworks.setCurrent(this, null)
            ssidMonitor.start()
            return START_STICKY
        }
        if (intent?.action != ACTION_REFRESH_NOTIFICATION) DebugLog.i(VPN_TAG, "start command: ${intent?.action ?: "restarted by system"}")
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REFRESH_NOTIFICATION) {
            if (Prefs.isNotificationEnabled(this, NotificationKind.RUNNING)) {
                startForegroundWithNotification()
            } else {
                applyRunningNotificationSetting()
            }
            return START_STICKY
        }
        // ACTION_START、常時接続 VPN でシステムから起動された場合 (action は android.net.VpnService)、
        // START_STICKY での再起動 (intent は null) のいずれか
        startForegroundWithNotification()
        // プロセスが落ちてから再起動されるまでの間に、利用者がオフにしていた (タイル・ウィジェットで。そのときは stop() が
        // 何もしない) なら、再起動でオンに戻さない
        if (intent == null && !Prefs.isEnabled(this)) {
            DebugLog.i(VPN_TAG, "restarted by system but turned off: stopping")
            stopVpn()
            return START_NOT_STICKY
        }
        Prefs.setEnabled(this, true)
        Notifications.clearStopped(this)
        // 開始の要求は重なることがある (アプリの更新直後は BootReceiver と画面の両方から届く)。
        // そのたびに作り直すと、古い tun の後片付けと新しい tun の作成が重なり、問い合わせが届かなくなることがあった
        if (intent?.action != ACTION_REBUILD && worker != null) {
            applyRunningNotificationSetting()
            return START_STICKY
        }
        if (state != State.RUNNING) SessionStats.reset()
        restart()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 言語が変わったら、出ている常駐通知とチャンネル名を新しい言語で出し直す (回転などでは何もしない)
        if (newConfig.locales == locales) return
        locales = newConfig.locales
        if (state != State.STOPPED && Prefs.isNotificationEnabled(this, NotificationKind.RUNNING)) {
            startForegroundWithNotification()
        }
    }

    override fun onRevoke() {
        // 別の VPN が有効になった、またはユーザーが設定から切断した
        DebugLog.i(VPN_TAG, "VPN revoked")
        stopVpn(notify = true)
    }

    override fun onDestroy() {
        DebugLog.i(VPN_TAG, "service destroyed")
        unregisterReceiver(packageAdded)
        Pause.removeListener(statusListener)
        WifiNetworks.removeListener(statusListener)
        ssidMonitor.stop()
        WifiNetworks.setCurrent(this, null)
        mainHandler.removeCallbacks(statsFlusher)
        StatsStore.flush(applicationContext)
        QueryLogFiles.flush()
        shutdown()
        state = State.STOPPED
        upstream.stop()
        forwarder.close()
        super.onDestroy()
    }

    /** 停止して OFF 状態にする (ユーザー操作・VPN の取り消し・異常終了で共通)。notify: 利用者の操作ではないので知らせる。 */
    private fun stopVpn(notify: Boolean = false) {
        Prefs.setEnabled(this, false)
        if (notify) Notifications.stopped(this)
        shutdown()
        state = State.STOPPED
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** 新しいワーカーで VPN を作り直す。新しいワーカーは、古いワーカーが終わってから tun を作る。 */
    @Synchronized
    private fun restart() {
        shutdown()
        cache.clear()
        val previous = stopping
        state = State.STARTING
        val pipe = Os.pipe()
        stopSignal = pipe[1]
        worker = Thread({ runVpn(pipe[0], previous) }, "AdBlockVpn").also { it.start() }
    }

    /** 現在のワーカーに停止を伝える (終了は待たない)。 */
    @Synchronized
    private fun shutdown() {
        val signal = stopSignal ?: return
        stopSignal = null
        stopping = worker
        worker = null
        try {
            Os.write(signal, byteArrayOf(1), 0, 1)
        } catch (e: ErrnoException) {
            Log.w(VPN_TAG, "stop signal failed", e)
        }
        // 読み取り側はワーカーが終了時に閉じる
        closeQuietly(signal)
    }

    /** previous: 作り直す前のワーカー。それが古い tun を閉じてから新しい tun を作る。 */
    private fun runVpn(stopFd: FileDescriptor, previous: Thread?) {
        val me = Thread.currentThread()
        // 上限を超えたら古い問い合わせから捨てる (アプリ側は応答が無ければ再送する)
        val executor = ThreadPoolExecutor(
            FORWARD_THREADS, FORWARD_THREADS, IDLE_THREAD_KEEP_ALIVE_S, TimeUnit.SECONDS,
            ArrayBlockingQueue(MAX_PENDING_QUERIES), ThreadPoolExecutor.DiscardOldestPolicy(),
        ).apply {
            // 問い合わせが無い間 (画面を消している間など) は、転送のスレッドを残さない
            allowCoreThreadTimeOut(true)
        }
        var tun: ParcelFileDescriptor? = null
        var stoppedByRequest = false
        try {
            BlockList.load(this)
            // 古い tun が開いたまま新しい tun を作ると、端末がどちらに問い合わせを送るかが不安定になる
            previous?.join(PREVIOUS_WORKER_WAIT_MS)
            // 停止・作り直しが要求されていたら VPN を作らない (新しいワーカーの VPN を上書きしないため)。
            // restart() / shutdown() と同じロックの中で確認と作成をまとめて行う
            synchronized(this) {
                if (worker !== me) {
                    stoppedByRequest = true
                    return
                }
                tun = buildInterface()
                DebugLog.i(
                    VPN_TAG,
                    if (tun != null) {
                        "VPN established (excluded apps ${Prefs.excluded(this).size}, capture public DNS ${Prefs.captureHardcodedDns(this)}, " +
                            "encrypted DNS ${Prefs.encryptedDns(this)?.id ?: "off"} ${Prefs.encryptedDnsMode(this).id})"
                    } else {
                        "establish() returned null"
                    },
                )
                if (tun != null) {
                    state = State.RUNNING
                    mainHandler.post { applyRunningNotificationSetting() }
                }
            }
            val fd = tun?.fileDescriptor ?: run {
                Log.w(VPN_TAG, "establish() returned null (VPN permission missing?)")
                return
            }
            stoppedByRequest = runTunLoop(fd, stopFd, executor, handler)
            DebugLog.i(VPN_TAG, if (stoppedByRequest) "worker stopped" else "tun closed")
        } catch (e: Exception) {
            Log.e(VPN_TAG, "VPN loop stopped", e)
            DebugLog.w(VPN_TAG, "VPN loop stopped", e)
        } finally {
            executor.shutdownNow()
            try {
                tun?.close()
            } catch (_: IOException) {
            }
            closeQuietly(stopFd)
            // 停止要求以外で終わった (権限が無い・エラー) 場合はサービスごと止めて OFF に戻す
            if (!stoppedByRequest) mainHandler.post { if (worker === me) stopVpn(notify = true) }
        }
    }

    private fun buildInterface(): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(MTU)
            .addAddress(VPN_ADDR4, 24)
            .addDnsServer(VPN_DNS4)
            .addRoute(VPN_DNS4, 32)
            .addAddress(VPN_ADDR6, 64)
            .addDnsServer(VPN_DNS6)
            .addRoute(VPN_DNS6, 128)
            .setConfigureIntent(mainActivityIntent())
        // DNS サーバーを直接指定しているアプリ対策: 主な公開 DNS 宛ても VPN に通す。
        // 53 番の問い合わせは同じように判定して答え、それ以外 (DNS over HTTPS / TLS) は断って、端末の DNS に戻らせる
        if (Prefs.captureHardcodedDns(this)) {
            for (address in PublicDns.ADDRESSES) builder.addRoute(address, if (':' in address) 128 else 32)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        for (pkg in Prefs.excluded(this)) {
            try {
                builder.addDisallowedApplication(pkg)
            } catch (e: PackageManager.NameNotFoundException) {
                // アンインストール済みのアプリは無視
            }
        }
        return builder.establish()
    }

    private fun closeQuietly(fd: FileDescriptor) {
        if (!fd.valid()) return
        try {
            Os.close(fd)
        } catch (_: ErrnoException) {
        }
    }

    /**
     * 「動作中の表示」がオフなら、VPN の確立後に常駐通知を外す。
     *
     * startForegroundService() で起動した以上 startForeground() は必須なので、起動時にはいったん通知を出す。
     * VPN を確立した後は OS (ConnectivityService) が BIND_FOREGROUND_SERVICE でこのサービスに結び付いているので、
     * フォアグラウンドサービスをやめてもプロセスの優先度は下がらない (エミュレーターの Android 16 で確認)。
     * 通知チャンネルを IMPORTANCE_NONE / MIN にする方法は、Android 16 ではフォアグラウンドサービスの通知が
     * LOW に引き上げられて効かなかった。
     */
    private fun applyRunningNotificationSetting() {
        if (state != State.RUNNING) return
        if (!Prefs.isNotificationEnabled(this, NotificationKind.RUNNING)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun startForegroundWithNotification() {
        val notification = Notifications.running(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(Notifications.ID_RUNNING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifications.ID_RUNNING, notification)
        }
    }

    private fun mainActivityIntent(): PendingIntent =
        PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}
