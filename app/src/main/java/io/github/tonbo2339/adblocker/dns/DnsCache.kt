package io.github.tonbo2339.adblocker.dns

/**
 * 転送先の応答を TTL の間だけ覚えておく小さなキャッシュ。同じ問い合わせを転送せずにすぐ答える。
 *
 * ブロックの判定は覚えない (毎回ルールで判定してから引く) ので、ルールを変えてもすぐ効く。
 * 回線が変わったら clear() する (社内やルーターの中だけで使える名前の答えを、別の回線で返さないため)。
 * 時間は端末の時計ではなく単調に進む時計 (nanoTime) で測る (時計を合わせ直しても、答えを長く覚えすぎたりすぐ忘れたりしない)。
 */
class DnsCache(private val maxEntries: Int = 1000, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {

    companion object {
        /** TTL がこれより長くても、この秒数で忘れる (行き先が変わったときに古い答えを返し続けないため)。 */
        const val MAX_TTL_SECONDS = 3600L
    }

    private class Entry(val response: ByteArray, val storedAt: Long, val expiresAt: Long)

    // アクセス順の LinkedHashMap で、古いものから捨てる
    private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > maxEntries
    }

    /** 覚えている応答を、この問い合わせ向けに直して返す (無い・期限切れなら null)。 */
    /** key: Dns.cacheKey(query, q)。同じ問い合わせで get と put を続けて呼ぶときは、1 回作ったものを渡す。null ならキャッシュを使わない。 */
    fun get(query: ByteArray, q: Question, key: String? = Dns.cacheKey(query, q)): ByteArray? {
        if (key == null) return null
        val t = now()
        val entry = synchronized(entries) {
            val e = entries[key] ?: return null
            if (t >= e.expiresAt) {
                entries.remove(key)
                return null
            }
            e
        }
        return Dns.reuse(entry.response, query, q, (t - entry.storedAt) / 1000)
    }

    /** clear() のたびに増える (entries のロックの中で読み書きする)。 */
    private var clears = 0

    /**
     * 今の世代。転送を始める前に読んで put に渡す。転送している間に clear() されたら (回線が替わった)、
     * その答えは古い回線で引いたものなので覚えない。
     */
    val generation: Int get() = synchronized(entries) { clears }

    fun put(query: ByteArray, q: Question, response: ByteArray, key: String? = Dns.cacheKey(query, q), generation: Int = this.generation) {
        // ふつうでない問い合わせ (key が null) の答えと、切り詰められた (不完全な) 答えは覚えない
        if (key == null || Dns.isTruncated(response)) return
        val ttl = Dns.cacheTtl(response).coerceAtMost(MAX_TTL_SECONDS)
        if (ttl <= 0) return
        val t = now()
        synchronized(entries) {
            if (generation == clears) entries[key] = Entry(response, t, t + ttl * 1000)
        }
    }

    fun clear() {
        synchronized(entries) {
            clears++
            entries.clear()
        }
    }

    val size: Int get() = synchronized(entries) { entries.size }
}
