package com.autoanswer.recorder

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Plays a greeting through the phone's loudspeaker so that the caller hears it through the microphone.
 *
 * Used where nothing can be injected into the call line:
 *  - WhatsApp / Telegram calls (their audio is not reachable by other apps), and
 *  - phones that cannot inject into a normal call (Samsung and some others), when the speaker fallback is on.
 *
 * It uses the ALARM usage because Android mutes ordinary media playback while a phone call is active.
 * The alarm volume is raised for the greeting and restored afterwards. Supports a start delay and repeats.
 */
object AcousticPlayer {
    private const val RATE = 16000

    /** 0 idle, 1 waiting/playing, 2 finished, -1 failed. */
    @Volatile var state = 0
        private set

    @Volatile private var gen = 0

    @Synchronized
    fun start(
        ctx: Context,
        pcm: File,
        delayMs: Long,
        repeats: Int,
        gapMs: Long,
        waitForConnect: Boolean,
        tag: String,
        onFinished: (() -> Unit)? = null,
    ) {
        val myGen = ++gen
        state = 1
        val app = ctx.applicationContext
        Thread({ playSession(app, pcm, delayMs, repeats.coerceAtLeast(1), gapMs, waitForConnect, tag, myGen, onFinished) }, "acoustic").start()
    }

    /** Stops playback (also ends any wait). Safe to call at any time. */
    @Synchronized
    fun stop() {
        gen++
        if (state == 1) state = 0
    }

    private fun alive(g: Int) = g == gen

    private fun sleepAlive(ms: Long, g: Int): Boolean {
        var left = ms
        while (left > 0) {
            if (!alive(g)) return false
            val step = min(100L, left)
            Thread.sleep(step)
            left -= step
        }
        return alive(g)
    }

    private fun readPcm(f: File): ShortArray {
        val bytes = f.readBytes()
        val sa = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(sa)
        return sa
    }

    private fun playSession(
        ctx: Context, pcm: File, delayMs: Long, repeats: Int, gapMs: Long,
        waitForConnect: Boolean, tag: String, g: Int, onFinished: (() -> Unit)?
    ) {
        val am = ctx.getSystemService(AudioManager::class.java)
        var track: AudioTrack? = null
        var prevVol = -1
        try {
            val samples = readPcm(pcm)
            if (samples.isEmpty()) {
                SessionLog.add("$tag: greeting file is empty")
                if (alive(g)) state = -1
                return
            }

            if (waitForConnect) {
                // A WhatsApp / Telegram call switches the phone to communication mode once the audio is really connected.
                var seen = false
                val end = System.currentTimeMillis() + 12000
                while (alive(g) && System.currentTimeMillis() < end) {
                    val m = am.mode
                    if (m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_IN_CALL) { seen = true; break }
                    Thread.sleep(200)
                }
                if (!alive(g)) return
                SessionLog.add("$tag: " + if (seen) "call audio connected" else "call audio not detected, playing anyway")
            }

            if (!sleepAlive(delayMs, g)) return

            val maxV = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            prevVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val wanted = (maxV * Prefs.speakerVolume / 100f).roundToInt().coerceIn(1, maxV)
            runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, wanted, 0) }

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(max(minBuf * 4, 16384))
                .build()
            track = t
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { runCatching { t.setPreferredDevice(it) } }
            t.setVolume(1f)
            t.play()
            val drainMs = t.bufferSizeInFrames.toLong() * 1000 / RATE + 300
            SessionLog.add("$tag: playing through the loudspeaker (${repeats}x), routedType=${t.routedDevice?.type}")

            for (n in 1..repeats) {
                if (!alive(g)) return
                var off = 0
                while (alive(g) && off < samples.size) {
                    val w = t.write(samples, off, min(RATE / 10, samples.size - off))
                    if (w < 0) break
                    off += w
                }
                if (!sleepAlive(drainMs, g)) return
                if (n < repeats && !sleepAlive(gapMs, g)) return
            }
            if (alive(g)) {
                state = 2
                SessionLog.add("$tag: greeting finished")
                onFinished?.invoke()
            }
        } catch (t: Throwable) {
            SessionLog.add("$tag: speaker playback failed: ${t.javaClass.simpleName}: ${t.message}")
            if (alive(g)) state = -1
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
            if (prevVol >= 0) runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, prevVol, 0) }
        }
    }
}
