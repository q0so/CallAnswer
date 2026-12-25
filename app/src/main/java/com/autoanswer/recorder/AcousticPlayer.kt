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
 * Used only on phones that cannot inject audio into the call line (many Samsung phones), when the
 * loudspeaker fallback is switched on. It uses the ALARM usage because Android mutes ordinary media
 * playback while a phone call is active. The alarm volume is raised for the greeting and restored afterwards.
 * Supports a start delay, repeats, pause / resume and restart.
 */
object AcousticPlayer {
    private const val RATE = 16000

    /** 0 idle, 1 waiting/playing, 2 finished, 3 paused, -1 failed. */
    @Volatile var state = 0
        private set

    @Volatile private var gen = 0
    @Volatile private var paused = false
    @Volatile private var currentTrack: AudioTrack? = null

    // Alarm volume bookkeeping: several play sessions can overlap (a new greeting replaces the old one),
    // the original volume is put back only when the last one has ended.
    private var activeSessions = 0
    private var savedAlarm = -1

    @Synchronized
    fun start(ctx: Context, pcm: File, delayMs: Long, repeats: Int, gapMs: Long, tag: String, volumePct: Int = Prefs.speakerVolume) {
        val myGen = ++gen
        state = 1
        paused = false
        val app = ctx.applicationContext
        Thread({ playSession(app, pcm, delayMs, repeats.coerceAtLeast(1), gapMs, tag, myGen, volumePct) }, "acoustic").start()
    }

    /** Stops playback and any wait. Safe to call at any time. */
    @Synchronized
    fun stop() {
        gen++
        paused = false
        if (state == 1 || state == 3) state = 0
    }

    fun pause() {
        if (state != 1) return
        paused = true
        state = 3
        runCatching { currentTrack?.pause() }
    }

    fun resume() {
        if (state != 3) return
        paused = false
        state = 1
        runCatching { currentTrack?.play() }
    }

    private fun alive(g: Int) = g == gen

    /** Sleeps up to [ms]; paused time does not count. */
    private fun sleepAlive(ms: Long, g: Int): Boolean {
        var left = ms
        while (left > 0) {
            if (!alive(g)) return false
            if (paused) { Thread.sleep(50); continue }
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

    private fun playSession(ctx: Context, pcm: File, delayMs: Long, repeats: Int, gapMs: Long, tag: String, g: Int, volumePct: Int) {
        val am = ctx.getSystemService(AudioManager::class.java)
        var track: AudioTrack? = null
        var counted = false
        try {
            val samples = readPcm(pcm)
            if (samples.isEmpty()) {
                SessionLog.add("$tag: greeting file is empty")
                if (alive(g)) state = -1
                return
            }
            if (!sleepAlive(delayMs, g)) return

            val maxV = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            synchronized(this) {
                if (activeSessions == 0) savedAlarm = am.getStreamVolume(AudioManager.STREAM_ALARM)
                activeSessions++
                counted = true
            }
            val wanted = (maxV * volumePct / 100f).roundToInt().coerceIn(1, maxV)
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
            currentTrack = t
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
                    if (paused) { Thread.sleep(50); continue }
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
            }
        } catch (t: Throwable) {
            SessionLog.add("$tag: speaker playback failed: ${t.javaClass.simpleName}: ${t.message}")
            if (alive(g)) state = -1
        } finally {
            if (currentTrack === track) currentTrack = null
            runCatching { track?.stop() }
            runCatching { track?.release() }
            if (counted) {
                synchronized(this) {
                    activeSessions--
                    if (activeSessions == 0 && savedAlarm >= 0) {
                        runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarm, 0) }
                        savedAlarm = -1
                    }
                }
            }
        }
    }
}
