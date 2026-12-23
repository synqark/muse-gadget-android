package jp.nuits.muse.rtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtpReorderBufferTest {
    private val buffer = RtpReorderBuffer()

    /** A complete one-packet access unit. */
    private fun packet(seq: Int, idr: Boolean = false) = RtpPacket(
        payloadType = 127,
        marker = true,
        seq = seq and 0xFFFF,
        timestamp = 0L,
        ssrc = 201L,
        payload = byteArrayOf(if (idr) 0x65 else 0x41, 0),
    )

    private fun push(seq: Int, nowMs: Long = 0L) = buffer.push(packet(seq), nowMs).map { it.seq }

    @Test
    fun orderedPacketsPassStraightThroughAcrossWraparound() {
        for (seq in 0xFFFE..0x10002) assertEquals(listOf(seq and 0xFFFF), push(seq))
    }

    @Test
    fun reorderedPacketsAreReleasedInOrderAcrossWraparound() {
        push(0xFFFE)
        assertTrue(push(0x10000).isEmpty())
        assertTrue(push(0x10001).isEmpty())
        assertEquals(listOf(0xFFFF, 0, 1), push(0xFFFF))
    }

    @Test
    fun fillingOneGapKeepsWaitingForTheNext() {
        push(0)
        push(2)
        push(4)
        assertEquals(listOf(1, 2), push(1))
        assertEquals(listOf(3, 4), push(3))
    }

    @Test
    fun lateAndDuplicatePacketsAreDropped() {
        push(10)
        push(12)
        assertTrue(push(12).isEmpty())
        assertTrue(push(10).isEmpty())
        assertTrue(push(9).isEmpty())
        assertEquals(listOf(11, 12), push(11))
    }

    @Test
    fun gapIsGivenUpOnceTheWindowIsFull() {
        push(0)
        for (seq in 2..32) assertTrue(push(seq).isEmpty())
        assertEquals((2..33).toList(), push(33))
        assertTrue(push(1).isEmpty())
        assertEquals(listOf(34), push(34))
    }

    @Test
    fun gapIsGivenUpAfterTheMaximumWait() {
        push(0, nowMs = 0)
        assertTrue(push(2, nowMs = 40).isEmpty())
        assertTrue(push(3, nowMs = 139).isEmpty())
        assertEquals(listOf(2, 3, 4), push(4, nowMs = 140))
    }

    @Test
    fun givingUpOneGapKeepsWaitingForANewerOne() {
        push(0, nowMs = 0)
        push(2, nowMs = 0)
        push(4, nowMs = 90)
        assertEquals(listOf(2), push(5, nowMs = 100))
        assertEquals(listOf(3, 4, 5), push(3, nowMs = 110))
    }

    @Test
    fun burstLossLongerThanTheWindowResynchronizes() {
        push(0)
        assertEquals(listOf(500), push(500))
        assertEquals(listOf(501), push(501))
    }

    @Test
    fun depacketizerSurvivesReorderingButStillSeesLoss() {
        val h264 = H264Depacketizer()
        fun units(seq: Int, idr: Boolean = false, nowMs: Long = 0L) =
            buffer.push(packet(seq, idr), nowMs).count { h264.push(it) != null }

        assertEquals(1, units(0, idr = true))
        assertEquals(0, units(2))
        assertEquals(2, units(1))
        assertFalse(h264.needsKeyframe)

        assertEquals(0, units(4))
        assertEquals(0, units(5, nowMs = 100))
        assertTrue(h264.needsKeyframe)
        assertEquals(1, units(6, idr = true, nowMs = 101))
        assertFalse(h264.needsKeyframe)
    }
}
