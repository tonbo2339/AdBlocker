package io.github.tonbo2339.adblocker.dns

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * つながらなかった転送先を、いつ・誰がもう一度試すかを決める (通信はしない。テストしやすいよう分けてある)。
 *
 * 失敗したら、しばらくは試さない (呼び出し側は通常の DNS を使う)。待つ時間は、続けて失敗するたびに倍にする (上限あり)。
 * 待ち終わったあとに試すのは 1 件の問い合わせだけで、その間に届いた問い合わせは試さずに通常の DNS へ回す
 * (ポートを黙って捨てる回線では、1 回の試行が接続のタイムアウトまでかかり、全部の転送のスレッドが待たされるため)。
 */
internal class RetryGate(
    private val firstWaitMs: Long,
    private val maxWaitMs: Long,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** 続けて失敗した回数 (成功したら 0)。 */
    private var failures = 0

    /** この時刻までは試さない。 */
    @Volatile
    private var failedUntil = 0L

    /** 失敗のあとの試行が進行中か。 */
    private val probing = AtomicBoolean(false)

    /**
     * 試してよければ block を呼び、その結果を返す。block が null を返したら失敗として数える。
     * 待っている間や、ほかの問い合わせが試している間は、block を呼ばずに null。
     */
    fun <T : Any> attempt(block: () -> T?): T? {
        if (now() < failedUntil) return null
        // 前回が失敗なら、これは試し直し。同時に試すのは 1 件だけ
        val probe = synchronized(this) { failures > 0 }
        if (probe && !probing.compareAndSet(false, true)) return null
        try {
            val result = block()
            synchronized(this) {
                if (result != null) {
                    failures = 0
                } else if (now() >= failedUntil) {
                    // 同時に試していた問い合わせが続けて失敗しても、1 回と数える (待つ時間が一気に延びないように)
                    failedUntil = now() + waitMs(failures)
                    failures++
                }
            }
            return result
        } finally {
            if (probe) probing.set(false)
        }
    }

    private fun waitMs(previousFailures: Int): Long =
        if (previousFailures >= 20) maxWaitMs else minOf(firstWaitMs shl previousFailures, maxWaitMs)
}

/**
 * 答えの無い (タイムアウトした) 問い合わせが limit 回続いたら、つながらないのと同じに扱う、を決める (テストしやすいよう分けてある)。
 * 数えるのは、待っている間にほかの問い合わせの答えが 1 つも届かなかったものだけ。届いていれば相手は答えていて、遅いのはその名前だけ
 * (1 つのアプリが、答えの遅い名前を続けて問い合わせるだけで、全部のアプリの暗号化 DNS を通常の DNS に戻せないように)。
 * 握手はできるのに答えを返さない相手では、答えが 1 つも届かないので、今までどおり limit 回で止まる。
 */
internal class NoAnswerStreak(private val limit: Int, private val now: () -> Long = System::nanoTime) {

    /** 最後に答えが届いた時刻 (now() の値)。 */
    @Volatile
    private var lastAnswerAt = now()

    /** 続けて数えた数 (答えが届いたら 0)。 */
    private val inARow = AtomicInteger()

    /** 問い合わせを送る時刻。timedOut に渡す。 */
    fun mark(): Long = now()

    fun answered() {
        lastAnswerAt = now()
        inARow.set(0)
    }

    /** sentAt (mark() の値) に送った問い合わせがタイムアウトした。つながらない扱いにするなら true (数え直す)。 */
    fun timedOut(sentAt: Long): Boolean {
        if (lastAnswerAt - sentAt > 0) return false // 待っている間に、ほかの答えが届いた
        if (inARow.incrementAndGet() < limit) return false
        inARow.set(0)
        return true
    }
}
