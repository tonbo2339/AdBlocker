package io.github.tonbo2339.adblocker.vpn

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 転送のスレッドと、その待ち行列。待ち行列は問い合わせたアプリ (uid) ごとに分け、アプリの順番に 1 件ずつ実行する ([ForwardQueue])。
 * 1 つのアプリが、答えの返らない名前を大量に問い合わせても、ほかのアプリの問い合わせが、その後ろで待たされたり押し出されたりしない。
 */
internal class ForwardPool(private val threads: Int, keepAliveSeconds: Long, maxPending: Int) {

    companion object {
        /** 問い合わせたアプリを調べていない (待ちが無いとき)・分からない (Android 9 以前など) ときの owner。 */
        const val ANY_OWNER = QueryOwners.UNKNOWN_UID
    }

    private val queue = ForwardQueue(maxPending)

    // 実行するのは「待ち行列から次の 1 件を取り出す」役 (queue の件数と同じ数だけ入るので、ここに上限は要らない)
    private val executor = ThreadPoolExecutor(threads, threads, keepAliveSeconds, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
        // 問い合わせが無い間 (画面を消している間など) は、転送のスレッドを残さない
        allowCoreThreadTimeOut(true)
    }

    /**
     * 足した問い合わせが待たされるか (空いているスレッドが無い・待っているものがある)。このときだけ、問い合わせたアプリを調べて分ける
     * (調べるのは binder の呼び出しなので、待ちの無いふだんは tun の読み取りスレッドで呼ばない)。
     */
    val busy: Boolean get() = queue.pending > 0 || executor.activeCount >= threads

    fun execute(owner: Int, task: Runnable) {
        // 上限を超えて 1 件捨てたときは、待っている件数が変わらないので、取り出す役は足さない
        if (queue.offer(owner, task) != null) return
        executor.execute { queue.poll()?.run() }
    }

    fun shutdownNow() {
        executor.shutdownNow()
    }
}

/**
 * 一定の時間 (window) の中で、何回まで許すか。tun の読み取りスレッドで、問い合わせたアプリを調べる (binder の呼び出し) 回数を抑える。
 * 待たされる問い合わせが大量に来ても、読み取りが binder の呼び出しで遅くならない (超えた分はアプリを調べず ANY_OWNER の列に入れる)。
 * tun の読み取りスレッドだけで使う (同期しない)。
 */
internal class LookupBudget(private val maxPerWindow: Int, private val windowNanos: Long) {
    private var windowStart = Long.MIN_VALUE
    private var used = 0

    fun tryAcquire(nowNanos: Long): Boolean {
        if (windowStart == Long.MIN_VALUE || nowNanos - windowStart >= windowNanos || nowNanos < windowStart) {
            windowStart = nowNanos
            used = 0
        }
        if (used >= maxPerWindow) return false
        used++
        return true
    }
}

/**
 * アプリ (owner) ごとの待ち行列。取り出すときは、アプリの順番に 1 件ずつ (ラウンドロビン)。
 * 合わせて maxPending 件を超えたら、いちばん多く待っているアプリの、いちばん古いものを捨てる
 * (たくさん送っているアプリが自分の問い合わせを押し出すだけで、ほかのアプリのものは捨てない。アプリ側は答えが無ければ再送する)。
 */
internal class ForwardQueue(private val maxPending: Int) {
    /** 待っているものがあるアプリだけを、次に取り出す順に持つ。 */
    private val queues = LinkedHashMap<Int, ArrayDeque<Runnable>>()
    private var size = 0

    val pending: Int @Synchronized get() = size

    /** 足す。上限を超えて捨てたものがあれば、それを返す。 */
    @Synchronized
    fun offer(owner: Int, task: Runnable): Runnable? {
        queues.getOrPut(owner) { ArrayDeque() }.addLast(task)
        if (++size <= maxPending) return null
        val largest = queues.entries.maxBy { it.value.size }
        val dropped = largest.value.removeFirst()
        if (largest.value.isEmpty()) queues.remove(largest.key)
        size--
        return dropped
    }

    /** 次のアプリの、いちばん古いもの (無ければ null)。取り出したアプリは、順番の最後に回す。 */
    @Synchronized
    fun poll(): Runnable? {
        val first = queues.entries.firstOrNull() ?: return null
        val owner = first.key
        val list = first.value
        val task = list.removeFirst()
        queues.remove(owner)
        if (list.isNotEmpty()) queues[owner] = list
        size--
        return task
    }
}
