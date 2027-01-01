package com.autoanswer.recorder.shizuku

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Binder
import android.os.Looper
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
        private const val SRC_VOICE_UPLINK = 2
        private const val VOIP_RATE = 48000
        private const val SRC_VOICE_DOWNLINK = 3
        private const val SRC_VOICE_CALL = 4
    }

    @Volatile private var running = false
    @Volatile private var recordedSamples = 0L
    @Volatile private var peak = 0
    @Volatile private var playStateValue = 0          // 0 idle/no greeting, 1 waiting/playing, 2 finished, 3 paused, -1 not playable
    @Volatile private var playGen = 0                 // bumped to stop the current play thread (restart / other greeting / stop)
    @Volatile private var paused = false
    @Volatile private var injectStatus = "none"

    private var audioMgr: AudioManager? = null
    private var greeting = ShortArray(0)
    private var track: AudioTrack? = null
    private var rec: AudioRecord? = null
    private var mixGreeting = true
    private var rec2: AudioRecord? = null              // second recorder when both sides are captured separately
    private var sessMuteMic = false
    private var sessOutputType = -1

    // WhatsApp / Telegram: the greeting goes into the apps' microphone input through an audio policy
    private var voipMode = false
    private var vPolicy: Any? = null
    private var vRecPolicy: Any? = null         // loop-back policy that captures the other person's voice
    private val voipLock = Any()
    private var playData = ShortArray(0)       // what the play thread writes (converted to the track's format)
    private var playRate = RATE
    private var playChannels = 1

    /** One chunk of greeting audio sent into the call, kept so a caller-only recording can be mixed with it. */
    private class Seg(val startRec: Long, val data: ShortArray, val off: Int, val len: Int)
    private val segs = CopyOnWriteArrayList<Seg>()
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
        repeatGapMs: Int,
        bothSides: Boolean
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
            segs.clear()
            playStateValue = 0
            paused = false
            running = true
            sessMuteMic = muteMic
            sessOutputType = outputType
            expectedType = if (outputType > 0) outputType else AudioDeviceInfo.TYPE_TELEPHONY

            note("greeting=${greeting.size / RATE.toFloat()}s start delay=${startDelayMs}ms repeat=${repeatCount}x gap=${repeatGapMs}ms recording=${recordingPcm != null} bothSides=$bothSides")
            applyMode(am, audioMode) { note(it) }

            if (recordingPcm != null) startRecorders(am, ctx, bothSides, diagnostic) { note(it) }

            if (greeting.isNotEmpty()) beginPlayback(startDelayMs, repeatCount.coerceIn(1, 100000), repeatGapMs) { note(it) }
        } catch (t: Throwable) {
            note("startSession error: ${t.root()}")
        }
        return r.toString().trim()
    }

    /** Picks the best recorder this phone offers. [bothSides] = caller and this phone's own voice. */
    private fun startRecorders(am: AudioManager, ctx: Context, bothSides: Boolean, diagnostic: Boolean, note: (String) -> Unit) {
        val recFmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        class Cand(val name: String, val make: () -> Pair<AudioRecord, AudioRecord?>, val mix: Boolean)
        val cands = ArrayList<Cand>()
        fun single(name: String, mix: Boolean, mk: () -> AudioRecord) { cands.add(Cand(name, { Pair(mk(), null) }, mix)) }

        if (diagnostic) {
            note("DIAGNOSTIC: capturing with VOICE_CALL, greeting NOT mixed in. Greeting audible in the file = it reached the call line.")
            single("AudioSource.VOICE_CALL", false) { recordManual(ctx, recFmt, SRC_VOICE_CALL) }
            single("AudioSource.VOICE_DOWNLINK", true) { recordManual(ctx, recFmt, SRC_VOICE_DOWNLINK) }
        } else if (bothSides) {
            // Plain capture sources only: the call-redirection extraction API could mute the other party on this phone.
            single("AudioSource.VOICE_CALL (both sides)", false) { recordManual(ctx, recFmt, SRC_VOICE_CALL) }
            cands.add(Cand(
                "VOICE_DOWNLINK + VOICE_UPLINK (both sides)",
                { Pair(recordManual(ctx, recFmt, SRC_VOICE_DOWNLINK), recordManual(ctx, recFmt, SRC_VOICE_UPLINK)) },
                false
            ))
            single("AudioSource.VOICE_DOWNLINK (caller only)", true) { recordManual(ctx, recFmt, SRC_VOICE_DOWNLINK) }
        } else {
            single("AudioManager.getCallDownlinkExtractionAudioRecord", true) { recordViaManager(am, recFmt) }
            single("AudioSource.VOICE_DOWNLINK", true) { recordManual(ctx, recFmt, SRC_VOICE_DOWNLINK) }
            single("AudioSource.VOICE_CALL", false) { recordManual(ctx, recFmt, SRC_VOICE_CALL) }
        }

        for (c in cands) {
            var a: AudioRecord? = null
            var b: AudioRecord? = null
            try {
                val pair = c.make()
                a = pair.first
                b = pair.second
                a.startRecording()
                b?.startRecording()
                val bad = a.recordingState != AudioRecord.RECORDSTATE_RECORDING ||
                    (b != null && b.recordingState != AudioRecord.RECORDSTATE_RECORDING)
                if (bad) {
                    runCatching { a.release() }; runCatching { b?.release() }
                    note("recorder ${c.name}: did not start")
                    continue
                }
                rec = a; rec2 = b; mixGreeting = c.mix
                note("recorder=${c.name}")
                break
            } catch (t: Throwable) {
                runCatching { a?.release() }; runCatching { b?.release() }
                note("recorder ${c.name} failed: ${t.root()}")
            }
        }
        val first = rec
        if (first == null) {
            note("WARNING: no call recorder could be created on this device")
        } else {
            val second = rec2
            recThread = Thread({ recordLoop(first, second) }, "rec").also { it.start() }
        }
    }

    /**
     * Opens the uplink track if needed and starts the play thread. Caller must hold the service lock.
     * The phone microphone is muted only when the greeting really goes through the call line, and only for
     * automatic sessions; otherwise the microphone stays open (own voice in an ongoing call, speaker fallback).
     */
    private fun beginPlayback(delayMs: Int, repeats: Int, gapMs: Int, note: (String) -> Unit) {
        playGen++
        if (greeting.isEmpty()) { playStateValue = 0; return }
        if (voipMode) { beginVoipPlayback(delayMs, repeats, gapMs, note); return }
        val am = audioManager()
        val ctx = ShellEnv.context
        val interceptable = try {
            AudioManager::class.java.getMethod("isPstnCallAudioInterceptable").invoke(am).toString()
        } catch (_: Throwable) { "unknown" }
        if (interceptable == "false") {
            note("pstnCallAudioInterceptable=false -> this phone cannot inject audio into the call line")
            injectStatus = "unsupported"
            playStateValue = -1
            return
        }
        if (track == null) {
            track = openUplink(am, ctx, RATE, 1, sessOutputType) { note(it) }
            if (track == null) {
                note("WARNING: could not route to output type $expectedType -> greeting NOT played on the call line")
                injectStatus = "BLOCKED: not routed to output type $expectedType; nothing was played"
                playStateValue = -1
                return
            }
            note("injector ready (output type $expectedType)")
            if (sessMuteMic && !micChanged) {
                try {
                    micWasMuted = am.isMicrophoneMute
                    am.isMicrophoneMute = true
                    micChanged = true
                    note("microphone muted")
                } catch (t: Throwable) { note("mic mute failed: ${t.root()}") }
            }
        } else {
            runCatching { track?.pause(); track?.flush(); track?.play() }     // drop what is still queued
        }
        val t = track ?: return
        val g = playGen
        paused = false
        playStateValue = 1            // set here, not in the thread, so the app never sees a gap
        playThread = Thread({ playLoop(t, delayMs, repeats, gapMs, g) }, "play").also { it.start() }
    }

    @Synchronized
    override fun playGreeting(greetingPcm: ParcelFileDescriptor?, startDelayMs: Int, repeatCount: Int, repeatGapMs: Int): String {
        val r = StringBuilder()
        fun note(s: String) { r.append(s).append('\n') }
        if (!running) return "no active session"
        try {
            playGen++                                  // stop the previous play thread first
            greeting = greetingPcm?.let { readPcm(it) } ?: ShortArray(0)
            note("play greeting ${greeting.size / RATE.toFloat()}s from the start")
            beginPlayback(startDelayMs, repeatCount.coerceIn(1, 100000), repeatGapMs) { note(it) }
        } catch (t: Throwable) {
            note("playGreeting error: ${t.root()}")
        }
        return r.toString().trim()
    }

    // ---------------------------------------------------------------- WhatsApp / Telegram

    @Synchronized
    override fun startVoipSession(keepMuted: Boolean): String {
        stopInternal()
        greeting = ShortArray(0)
        segs.clear()
        playStateValue = 0
        paused = false
        sessMuteMic = keepMuted
        running = true
        voipMode = true
        return "VoIP session ready: the audio policy is created when a greeting starts"
    }

    private fun beginVoipPlayback(delayMs: Int, repeats: Int, gapMs: Int, note: (String) -> Unit) {
        if (track == null) {
            track = openVoipTrack(note)
            if (track == null) {
                injectStatus = "BLOCKED: the virtual microphone could not be created (see the log lines above)"
                playStateValue = -1
                return
            }
            note("virtual microphone ready")
        } else {
            runCatching { track?.pause(); track?.flush(); track?.play() }
        }
        val t = track ?: return
        playRate = VOIP_RATE
        playChannels = t.channelCount.coerceIn(1, 2)
        playData = convertForVoip(greeting, playChannels)
        val g = playGen
        paused = false
        playStateValue = 1
        playThread = Thread({ playLoop(t, delayMs, repeats, gapMs, g) }, "play").also { it.start() }
    }

    /** 16 kHz mono PCM -> 48 kHz (linear interpolation), duplicated into [channels] channels. */
    private fun convertForVoip(src: ShortArray, channels: Int): ShortArray {
        val n = src.size
        val out = ShortArray(n * 3 * channels)
        var o = 0
        for (i in 0 until n) {
            val a = src[i].toInt()
            val b = if (i + 1 < n) src[i + 1].toInt() else a
            for (k in 0 until 3) {
                val v = (a + (b - a) * k / 3).toShort()
                for (c in 0 until channels) out[o++] = v
            }
        }
        return out
    }

    /**
     * Registers a loop-back "injector" audio policy that replaces the microphone input of every app that records with the
     * usual capture presets (VoIP apps use VOICE_COMMUNICATION), and returns the AudioTrack that feeds it.
     * Everything goes through reflection: these are system APIs. Needs MODIFY_AUDIO_ROUTING (the shell has it), Android 13+.
     */
    private fun openVoipTrack(note: (String) -> Unit): AudioTrack? {
        // AudioPolicy.createAudioTrackSource() checks MODIFY_AUDIO_ROUTING with checkCallingOrSelfPermission. While a call from the
        // app is being handled, "the caller" is the app (which has no such permission) -> null. Act as this process (shell) instead.
        val token = Binder.clearCallingIdentity()
        try {
            return openVoipTrackInner(note)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun openVoipTrackInner(note: (String) -> Unit): AudioTrack? {
        closeVoip()
        try {
            val am = audioManager()
            val ctx = ShellEnv.context

            fun attrs(preset: Int): AudioAttributes {
                val b = AudioAttributes.Builder()
                AudioAttributes.Builder::class.java.getDeclaredMethod("setCapturePreset", Int::class.javaPrimitiveType).invoke(b, preset)
                return b.build()
            }

            val ruleBuilderCls = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val rb = ruleBuilderCls.getDeclaredConstructor().newInstance()
            try {
                // MIX_ROLE_INJECTOR = 1 (Android 13+)
                ruleBuilderCls.getDeclaredMethod("setTargetMixRole", Int::class.javaPrimitiveType).invoke(rb, 1)
            } catch (t: Throwable) {
                note("setTargetMixRole not available (Android 13 or newer is required): ${t.root()}")
            }
            val addRule = ruleBuilderCls.getDeclaredMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
            // RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET = 1 << 1 ; DEFAULT, MIC, CAMCORDER, VOICE_RECOGNITION, VOICE_COMMUNICATION, UNPROCESSED
            for (preset in intArrayOf(0, 1, 5, 6, 7, 9)) addRule.invoke(rb, 1 shl 1, attrs(preset))
            val rule = ruleBuilderCls.getDeclaredMethod("build").invoke(rb) ?: error("no mixing rule")

            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(VOIP_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val mixBuilderCls = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val mb = mixBuilderCls.getDeclaredConstructor(rule.javaClass).newInstance(rule)
            mixBuilderCls.getDeclaredMethod("setFormat", AudioFormat::class.java).invoke(mb, fmt)
            mixBuilderCls.getDeclaredMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mb, 1 shl 1)   // ROUTE_FLAG_LOOP_BACK
            val mix = mixBuilderCls.getDeclaredMethod("build").invoke(mb) ?: error("no audio mix")

            val policyBuilderCls = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val pb = policyBuilderCls.getDeclaredConstructor(Context::class.java).newInstance(ctx)
            runCatching { policyBuilderCls.getDeclaredMethod("setLooper", Looper::class.java).invoke(pb, Looper.getMainLooper()) }
            policyBuilderCls.getDeclaredMethod("addMix", mix.javaClass).invoke(pb, mix)
            val policy = policyBuilderCls.getDeclaredMethod("build").invoke(pb) ?: error("no audio policy")

            val code = AudioManager::class.java.getDeclaredMethod("registerAudioPolicy", policy.javaClass).invoke(am, policy) as Int
            if (code != 0) {
                note("registerAudioPolicy failed (code $code): MODIFY_AUDIO_ROUTING is missing or Android is older than 13")
                return null
            }
            vPolicy = policy
            val status = runCatching { policy.javaClass.getDeclaredMethod("getStatus").invoke(policy) }.getOrNull()
            note("audio policy status=$status (2 = registered)")
            val t = policy.javaClass.getDeclaredMethod("createAudioTrackSource", mix.javaClass).invoke(policy, mix) as? AudioTrack
            if (t == null) {
                note("createAudioTrackSource returned nothing: the policy is not ready or MODIFY_AUDIO_ROUTING is not granted to the shell on this phone")
                closeVoip()
                return null
            }
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                note("the injection track did not initialise (state ${t.state})")
                runCatching { t.release() }
                closeVoip()
                return null
            }
            t.setVolume(1f)
            t.play()
            note("audio policy registered: microphone capture of VoIP apps now reads the greeting (${t.channelCount} ch)")
            return t
        } catch (t: Throwable) {
            note("virtual microphone failed: ${t.root()}")
            closeVoip()
            return null
        }
    }

    // ---------------------------------------------------------------- recording a WhatsApp / Telegram call

    @Synchronized
    override fun startVoipRecording(recordingPcm: ParcelFileDescriptor?): String {
        val r = StringBuilder()
        fun note(s: String) { r.append(s).append('\n') }
        if (!running || !voipMode) return "no VoIP session"
        if (recordingPcm == null) return "no recording file"
        try {
            outPfd = recordingPcm
            out = FileOutputStream(recordingPcm.fileDescriptor)
            recordedSamples = 0
            peak = 0
            segs.clear()
            val sink = openVoipSink { note(it) }
            if (sink == null) {
                note("WARNING: the other person's voice cannot be captured on this phone: this call is not recorded")
                runCatching { out?.close() }
                out = null
                outPfd = null
            } else {
                rec = sink
                rec2 = null
                mixGreeting = true                 // the greeting / ring tone sent into the call is added to the recording
                recThread = Thread({ voipRecordLoop(sink) }, "rec").also { it.start() }
                note("recording the call: the other person + what the app plays into it (not your own voice)")
            }
        } catch (t: Throwable) {
            note("startVoipRecording error: ${t.root()}")
        }
        return r.toString().trim()
    }

    private fun openVoipSink(note: (String) -> Unit): AudioRecord? {
        val token = Binder.clearCallingIdentity()      // same reason as in openVoipTrack
        try {
            return openVoipSinkInner(note)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun openVoipSinkInner(note: (String) -> Unit): AudioRecord? {
        closeVoipRec()
        try {
            val am = audioManager()
            val ctx = ShellEnv.context
            val ruleBuilderCls = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val rb = ruleBuilderCls.getDeclaredConstructor().newInstance()
            val addRule = ruleBuilderCls.getDeclaredMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
            // RULE_MATCH_ATTRIBUTE_USAGE = 1: everything played with the voice-communication usage (WhatsApp / Telegram call audio)
            for (usage in intArrayOf(AudioAttributes.USAGE_VOICE_COMMUNICATION, AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING)) {
                addRule.invoke(rb, 1, AudioAttributes.Builder().setUsage(usage).build())
            }
            val rule = ruleBuilderCls.getDeclaredMethod("build").invoke(rb) ?: error("no mixing rule")

            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(VOIP_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val mixBuilderCls = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val mb = mixBuilderCls.getDeclaredConstructor(rule.javaClass).newInstance(rule)
            mixBuilderCls.getDeclaredMethod("setFormat", AudioFormat::class.java).invoke(mb, fmt)
            // ROUTE_FLAG_RENDER | ROUTE_FLAG_LOOP_BACK = 3: copy the audio into the capture AND let it play normally
            mixBuilderCls.getDeclaredMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mb, 3)
            val mix = mixBuilderCls.getDeclaredMethod("build").invoke(mb) ?: error("no audio mix")

            val policyBuilderCls = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val pb = policyBuilderCls.getDeclaredConstructor(Context::class.java).newInstance(ctx)
            runCatching { policyBuilderCls.getDeclaredMethod("setLooper", Looper::class.java).invoke(pb, Looper.getMainLooper()) }
            policyBuilderCls.getDeclaredMethod("addMix", mix.javaClass).invoke(pb, mix)
            val policy = policyBuilderCls.getDeclaredMethod("build").invoke(pb) ?: error("no audio policy")

            val code = AudioManager::class.java.getDeclaredMethod("registerAudioPolicy", policy.javaClass).invoke(am, policy) as Int
            if (code != 0) {
                note("recording policy: registerAudioPolicy failed (code $code)")
                return null
            }
            vRecPolicy = policy
            val sink = policy.javaClass.getDeclaredMethod("createAudioRecordSink", mix.javaClass).invoke(policy, mix) as? AudioRecord
            if (sink == null) {
                note("createAudioRecordSink returned nothing (this phone does not allow capturing call playback)")
                closeVoipRec()
                return null
            }
            sink.startRecording()
            if (sink.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                note("the capture of the call audio did not start")
                runCatching { sink.release() }
                closeVoipRec()
                return null
            }
            note("call-audio capture ready (loop-back on the voice-communication usage)")
            return sink
        } catch (t: Throwable) {
            note("call-audio capture failed: ${t.root()}")
            closeVoipRec()
            return null
        }
    }

    private fun unregisterPolicy(p: Any) {
        val am = audioMgr
        try {
            AudioManager::class.java.getDeclaredMethod("unregisterAudioPolicyAsync", p.javaClass).invoke(am, p)
        } catch (_: Throwable) {
            runCatching { AudioManager::class.java.getDeclaredMethod("unregisterAudioPolicy", p.javaClass).invoke(am, p) }
        }
    }

    private fun closeVoipRec() {
        synchronized(voipLock) {
            vRecPolicy?.let { unregisterPolicy(it) }
            vRecPolicy = null
        }
    }

    /** The captured call audio arrives at 48 kHz: average each group of three samples down to the 16 kHz of the recording. */
    private fun voipRecordLoop(sink: AudioRecord) {
        val raw = ShortArray(VOIP_RATE / 10)
        val buf = ShortArray(RATE / 10)
        val bytes = ByteArray(buf.size * 2)
        while (running) {
            val n = try { sink.read(raw, 0, raw.size) } catch (_: Throwable) { -1 }
            if (n < 0) break
            if (n < 3) continue
            val m = n / 3
            for (i in 0 until m) {
                val sum = raw[3 * i] + raw[3 * i + 1] + raw[3 * i + 2]
                buf[i] = (sum / 3).toShort()
            }
            if (!emit(buf, m, bytes)) break
        }
    }

    /** Gives the real microphone back to the apps. Safe to call at any time and from any thread. */
    private fun closeVoip() {
        synchronized(voipLock) {
            val p = vPolicy
            if (voipMode) {
                runCatching { track?.stop() }
                runCatching { track?.release() }
                track = null
            }
            if (p != null) unregisterPolicy(p)
            vPolicy = null
        }
    }

    @Synchronized
    override fun muteNow() {
        if (!running || !voipMode || track != null) return
        track = openVoipTrack { }
        track?.setVolume(1f)
    }

    override fun pauseGreeting() {
        if (playStateValue != 1) return
        paused = true
        playStateValue = 3
        runCatching { track?.pause() }
    }

    override fun stopGreeting() {
        playGen++
        paused = false
        playStateValue = 0
        runCatching { track?.pause(); track?.flush(); track?.play() }
    }

    @Synchronized
    override fun releaseToOwner() {
        playGen++
        paused = false
        playStateValue = 0
        sessMuteMic = false
        if (voipMode) closeVoip()
        runCatching { track?.pause(); track?.flush() }
        if (micChanged) {
            runCatching { audioMgr?.isMicrophoneMute = micWasMuted }
            micChanged = false
        }
        restoreMode(audioMgr)
    }

    override fun resumeGreeting() {
        if (playStateValue != 3) return
        paused = false
        playStateValue = 1
        runCatching { track?.play() }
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
        step("full-screen call notification", "cmd appops set $pkg USE_FULL_SCREEN_INTENT allow")
        for (perm in listOf("POST_NOTIFICATIONS", "READ_PHONE_STATE", "ANSWER_PHONE_CALLS", "READ_CONTACTS", "READ_CALL_LOG")) {
            step("permission $perm", "pm grant $pkg android.permission.$perm")
        }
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

    private fun recordLoop(ar: AudioRecord, ar2: AudioRecord?) {
        val buf = ShortArray(RATE / 10)
        val buf2 = if (ar2 != null) ShortArray(RATE / 10) else null
        val bytes = ByteArray(buf.size * 2)
        while (running) {
            val n = try { ar.read(buf, 0, buf.size) } catch (_: Throwable) { -1 }
            if (n < 0) break
            if (n == 0) continue
            if (ar2 != null && buf2 != null) {          // both sides captured separately: add them
                val n2 = try { ar2.read(buf2, 0, n) } catch (_: Throwable) { -1 }
                for (i in 0 until max(n2, 0)) {
                    val sum = buf[i] + buf2[i]
                    buf[i] = max(-32768, min(32767, sum)).toShort()
                }
            }
            if (!emit(buf, n, bytes)) break
        }
    }

    /** Adds the greeting segments (when the capture does not contain them), writes [n] samples to the file. */
    private fun emit(buf: ShortArray, n: Int, bytes: ByteArray): Boolean {
        if (mixGreeting && segs.isNotEmpty()) {
            for (sg in segs) {
                val base = recordedSamples - sg.startRec
                if (base >= sg.len || base + n <= 0) continue
                for (i in 0 until n) {
                    val gi = base + i
                    if (gi >= 0 && gi < sg.len) {
                        val sum = buf[i] + sg.data[sg.off + gi.toInt()]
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
        try { out?.write(bytes, 0, n * 2) } catch (_: Throwable) { return false }
        recordedSamples += n
        return true
    }

    private fun alive(g: Int) = running && g == playGen

    /** Sleeps up to [ms]; time does not count while paused. Returns false when this play thread must stop. */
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

    /**
     * The track was already verified (routed + playing at volume 0) by openUplink.
     * Waits the start delay, then plays the greeting [repeats] times with [gapMs] between plays.
     * [g] identifies this thread: restart / another greeting / end of session make [alive] false and it exits.
     */
    private fun playLoop(t: AudioTrack, delayMs: Int, repeats: Int, gapMs: Int, g: Int) {
        val voip = voipMode
        val src16 = greeting                                   // the original 16 kHz greeting (for the recording mix)
        val data = if (voip) playData else greeting
        val rate = if (voip) playRate else RATE
        val ch = if (voip) playChannels else 1
        try {
            injectStatus = "waiting ${delayMs}ms before the greeting"
            if (!sleepAlive(delayMs.toLong(), g)) return
            t.setVolume(1f)
            val drainMs = t.bufferSizeInFrames.toLong() * 1000 / rate + 300     // upper bound for the queued audio to leave
            val chunk = rate / 10 * ch
            for (n in 1..repeats) {
                if (!alive(g)) return
                injectStatus = "${if (voip) "virtual microphone" else "uplink"} OK (output type $expectedType), greeting $n/$repeats"
                var off = 0
                while (alive(g) && off < data.size) {
                    if (paused) { Thread.sleep(50); continue }
                    val len = min(chunk, data.size - off)
                    if (!voip) segs.add(Seg(recordedSamples, data, off, len))
                    else if (out != null) segs.add(Seg(recordedSamples, src16, off / (3 * ch), len / (3 * ch)))
                    val w = t.write(data, off, len)
                    if (w < 0) break
                    off += w
                }
                segs.removeIf { it.startRec + RATE * 8L < recordedSamples }
                if (!sleepAlive(drainMs, g)) return
                if (n < repeats && !sleepAlive(gapMs.toLong(), g)) return
            }
            if (alive(g)) {
                injectStatus = "greeting done"
                playStateValue = 2
                if (voip && !sessMuteMic) closeVoip()   // greeting over: the real microphone is back (unless it must stay silent)
            }
        } catch (_: Throwable) {
        }
    }

    // ---------------------------------------------------------------- teardown

    private fun stopInternal(): String {
        val wasRunning = running
        running = false
        playGen++
        paused = false
        closeVoip()
        voipMode = false
        runCatching { rec?.stop() }
        runCatching { rec2?.stop() }
        runCatching { recThread?.join(2000) }
        runCatching { playThread?.join(2000) }
        runCatching { track?.stop() }
        runCatching { track?.release() }
        runCatching { rec?.release() }
        runCatching { rec2?.release() }
        rec2 = null
        closeVoipRec()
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
