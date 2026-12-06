package io.github.tonbo2339.adblocker.block

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.tonbo2339.adblocker.BuildConfig
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.log.DebugLog
import java.io.File
import java.io.FileNotFoundException

/**
 * ブロック対象ドメインの集合。
 *
 * BlockListUpdater がダウンロードしたリスト (filesDir/blocklists/ 内の .txt) を使い、
 * StevenBlack のリストをオンにしていて、まだダウンロードできていなければ、同梱の assets/blocklist.txt を使う。
 * reload() は集合を丸ごと差し替えるので、VPN を止めずに反映される。
 *
 * 組み立てた集合は filesDir/blocklist.cache に保存し、元のファイルが変わっていなければ次の起動ではそれを読む
 * (数十万行の文字列を読み直してハッシュを計算するより、ずっと速い)。
 */
object BlockList {
    private const val ASSET = "blocklist.txt"
    private const val DIR = "blocklists"
    private const val CACHE = "blocklist.cache"
    private const val TAG = "BlockList"

    /** assets/blocklist.txt の中身と同じ取得元。 */
    const val BUNDLED_SOURCE_ID = "stevenblack"

    /**
     * どのリストに入っていても止めないドメイン。広告ブロックを見つけるとページ全体を隠して「広告を許可して」と出す
     * 仕組み (AdShield) の配信元で、止めるとサイトが読めなくなる (日刊スポーツで確認)。AdGuard DNS と HaGeZi も止めていない。
     */
    internal val ALWAYS_ALLOWED = listOf("html-load.com", "content-loader.com")

    private class Rules(val blocked: DomainSet, val allowed: DomainSet)

    @Volatile
    private var rules = Rules(DomainSet.EMPTY, DomainSet.EMPTY)

    @Volatile
    private var loaded = false

    val size: Int get() = rules.blocked.size

    /** ダウンロードしたリストの保存先。 */
    fun dir(context: Context): File = File(context.filesDir, DIR)

    /** ダウンロード済みのリストのファイル (名前順)。 */
    fun downloadedFiles(context: Context): List<File> =
        dir(context).listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().sortedBy { it.name }

    /**
     * 同梱リストを使うか。必ず、読んだ一覧 (files) だけで決める。別に exists() で調べると、その間に
     * ダウンロードしたファイルの名前が確定したとき、どちらも読まずに 0 件になる (初回起動時に実際に起きた)。
     */
    fun bundledInUse(context: Context, files: List<File>): Boolean =
        Prefs.isSourceEnabled(context, BlockListUpdater.BUILT_IN.first { it.id == BUNDLED_SOURCE_ID }) &&
            files.none { it.name == "$BUNDLED_SOURCE_ID.txt" }

    /** 同梱リストを開く。 */
    fun openBundled(context: Context): java.io.InputStream = context.assets.open(ASSET)

    /** まだ読み込んでいなければ読み込む (保存した集合が使えればそれを読む)。 */
    fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (!loaded) build(context, useCache = true)
        }
    }

    /** リストのファイルから組み立て直す (更新・取得元の選択を変えたとき)。 */
    @Synchronized
    fun reload(context: Context) = build(context, useCache = false)

    private fun build(context: Context, useCache: Boolean) {
        val started = SystemClock.elapsedRealtime()
        val dir = dir(context)
        val files = downloadedFiles(context)
        val useBundled = bundledInUse(context, files)
        // 元のファイルの名前・大きさ・更新日時と、同梱リスト (アプリの版で変わる) で、保存した集合が使えるか決める
        val key = buildString {
            append(BuildConfig.VERSION_CODE).append('|').append(useBundled).append('|').append(ALWAYS_ALLOWED.joinToString(","))
            for (f in files) append('|').append(f.name).append(':').append(f.length()).append(':').append(f.lastModified())
        }
        val cacheFile = File(context.filesDir, CACHE)
        val cached = if (useCache) BlockListCache.read(cacheFile, key) else null
        if (cached != null) {
            rules = Rules(cached.first, cached.second)
        } else {
            val blocked = DomainSet.Builder()
            val allowed = DomainSet.Builder()
            var allRead = true
            for (f in files) {
                if (readLinesIfPresent(f) { addNormalized(it, blocked, allowed) } == null) allRead = false
            }
            if (useBundled) openBundled(context).bufferedReader().useLines { addNormalized(it, blocked, allowed) }
            ALWAYS_ALLOWED.forEach { allowed.add(it) }
            rules = Rules(blocked.build(), allowed.build())
            // 読めなかったファイルがあれば、key (そのファイルがある前提で作った) と中身が合わないので保存しない
            if (allRead) BlockListCache.write(cacheFile, key, rules.blocked, rules.allowed)
        }
        loaded = true
        DebugLog.i(TAG, "${rules.blocked.size} domains (${if (cached != null) "cache" else "lists"}, ${SystemClock.elapsedRealtime() - started} ms)")
    }

    /** 正規化済みの行 (RuleParser.format の出力と同梱リスト) を読む。 */
    private fun addNormalized(lines: Sequence<String>, blocked: DomainSet.Builder, allowed: DomainSet.Builder) {
        for (raw in lines) {
            when (val rule = RuleParser.readNormalized(raw)) {
                null -> {}
                is Rule.Allow -> allowed.add(rule.domain)
                is Rule.Block -> blocked.add(rule.domain)
            }
        }
    }

    /**
     * リストのファイルを 1 行ずつ読む。ファイルが無ければ null。
     * 一覧を取ってから開くまでの間に、取得元をやめたファイルが消される (BlockListUpdater.removeUnused) ことがあるので、
     * 消えていたら「無い」扱いにする (例外で VPN が止まったり、アプリが落ちたりしないように)。
     */
    internal fun <T> readLinesIfPresent(file: File, block: (Sequence<String>) -> T): T? =
        try {
            file.bufferedReader().useLines(block)
        } catch (_: FileNotFoundException) {
            null
        }

    /**
     * 名前そのものか、その親ドメインがリストにあればブロック (ads.example.com → example.com も見る)。
     * ただし例外ルール (@@) に当たれば通す。
     */
    fun isBlocked(name: String): Boolean {
        val r = rules
        return r.blocked.matchesSelfOrParent(name) && !r.allowed.matchesSelfOrParent(name)
    }
}

