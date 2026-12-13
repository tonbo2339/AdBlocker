package io.github.tonbo2339.adblocker.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ブロックしない Wi-Fi の判定: 鍵ありで見たことのある名前の、鍵なしの偽物ではブロックを止めない (セキュリティの見直し 2026-12-13)。 */
class WifiSecurityTest {

    private val list = setOf("Home", "Hotel")

    @Test
    fun nameOnTheListTurnsBlockingOff() {
        assertTrue(WifiSecurity.unblocked("Home", WifiSecurity.KEYED, list, keyedSeen = setOf("Home")))
        assertFalse(WifiSecurity.unblocked("Other", WifiSecurity.KEYED, list, keyedSeen = emptySet()))
        assertFalse(WifiSecurity.unblocked(null, WifiSecurity.UNKNOWN, list, keyedSeen = emptySet()))
    }

    @Test
    fun openTwinOfAKeyedNetworkKeepsBlocking() {
        assertFalse(WifiSecurity.unblocked("Home", WifiSecurity.OPEN, list, keyedSeen = setOf("Home")))
    }

    @Test
    fun openNetworksUsedOpenFromTheStartStillWork() {
        assertTrue(WifiSecurity.unblocked("Hotel", WifiSecurity.OPEN, list, keyedSeen = setOf("Home")))
    }

    @Test
    fun unknownSecurityFallsBackToTheName() {
        // Android 12 未満など、鍵の有無が分からないときは、これまでどおり名前だけで決める
        assertTrue(WifiSecurity.unblocked("Home", WifiSecurity.UNKNOWN, list, keyedSeen = setOf("Home")))
    }

    @Test
    fun securityTypesMapToKeyedOpenOrUnknown() {
        assertEquals(WifiSecurity.UNKNOWN, WifiSecurity.fromSecurityType(-1))
        assertEquals(WifiSecurity.OPEN, WifiSecurity.fromSecurityType(0)) // OPEN
        assertEquals(WifiSecurity.OPEN, WifiSecurity.fromSecurityType(6)) // OWE (Enhanced Open)
        assertEquals(WifiSecurity.KEYED, WifiSecurity.fromSecurityType(2)) // PSK
        assertEquals(WifiSecurity.KEYED, WifiSecurity.fromSecurityType(4)) // SAE
        assertEquals(WifiSecurity.KEYED, WifiSecurity.fromSecurityType(3)) // EAP
    }
}
