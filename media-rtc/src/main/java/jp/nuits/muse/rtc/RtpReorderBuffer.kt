package jp.nuits.muse.rtc

/**
 * Puts one RTP stream back in sequence order ahead of its depacketizer.
 *
 * Packets that arrive early are held until the gap before them fills. A gap is given up on once a held packet
 * is [WINDOW] ahead or has waited [MAX_WAIT_MS], and the packets after it are released, so the depacketizer
 * sees the loss as usual. Late and duplicate packets are dropped. Time is only checked when a packet arrives.
 * Not thread-safe.
 */
internal class RtpReorderBuffer {
    companion object {
        const val WINDOW = 32
        const val MAX_WAIT_MS = 100L
    }

    private class Held(val packet: RtpPacket, val arrivedMs: Long)

    private val held = HashMap<Int, Held>()
    private var nextSeq: Int? = null

    /** Returns the packets now ready, in sequence order. [nowMs] must come from a monotonic clock. */
    fun push(packet: RtpPacket, nowMs: Long): List<RtpPacket> {
        val expected = nextSeq ?: packet.seq
        if (distance(expected, packet.seq) >= 0x8000) return emptyList()
        nextSeq = expected
        if (packet.seq == expected && held.isEmpty()) {
            nextSeq = following(expected)
            return listOf(packet)
        }

        held.putIfAbsent(packet.seq, Held(packet, nowMs))
        val ready = ArrayList<RtpPacket>()
        var next = release(expected, ready)
        while (held.isNotEmpty() && isGapLost(next, nowMs)) {
            next = release(held.keys.minBy { distance(next, it) }, ready)
        }
        nextSeq = next
        return ready
    }

    /** Moves the consecutive packets starting at [from] to [ready] and returns the first missing number. */
    private fun release(from: Int, ready: MutableList<RtpPacket>): Int {
        var seq = from
        while (true) {
            ready.add((held.remove(seq) ?: return seq).packet)
            seq = following(seq)
        }
    }

    private fun isGapLost(next: Int, nowMs: Long): Boolean =
        held.any { (seq, h) -> distance(next, seq) >= WINDOW || nowMs - h.arrivedMs >= MAX_WAIT_MS }

    private fun following(seq: Int): Int = (seq + 1) and 0xFFFF

    private fun distance(from: Int, to: Int): Int = (to - from) and 0xFFFF
}
