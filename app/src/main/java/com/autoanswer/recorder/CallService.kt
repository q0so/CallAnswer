package com.autoanswer.recorder

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Foreground service that watches call state.
 *
 *  - Incoming call: applies the per-number rules, the schedules and the who-to-answer settings, then answers,
 *    rejects, leaves it ringing or does nothing (manual mode).
 *  - Answered by the app: plays the greeting into the call line (or through the loudspeaker on phones that cannot
 *    inject), records, quiets the caller's voice on this phone, optionally hangs up after the greeting.
 *  - Any call (incoming, outgoing, ongoing): a notification with Play / Pause / Restart / Other greeting, and
 *    optional recording of both sides.
 *
 * This app never touches the microphone itself.
 */
class CallService : Service() {

    companion object {
        private const val CHANNEL = "autoanswer"
        private const val CHANNEL_CTL = "callcontrols"
        private const val NOTIF_ID = 1
        private const val CTL_ID = 2
        private const val PCM_RATE = 16000

        const val ACTION_PLAY_PAUSE = "com.autoanswer.recorder.PLAY_PAUSE"
        const val ACTION_RESTART = "com.autoanswer.recorder.RESTART"
        const val ACTION_PLAY_GREETING = "com.autoanswer.recorder.PLAY_GREETING"
        const val EXTRA_GREETING_ID = "greeting_id"

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, CallService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, CallService::class.java))
        }

        /** Sends a control action to the running service (used by the greeting chooser). */
        fun sendAction(ctx: Context, action: String, greetingId: String? = null) {
            ctx.startService(
                Intent(ctx, CallService::class.java).setAction(action).putExtra(EXTRA_GREETING_ID, greetingId)
            )
        }
    }

    private enum class Act(val label: String) {
        ANSWER("answer"), REJECT("reject"), RING("leave ringing"), MANUAL("manual only")
    }

    private lateinit var tm: TelephonyManager
    private lateinit var telecom: TelecomManager
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var lastState = TelephonyManager.CALL_STATE_IDLE
    private var answeredByUs = false
    private var callActive = false
    private var callIncoming = false
    private var sessionActive = false
    private var pendingEval: Runnable? = null
    private var pendingAnswer: Runnable? = null
    private var sessionPcm: File? = null
    private var watcher: Thread? = null
    private var ctlThread: Thread? = null

    @Volatile private var usedAcoustic = false
    @Volatile private var incomingNumber: String? = null
    @Volatile private var caller = CallerInfo(null, null, false)
    @Volatile private var currentRule: Rule? = null
    @Volatile private var lastGreetingFile: File? = null
    @Volatile private var lastGreetingLabel = ""

    private val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) = handleState(state)
    }

    /** The call-state callback has no number; the PHONE_STATE broadcast carries it when READ_CALL_LOG is granted. */
    private val phoneReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context?, i: Intent?) {
            val n = i?.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
            if (!n.isNullOrBlank()) incomingNumber = n
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        SessionLog.init(this)
        ShizukuHelper.init(this)

        createChannels()
        val n = buildNotification()
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }

        tm = getSystemService(TELEPHONY_SERVICE) as TelephonyManager
        telecom = getSystemService(TELECOM_SERVICE) as TelecomManager
        try {
            tm.registerTelephonyCallback(mainExecutor, callback)
            SessionLog.add("Service started")
        } catch (t: SecurityException) {
            SessionLog.add("READ_PHONE_STATE missing: ${t.message}")
            Prefs.serviceEnabled = false; Prefs.save()
            stopSelf()
            return
        }
        runCatching {
            ContextCompat.registerReceiver(
                this, phoneReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
        }
        // A previous process may have died mid-call with the in-call volume lowered.
        if (tm.callState == TelephonyManager.CALL_STATE_IDLE) CallVolume.restore(this)
        ShizukuHelper.bind()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> ctlPlayPause()
            ACTION_RESTART -> ctlStart(null)
            ACTION_PLAY_GREETING -> ctlStart(intent?.getStringExtra(EXTRA_GREETING_ID))
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { tm.unregisterTelephonyCallback(callback) }
        runCatching { unregisterReceiver(phoneReceiver) }
        cancelPending()
        stopControls()
        if (sessionActive) endSession()
        AcousticPlayer.stop()
        CallVolume.restore(this)
        worker.shutdown()
        SessionLog.add("Service stopped")
        super.onDestroy()
    }

    // ------------------------------------------------------------ call state

    private fun handleState(state: Int) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                if (lastState == TelephonyManager.CALL_STATE_IDLE) {
                    SessionLog.add("Incoming call")
                    callIncoming = true
                    scheduleEvaluate()
                }
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                cancelPending()
                callActive = true
                if (lastState == TelephonyManager.CALL_STATE_IDLE) callIncoming = false   // outgoing call
                if (!sessionActive) beginSession(answeredByUs)
                startControls()
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                cancelPending()
                callActive = false
                stopControls()
                if (sessionActive) endSession()
                AcousticPlayer.stop()
                answeredByUs = false
                callIncoming = false
                incomingNumber = null
                caller = CallerInfo(null, null, false)
                currentRule = null
                lastGreetingFile = null
                lastGreetingLabel = ""
                usedAcoustic = false
                CallVolume.restore(this)
            }
        }
        lastState = state
    }

    private fun cancelPending() {
        pendingEval?.let { main.removeCallbacks(it) }
        pendingAnswer?.let { main.removeCallbacks(it) }
        pendingEval = null
        pendingAnswer = null
    }

    // ------------------------------------------------------------ deciding what to do with a ringing call

    /** Short wait so the caller's number has arrived, then rules / schedules / settings decide. */
    private fun scheduleEvaluate() {
        val r = Runnable { evaluate() }
        pendingEval = r
        main.postDelayed(r, 400)
    }

    private fun evaluate() {
        pendingEval = null
        if (lastState != TelephonyManager.CALL_STATE_RINGING) return
        val number = incomingNumber
        worker.execute {
            val c = Callers.resolveNumber(this, number)
            val rule = Rules.matching(c)
            val (act, why) = decide(c, rule)
            SessionLog.add(
                "Caller: ${c.describe()}" + (rule?.let { " | rule \"${it.name}\"" } ?: "") + " -> ${act.label} ($why)"
            )
            main.post { applyAction(c, rule, act) }
        }
    }

    private fun decide(c: CallerInfo, rule: Rule?): Pair<Act, String> {
        if (Prefs.manualOnly) return Pair(Act.MANUAL, "manual mode")
        when (rule?.action) {
            RuleAction.ANSWER -> return Pair(Act.ANSWER, "rule says answer")
            RuleAction.REJECT -> return Pair(Act.REJECT, "rule says reject")
            RuleAction.RING -> return Pair(Act.RING, "rule says leave ringing")
            RuleAction.MANUAL -> return Pair(Act.MANUAL, "rule says manual")
            else -> { /* no rule, or "normal behaviour": use the general settings */ }
        }
        val d = AnswerPolicy.decide(c)
        if (d.answer) return Pair(Act.ANSWER, d.reason)
        return Pair(if (Prefs.rejectUnanswered) Act.REJECT else Act.RING, d.reason)
    }

    private fun applyAction(c: CallerInfo, rule: Rule?, act: Act) {
        if (lastState != TelephonyManager.CALL_STATE_RINGING) return
        caller = c
        currentRule = rule
        when (act) {
            Act.ANSWER -> {
                val wait = if (Prefs.delayedMode) max(0L, Prefs.delaySeconds * 1000L - 400L) else 0L
                if (Prefs.delayedMode) SessionLog.add("Will answer in ${Prefs.delaySeconds}s if still ringing")
                val r = Runnable { pendingAnswer = null; acceptCall() }
                pendingAnswer = r
                main.postDelayed(r, wait)
            }
            Act.REJECT -> rejectCall()
            Act.RING, Act.MANUAL -> { /* nothing automatic */ }
        }
    }

    @SuppressLint("MissingPermission")
    private fun rejectCall() {
        var ok = false
        try { ok = telecom.endCall() } catch (t: Throwable) { SessionLog.add("endCall failed: ${t.message}") }
        if (ok) {
            SessionLog.add("Call rejected")
        } else {
            SessionLog.add("endCall refused -> END key through Shizuku")
            worker.execute { runCatching { ShizukuHelper.service?.pressKey(6) } }
        }
    }

    @SuppressLint("MissingPermission")
    private fun acceptCall() {
        if (lastState != TelephonyManager.CALL_STATE_RINGING) return
        answeredByUs = true
        try {
            telecom.acceptRingingCall()
        } catch (t: Throwable) {
            SessionLog.add("acceptRingingCall failed: ${t.message}")
        }
        // Some phones (Samsung especially) ignore acceptRingingCall: escalate step by step while it still rings.
        main.postDelayed({ answerFallback(1) }, 1200)
    }

    private fun stillRingingForUs() = answeredByUs && lastState == TelephonyManager.CALL_STATE_RINGING

    private fun answerFallback(step: Int) {
        if (!stillRingingForUs()) return
        when (step) {
            1 -> {
                SessionLog.add("Still ringing -> CALL key through Shizuku")
                worker.execute { runCatching { ShizukuHelper.service?.pressKey(5) } }
            }
            2 -> {
                SessionLog.add("Still ringing -> headset-hook key through Shizuku")
                worker.execute { runCatching { ShizukuHelper.service?.pressKey(79) } }
            }
            3 -> {
                SessionLog.add("Still ringing -> Answer action of the phone app's notification")
                if (!VoipAnswerService.answerDialerNotification()) {
                    SessionLog.add("No answerable call notification found (is Notification access granted?)")
                }
            }
            4 -> {
                if (AnswerAccessibilityService.isRunning) {
                    SessionLog.add("Still ringing -> tapping Answer through accessibility")
                    AnswerAccessibilityService.request(6000, AnswerAccessibilityService.Mode.ANSWER)
                } else {
                    SessionLog.add("Could not answer: turn on the accessibility fallback in Settings > Answering helpers")
                }
                return
            }
            else -> return
        }
        main.postDelayed({ answerFallback(step + 1) }, 1200)
    }

    // ------------------------------------------------------------ session: greeting + recording

    /**
     * Called when the call connects. [auto] = the app answered it: greeting, quiet caller, mic mute, optional hang-up.
     * Otherwise (outgoing / answered by the user) only the recording (if enabled for all calls) starts; the greeting
     * is played later from the notification.
     */
    private fun beginSession(auto: Boolean) {
        val record = if (auto) Prefs.recordMode != RecordMode.OFF else Prefs.recordMode == RecordMode.ALL
        if (!auto && !record) return          // controls only: the Shizuku session starts when Play is pressed
        sessionActive = true
        if (auto && Prefs.silenceCaller) CallVolume.duck(this)
        val kind = if (callIncoming) "Incoming" else "Outgoing"
        SessionLog.add(
            if (auto) "Call answered by app -> starting greeting" + (if (record) " + recording" else "")
            else "$kind call -> recording"
        )
        val c = caller
        val rule = currentRule
        worker.execute {
            val svc = ShizukuHelper.awaitService(3000)
            if (svc == null) {
                SessionLog.add("Shizuku service unavailable: no greeting, no recording for this call")
                return@execute
            }
            val (g, why) = if (auto) GreetingResolver.resolve(this, c, rule) else Pair<File?, String>(null, "")
            if (auto) SessionLog.add("Greeting: $why")
            lastGreetingFile = g
            lastGreetingLabel = why

            var pcm: File? = null
            if (record) {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val dir = if (callIncoming) "in" else "out"
                pcm = File(Recordings.dir(this), "call_${stamp}_$dir${Callers.fileTag(c)}.pcm")
                sessionPcm = pcm
            }
            var gp: ParcelFileDescriptor? = null
            var rp: ParcelFileDescriptor? = null
            val delayMs = (rule?.delaySec ?: Prefs.greetingDelaySec) * 1000
            val gapMs = Prefs.repeatGapSec * 1000
            try {
                if (g != null) gp = ParcelFileDescriptor.open(g, ParcelFileDescriptor.MODE_READ_ONLY)
                if (pcm != null) {
                    rp = ParcelFileDescriptor.open(
                        pcm,
                        ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
                    )
                }
                SessionLog.add(
                    svc.startSession(
                        gp, rp, auto && Prefs.muteMic, Prefs.diagnostic, Prefs.audioMode, Prefs.outputType,
                        delayMs, Prefs.repeatCount, gapMs, Prefs.recordBothSides
                    )
                )
            } catch (t: Throwable) {
                SessionLog.add("startSession error: ${t.message}")
            } finally {
                runCatching { gp?.close() }
                runCatching { rp?.close() }
            }

            if (auto) {
                // The phone cannot send the greeting into the call line (Samsung and some others): use the loudspeaker.
                usedAcoustic = false
                val st = try { svc.playState() } catch (_: Throwable) { 0 }
                if (g != null && st == -1 && Prefs.speakerFallback) {
                    SessionLog.add("Call-line injection is not available -> playing through the loudspeaker (the caller hears it through the microphone)")
                    usedAcoustic = true
                    AcousticPlayer.start(this, g, delayMs.toLong(), Prefs.repeatCount, gapMs.toLong(), "Call")
                } else if (g != null && st == -1) {
                    SessionLog.add("Call-line injection is not available and the speaker fallback is off: the greeting is not played")
                }
                startHangUpWatcher(g != null)
            }
        }
    }

    private fun endSession() {
        sessionActive = false
        worker.execute {
            var summary = "n/a"
            try { summary = ShizukuHelper.service?.stopSession() ?: "no service" }
            catch (t: Throwable) { summary = "stop error: ${t.message}" }
            SessionLog.add("Call ended: $summary")

            val pcm = sessionPcm
            sessionPcm = null
            if (pcm != null && pcm.exists()) {
                if (pcm.length() > PCM_RATE * 2) { // > 1 second of audio
                    val wav = File(pcm.parentFile, pcm.nameWithoutExtension + ".wav")
                    try {
                        WavWriter.pcmToWav(pcm, wav, PCM_RATE)
                        SessionLog.add(Recordings.publish(this, wav))
                    } catch (t: Throwable) {
                        SessionLog.add("WAV write failed: ${t.message}")
                    }
                } else {
                    SessionLog.add("Nothing was recorded (empty capture)")
                }
                pcm.delete()
                Recordings.bump()
            }
        }
    }

    // ------------------------------------------------------------ hang up after the greeting

    private fun engineState(): Int {
        if (usedAcoustic) return AcousticPlayer.state
        return try { ShizukuHelper.service?.playState() ?: 0 } catch (_: Throwable) { 0 }
    }

    /** Ends the call after the greeting has been played (when enabled in Settings). */
    private fun startHangUpWatcher(hasGreeting: Boolean) {
        if (!Prefs.hangUpAfter) return
        if (!hasGreeting) {
            SessionLog.add("Hang-up after greeting: this caller has no greeting, the call is left open")
            return
        }
        watcher = Thread({
            try {
                while (sessionActive) {
                    val st = engineState()
                    if (st == 2) {
                        SessionLog.add("Greeting finished -> hanging up in ${Prefs.hangUpDelaySec}s")
                        Thread.sleep(Prefs.hangUpDelaySec * 1000L)
                        if (sessionActive) main.post { hangUp() }
                        return@Thread
                    }
                    if (st == -1 || st == 0) {
                        SessionLog.add("Greeting did not play (state $st): the call is left open")
                        return@Thread
                    }
                    Thread.sleep(400)
                }
            } catch (_: InterruptedException) {
            }
        }, "hangup-watch").also { it.start() }
    }

    @SuppressLint("MissingPermission")
    private fun hangUp() {
        if (lastState == TelephonyManager.CALL_STATE_IDLE) return
        var ok = false
        try { ok = telecom.endCall() } catch (t: Throwable) { SessionLog.add("endCall failed: ${t.message}") }
        if (ok) {
            SessionLog.add("Call ended by the app")
        } else {
            SessionLog.add("endCall refused -> END key through Shizuku")
            worker.execute { runCatching { ShizukuHelper.service?.pressKey(6) } }
        }
    }

    // ------------------------------------------------------------ call controls (notification)

    private fun startControls() {
        if (!(Prefs.callControls || answeredByUs)) return
        postControls(0)                    // the poll thread below fills in the real state a moment later
        ctlThread?.interrupt()
        ctlThread = Thread({
            try {
                var last = ""
                while (callActive) {
                    val st = engineState()
                    val key = "$st|$lastGreetingLabel"
                    if (key != last) {
                        last = key
                        main.post { if (callActive) postControls(st) }
                    }
                    Thread.sleep(800)
                }
            } catch (_: InterruptedException) {
            }
        }, "ctl-poll").also { it.start() }
    }

    private fun stopControls() {
        ctlThread?.interrupt()
        ctlThread = null
        runCatching { getSystemService(NotificationManager::class.java).cancel(CTL_ID) }
    }

    private fun actionIntent(code: Int, action: String): PendingIntent =
        PendingIntent.getService(
            this, code, Intent(this, CallService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun postControls(state: Int) {
        val title = when {
            answeredByUs -> "Call answered by the app"
            callIncoming -> "Incoming call in progress"
            else -> "Outgoing call"
        }
        val label = lastGreetingLabel.ifBlank { "greeting" }
        val text = when (state) {
            1 -> "Playing: $label"
            3 -> "Paused: $label"
            2 -> "Finished: $label"
            -1 -> "The greeting could not be played on this phone"
            else -> "No greeting playing"
        }
        val playLabel = when (state) { 1 -> "Pause"; 3 -> "Resume"; else -> "Play" }
        val pick = PendingIntent.getActivity(
            this, 13,
            Intent(this, GreetingPickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL_CTL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, playLabel, actionIntent(11, ACTION_PLAY_PAUSE))
            .addAction(0, "Restart", actionIntent(12, ACTION_RESTART))
            .addAction(0, "Other greeting", pick)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(CTL_ID, n) }
    }

    private fun ctlPlayPause() {
        worker.execute {
            when (engineState()) {
                1 -> {
                    if (usedAcoustic) AcousticPlayer.pause() else runCatching { ShizukuHelper.service?.pauseGreeting() }
                }
                3 -> {
                    if (usedAcoustic) AcousticPlayer.resume() else runCatching { ShizukuHelper.service?.resumeGreeting() }
                }
                else -> startManualPlayback(null)
            }
        }
    }

    private fun ctlStart(greetingId: String?) {
        worker.execute { startManualPlayback(greetingId) }
    }

    /** Plays a greeting from the start: the given library greeting, otherwise the last one / the one the rules choose. */
    private fun startManualPlayback(greetingId: String?) {
        val (file, label) = when {
            greetingId != null -> {
                val g = Prefs.greetings.firstOrNull { it.id == greetingId }
                val f = if (g != null) Prefs.greetingFile(this, greetingId).takeIf { it.exists() } else null
                Pair<File?, String>(f, g?.name ?: "")
            }
            lastGreetingFile != null -> Pair<File?, String>(lastGreetingFile, lastGreetingLabel)
            else -> GreetingResolver.resolve(this, caller, currentRule)
        }
        if (file == null) {
            SessionLog.add("No greeting to play (add one in the Greetings page)")
            return
        }
        val svc = ShizukuHelper.awaitService(3000)
        if (svc == null) {
            SessionLog.add("Shizuku service unavailable: cannot play the greeting")
            return
        }
        lastGreetingFile = file
        lastGreetingLabel = label
        ensureSession(svc)
        AcousticPlayer.stop()
        usedAcoustic = false
        val gapMs = Prefs.repeatGapSec * 1000
        var pfd: ParcelFileDescriptor? = null
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            SessionLog.add(svc.playGreeting(pfd, 0, Prefs.repeatCount, gapMs))
        } catch (t: Throwable) {
            SessionLog.add("playGreeting error: ${t.message}")
        } finally {
            runCatching { pfd?.close() }
        }
        val st = try { svc.playState() } catch (_: Throwable) { 0 }
        if (st == -1 && Prefs.speakerFallback) {
            SessionLog.add("Call-line injection is not available -> playing through the loudspeaker")
            usedAcoustic = true
            AcousticPlayer.start(this, file, 0L, Prefs.repeatCount, gapMs.toLong(), "Call")
        }
        val now = engineState()
        main.post { if (callActive) postControls(now) }
    }

    /** Controls-only calls have no Shizuku session yet: start one (no recording, microphone untouched). */
    private fun ensureSession(svc: ICallAudioService) {
        if (sessionActive) return
        sessionActive = true
        try {
            SessionLog.add(
                svc.startSession(null, null, false, false, Prefs.audioMode, Prefs.outputType, 0, 1, 0, false)
            )
        } catch (t: Throwable) {
            SessionLog.add("startSession error: ${t.message}")
        }
    }

    // ------------------------------------------------------------ notifications

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Auto-answer", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_CTL, "Call controls", NotificationManager.IMPORTANCE_LOW))
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val what = when {
            Prefs.manualOnly -> "Manual mode: call controls only"
            Prefs.delayedMode -> "Answers calls after ${Prefs.delaySeconds}s of ringing"
            else -> "Answers calls immediately"
        }
        val sched = if (Prefs.scheduleGate && Prefs.schedules.any { it.enabled }) " (during schedules)" else ""
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Call Answerer is active")
            .setContentText(what + sched)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
