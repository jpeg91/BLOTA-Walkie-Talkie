package io.github.jpeg91.blota

// BLOTA draft 1 packet format (BLuetooth On The Air), carried as Manufacturer Specific Data, ID 0xFFFF.
//
// A legacy advertisement leaves 27 bytes of manufacturer data. Layout:
//   byte 0      bits 7..3 = channel (0-31)
//               bits 2..1 = audio mode (index into MODES below)
//               bit 0     = end-of-transmission flag
//   byte 1      sequence number (0-255, wraps)
//   bytes 2..26 audio: as many whole Codec 2 frames as fit in 200 bits, bit-packed and padded
//               with zero bits to 25 bytes
//
// Better modes need more bits per second, and a packet cannot grow, so they carry less speech per
// packet and so need more packets per second:
//   700C  7 frames x 40 ms = 280 ms per packet
//   1200  4 frames x 40 ms = 160 ms per packet
//   1600  3 frames x 40 ms = 120 ms per packet
//   2400  4 frames x 20 ms =  80 ms per packet (experimental)
//
// The mode is in every packet, so a listener follows the sender automatically. There is no sender
// ID, no redundancy and no encryption, on purpose: it behaves like a shared analogue radio channel.

internal object WalkieProtocol {
    /** Codec 2 mode names; the position in this list is what goes in the header. */
    val MODES = listOf("700C", "1200", "1600", "2400")
    val MODE_LABELS = listOf(
        "700C - lowest quality, most reliable (280 ms packets)",
        "1200 - better (160 ms packets)",
        "1600 - better still (120 ms packets)",
        "2400 - experimental (80 ms packets)"
    )

    const val HEADER_BYTES = 2
    const val AUDIO_BYTES = 25
    const val PACKET_BYTES = HEADER_BYTES + AUDIO_BYTES // 27
    const val MAX_CHANNEL = 31

    fun build(channel: Int, mode: Int, eot: Boolean, seq: Int, audio: ByteArray): ByteArray {
        val b = ByteArray(PACKET_BYTES) // always full size; unused audio bytes stay zero
        b[0] = (((channel and 0x1F) shl 3) or ((mode and 0x03) shl 1) or (if (eot) 1 else 0)).toByte()
        b[1] = seq.toByte()
        System.arraycopy(audio, 0, b, HEADER_BYTES, minOf(audio.size, AUDIO_BYTES))
        return b
    }

    fun channelOf(b0: Byte): Int = (b0.toInt() and 0xF8) shr 3

    fun modeOf(b0: Byte): Int = (b0.toInt() and 0x06) shr 1

    fun isEot(b0: Byte): Boolean = (b0.toInt() and 1) != 0
}
