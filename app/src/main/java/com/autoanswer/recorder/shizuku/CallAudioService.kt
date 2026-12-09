package com.autoanswer.recorder.shizuku

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.ParcelFileDescriptor
import android.os.Process
import com.autoanswer.recorder.ICallAudioService
import java.io.FileOutputStream
import java.lang.reflect.InvocationTargetException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.max
import kotlin.math.min
import kotlin.system.exitProcess

/**
 * Runs inside the Shizuku user service (uid 2000 / shell). No root.
 *
 * - Greeting goes ONLY into the call uplink (telephony TX). Never to the speaker, never via the mic.
 * - Recording uses call-audio extraction (downlink), optionally mixed with the greeting we sent.
 * - If uplink injection is not supported by the device, nothing is played (no speaker fallback).
 * - Advanced options: audio mode (2 / 3 / default) and the output device type the track is pinned to.
 */
class CallAudioService : ICallAudioService.Stub() {

    companion object {
        const val RATE = 16000
        private const val USAGE_CALL_ASSISTANT = 17
        private const val CALL_REDIRECT_PSTN = 1
        private const val SRC_VOICE_DOWNLINK = 3
        private const val SRC_VOICE_CALL = 4
    }

    @Volatile private var running = false
    @Volatile private var recordedSamples = 0L
    @Volatile private var peak = 0
    @Volatile private var playStateValue = 0          // 0 idle/no greeting, 1 waiting/playing, 2 finished, -1 not playable
    @Volatile private var injectStatus = "none"

    private var audioMgr: AudioManager? = null
    private var greeting = ShortArray(0)
    private var track: AudioTrack? = null
    private var rec: AudioRecord? = null
    private var mixGreeting = true
    private val starts = CopyOnWriteArrayList<Long>()  // recorded-sample position at which each play of the greeting started
    private var out: FileOutputStream? = null
    private var outPfd: ParcelFileDescriptor? = null
    private var recThread: Thread? = null
    private var playThread: Thread? = null
    private var micChanged = false
    private var micWasMuted = false
    private var modeChanged = false
    private var prevMode = AudioManager.MODE_NORMAL
    private var expectedType = AudioDeviceInfo.TYPE_TELEPHONY

    // ---------------------------------------------------------------- AIDL

    override fun destroy() {
        runCatching { stopInternal() }
        exitProcess(0)
    }

    override fun probe(): String = try {
        val am = audioManager()
        val interceptable = try {
            AudioManager::class.java.getMethod("isPstnCallAudioInterceptable").invoke(am).toString()
        } catch (t: Throwable) { "unknown (${t.root()})" }
        "uid=${Process.myUid()}  pstnCallAudioInterceptable=$interceptable\n${diag(am)}\nshellContext=${ShellEnv.how}"
    } catch (t: Throwable) {
        "probe failed: ${t.root()}"
    }

