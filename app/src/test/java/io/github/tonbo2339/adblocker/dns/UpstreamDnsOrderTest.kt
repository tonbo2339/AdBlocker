package io.github.tonbo2339.adblocker.dns

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

/** 転送先を試す順 (UpstreamDns.order)。先頭の数台だけに送るので、順が悪いと使っている回線の DNS を試さない。 */
class UpstreamDnsOrderTest {

    private fun ip(s: String): InetAddress = InetAddress.getByName(s)
    private fun ips(vararg s: String) = s.map(::ip)

    private val public = ips("1.1.1.1", "8.8.8.8")

    @Test
    fun oneNetworkKeepsItsOrderBeforePublicDns() {
        val wifi = ips("192.168.1.1", "192.168.1.2")
        assertEquals(wifi + public, UpstreamDns.order(listOf(wifi), null))
    }

    @Test
    fun firstServerOfEveryNetworkComesBeforeAnySecondServer() {
        val cell = ips("10.0.0.1", "10.0.0.2")
        val wifi = ips("192.168.1.1")
        // 転送は先頭 2 台 + 最後の 1 台に送るので、Wi-Fi のルーターが先頭 2 台に入っていること
        assertEquals(ips("10.0.0.1", "192.168.1.1", "10.0.0.2") + public, UpstreamDns.order(listOf(cell, wifi), null))
    }

    @Test
    fun lastWorkingComesFirstWhenStillCandidate() {
        val wifi = ips("192.168.1.1", "192.168.1.2")
        assertEquals(
            ips("192.168.1.2", "192.168.1.1") + public,
            UpstreamDns.order(listOf(wifi), ip("192.168.1.2")),
        )
        // 今の候補に無いサーバー (前の回線のもの) は使わない
        assertEquals(wifi + public, UpstreamDns.order(listOf(wifi), ip("10.9.9.9")))
    }

    @Test
    fun publicDnsThatAnsweredFirstStaysBehindNetworkDns() {
        // ルーターの答えが遅れて公開 DNS が先に答えても、ルーターを先に試し続ける (ルーターだけで引ける名前のため)
        val wifi = ips("192.168.1.1")
        assertEquals(wifi + public, UpstreamDns.order(listOf(wifi), ip("1.1.1.1")))
        assertEquals(public, UpstreamDns.order(emptyList(), ip("8.8.8.8")))
        // 回線の DNS に公開 DNS が設定されているなら、それは回線の DNS として前に出してよい
        val custom = ips("192.168.1.1", "8.8.8.8")
        assertEquals(ips("8.8.8.8", "192.168.1.1", "1.1.1.1"), UpstreamDns.order(listOf(custom), ip("8.8.8.8")))
    }

    @Test
    fun duplicatesAndPublicDnsOfTheNetworkAppearOnce() {
        val a = ips("1.1.1.1", "192.168.1.1")
        val b = ips("192.168.1.1")
        assertEquals(ips("1.1.1.1", "192.168.1.1", "8.8.8.8"), UpstreamDns.order(listOf(a, b), null))
    }

    @Test
    fun noNetworkUsesPublicDns() {
        assertEquals(public, UpstreamDns.order(emptyList(), null))
    }
}
