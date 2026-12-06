package io.github.tonbo2339.adblocker.dns

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 暗号化 DNS の 2 つの方式の使い分け (EncryptedDnsResolver.choose)。 */
class EncryptedDnsResolverTest {

    private val answer = byteArrayOf(1, 2, 3)

    @Test
    fun answerFromTheChosenModeIsUsedWithoutTryingTheOther() {
        var triedOther = false
        val result = EncryptedDnsResolver.choose(EncryptedReply.Answer(answer)) { triedOther = true; EncryptedReply.Unavailable }
        assertArrayEquals(answer, result)
        assertFalse(triedOther)
    }

    @Test
    fun slowAnswerDoesNotTryTheOtherMode() {
        // つながったのに答えが遅いだけなら、もう一方の方式でも待つだけなので、すぐ通常の DNS に回す
        var triedOther = false
        assertNull(EncryptedDnsResolver.choose(EncryptedReply.NoAnswer) { triedOther = true; EncryptedReply.Answer(answer) })
        assertFalse(triedOther)
    }

    @Test
    fun unreachableModeFallsBackToTheOtherMode() {
        assertArrayEquals(answer, EncryptedDnsResolver.choose(EncryptedReply.Unavailable) { EncryptedReply.Answer(answer) })
        assertNull(EncryptedDnsResolver.choose(EncryptedReply.Unavailable) { EncryptedReply.NoAnswer })
        assertNull(EncryptedDnsResolver.choose(EncryptedReply.Unavailable) { EncryptedReply.Unavailable })
    }
}