    @Synchronized
    override fun startSession(
        greetingPcm: ParcelFileDescriptor?,
        recordingPcm: ParcelFileDescriptor?,
        muteMic: Boolean,
        diagnostic: Boolean,
        audioMode: Int,
        outputType: Int,
        startDelayMs: Int,
        repeatCount: Int,
        repeatGapMs: Int
    ): String {
        stopInternal()
        val r = StringBuilder()
        fun note(s: String) { r.append(s).append('\n') }
        try {
            val am = audioManager()
            val ctx = ShellEnv.context
            greeting = greetingPcm?.let { readPcm(it) } ?: ShortArray(0)
            outPfd = recordingPcm
            out = recordingPcm?.let { FileOutputStream(it.fileDescriptor) }
            recordedSamples = 0; peak = 0
            starts.clear()
            playStateValue = 0
            running = true
            expectedType = if (outputType > 0) outputType else AudioDeviceInfo.TYPE_TELEPHONY
            val repeats = repeatCount.coerceIn(1, 10)

            note("greeting=${greeting.size / RATE.toFloat()}s start delay=${startDelayMs}ms repeat=${repeats}x gap=${repeatGapMs}ms")
            applyMode(am, audioMode) { note(it) }

            // ---- recorder: downlink extraction -> VOICE_DOWNLINK -> VOICE_CALL
            val recFmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val recCandidates = listOf<Triple<String, () -> AudioRecord, Boolean>>(
                Triple("AudioManager.getCallDownlinkExtractionAudioRecord", { recordViaManager(am, recFmt) }, true),
                Triple("AudioSource.VOICE_DOWNLINK", { recordManual(ctx, recFmt, SRC_VOICE_DOWNLINK) }, true),
                Triple("AudioSource.VOICE_CALL", { recordManual(ctx, recFmt, SRC_VOICE_CALL) }, false),
            )
            val ordered = if (diagnostic) {
                note("DIAGNOSTIC: capturing with VOICE_CALL, greeting NOT mixed in. Greeting audible in the file = it reached the call line.")
                recCandidates.sortedBy { if (it.first.contains("VOICE_CALL")) 0 else 1 }
            } else recCandidates
            for ((name, make, mix) in ordered) {
                try {
                    val ar = make()
                    ar.startRecording()
                    if (ar.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        ar.release(); note("recorder $name: did not start"); continue
                    }
                    rec = ar; mixGreeting = mix
                    note("recorder=$name")
                    break
                } catch (t: Throwable) { note("recorder $name failed: ${t.root()}") }
            }
            if (rec == null) note("WARNING: no call recorder could be created on this device")
            // Recording starts now; the injection below may take a moment to route.
            rec?.let { ar -> recThread = Thread({ recordLoop(ar) }, "rec").also { it.start() } }

            // ---- uplink injection (never speaker/mic unless the advanced output type says so)
            val interceptable = try {
                AudioManager::class.java.getMethod("isPstnCallAudioInterceptable").invoke(am).toString()
            } catch (_: Throwable) { "unknown" }
            injectStatus = "none"
            if (greeting.isNotEmpty() && interceptable == "false") {
                note("pstnCallAudioInterceptable=false -> this phone cannot inject audio into the call line")
                injectStatus = "unsupported"
                playStateValue = -1
            } else if (greeting.isNotEmpty()) {
                track = openUplink(am, ctx, RATE, 1, outputType) { note(it) }
                if (track == null) {
                    note("WARNING: could not route to output type $expectedType -> greeting NOT played on the call line")
                    injectStatus = "BLOCKED: not routed to output type $expectedType; nothing was played"
                    playStateValue = -1
                } else {
                    note("injector ready (output type $expectedType)")
                    playStateValue = 1            // set here, not in the thread, so the app never sees a gap
                }
            }

            // The phone microphone is muted only when the greeting really goes through the call line. When it does not
            // (speaker fallback in the app), the microphone must stay open so the caller can hear the loudspeaker.
            if (muteMic && track != null) {
                try {
                    micWasMuted = am.isMicrophoneMute
                    am.isMicrophoneMute = true
                    micChanged = true
                    note("microphone muted")
                } catch (t: Throwable) { note("mic mute failed: ${t.root()}") }
            }

            track?.let { t ->
                playThread = Thread({ playLoop(t, startDelayMs, repeats, repeatGapMs) }, "play").also { it.start() }
            }
        } catch (t: Throwable) {
            note("startSession error: ${t.root()}")
        }
        return r.toString().trim()
    }

    @Synchronized
    override fun stopSession(): String = stopInternal()

    override fun answerWithKeyEvent() = pressKey(5)

    override fun pressKey(keyCode: Int) {
        try { Runtime.getRuntime().exec(arrayOf("input", "keyevent", keyCode.toString())).waitFor() } catch (_: Throwable) {}
    }

    override fun playState(): Int = playStateValue

