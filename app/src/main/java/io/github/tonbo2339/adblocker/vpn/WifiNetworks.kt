package io.github.tonbo2339.adblocker.vpn

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.log.DebugLog
import io.github.tonbo2339.adblocker.surface.StatusSurfaces
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 広告ブロックをしない Wi-Fi (自宅の Wi-Fi で別の広告ブロックを使っている、社内の Wi-Fi で困る、など)。
 * つながっている Wi-Fi の名前 (SSID) が一覧にあれば、一時停止と同じく VPN は動かしたまますべて通す。
 *
 * Wi-Fi の名前を読むには、Android の仕様で位置情報の許可が要る (画面を閉じている間も読むには「常に許可」)。
 * 位置そのものは使わない。
 */
object WifiNetworks {
    private const val TAG = "WifiNetworks"

    @Volatile
    private var ssids: Set<String> = emptySet()

    /**
     * 一覧の名前のうち、鍵 (パスワード) ありでつながったことがあるもの。この名前で鍵なしの Wi-Fi が出てきたら、
     * 同じ名前の偽のアクセスポイントかもしれないので、ブロックを止めない (セキュリティの見直し 2026-12-13)。
     * 初めから鍵なしで使っている名前 (ホテルなど) は、これまでどおり止める。端末ごとの状態 (バックアップしない)
     */
    @Volatile
    private var keyedSeen: Set<String> = emptySet()

    /** VPN サービスが見ている、今つながっている Wi-Fi の名前 (VPN が止まっているとき・読めないときは null)。 */
    @Volatile
    private var current: String? = null

    /** 今つながっている Wi-Fi の鍵の有無 (Android 12 未満・読めないときは UNKNOWN)。 */
    @Volatile
    private var currentSecurity: WifiSecurity = WifiSecurity.UNKNOWN

    private val handler = Handler(Looper.getMainLooper())

    /** 一覧やつながっている Wi-Fi が変わって、素通しにするかが変わったときに (メインスレッドで) 呼ばれる。 */
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) = listeners.add(listener)

    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    /** プロセスの開始時に呼ぶ。 */
    fun load(context: Context) {
        ssids = Prefs.unblockedWifi(context)
        keyedSeen = Prefs.unblockedWifiKeyed(context) intersect ssids
    }

    val list: Set<String> get() = ssids

    /** 今の Wi-Fi では広告をブロックしないか。 */
    fun isUnblocked(): Boolean = WifiSecurity.unblocked(current, currentSecurity, ssids, keyedSeen)

    /** VPN サービスが今の Wi-Fi の名前を読めているか (Wi-Fi でないとき・名前が伏せられているときは false)。 */
    fun knowsCurrent(): Boolean = current != null

    fun add(context: Context, ssid: String) = replace(context, ssids + ssid)

    fun remove(context: Context, ssid: String) = replace(context, ssids - ssid)

    fun replace(context: Context, value: Set<String>) {
        val before = isUnblocked()
        ssids = value
        Prefs.setUnblockedWifi(context, value)
        // 一覧から外した名前は、鍵ありで見た記録も消す (登録し直したら、最初から数える)
        if (!value.containsAll(keyedSeen)) {
            keyedSeen = keyedSeen intersect value
            Prefs.setUnblockedWifiKeyed(context, keyedSeen)
        }
        if (isUnblocked() != before) changed(context.applicationContext)
    }

    /** VPN サービスの SsidMonitor から呼ぶ。security = 鍵の有無 (分からなければ UNKNOWN)。 */
    fun setCurrent(context: Context, ssid: String?, security: WifiSecurity = WifiSecurity.UNKNOWN) {
        val before = isUnblocked()
        current = ssid
        currentSecurity = if (ssid == null) WifiSecurity.UNKNOWN else security
        // 一覧の名前に鍵ありでつながったら覚えておく (あとで同じ名前の鍵なしが出てきても、ブロックを止めない)
        if (ssid != null && security == WifiSecurity.KEYED && ssid in ssids && ssid !in keyedSeen) {
            keyedSeen = keyedSeen + ssid
            Prefs.setUnblockedWifiKeyed(context, keyedSeen)
        }
        if (isUnblocked() != before) handler.post { changed(context.applicationContext) }
    }

    private fun changed(context: Context) {
        DebugLog.i(TAG, if (isUnblocked()) "on an unblocked Wi-Fi: blocking off" else "blocking on")
        StatusSurfaces.refresh(context)
        for (l in listeners) l()
    }

    /** Wi-Fi の名前を読む許可。画面を閉じている間も読むには、Android 10 以上は「常に許可」も要る。 */
    enum class Permission { NONE, WHILE_IN_USE, ALWAYS }

    fun permission(context: Context): Permission {
        fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return when {
            !granted(Manifest.permission.ACCESS_FINE_LOCATION) -> Permission.NONE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> Permission.WHILE_IN_USE
            else -> Permission.ALWAYS
        }
    }

    /** 端末の位置情報がオンか (オフだと許可があっても Wi-Fi の名前を読めない)。 */
    fun locationEnabled(context: Context): Boolean {
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled else true
    }
}

/** Wi-Fi の鍵 (パスワード) の有無。 */
enum class WifiSecurity {
    /** 鍵あり (WPA2・WPA3・企業向けなど。同じ名前の偽物には、鍵を知らなければ自動でつながらない) */
    KEYED,