/** 組み立て済みの DomainSet の保存と読み込み。壊れていたり key が違ったりすれば null (組み立て直す)。 */
internal object BlockListCache {
    private const val MAGIC = 0x41424c43 // "ABLC"
    private const val FORMAT = 1

    /** 読むときに一度に読む大きさ (バイト。8 の倍数)。 */
    private const val CHUNK = 64 * 1024

    fun read(file: File, key: String): Pair<DomainSet, DomainSet>? {
        if (!file.exists()) return null
        return try {
            // ファイル全体を 1 つの byte 配列に読まずに、少しずつ読む (起動のたびに 3MB 余りの配列を余分に作らない)
            java.io.DataInputStream(file.inputStream().buffered(CHUNK)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != FORMAT) return null
                val keySize = input.readInt()
                var left = file.length() - 12 - keySize
                if (keySize < 0 || left < 0) return null
                val keyBytes = ByteArray(keySize).also { input.readFully(it) }
                if (String(keyBytes, Charsets.UTF_8) != key) return null
                val b = longs(input, left)
                left -= 4 + 8L * b.size
                val a = longs(input, left)
                val blocked = DomainSet.fromSorted(b) ?: return null
                val allowed = DomainSet.fromSorted(a) ?: return null
                blocked to allowed
            }
        } catch (e: Exception) {
            // 途中で切れている (EOFException) など
            null
        }
    }

    fun write(file: File, key: String, blocked: DomainSet, allowed: DomainSet) {
        val keyBytes = key.toByteArray(Charsets.UTF_8)
        val b = blocked.toArray()
        val a = allowed.toArray()
        val buf = java.nio.ByteBuffer.allocate(4 * 5 + keyBytes.size + 8 * (b.size + a.size))
        buf.putInt(MAGIC).putInt(FORMAT).putInt(keyBytes.size).put(keyBytes)
        buf.putInt(b.size)
        buf.asLongBuffer().put(b)
        buf.position(buf.position() + 8 * b.size)
        buf.putInt(a.size)
        buf.asLongBuffer().put(a)
        // 書きかけのファイルを読まないよう、別名で書いてから置き換える
        val tmp = File(file.path + ".tmp")
        try {
            tmp.writeBytes(buf.array())
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (e: java.io.IOException) {
            Log.w("BlockList", "cache write failed", e)
            tmp.delete()
        }
    }

    /** 件数 (Int) と、その数の Long を読む。left はファイルの残りのバイト数 (件数が壊れていて、巨大な配列を作らないため)。 */
    private fun longs(input: java.io.DataInputStream, left: Long): LongArray {
        val n = input.readInt()
        if (n < 0 || 4 + 8L * n > left) throw java.io.IOException("bad length")
        val out = LongArray(n)
        val chunk = ByteArray(CHUNK)
        var done = 0
        while (done < n) {
            val count = minOf(n - done, CHUNK / 8)
            input.readFully(chunk, 0, count * 8)
            java.nio.ByteBuffer.wrap(chunk, 0, count * 8).asLongBuffer().get(out, done, count)
            done += count
        }
        return out
    }
}
