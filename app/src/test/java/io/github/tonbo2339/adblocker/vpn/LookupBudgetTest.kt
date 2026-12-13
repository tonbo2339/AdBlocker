package io.github.tonbo2339.adblocker.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** アプリを調べる回数の上限: 1 つの時間の中で決めた回数まで・次の時間で元に戻る。 */
class LookupBudgetTest {

    @Test
    fun allowsUpToTheLimitInOneWindow() {
        val budget = LookupBudget(maxPerWindow = 3, windowNanos = 100)
        val got = (0 until 5).map { budget.tryAcquire(1_000L + it) }
        assertEquals(listOf(true, true, true, false, false), got)
    }

    @Test
    fun resetsInTheNextWindow() {
        val budget = LookupBudget(maxPerWindow = 2, windowNanos = 100)
        budget.tryAcquire(0)
        budget.tryAcquire(1)
        assertEquals(false, budget.tryAcquire(50))
        assertTrue(budget.tryAcquire(100))
        assertTrue(budget.tryAcquire(150))
        assertEquals(false, budget.tryAcquire(199))
    }

    @Test
    fun aClockThatGoesBackStartsANewWindow() {
        val budget = LookupBudget(maxPerWindow = 1, windowNanos = 100)
        assertTrue(budget.tryAcquire(1_000))
        assertEquals(false, budget.tryAcquire(1_050))
        assertTrue(budget.tryAcquire(10))
    }
}