    @Synchronized
    override fun selfTest(muteMic: Boolean, audioMode: Int, outputType: Int): String {
        stopInternal()
        val r = StringBuilder()
        fun note(x: String) { r.append(x).append('\n') }
        var ar: AudioRecord? = null
        var tr: AudioTrack? = null
        var micChangedT = false
        var micWas = false
        val am = try { audioManager() } catch (t: Throwable) { return "audio manager unavailable: ${t.root()}" }
        try {
            val ctx = ShellEnv.context
            expectedType = if (outputType > 0) outputType else AudioDeviceInfo.TYPE_TELEPHONY
            note("pstnCallAudioInterceptable=" + (try {
                AudioManager::class.java.getMethod("isPstnCallAudioInterceptable").invoke(am).toString()
            } catch (_: Throwable) { "unknown" }))
            applyMode(am, audioMode) { note(it) }
            if (muteMic) { micWas = am.isMicrophoneMute; am.isMicrophoneMute = true; micChangedT = true }
            note("mic muted=$muteMic")

            val recFmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()

            ar = try { recordManual(ctx, recFmt, 2) } catch (t: Throwable) {
                note("uplink capture unavailable: ${t.root()}"); null
            }
            ar?.startRecording()

            tr = openUplink(am, ctx, RATE, 1, outputType) { note(it) }
            val track = tr ?: return r.append("RESULT: FAIL - track not routed to the call uplink; nothing was played").toString().trim()

            val total = RATE * 3                       // 1 s baseline + 2 s tone
            val cap = ShortArray(total)
            val tone = ShortArray(RATE * 2) { i -> (sin(2 * PI * 1000 * i / RATE) * 8000).toInt().toShort() }
            var writer: Thread? = null
            var got = 0
            val buf = ShortArray(RATE / 10)
            val rec = ar
            while (got < total) {
                if (got >= RATE && writer == null) {
                    track.setVolume(1f)
                    writer = Thread {
                        var off = 0
                        while (off < tone.size) {
                            val w = track.write(tone, off, min(RATE / 10, tone.size - off))
                            if (w < 0) break
                            off += w
                        }
                    }.also { it.start() }
                }
                if (rec == null) { Thread.sleep(100); got += buf.size; continue }
                val n = rec.read(buf, 0, min(buf.size, total - got))
                if (n < 0) break
                System.arraycopy(buf, 0, cap, got, n)
                got += n
            }
            writer?.join(1500)

            if (rec == null) {
                note("RESULT: INCONCLUSIVE - uplink capture not available on this device; ask the other side if they heard a beep")
            } else {
                val capPeak = cap.maxOf { abs(it.toInt()) }
                val baseLvl = goertzel(cap, 0, RATE, 1000.0)
                val toneLvl = goertzel(cap, RATE + 4000, RATE, 1000.0)
                note("capturePeak=$capPeak toneLevel=${toneLvl.toInt()} baselineLevel=${baseLvl.toInt()}")
                when {
                    capPeak == 0 ->
                        note("RESULT: INCONCLUSIVE - uplink capture is silent (device may not expose it)")
                    toneLvl > 300 && toneLvl > 5 * baseLvl + 1 ->
                        note("RESULT: PASS - the test tone reached the call uplink")
                    else ->
                        note("RESULT: FAIL - capture works but the tone did not appear in the uplink")
                }
            }
        } catch (t: Throwable) {
            note("selfTest error: ${t.root()}")
        } finally {
            runCatching { tr?.stop() }; runCatching { tr?.release() }
            runCatching { ar?.stop() }; runCatching { ar?.release() }
            if (micChangedT) runCatching { am.isMicrophoneMute = micWas }
            restoreMode(am)
        }
        return r.toString().trim()
    }

