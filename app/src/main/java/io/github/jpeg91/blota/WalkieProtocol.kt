package io.github.jpeg91.blota

// The walkie-talkie's voice format, an application of BLOTA (see Blota.kt for the packet layer).
//
// Voice uses application types 16..19, one per Codec 2 mode, so the type tells the receiver which
// decoder to use. The 24-byte payload holds as many whole Codec 2 frames as fit in 192 bits,
// bit-packed and padded with zero bits to 24 bytes:
//   700C  6 frames x 40 ms = 240 ms per packet (28 bits per frame, 168 bits used)
//   1200  4 frames x 40 ms = 160 ms per packet (48 bits per frame, 192 bits used)
//   1600  3 frames x 40 ms = 120 ms per packet (64 bits per frame, 192 bits used)
//   2400  4 frames x 20 ms =  80 ms per packet (48 bits per frame, 192 bits used, experimental)
//
// Better modes need more bits per second and a packet cannot grow, so they carry less speech per
// packet and need more packets per second. The end flag marks the last packet of a transmission,
// and the talker tag (a random number chosen when a transmission starts) lets a receiver follow
// one talker and ignore anyone else who talks at the same time. There is no redundancy and no
// encryption, on purpose: it behaves like a shared analogue radio channel.

internal object WalkieProtocol {
    /** Codec 2 mode names; the position in this list is the mode index. */
    val MODES = listOf("700C", "1200", "1600", "2400")
    val MODE_LABELS = listOf(
        "700C - lowest quality, most reliable (240 ms packets)",
        "1200 - better (160 ms packets)",
        "1600 - better still (120 ms packets)",
        "2400 - experimental (80 ms packets)"
    )

    /** Voice types are 16..19 (700C, 1200, 1600, 2400). */
    const val TYPE_FIRST = Blota.TYPE_AUDIO_FIRST
    const val AUDIO_BYTES = Blota.PAYLOAD_BYTES
    const val MAX_CHANNEL = Blota.MAX_CHANNEL

    /** Samples in a silent packet when nothing better is known (700C, 6 frames of 320). */
    const val DEFAULT_PACKET_SAMPLES = 1920

    fun typeOfMode(mode: Int): Int = TYPE_FIRST + mode

    /** The mode index for a voice type, or -1 if the type is not a voice type. */
    fun modeOfType(type: Int): Int = if (type in TYPE_FIRST until TYPE_FIRST + MODES.size) type - TYPE_FIRST else -1

    fun build(channel: Int, mode: Int, end: Boolean, tag: Int, seq: Int, audio: ByteArray): ByteArray =
        Blota.build(channel, typeOfMode(mode), tag, seq, end, audio)

    /** Hardware filter: this channel, voice types only. */
    fun scanFilter(channel: Int) = Blota.scanFilter(channel, TYPE_FIRST, 4)
}
