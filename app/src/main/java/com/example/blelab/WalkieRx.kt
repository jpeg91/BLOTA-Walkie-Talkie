
package com.example.blelab

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * Listener. Scans for packets on the chosen channel, drops repeats by sequence number, decodes each
 * packet to 80-280 ms of audio (depending on the mode in its header) and feeds a playback thread through a queue.
 *
 *  - Missing packets (a gap in the sequence numbers) become silence, or a quieter repeat of the last
 *    packet, so speech timing stays natural.
 *  - The first packet of a transmission is held for [jitterMs] before playback starts.
 *  - A packet with the end-of-transmission flag ends the transmission with a short roger beep; if it
 *    is lost, silence for 1.5 s ends it instead.
 */
@SuppressLint("MissingPermission")
internal class WalkieRx(
    private val adapter: BluetoothAdapter,
    private val handler: Handler,
    private val say: (String) -> Unit,
    private val onState: (String) -> Unit
) {
    /** Roger beep amplitude (0..32767); set from the volume slider via WalkieCore. */
    @Volatile
    var beepLevel = 2000

    var currentChannel = 1

    @Volatile
    var jitterMs = 200

    @Volatile
    var fillWithPrevious = false

    private val startMarker = ShortArray(0) // compared by identity
    private val endMarker = ShortArray(0)
    private val queue = LinkedBlockingQueue<ShortArray>()

    /** While true (we are transmitting), incoming packets are ignored. */
    @Volatile
    var muted = false
        set(value) {
            field = value
            if (value) {
                queue.clear()
                active = false
            }
        }

    var received = 0
        private set
    var lostEstimate = 0
        private set
    var repeats = 0
        private set
    var lastRssi = 0
        private set

    private val codecs = HashMap<Int, Codec2Codec>() // one decoder per mode, made when first needed
    private var scanning = false

    /** Index into WalkieProtocol.MODES of the last packet received. */
    var lastMode = 0
        private set

    @Volatile
    private var playing = false
    private var playThread: Thread? = null

    // transmission state, main thread only
    private var active = false
    private var lastSeq = 0
    private var lastPacketMs = 0L
    private var lastPcm: ShortArray? = null
    private var endedSeq = -1
    private var endedMs = 0L

    val isListening get() = scanning

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { handle(it) }
        override fun onScanFailed(errorCode: Int) = say("scan failed: code $errorCode")
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!scanning) return
            if (active && SystemClock.elapsedRealtime() - lastPacketMs > 1500) {
                queue.offer(endMarker)
                finish(lastSeq)
            }
            handler.postDelayed(this, 300)
        }
    }

    // ------------------------------------------------------------ control

    fun start(): Boolean {
        if (scanning) return true
        if (adapter.bluetoothLeScanner == null) {
            say("no scanner available (Bluetooth off?)")
            return false
        }
        try {
            codecFor(0)
        } catch (e: Throwable) {
            say("Codec 2 unavailable: ${e.message}")
            return false
        }
        startScan()
        startPlayback()
        handler.postDelayed(watchdog, 300)
        onState("listening on channel $currentChannel")
        return true
    }

    fun stop() {
        handler.removeCallbacks(watchdog)
        if (scanning) {
            try {
                adapter.bluetoothLeScanner?.stopScan(scanCb)
            } catch (e: Exception) {
                say("scan stop error: ${e.message}")
            }
            scanning = false
        }
        playing = false
        playThread?.interrupt()
        playThread = null
        queue.clear()
        active = false
        codecs.values.forEach { it.release() }
        codecs.clear()
        onState("not listening")
    }

    fun setChannel(ch: Int) {
        currentChannel = ch
        if (scanning) {
            try {
                adapter.bluetoothLeScanner?.stopScan(scanCb)
            } catch (e: Exception) {
                say("scan stop error: ${e.message}")
            }
            startScan()
        }
        queue.clear()
        active = false
        onState("listening on channel $currentChannel")
    }

    private fun startScan() {
        val scanner = adapter.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder()
            .setManufacturerData(
                MFR_ID,
                byteArrayOf((currentChannel shl 3).toByte()),
                byteArrayOf(0xF8.toByte()) // channel bits only; mode and end flag are ignored
            )
            .build()
        val sb = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        if (Build.VERSION.SDK_INT >= 23) {
            sb.setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            sb.setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            sb.setLegacy(false)
            sb.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
        scanner.startScan(listOf(filter), sb.build(), scanCb)
        scanning = true
    }

    // ------------------------------------------------------------ packets

    private fun handle(r: ScanResult) {
        if (muted) return
        val d = r.scanRecord?.getManufacturerSpecificData(MFR_ID) ?: return
        if (d.size < WalkieProtocol.PACKET_BYTES) return
        if (WalkieProtocol.channelOf(d[0]) != currentChannel) return
        val seq = d[1].toInt() and 0xFF
        val eot = WalkieProtocol.isEot(d[0])
        val mode = WalkieProtocol.modeOf(d[0])
        val now = SystemClock.elapsedRealtime()
        lastRssi = r.rssi

        var missing = 0
        if (active) {
            val diff = (seq - lastSeq) and 0xFF
            if (diff == 0 || diff >= 128) { // repeat of a packet we already have, or an old one
                repeats++
                return
            }
            missing = diff - 1
        } else {
            // a repeat of the packet that ended the last transmission must not start a new one
            if (seq == endedSeq && now - endedMs < 2000) return
            queue.clear()
            queue.offer(startMarker)
            lastPcm = null
        }

        if (missing > 0) {
            lostEstimate += missing
            repeat(minOf(missing, 3)) { queue.offer(gapFill()) }
        }

        val pcm = decode(d, mode) ?: return
        lastMode = mode
        queue.offer(pcm)
        lastPcm = pcm
        received++
        lastSeq = seq
        lastPacketMs = now
        if (!active) {
            active = true
            onState("receiving on channel $currentChannel")
        }
        if (eot) {
            queue.offer(rogerBeep())
            queue.offer(endMarker)
            finish(seq)
        }
    }

    private fun finish(seq: Int) {
        active = false
        endedSeq = seq
        endedMs = SystemClock.elapsedRealtime()
        onState("listening on channel $currentChannel")
    }

    private fun framesPerPacket(c: Codec2Codec) = (WalkieProtocol.AUDIO_BYTES * 8) / c.bitsPerFrame

    private fun codecFor(mode: Int): Codec2Codec =
        codecs.getOrPut(mode) { Codec2Codec(WalkieProtocol.MODES[mode]) }

    private fun decode(d: ByteArray, mode: Int): ShortArray? {
        val c = try {
            codecFor(mode)
        } catch (e: Throwable) {
            return null
        }
        val per = framesPerPacket(c)
        val audio = d.copyOfRange(
            WalkieProtocol.HEADER_BYTES,
            WalkieProtocol.HEADER_BYTES + WalkieProtocol.AUDIO_BYTES
        )
        val frames = BitPack.unpack(audio, per, c.bitsPerFrame)
        val out = ShortArray(per * c.frameSamples)
        for (i in 0 until per) {
            val dec = c.decode(frames[i])
            System.arraycopy(dec, 0, out, i * c.frameSamples, c.frameSamples)
        }
        return out
    }

    private fun gapFill(): ShortArray {
        val prev = lastPcm
        if (fillWithPrevious && prev != null) {
            return ShortArray(prev.size) { (prev[it] / 2).toShort() }
        }
        return ShortArray(prev?.size ?: 2240) // silence the length of the last packet
    }

    /** Plays one roger beep right now (for the volume slider), whether or not we are listening. */
    fun previewBeep() {
        val pcm = rogerBeep()
        Thread {
            try {
                val min = AudioTrack.getMinBufferSize(
                    8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                @Suppress("DEPRECATION")
                val t = AudioTrack(
                    AudioManager.STREAM_MUSIC, 8000,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, pcm.size * 2), AudioTrack.MODE_STATIC
                )
                t.write(pcm, 0, pcm.size)
                t.play()
                Thread.sleep(300)
                t.release()
            } catch (e: Exception) {
                // ignore: preview only
            }
        }.start()
    }

    private fun rogerBeep(): ShortArray {
        val out = ShortArray(8 * 140) // 140 ms
        for (i in out.indices) {
            val f = if (i < 8 * 70) 1400.0 else 1000.0
            val fade = minOf(1.0, minOf(i, out.size - i) / 40.0)
            out[i] = (sin(2 * PI * f * i / 8000.0) * beepLevel * fade).toInt().toShort()
        }
        return out
    }

    // ------------------------------------------------------------ playback

    private fun startPlayback() {
        playing = true
        val t = Thread {
            val minBuf = AudioTrack.getMinBufferSize(
                8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            @Suppress("DEPRECATION")
            val track = AudioTrack(
                AudioManager.STREAM_MUSIC, 8000,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 16000), AudioTrack.MODE_STREAM
            )
            try {
                track.play()
                while (playing) {
                    val chunk = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    if (chunk === startMarker) {
                        Thread.sleep(jitterMs.toLong()) // let the next packet arrive before we start
                        continue
                    }
                    if (chunk === endMarker) continue
                    var off = 0
                    while (off < chunk.size && playing) {
                        val n = track.write(chunk, off, chunk.size - off)
                        if (n <= 0) break
                        off += n
                    }
                }
            } catch (e: InterruptedException) {
                // stop() interrupts the thread
            } catch (e: Exception) {
                handler.post { say("playback error: ${e.javaClass.simpleName}: ${e.message}") }
            } finally {
                try {
                    track.stop()
                } catch (e: Exception) {
                    // ignore
                }
                track.release()
            }
        }
        playThread = t
        t.start()
    }
}