    override fun setVoiceCallVolume(index: Int): Int = try {
        val am = audioManager()
        am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, index, 0)
        am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
    } catch (_: Throwable) { -1 }

    /**
     * Shell-privilege device preparation. Every step is independent and harmless if the device does not know it
     * (for example the MIUI/HyperOS numeric app-ops simply report an error on other phones).
     */
    override fun prepareDevice(pkg: String, listener: String, a11y: String): String {
        val r = StringBuilder()
        fun step(label: String, cmd: String) {
            val o = sh(cmd).lines().firstOrNull { it.isNotBlank() }?.take(110) ?: ""
            r.append(label).append(": ").append(if (o.isEmpty()) "ok" else o).append('\n')
        }
        step("battery optimisation off", "cmd deviceidle whitelist +$pkg")
        step("run in background", "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow")
        step("run in background (legacy)", "cmd appops set $pkg RUN_IN_BACKGROUND allow")
        step("restricted settings", "cmd appops set $pkg ACCESS_RESTRICTED_SETTINGS allow")
        step("Xiaomi: start from background", "cmd appops set $pkg 10021 allow")
        step("Xiaomi: show on lock screen", "cmd appops set $pkg 10020 allow")
        step("Xiaomi: autostart", "cmd appops set $pkg 10008 allow")
        step("notification access", "cmd notification allow_listener $listener")

        val cur = sh("settings get secure enabled_accessibility_services").trim()
        val have = cur.split(':').any { it.equals(a11y, ignoreCase = true) }
        if (!have) {
            val nv = if (cur.isEmpty() || cur == "null") a11y else "$cur:$a11y"
            step("accessibility fallback", "settings put secure enabled_accessibility_services $nv")
        } else {
            r.append("accessibility fallback: already on\n")
        }
        step("accessibility master switch", "settings put secure accessibility_enabled 1")
        return r.toString().trim()
    }

    // ---------------------------------------------------------------- audio mode / uplink routing helpers

    private fun diag(am: AudioManager): String {
        val outs = try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString(",") { it.type.toString() }
        } catch (t: Throwable) { "?" }
        val mode = try { am.mode } catch (t: Throwable) { -99 }
        return "audioMode=$mode (2=IN_CALL, 3=IN_COMMUNICATION) outputTypes=[$outs] (18=telephony)"
    }

    private fun applyMode(am: AudioManager, mode: Int, note: (String) -> Unit) {
        if (mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_IN_COMMUNICATION) return
        try {
            prevMode = am.mode
            am.mode = mode
            modeChanged = true
            note("audio mode set to $mode (was $prevMode)")
        } catch (t: Throwable) {
            note("audio mode change failed: ${t.root()}")
        }
    }

    private fun restoreMode(am: AudioManager?) {
        if (!modeChanged) return
        runCatching { am?.mode = prevMode }
        modeChanged = false
    }

    /** Waits (up to 2.5 s) until the track is routed to [expected], feeding silence to force routing. */
    private fun waitRoute(t: AudioTrack, ch: Int, rate: Int, expected: Int): Int {
        val silence = ShortArray(rate / 50 * ch)
        var type = -1
        val end = System.currentTimeMillis() + 2500
        while (System.currentTimeMillis() < end) {
            runCatching { t.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING) }
            val d = t.routedDevice
            if (d != null) {
                type = d.type
                if (type == expected) break
            }
            Thread.sleep(50)
        }
        return type
    }

    /**
     * Creates a muted, playing track that is verified to be routed to the wanted output type (default: call uplink).
     * Tries several creation methods and pins the track to that output device (setPreferredDevice) because some
     * OEM audio policies (Xiaomi/Poco) otherwise fall back to the speaker. Returns null if nothing reached it.
     */
    private fun openUplink(
        am: AudioManager, ctx: Context, rate: Int, ch: Int, outputType: Int, note: (String) -> Unit
    ): AudioTrack? {
        val expected = if (outputType > 0) outputType else AudioDeviceInfo.TYPE_TELEPHONY
        note(diag(am))
        note("target output type=$expected")
        val mask = if (ch == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate).setChannelMask(mask).build()
        val makers = listOf<Pair<String, () -> AudioTrack>>(
            "manual" to { trackManualFmt(ctx, rate, ch) },
            "AudioManager.getCallUplinkInjectionAudioTrack" to { trackViaManager(am, fmt) },
        )
        val pins = if (outputType > 0) listOf(true) else listOf(true, false)
        for ((name, make) in makers) {
            for (pin in pins) {
                var t: AudioTrack? = null
                try {
                    t = make()
                    if (pin) {
                        val dev = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == expected }
                        if (dev == null) {
                            note("$name: no output device of type $expected exposed")
                            t.release()
                            continue
                        }
                        note("$name: setPreferredDevice($expected)=${t.setPreferredDevice(dev)}")
                    }
                    t.setVolume(0f)
                    t.play()
                    val type = waitRoute(t, ch, rate, expected)
                    note("$name pinned=$pin: routedDeviceType=$type (wanted $expected)")
                    if (type == expected) return t
                } catch (e: Throwable) {
                    note("$name pinned=$pin failed: ${e.root()}")
                }
                runCatching { t?.stop() }; runCatching { t?.release() }
            }
        }
        return null
    }

    private fun trackManualFmt(ctx: Context, rate: Int, channels: Int): AudioTrack {
        val mask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate).setChannelMask(mask).build()
        val ab = AudioAttributes.Builder()
        AudioAttributes.Builder::class.java
            .getMethod("setSystemUsage", Int::class.javaPrimitiveType).invoke(ab, USAGE_CALL_ASSISTANT)
        ab.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        val tb = AudioTrack.Builder()
        runCatching { AudioTrack.Builder::class.java.getMethod("setContext", Context::class.java).invoke(tb, ctx) }
        AudioTrack.Builder::class.java
            .getMethod("setCallRedirectionMode", Int::class.javaPrimitiveType).invoke(tb, CALL_REDIRECT_PSTN)
        val minBuf = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        tb.setAudioAttributes(ab.build()).setAudioFormat(fmt)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(max(minBuf * 4, 8192))
        return tb.build()
    }

    private fun goertzel(x: ShortArray, off: Int, len: Int, f: Double): Double {
        val k = 2 * cos(2 * PI * f / RATE)
        var s1 = 0.0
        var s2 = 0.0
        for (i in off until minOf(off + len, x.size)) {
            val s = x[i] + k * s1 - s2
            s2 = s1; s1 = s
        }
        val p = s1 * s1 + s2 * s2 - k * s1 * s2
        return sqrt(maxOf(p, 0.0)) / len
    }

    // ---------------------------------------------------------------- loops

    private fun recordLoop(ar: AudioRecord) {
        val buf = ShortArray(RATE / 10)
        val bytes = ByteArray(buf.size * 2)
        while (running) {
            val n = try { ar.read(buf, 0, buf.size) } catch (_: Throwable) { -1 }
            if (n < 0) break
            if (n == 0) continue
            if (mixGreeting && starts.isNotEmpty()) {
                for (gs in starts) {
                    val base = recordedSamples - gs
                    if (base >= greeting.size || base + n <= 0) continue
                    for (i in 0 until n) {
                        val gi = base + i
                        if (gi >= 0 && gi < greeting.size) {
                            val sum = buf[i] + greeting[gi.toInt()]
                            buf[i] = max(-32768, min(32767, sum)).toShort()
                        }
                    }
                }
            }
            for (i in 0 until n) {
                val v = buf[i].toInt()
                bytes[2 * i] = (v and 0xFF).toByte()
                bytes[2 * i + 1] = (v shr 8).toByte()
                val a = abs(v); if (a > peak) peak = a
            }
            try { out?.write(bytes, 0, n * 2) } catch (_: Throwable) { break }
            recordedSamples += n
        }
    }

    /** Sleeps up to [ms] but returns false as soon as the session is stopped. */
    private fun sleepWhileRunning(ms: Long): Boolean {
        var left = ms
        while (left > 0) {
            if (!running) return false
            val step = min(100L, left)
            Thread.sleep(step)
            left -= step
        }
        return running
    }

    /**
     * The track was already verified (routed + playing at volume 0) by openUplink.
     * Waits the start delay, then plays the greeting [repeats] times with [gapMs] between plays.
     */
    private fun playLoop(t: AudioTrack, delayMs: Int, repeats: Int, gapMs: Int) {
        try {
            injectStatus = "waiting ${delayMs}ms before the greeting"
            if (!sleepWhileRunning(delayMs.toLong())) return
            t.setVolume(1f)
            val drainMs = t.bufferSizeInFrames.toLong() * 1000 / RATE + 300     // upper bound for the queued audio to leave
            for (n in 1..repeats) {
                if (!running) return
                starts.add(recordedSamples)
                injectStatus = "uplink OK (output type $expectedType), greeting $n/$repeats"
                var off = 0
                while (running && off < greeting.size) {
                    val w = t.write(greeting, off, min(RATE / 10, greeting.size - off))
                    if (w < 0) break
                    off += w
                }
                if (!sleepWhileRunning(drainMs)) return
                if (n < repeats && !sleepWhileRunning(gapMs.toLong())) return
            }
            injectStatus = "uplink OK (output type $expectedType), greeting done"
            if (running) playStateValue = 2
        } catch (_: Throwable) {
        }
    }

    // ---------------------------------------------------------------- teardown

    private fun stopInternal(): String {
        val wasRunning = running
        running = false
        runCatching { rec?.stop() }
        runCatching { recThread?.join(2000) }
        runCatching { playThread?.join(2000) }
        runCatching { track?.stop() }
        runCatching { track?.release() }
        runCatching { rec?.release() }
        track = null; rec = null; recThread = null; playThread = null
        if (micChanged) {
            runCatching { audioMgr?.isMicrophoneMute = micWasMuted }
            micChanged = false
        }
        restoreMode(audioMgr)
        runCatching { out?.flush() }
        runCatching { out?.close() }
        runCatching { outPfd?.close() }
        out = null; outPfd = null
        return if (wasRunning) "samples=$recordedSamples peak=$peak inject=$injectStatus" else "no active session"
    }

    // ---------------------------------------------------------------- helpers

    private fun sh(cmd: String): String = try {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text.trim()
    } catch (t: Throwable) {
        "error: ${t.root()}"
    }

    private fun audioManager(): AudioManager {
        audioMgr?.let { return it }
        val ctx = ShellEnv.context
        val am = try {
            AudioManager::class.java.getConstructor(Context::class.java).newInstance(ctx)
        } catch (_: Throwable) {
            ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        }
        audioMgr = am
        return am
    }

    private fun readPcm(pfd: ParcelFileDescriptor): ShortArray {
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { ins ->
            val bytes = ins.readBytes()
            val sa = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(sa)
            return sa
        }
    }

    private fun trackViaManager(am: AudioManager, fmt: AudioFormat): AudioTrack {
        val m = AudioManager::class.java.getMethod("getCallUplinkInjectionAudioTrack", AudioFormat::class.java)
        return m.invoke(am, fmt) as AudioTrack
    }

    private fun recordViaManager(am: AudioManager, fmt: AudioFormat): AudioRecord {
        val m = AudioManager::class.java.getMethod("getCallDownlinkExtractionAudioRecord", AudioFormat::class.java)
        return m.invoke(am, fmt) as AudioRecord
    }

    private fun recordManual(ctx: Context, fmt: AudioFormat, source: Int): AudioRecord {
        val b = AudioRecord.Builder()
        runCatching {
            AudioRecord.Builder::class.java.getMethod("setContext", Context::class.java).invoke(b, ctx)
        }
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        b.setAudioSource(source)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(max(minBuf * 4, 8192))
        return b.build()
    }

    private fun Throwable.root(): String {
        var t: Throwable = this
        while (t is InvocationTargetException && t.cause != null) t = t.cause!!
        return "${t.javaClass.simpleName}: ${t.message}"
    }
}
