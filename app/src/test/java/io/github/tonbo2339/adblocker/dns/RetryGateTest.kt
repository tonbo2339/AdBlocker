package io.github.tonbo2339.adblocker.dns

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 暗号化 DNS がつながらなかったあとの、試し直しの間隔と、同時に試すのは 1 件だけ、の決まり (RetryGate)。 */
class RetryGateTest {

    private var now = 1_000_000L
    private val gate = RetryGate(firstWaitMs = 30_000, maxWaitMs = 120_000, now = { now })

    @Test
    fun successPassesThroughAndKeepsTrying() {
        assertEquals("a", gate.attempt { "a" })
        assertEquals("b", gate.attempt { "b" })
    }

    @Test
    fun failureSkipsUntilWaitIsOver() {
        assertNull(gate.attempt<String> { null })
        var called = false
        now += 29_999
        assertNull(gate.attempt { called = true; "x" })
        assertEquals(false, called)
        now += 1
        assertEquals("x", gate.attempt { "x" })
    }

    @Test
    fun waitDoublesWhileProbesFailAndResetsOnSuccess() {
        gate.attempt<String> { null } // 30 秒
        now += 30_000
        gate.attempt<String> { null } // 60 秒
        now += 59_999
        assertNull(gate.attempt { "too early" })
        now += 1
        gate.attempt<String> { null } // 120 秒
        now += 120_000
        gate.attempt<String> { null } // 上限の 120 秒
        now += 120_000
        assertEquals("ok", gate.attempt { "ok" })
        // 成功したら最初の 30 秒に戻る
        gate.attempt<String> { null }
        now += 30_000
        assertEquals("again", gate.attempt { "again" })
    }

    @Test
    fun onlyOneProbeAtATimeAfterFailure() {
        gate.attempt<String> { null }
        now += 30_000
        val inProbe = CountDownLatch(1)
        val release = CountDownLatch(1)
        var probeResult: String? = null
        val probe = Thread {
            probeResult = gate.attempt {
                inProbe.countDown()
                release.await(5, TimeUnit.SECONDS)
                "probe"
            }
        }.apply { start() }
        assertTrue(inProbe.await(5, TimeUnit.SECONDS))
        // 試し直しの最中に来た問い合わせは、待たずに通常の DNS へ (block を呼ばない)
        var called = false
        assertNull(gate.attempt { called = true; "other" })
        assertEquals(false, called)
        release.countDown()
        probe.join(5_000)
        assertEquals("probe", probeResult)
        // 試し直しが成功したら、また誰でも試せる
        assertEquals("after", gate.attempt { "after" })
    }

    @Test
    fun concurrentFirstFailuresCountOnce() {
        // まだ失敗していないときは、同時に何件でも試す (8 本の転送のスレッドが同時につながらなかった場合)
        val started = CountDownLatch(3)
        val release = CountDownLatch(1)
        val threads = List(3) {
            Thread {
                gate.attempt<String> {
                    started.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    null
                }
            }.apply { start() }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        release.countDown()
        threads.forEach { it.join(5_000) }
        // 3 回ではなく 1 回の失敗として、30 秒後に試し直せる
        now += 30_000
        assertEquals("retry", gate.attempt { "retry" })
    }

    @Test
    fun exceptionInBlockReleasesTheProbe() {
        gate.attempt<String> { null }
        now += 30_000
        try {
            gate.attempt<String> { throw IllegalStateException("boom") }
        } catch (_: IllegalStateException) {
        }
        assertEquals("next", gate.attempt { "next" })
    }

    @Test
    fun noAnswerStreakTripsWhenNothingAnswers() {
        // 握手はできるのに何も答えない相手: 3 回続いたら、つながらない扱い
        val streak = NoAnswerStreak(limit = 3, now = { now })
        repeat(2) { assertEquals(false, streak.timedOut(streak.mark().also { now += 3000 })) }
        assertEquals(true, streak.timedOut(streak.mark().also { now += 3000 }))
        // 数え直す
        assertEquals(false, streak.timedOut(streak.mark().also { now += 3000 }))
    }

    @Test
    fun slowNamesDoNotTripWhileOtherQueriesAreAnswered() {
        // 1 つのアプリが答えの遅い名前を同時に 3 つ問い合わせても、待っている間にほかの答えが届いていれば数えない
        val streak = NoAnswerStreak(limit = 3, now = { now })
        val sent = List(3) { streak.mark().also { now += 1 } }
        now += 1000
        streak.answered() // ほかのアプリの問い合わせの答え
        now += 2000
        for (s in sent) assertEquals(false, streak.timedOut(s))
        // 答えのあとに送ったものは数える
        repeat(2) { assertEquals(false, streak.timedOut(streak.mark().also { now += 3000 })) }
        assertEquals(true, streak.timedOut(streak.mark().also { now += 3000 }))
    }
}
