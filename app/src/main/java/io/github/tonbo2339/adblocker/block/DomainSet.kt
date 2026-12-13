package io.github.tonbo2339.adblocker.block

/**
 * ドメイン名の集合。64bit ハッシュのソート済み配列で持つので、文字列の HashSet よりずっと省メモリ
 * (24 万件で約 2MB、HashSet だと 25MB 前後)。
 * 別のドメインがハッシュ衝突で「含まれる」と誤判定される確率は 1 回の照合あたり 約 件数 / 2^64 で、実用上無視できる。
 */
class DomainSet private constructor(private val hashes: LongArray) {

    val size: Int get() = hashes.size

    operator fun contains(domain: String): Boolean =
        hashes.isNotEmpty() && hashes.binarySearch(hash(domain, 0, domain.length)) >= 0

    /**
     * name そのものか、その親ドメイン (ads.example.com なら example.com) のどれかを含むか。
     * ラベルが 1 つだけの名前 (com などの TLD) は比べない。リストにはラベル 2 つ以上の名前しか入らない (RuleParser.isDomain) ので、
     * 当たるのはハッシュが偶然 (または細工されて) 同じになった行だけで、そうなると TLD 全体をブロック・許可してしまうため。
     */
    fun matchesSelfOrParent(name: String): Boolean {
        if (hashes.isEmpty()) return false
        val end = if (name.endsWith('.')) name.length - 1 else name.length
        var from = 0
        while (true) {
            val dot = name.indexOf('.', from)
            if (dot < 0 || dot >= end) return false // ここから先はラベル 1 つ
            if (hashes.binarySearch(hash(name, from, end)) >= 0) return true
            from = dot + 1
        }
    }

    class Builder {
        private var hashes = LongArray(1024)
        private var count = 0

        fun add(domain: String) {
            if (count == hashes.size) hashes = hashes.copyOf(count * 2)
            hashes[count++] = hash(domain, 0, domain.length)
        }

        /** 組み立てる。このあと、この Builder は使わない (配列をその場で並べ替えるため)。 */
        fun build(): DomainSet {
            // コピーせずにその場で並べ替え、重複を詰める (数十万件で数 MB の配列を、余分に 1 つ作らない)
            hashes.sort(0, count)
            var n = 0
            for (i in 0 until count) {
                val h = hashes[i]
                if (n == 0 || hashes[n - 1] != h) hashes[n++] = h
            }
            return DomainSet(hashes.copyOf(n))
        }
    }

    /** 保存用の中身 (ソート済みのハッシュ)。fromSorted() で戻せる。 */
    fun toArray(): LongArray = hashes.copyOf()

    companion object {
        val EMPTY = DomainSet(LongArray(0))

        /** toArray() で取り出した中身から作る。ソート済みで重複が無いこと (壊れていれば null)。 */
        fun fromSorted(hashes: LongArray): DomainSet? {
            for (i in 1 until hashes.size) if (hashes[i - 1] >= hashes[i]) return null
            return DomainSet(hashes)
        }

        /** FNV-1a (64bit)。部分文字列を作らずに親ドメインのハッシュを計算できるよう範囲を受け取る。 */
        private fun hash(s: String, from: Int, end: Int): Long {
            var h = -3750763034362895579L // 0xcbf29ce484222325
            for (i in from until end) {
                h = h xor s[i].code.toLong()
                h *= 1099511628211L // 0x100000001b3
            }
            return h
        }
    }
}
