package io.github.tonbo2339.adblocker.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 転送の待ち行列: アプリごとに順番に取り出す・あふれたら、いちばん多く待っているアプリのものを捨てる。 */
class ForwardQueueTest {

    /** 名前の付いた、何もしない問い合わせ (取り出した順を比べるため)。 */
    private class Task(val name: String) : Runnable {
        override fun run() {}
        override fun toString() = name
    }

    private fun ForwardQueue.drain(): List<String> = generateSequence { poll() }.map { it.toString() }.toList()

    @Test
    fun takesOneFromEachAppInTurn() {
        val q = ForwardQueue(maxPending = 100)
        // アプリ 1 が先に 5 件送ったあとで、アプリ 2・3 が 1 件ずつ
        repeat(5) { q.offer(1, Task("a$it")) }
        q.offer(2, Task("b0"))
        q.offer(3, Task("c0"))
        // アプリ 2・3 は、アプリ 1 の 5 件を待たずに 2・3 番目に転送される
        assertEquals(listOf("a0", "b0", "c0", "a1", "a2", "a3", "a4"), q.drain())
        assertEquals(0, q.pending)
        assertNull(q.poll())
    }

    @Test
    fun floodPushesOutOnlyTheFloodingAppsQueries() {
        val q = ForwardQueue(maxPending = 10)
        val other = Task("other")
        q.offer(2, other)
        val flood = List(100) { Task("flood$it") }
        val dropped = flood.mapNotNull { q.offer(1, it) }
        assertEquals(91, dropped.size)
        assertEquals(10, q.pending)
        // 捨てたのは、送り続けたアプリの古いものだけ。ほかのアプリの問い合わせは残る
        assertSame(flood[0], dropped[0])
        assertEquals(listOf("other") + (91..99).map { "flood$it" }, q.drain())
    }

    @Test
    fun singleOwnerBehavesLikeAFifoThatDropsTheOldest() {
        // アプリが分からない (Android 9 以前・待ちが無いとき) ものは 1 つにまとめる: 前と同じく、古いものから捨てる
        val q = ForwardQueue(maxPending = 3)
        val dropped = (0 until 5).mapNotNull { q.offer(ForwardPool.ANY_OWNER, Task("t$it")) }
        assertEquals(listOf("t0", "t1"), dropped.map { it.toString() })
        assertEquals(listOf("t2", "t3", "t4"), q.drain())
    }
}