    /** 鍵なし (オープン・Enhanced Open。同じ名前の偽物にも自動でつながりうる) */
    OPEN,

    /** 分からない (Android 12 未満・読めない) */
    UNKNOWN;

    companion object {
        /**
         * 今の Wi-Fi で広告をブロックしないか。名前が一覧にあればブロックしない。ただし、鍵ありで見たことのある名前
         * (keyedSeen) なのに今は鍵なしなら、ブロックを続ける。鍵の有無が分からない (Android 12 未満など) ときは、名前だけで決める。
         * (WifiNetworks はメインスレッドの Handler を持つので、JVM のテストで呼べるよう、判定はここに置く)
         */
        fun unblocked(current: String?, security: WifiSecurity, ssids: Set<String>, keyedSeen: Set<String>): Boolean =
            current != null && current in ssids && !(security == OPEN && current in keyedSeen)

        /** WifiInfo.getCurrentSecurityType() の値 → 鍵の有無。 */
        fun fromSecurityType(type: Int): WifiSecurity = when (type) {
            SECURITY_TYPE_UNKNOWN -> UNKNOWN
            SECURITY_TYPE_OPEN, SECURITY_TYPE_OWE -> OPEN
            else -> KEYED
        }

        // WifiInfo の定数と同じ値 (Android 12 からの定数なので、ここで決める)
        private const val SECURITY_TYPE_UNKNOWN = -1
        private const val SECURITY_TYPE_OPEN = 0
        private const val SECURITY_TYPE_OWE = 6
    }
}

/**
 * つながっている Wi-Fi の名前を見張る。onChange は名前か鍵の有無が変わったときに別のスレッドから呼ばれる
 * (読めないとき・Wi-Fi でないときは null。鍵の有無は Android 12 から。それより前は UNKNOWN)。
 * logHidden なら、名前が伏せられたことをデバッグログに残す (VPN サービス用)。
 */
class SsidMonitor(context: Context, private val logHidden: Boolean = false, private val onChange: (String?, WifiSecurity) -> Unit) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val ssids = ConcurrentHashMap<Network, String>()
    private val securities = ConcurrentHashMap<Network, WifiSecurity>()

    @Volatile
    private var lastSecurity: WifiSecurity = WifiSecurity.UNKNOWN

    /** 見張っているか。stop() のあとに届いた通知 (登録の解除と行き違ったもの) は無視する。 */
    @Volatile
    private var registered = false

    @Volatile
    private var last: String? = null

    /** Wi-Fi につながっているのに名前が伏せられているか (デバッグログに変わったときだけ書く)。 */
    @Volatile
    private var hidden = false

    /** Android 12 以上は、位置情報を含めるよう求めないと Wi-Fi の名前が伏せられる。 */
    private val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val info = caps.transportInfo as? WifiInfo
                update(network, info?.ssid, info?.let { WifiSecurity.fromSecurityType(it.currentSecurityType) } ?: WifiSecurity.UNKNOWN)
            }

            override fun onLost(network: Network) = update(network, null, WifiSecurity.UNKNOWN)
        }
    } else {
        object : ConnectivityManager.NetworkCallback() {
            @Suppress("DEPRECATION")
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                update(network, wifi?.connectionInfo?.ssid, WifiSecurity.UNKNOWN)

            override fun onLost(network: Network) = update(network, null, WifiSecurity.UNKNOWN)
        }
    }

    val ssid: String? get() = ssids.values.firstOrNull()

    private fun update(network: Network, raw: String?, security: WifiSecurity) {
        if (!registered) return
        val name = clean(raw)
        val nowHidden = raw != null && name == null
        if (nowHidden != hidden) {
            hidden = nowHidden
            if (nowHidden && logHidden) DebugLog.w("SsidMonitor", "Wi-Fi name is hidden (location permission missing or location off)")
        }
        if (name != null) {
            ssids[network] = name
            securities[network] = security
        } else {
            ssids.remove(network)
            securities.remove(network)
        }
        val now = ssid
        // 名前の取れているネットワーク (ssid と同じもの) の鍵の有無
        val nowSecurity = ssids.entries.firstOrNull()?.let { securities[it.key] } ?: WifiSecurity.UNKNOWN
        if (now != last || nowSecurity != lastSecurity) {
            last = now
            lastSecurity = nowSecurity
            onChange(now, nowSecurity)
        }
    }

    fun start() {
        if (registered) return
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        // 登録の直後に別のスレッドで通知が来るので、先に true にしておく (後にすると最初の通知を捨ててしまう)
        registered = true
        try {
            connectivity.registerNetworkCallback(request, callback)
        } catch (e: RuntimeException) {
            registered = false
            DebugLog.w("SsidMonitor", "registerNetworkCallback failed", e)
        }
    }

    fun stop() {
        if (!registered) return
        registered = false
        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (_: IllegalArgumentException) {
        }
        ssids.clear()
        securities.clear()
        last = null
        lastSecurity = WifiSecurity.UNKNOWN
        hidden = false
    }

    companion object {
        /** "MyWifi" (引用符付き) → MyWifi。読めないとき ("<unknown ssid>") は null。 */
        fun clean(raw: String?): String? {
            if (raw == null || raw == WifiManager.UNKNOWN_SSID) return null
            val name = if (raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"')) raw.substring(1, raw.length - 1) else raw
            return name.ifEmpty { null }
        }
    }
}
