package com.example.blelab

// Walkie-talkie packet format (version 1), carried as Manufacturer Specific Data, ID 0xFFFF.
//
// A legacy advertisement leaves 27 bytes of manufacturer data. Layout:
//   byte 0      bits 7..1 = channel (0-127), bit 0 = end-of-transmission flag
//   byte 1      sequence number (0-255, wraps)
//   bytes 2..26 audio: 7 consecutive Codec 2 700C frames (7 x 28 bits = 196 bits), bit-packed,
//               padded with zero bits to 25 bytes
//
// One packet is 7 x 40 ms = 280 ms of speech. There is no sender ID, no redundancy and no
// encryption, on purpose: it behaves like a shared analogue radio channel.

internal object WalkieProtocol {
    const val MODE = "700C"
    const val HEADER_BYTES = 2
    const val AUDIO_BYTES = 25
    const val PACKET_BYTES = HEADER_BYTES + AUDIO_BYTES // 27
    const val MAX_CHANNEL = 127

    fun build(channel: Int, eot: Boolean, seq: Int, audio: ByteArray): ByteArray {
        val b = ByteArray(HEADER_BYTES + audio.size)
        b[0] = (((channel and 0x7F) shl 1) or (if (eot) 1 else 0)).toByte()
        b[1] = seq.toByte()
        System.arraycopy(audio, 0, b, HEADER_BYTES, audio.size)
        return b
    }

    fun channelOf(b0: Byte): Int = (b0.toInt() and 0xFE) shr 1

    fun isEot(b0: Byte): Boolean = (b0.toInt() and 1) != 0
}
