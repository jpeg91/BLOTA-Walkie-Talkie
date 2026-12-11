package io.github.jpeg91.blota

// Speech codec abstraction for the Voice Lab. All audio is 8 kHz, 16-bit, mono.
//
// Two implementations:
//  - ToyMuLawCodec: simple G.711 mu-law, 64 kbps. NOT a realistic size for BLE packets. It exists so
//    the record / packetise / lose packets / play pipeline can be tried before Codec 2 is built in.
//  - Codec2Codec: Codec 2 through a small JNI bridge (codec2_jni.c). Only offered when the native
//    library "codec2jni" is present in the APK.

internal interface SpeechCodec {
    val name: String
    val frameSamples: Int // PCM samples per frame (8 samples = 1 ms)
    val bitsPerFrame: Int // compressed bits per frame
    fun encode(pcm: ShortArray, offset: Int): ByteArray // ceil(bitsPerFrame / 8) bytes, MSB first
    fun decode(bits: ByteArray): ShortArray // frameSamples samples
    fun release()
}

/** Packs several frames into one payload without padding between frames. */
internal object BitPack {
    fun pack(frames: List<ByteArray>, bitsPerFrame: Int): ByteArray {
        val total = frames.size * bitsPerFrame
        val out = ByteArray((total + 7) / 8)
        var pos = 0
        for (f in frames) {
            for (b in 0 until bitsPerFrame) {
                val bit = (f[b shr 3].toInt() shr (7 - (b and 7))) and 1
                if (bit != 0) out[pos shr 3] = (out[pos shr 3].toInt() or (0x80 shr (pos and 7))).toByte()
                pos++
            }
        }
        return out
    }

    fun unpack(data: ByteArray, count: Int, bitsPerFrame: Int): List<ByteArray> {
        val frameBytes = (bitsPerFrame + 7) / 8
        val out = ArrayList<ByteArray>(count)
        var pos = 0
        for (i in 0 until count) {
            val f = ByteArray(frameBytes)
            for (b in 0 until bitsPerFrame) {
                val bit = (data[pos shr 3].toInt() shr (7 - (pos and 7))) and 1
                if (bit != 0) f[b shr 3] = (f[b shr 3].toInt() or (0x80 shr (b and 7))).toByte()
                pos++
            }
            out.add(f)
        }
        return out
    }
}

// ---------------------------------------------------------------- toy codec (G.711 mu-law)

private const val MU_BIAS = 0x84
private const val MU_CLIP = 32635

private fun linearToMuLaw(sample: Int): Byte {
    var s = sample
    val sign = if (s < 0) 0x80 else 0
    if (s < 0) s = -s
    if (s > MU_CLIP) s = MU_CLIP
    s += MU_BIAS
    var exponent = 7
    var mask = 0x4000
    while (exponent > 0 && (s and mask) == 0) {
        exponent--
        mask = mask shr 1
    }
    val mantissa = (s shr (exponent + 3)) and 0x0F
    return (sign or (exponent shl 4) or mantissa).inv().toByte()
}

private fun muLawToLinear(b: Byte): Int {
    val u = b.toInt().inv() and 0xFF
    val sign = u and 0x80
    val exponent = (u shr 4) and 0x07
    val mantissa = u and 0x0F
    var s = ((mantissa shl 3) + MU_BIAS) shl exponent
    s -= MU_BIAS
    return if (sign != 0) -s else s
}

internal class ToyMuLawCodec : SpeechCodec {
    override val name = "Toy mu-law 64 kbps (test only)"
    override val frameSamples = 320 // 40 ms, same frame length as most Codec 2 modes
    override val bitsPerFrame = 320 * 8

    override fun encode(pcm: ShortArray, offset: Int): ByteArray {
        val out = ByteArray(frameSamples)
        for (i in 0 until frameSamples) out[i] = linearToMuLaw(pcm[offset + i].toInt())
        return out
    }

    override fun decode(bits: ByteArray): ShortArray =
        ShortArray(frameSamples) { muLawToLinear(bits[it]).toShort() }

    override fun release() {}
}

// ---------------------------------------------------------------- Codec 2 (optional native library)

object Codec2Native {
    val available: Boolean = try {
        System.loadLibrary("codec2jni")
        true
    } catch (e: Throwable) {
        false
    }

    @JvmStatic external fun create(mode: String): Long
    @JvmStatic external fun samplesPerFrame(handle: Long): Int
    @JvmStatic external fun bitsPerFrame(handle: Long): Int
    @JvmStatic external fun encode(handle: Long, pcm: ShortArray, offset: Int): ByteArray
    @JvmStatic external fun decode(handle: Long, bits: ByteArray): ShortArray
    @JvmStatic external fun destroy(handle: Long)
}

internal class Codec2Codec(mode: String) : SpeechCodec {
    private val handle: Long = Codec2Native.create(mode)
    override val name = "Codec 2 $mode"
    override val frameSamples: Int
    override val bitsPerFrame: Int

    init {
        if (handle == 0L) throw IllegalStateException("Codec 2 mode $mode is not available")
        frameSamples = Codec2Native.samplesPerFrame(handle)
        bitsPerFrame = Codec2Native.bitsPerFrame(handle)
    }

    override fun encode(pcm: ShortArray, offset: Int): ByteArray = Codec2Native.encode(handle, pcm, offset)

    override fun decode(bits: ByteArray): ShortArray = Codec2Native.decode(handle, bits)

    override fun release() = Codec2Native.destroy(handle)
}

internal fun codecChoices(): List<String> = buildList {
    add("Toy mu-law (test only)")
    if (Codec2Native.available) {
        for (m in listOf("700C", "1200", "1300", "1600", "3200")) add("Codec 2 $m")
    }
}

internal fun makeCodec(label: String): SpeechCodec =
    if (label.startsWith("Codec 2 ")) Codec2Codec(label.removePrefix("Codec 2 ")) else ToyMuLawCodec()
