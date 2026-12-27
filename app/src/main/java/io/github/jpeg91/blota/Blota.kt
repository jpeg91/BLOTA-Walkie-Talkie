package io.github.jpeg91.blota

import android.bluetooth.le.ScanFilter

// BLOTA draft 2 (BLuetooth On The Air): the packet layer. This file is the standard; what a payload
// means is up to the application type (see WalkieProtocol for the walkie-talkie's voice format).
//
// A BLOTA packet is the 27 bytes of Manufacturer Specific Data (ID 0xFFFF) left by a legacy
// advertisement: a 3-byte header and a 24-byte payload.
//
//   byte 0   bits 7..3  channel (0-31)
//            bits 2..1  version (this draft sends 1; anything else is dropped)
//            bit  0     end flag (last packet of a stream or message)
//   byte 1   bits 7..2  application type (0-63, see the registry below)
//            bits 1..0  talker tag, high 2 bits
//   byte 2   bits 7..6  talker tag, low 2 bits
//            bits 5..0  sequence number (0-63, wraps)
//   bytes 3..26         payload (24 bytes), defined by the application type
//
// Channel and version are in byte 0, and type in byte 1, so the Bluetooth chip can filter on them
// before the app ever sees a packet. The talker tag is a short random number chosen by a sender each
// time it starts a stream; it tells simultaneous senders apart and is not an identity.

internal object Blota {
    const val VERSION = 1
    const val HEADER_BYTES = 3
    const val PAYLOAD_BYTES = 24
    const val PACKET_BYTES = HEADER_BYTES + PAYLOAD_BYTES // 27, all a legacy advertisement can carry
    const val MAX_CHANNEL = 31

    const val SEQ_SIZE = 64
    const val SEQ_MASK = SEQ_SIZE - 1
    const val SEQ_HALF = SEQ_SIZE / 2 // a packet this far behind (or more) counts as old, not as ahead
    const val TAG_COUNT = 16

    // application type registry
    const val TYPE_RESERVED = 0 // never used
    const val TYPE_ANNOUNCE = 1 // reserved: binds a name to a talker tag (not defined yet)
    // 2..15 reserved for future standard types
    const val TYPE_AUDIO_FIRST = 16 // 16..31 audio streams
    const val TYPE_AUDIO_LAST = 31
    const val TYPE_APP_FIRST = 32 // 32..47 registered applications
    const val TYPE_APP_LAST = 47
    const val TYPE_EXPERIMENTAL_FIRST = 48 // 48..62 experiments and tests
    const val TYPE_EXPERIMENTAL_LAST = 62
    const val TYPE_ESCAPE = 63 // the first payload byte then carries an extended type

    class Header(val channel: Int, val end: Boolean, val type: Int, val tag: Int, val seq: Int)

    /** Writes the 3 header bytes into the start of [b] (which must be at least 3 bytes long). */
    fun writeHeader(b: ByteArray, channel: Int, type: Int, tag: Int, seq: Int, end: Boolean) {
        b[0] = (((channel and 0x1F) shl 3) or (VERSION shl 1) or (if (end) 1 else 0)).toByte()
        b[1] = (((type and 0x3F) shl 2) or ((tag and 0x0F) shr 2)).toByte()
        b[2] = ((((tag and 0x03) shl 6)) or (seq and SEQ_MASK)).toByte()
    }

    /** A full-size packet: header plus up to 24 payload bytes (unused payload bytes stay zero). */
    fun build(channel: Int, type: Int, tag: Int, seq: Int, end: Boolean, payload: ByteArray): ByteArray {
        val b = ByteArray(PACKET_BYTES)
        writeHeader(b, channel, type, tag, seq, end)
        System.arraycopy(payload, 0, b, HEADER_BYTES, minOf(payload.size, PAYLOAD_BYTES))
        return b
    }

    /** The header of a received packet, or null if it is too short or is another version. */
    fun parse(d: ByteArray): Header? {
        if (d.size < HEADER_BYTES) return null
        val b0 = d[0].toInt() and 0xFF
        if (((b0 shr 1) and 0x03) != VERSION) return null
        val b1 = d[1].toInt() and 0xFF
        val b2 = d[2].toInt() and 0xFF
        return Header(
            channel = b0 shr 3,
            end = (b0 and 1) != 0,
            type = b1 shr 2,
            tag = ((b1 and 0x03) shl 2) or (b2 shr 6),
            seq = b2 and SEQ_MASK
        )
    }

    /**
     * A hardware scan filter for one channel and a block of application types: [typeCount] types
     * starting at [typeFirst], which must be a power of two and [typeFirst] a multiple of it.
     */
    fun scanFilter(channel: Int, typeFirst: Int, typeCount: Int): ScanFilter {
        val typeMask = (0x3F and (typeCount - 1).inv()) and 0x3F
        val data = byteArrayOf(
            (((channel and 0x1F) shl 3) or (VERSION shl 1)).toByte(),
            (((typeFirst and typeMask) shl 2)).toByte()
        )
        val mask = byteArrayOf(0xFE.toByte(), ((typeMask shl 2) and 0xFF).toByte())
        return ScanFilter.Builder().setManufacturerData(MFR_ID, data, mask).build()
    }
}
