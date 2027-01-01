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
import android.os.SystemClock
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
        private const val CHANNEL_CTL = "callcontrols2"
        private const val CHANNEL_RING = "ringscreen2"
        private const val RING_ID = 3
        private const val NOTIF_ID = 1
        private const val CTL_ID = 2
        private const val PCM_RATE = 16000

        const val ACTION_PLAY_PAUSE = "com.autoanswer.recorder.PLAY_PAUSE"
        const val ACTION_RESTART = "com.autoanswer.recorder.RESTART"
        const val ACTION_PLAY_GREETING = "com.autoanswer.recorder.PLAY_GREETING"
        const val ACTION_TALK = "com.autoanswer.recorder.TALK"
        const val ACTION_RING_ANSWER = "com.autoanswer.recorder.RING_ANSWER"
        const val ACTION_RING_DECLINE = "com.autoanswer.recorder.RING_DECLINE"
        const val EXTRA_GREETING_ID = "greeting_id"

        /** The running service, so the notification listener can tell it about WhatsApp / Telegram calls. */
        @Volatile var instance: CallService? = null
            private set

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
    private var ringThread: Thread? = null
    @Volatile private var voipActive = false
    private var voipApp = ""
    @Volatile private var voipAnsweredByUs = false
    @Volatile private var voipSawRinging = false         // the call rang first (incoming) instead of being started by you
    @Volatile private var voipPendingAnswer = false     // the app pressed Answer; the connected call should be handled as auto-answered
    @Volatile private var voipIncoming = false
    private var voipCaller = CallerInfo(null, null, false)
    private var voipRule: Rule? = null
    private var voipAnswerRunnable: Runnable? = null
    @Volatile private var ringPhase = false
    @Volatile private var ringStartMs = 0L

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
        instance = this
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
            ACTION_TALK -> ctlTalk()
            ACTION_RING_ANSWER -> ownerAnswer()
            ACTION_RING_DECLINE -> ownerDecline()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        runCatching { tm.unregisterTelephonyCallback(callback) }
        runCatching { unregisterReceiver(phoneReceiver) }
        cancelPending()
        stopControls()
        endRingPhase()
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
                val ring = answeredByUs && !sessionActive && shouldRing(currentRule)
                if (ring) beginRing()
                if (!sessionActive) beginSession(answeredByUs, ring)
                if (!ring) startControls()
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                cancelPending()
                callActive = false
                stopControls()
                endRingPhase()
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
    private fun beginSession(auto: Boolean, ring: Boolean = false) {
        val record = if (auto) Prefs.recordMode != RecordMode.OFF else Prefs.recordMode == RecordMode.ALL
        if (!auto && !record) return          // controls only: the Shizuku session starts when Play is pressed
        sessionActive = true
        if (auto && Prefs.silenceCaller) CallVolume.duck(this)
        val kind = if (callIncoming) "Incoming" else "Outgoing"
        SessionLog.add(
            if (auto) {
                "Call answered by app -> " + (if (ring) "ring screen + ring tone" else "starting greeting") +
                    (if (record) " + recording" else "")
            } else "$kind call -> recording"
        )
        val c = caller
        val rule = currentRule
        worker.execute {
            val svc = ShizukuHelper.awaitService(3000)
            if (svc == null) {
                SessionLog.add("Shizuku service unavailable: no greeting, no recording for this call")
                return@execute
            }
            // The owner may already have decided while the Shizuku service was starting: then no ring tone any more.
            val tone = if (ring && ringPhase) toneFile(Prefs.callerToneId) else null
            val (g, why) = when {
                ring -> Pair<File?, String>(tone, if (tone != null) "ring tone" else "no ring tone (silent ringing)")
                auto -> GreetingResolver.resolve(this, c, rule)
                else -> Pair<File?, String>(null, "")
            }
            if (auto) SessionLog.add(if (ring) "Ring: $why" else "Greeting: $why")
            lastGreetingFile = if (ring) null else g
            lastGreetingLabel = if (ring) "" else why

            var pcm: File? = null
            if (record) {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val dir = if (callIncoming) "in" else "out"
                pcm = File(Recordings.dir(this), "call_${stamp}_$dir${Callers.fileTag(c)}.pcm")
                sessionPcm = pcm
            }
            var gp: ParcelFileDescriptor? = null
            var rp: ParcelFileDescriptor? = null
            val delayMs = if (ring) 0 else (rule?.delaySec ?: Prefs.greetingDelaySec) * 1000
            val gapMs = (if (ring) Prefs.ringGapSec else Prefs.repeatGapSec) * 1000
            val repeats = if (ring) (if (Prefs.ringMaxRepeats > 0) Prefs.ringMaxRepeats else 100000) else Prefs.repeatCount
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
                        delayMs, repeats, gapMs, Prefs.recordBothSides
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
                    if (ring) OwnerRinger.stop()               // the loudspeaker already plays the tone for both of you
                    usedAcoustic = true
                    AcousticPlayer.start(this, g, delayMs.toLong(), repeats, gapMs.toLong(), if (ring) "Ring" else "Call")
                } else if (g != null && st == -1) {
                    SessionLog.add("Call-line injection is not available and the speaker fallback is off: nothing is played")
                }
                if (!ring) startHangUpWatcher(g != null)
            }
        }
    }

    // ------------------------------------------------------------ ring screen: the app answered, the owner decides

    private fun shouldRing(rule: Rule?): Boolean = !Prefs.manualOnly && (rule?.ringScreen ?: Prefs.ringEnabled)

    private fun toneFile(id: String?): File? {
        val use = id ?: Prefs.tones.firstOrNull()?.id ?: return null
        val f = Prefs.toneFile(this, use)
        return if (f.exists() && f.length() > 0) f else null
    }

    private fun displayName(c: CallerInfo): String = c.name ?: c.number ?: "Unknown number"

    /** Shows the incoming-call look, rings for the owner and watches the time / repeat limits. */
    private fun beginRing() {
        ringPhase = true
        ringStartMs = SystemClock.elapsedRealtime()
        val c = caller
        SessionLog.add("Ring screen: the call is shown to you as an incoming call")
        RingCall.show(displayName(c), c.number ?: "")
        postRingNotification(c)
        OwnerRinger.start(this)
        ringThread?.interrupt()
        ringThread = Thread({
            try {
                while (ringPhase && (callActive || voipActive)) {
                    val secs = (SystemClock.elapsedRealtime() - ringStartMs) / 1000
                    val timeUp = Prefs.ringMaxSeconds > 0 && secs >= Prefs.ringMaxSeconds
                    val repsDone = Prefs.ringMaxRepeats > 0 && engineState() == 2
                    if (timeUp || repsDone) {
                        main.post { ringTimeout() }
                        return@Thread
                    }
                    Thread.sleep(300)
                }
            } catch (_: InterruptedException) {
            }
        }, "ring-watch").also { it.start() }
    }

    /** Idempotent: stops everything that belongs to the ringing phase. */
    private fun endRingPhase() {
        ringPhase = false
        ringThread?.interrupt()
        ringThread = null
        OwnerRinger.stop()
        RingCall.hide()
        runCatching { getSystemService(NotificationManager::class.java).cancel(RING_ID) }
    }

    private fun ownerAnswer() {
        if (!ringPhase) return
        endRingPhase()
        usedAcoustic = false
        SessionLog.add("You answered: the caller now talks to you")
        worker.execute {
            val svc = ShizukuHelper.service
            runCatching { svc?.stopGreeting() }
            runCatching { svc?.releaseToOwner() }          // microphone back, tone gone
        }
        CallVolume.restore(this)
        startControls()
    }

    private fun ownerDecline() {
        if (!ringPhase) return
        endRingPhase()
        SessionLog.add("You rejected the call -> ${Prefs.rejectAction.title}")
        performEnd(Prefs.rejectAction)
    }

    private fun ringTimeout() {
        if (!ringPhase) return
        endRingPhase()
        SessionLog.add("Ringing time is over -> ${Prefs.ringTimeoutAction.title}")
        performEnd(Prefs.ringTimeoutAction)
    }

    private fun performEnd(action: RingEnd) {
        when (action) {
            RingEnd.HANG_UP -> hangUp()
            RingEnd.AUTO_REPLY -> startAutoReply()
        }
    }

    /** Plays the normal greeting (rule / schedule / contact rules apply), exactly like an ordinary auto-answer. */
    private fun startAutoReply() {
        val c = caller
        val rule = currentRule
        worker.execute {
            val (g, why) = GreetingResolver.resolve(this, c, rule)
            lastGreetingFile = g
            lastGreetingLabel = why
            SessionLog.add("Auto-reply greeting: $why")
            val svc = ShizukuHelper.awaitService(3000)
            if (svc == null || g == null) {
                SessionLog.add(
                    if (svc == null) "Shizuku service unavailable: the auto-reply cannot be played"
                    else "No greeting configured for this caller: the call stays open"
                )
                main.post { startControls() }
                return@execute
            }
            ensureSession(svc, if (voipActive) Prefs.voipKeepMuted else Prefs.muteMic)
            AcousticPlayer.stop()
            usedAcoustic = false
            val delayMs = (rule?.delaySec ?: Prefs.greetingDelaySec) * 1000
            val gapMs = Prefs.repeatGapSec * 1000
            var pfd: ParcelFileDescriptor? = null
            try {
                pfd = ParcelFileDescriptor.open(g, ParcelFileDescriptor.MODE_READ_ONLY)
                SessionLog.add(svc.playGreeting(pfd, delayMs, Prefs.repeatCount, gapMs))
            } catch (t: Throwable) {
                SessionLog.add("playGreeting error: ${t.message}")
            } finally {
                runCatching { pfd?.close() }
            }
            val st = try { svc.playState() } catch (_: Throwable) { 0 }
            if (st == -1 && voipActive) {
                SessionLog.add("The auto-reply could not be injected into this $voipApp call")
            } else if (st == -1 && Prefs.speakerFallback) {
                SessionLog.add("Call-line injection is not available -> playing through the loudspeaker")
                usedAcoustic = true
                AcousticPlayer.start(this, g, delayMs.toLong(), Prefs.repeatCount, gapMs.toLong(), "Call")
            }
            startHangUpWatcher(true)
            main.post { startControls() }
        }
    }

    private fun postRingNotification(c: CallerInfo) {
        val name = displayName(c)
        val person = androidx.core.app.Person.Builder().setName(name).setImportant(true).build()
        val full = PendingIntent.getActivity(
            this, 23,
            Intent(this, IncomingCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, CHANNEL_RING)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(name)
            .setContentText(c.number ?: "Incoming call")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(full)
            .setFullScreenIntent(full, true)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    person, actionIntent(22, ACTION_RING_DECLINE), actionIntent(21, ACTION_RING_ANSWER)
                )
            )
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(RING_ID, n) }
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
        if (voipActive) {
            val ok = VoipAnswerService.hangUpVoip()
            SessionLog.add(
                if (ok) "$voipApp call: hang-up sent"
                else "Could not hang up the $voipApp call (no hang-up button found; the accessibility fallback is off)"
            )
            return
        }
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

    @Volatile private var ctlPopUntil = 0L
    private var warnedNotifications = false

    private fun controlsWanted() = callActive || voipActive

    private fun startControls() {
        if (ringPhase) return                         // the ring screen is showing: no second notification
        if (!(Prefs.callControls || answeredByUs || voipActive)) return
        ctlPopUntil = SystemClock.elapsedRealtime() + 15000
        postControls(0)                    // the poll thread below fills in the real state a moment later
        main.postDelayed({ runCatching { getSystemService(NotificationManager::class.java).cancel(CTL_ID) } }, 15000)
        ctlThread?.interrupt()
        ctlThread = Thread({
            try {
                var last = ""
                while (controlsWanted()) {
                    val st = engineState()
                    val key = "$st|$lastGreetingLabel"
                    if (key != last) {
                        last = key
                        main.post { if (controlsWanted()) postControls(st) }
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
        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm.cancel(CTL_ID) }
        // the always-visible service notification goes back to its normal text
        runCatching { nm.notify(NOTIF_ID, buildNotification()) }
    }

    private fun actionIntent(code: Int, action: String): PendingIntent =
        PendingIntent.getService(
            this, code, Intent(this, CallService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun controlsBuilder(channel: String, state: Int): NotificationCompat.Builder {
        val title = when {
            voipActive && voipAnsweredByUs -> "$voipApp call answered by the app"
            voipActive -> "$voipApp call"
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
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, playLabel, actionIntent(11, ACTION_PLAY_PAUSE))
            .addAction(
                0,
                if (voipActive) "Talk" else "Restart",
                actionIntent(if (voipActive) 14 else 12, if (voipActive) ACTION_TALK else ACTION_RESTART)
            )
            .addAction(0, "Other greeting", pick)
    }

    /**
     * The controls live in TWO notifications: a copy inside the foreground-service notification (it can never be hidden or
     * swiped away, so it is always there) and, for the first seconds of the call, a high-importance copy that pops up.
     */
    private fun postControls(state: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled() && !warnedNotifications) {
            warnedNotifications = true
            SessionLog.add("Notifications are switched off for this app: call controls and the ring screen cannot be shown. Allow them in the phone's app settings.")
        }
        try {
            nm.notify(NOTIF_ID, controlsBuilder(CHANNEL, state).setPriority(NotificationCompat.PRIORITY_LOW).build())
        } catch (t: Throwable) {
            SessionLog.add("Could not update the service notification: ${t.message}")
        }
        if (SystemClock.elapsedRealtime() < ctlPopUntil) {
            try {
                nm.notify(CTL_ID, controlsBuilder(CHANNEL_CTL, state).setPriority(NotificationCompat.PRIORITY_HIGH).build())
            } catch (t: Throwable) {
                SessionLog.add("Could not show the call-controls notification: ${t.message}")
            }
        }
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

    /** "Talk": stop the greeting and give the real microphone back (works for VoIP calls, harmless otherwise). */
    private fun ctlTalk() {
        worker.execute {
            val svc = ShizukuHelper.service
            runCatching { svc?.stopGreeting() }
            runCatching { svc?.releaseToOwner() }
            SessionLog.add("Greeting stopped: your microphone is back in the call")
            main.post { if (controlsWanted()) postControls(0) }
        }
    }

    /**
     * A WhatsApp / Telegram call is RINGING (reported by the notification listener, main thread). Same decision as for a
     * normal call: rules, schedules, who to answer, reject / leave ringing / manual.
     */
    fun onVoipIncoming(app: String, key: String, candidates: List<String>, answer: PendingIntent, decline: PendingIntent?) {
        voipSawRinging = true
        if (!Prefs.voipInject || !Prefs.voipAnswer) return
        if (callActive || voipActive) return
        worker.execute {
            val c = Callers.resolveVoip(this, candidates)
            val rule = Rules.matching(c)
            val (act, why) = decide(c, rule)
            SessionLog.add(
                "$app caller: ${c.describe()}" + (rule?.let { " | rule \"${it.name}\"" } ?: "") + " -> ${act.label} ($why)"
            )
            main.post { applyVoipAction(app, key, c, rule, act, answer, decline) }
        }
    }

    private fun applyVoipAction(app: String, key: String, c: CallerInfo, rule: Rule?, act: Act, answer: PendingIntent, decline: PendingIntent?) {
        if (!VoipAnswerService.isRinging(key)) return           // the caller already gave up
        when (act) {
            Act.ANSWER -> {
                voipCaller = c
                voipRule = rule
                val wait = if (Prefs.delayedMode) Prefs.delaySeconds * 1000L else 400L
                if (Prefs.delayedMode) SessionLog.add("Will answer the $app call in ${Prefs.delaySeconds}s if it is still ringing")
                val r = Runnable {
                    voipAnswerRunnable = null
                    answerVoip(app, key, answer)
                }
                voipAnswerRunnable = r
                main.postDelayed(r, wait)
            }
            Act.REJECT -> rejectVoip(app, decline)
            Act.RING, Act.MANUAL -> { /* nothing automatic */ }
        }
    }

    /** Sends the Answer button of the notification (with background-start permission), then escalates if it keeps ringing. */
    private fun answerVoip(app: String, key: String, pi: PendingIntent) {
        voipPendingAnswer = true                       // from now on a connected call counts as answered by the app
        val ok = sendPending(pi)
        SessionLog.add(if (ok) "$app: Answer action sent" else "$app: Answer action failed")
        main.postDelayed({ voipPendingAnswer = false }, 40000)       // never leave a stale "auto-answered" mark behind
        main.postDelayed({ verifyVoipAnswer(app, key, 1) }, 2500)
    }

    private fun verifyVoipAnswer(app: String, key: String, step: Int) {
        if (voipActive) return                                      // connected: nothing to check
        if (!VoipAnswerService.isRinging(key)) return               // not ringing any more (answered a moment ago, or cancelled)
        if (step == 1) {
            if (AnswerAccessibilityService.isRunning) {
                SessionLog.add("$app: still ringing, trying the accessibility fallback")
                AnswerAccessibilityService.request(8000, AnswerAccessibilityService.Mode.ANSWER)
                main.postDelayed({ verifyVoipAnswer(app, key, 2) }, 9000)
            } else {
                SessionLog.add(
                    "$app: still ringing. Use 'Fix Poco/Xiaomi/Samsung restrictions' in Settings > Answering helpers " +
                        "and enable the accessibility fallback"
                )
            }
        } else {
            SessionLog.add("$app: still ringing after the accessibility fallback (no tappable Answer button found)")
            voipPendingAnswer = false
        }
    }

    private fun rejectVoip(app: String, decline: PendingIntent?) {
        val ok = decline != null && sendPending(decline)
        if (ok) {
            SessionLog.add("$app: Decline action sent")
        } else if (AnswerAccessibilityService.isRunning) {
            SessionLog.add("$app: no Decline action in the notification -> tapping Decline through accessibility")
            AnswerAccessibilityService.request(6000, AnswerAccessibilityService.Mode.DECLINE)
        } else {
            SessionLog.add("$app: cannot reject (no Decline action; the accessibility fallback is off)")
        }
    }

    private fun sendPending(pi: PendingIntent): Boolean = try {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            val opts = android.app.ActivityOptions.makeBasic()
            opts.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            pi.send(this, 0, null, null, null, null, opts.toBundle())
        } else {
            pi.send()
        }
        true
    } catch (t: Throwable) {
        SessionLog.add("PendingIntent.send failed: ${t.javaClass.simpleName}: ${t.message}")
        false
    }

    /** The ringing notification vanished before the app answered (the caller hung up): forget the planned answer. */
    fun onVoipRingEnded(key: String) {
        val r = voipAnswerRunnable ?: return
        main.removeCallbacks(r)
        voipAnswerRunnable = null
        voipPendingAnswer = false
        SessionLog.add("The call was cancelled before the app answered")
    }

    /**
     * A WhatsApp / Telegram call connected or ended (reported by the notification listener, on the main thread).
     * A call the app answered gets the same treatment as a normal auto-answered call (ring screen or greeting, quiet caller,
     * optional hang-up); a call you answered yourself gets the greeting controls.
     */
    fun onVoipCall(active: Boolean, app: String) {
        if (!Prefs.voipInject) return
        if (active) {
            if (voipActive || callActive) return
            // You answered first: the planned automatic answer is cancelled (it would press a stale button).
            voipAnswerRunnable?.let { main.removeCallbacks(it) }
            voipAnswerRunnable = null
            voipActive = true
            voipApp = app
            lastGreetingFile = null
            lastGreetingLabel = ""
            val auto = voipPendingAnswer
            voipPendingAnswer = false
            voipAnsweredByUs = auto
            voipIncoming = auto || voipSawRinging
            voipSawRinging = false
            if (auto) {
                caller = voipCaller
                currentRule = voipRule
                SessionLog.add("$app call answered by the app")
                val ring = shouldRing(currentRule)
                if (ring) beginRing()
                beginVoipAuto(ring)
                if (!ring) startControls()
            } else {
                SessionLog.add("$app call connected: greeting controls are on")
                startControls()
                if (shouldRecordVoip(false)) {
                    worker.execute {
                        val svc = ShizukuHelper.awaitService(3000)
                        if (svc == null) {
                            SessionLog.add("Shizuku service unavailable: this $app call is not recorded")
                        } else {
                            ensureSession(svc, Prefs.voipKeepMuted)
                            startVoipRecordingNow(svc)
                        }
                    }
                }
                if (Prefs.voipAuto) {
                    worker.execute { startManualPlayback(null, Prefs.greetingDelaySec * 1000) }
                }
            }
        } else if (voipActive) {
            voipActive = false
            voipAnsweredByUs = false
            voipIncoming = false
            voipSawRinging = false
            stopControls()
            endRingPhase()
            if (sessionActive) endSession()
            CallVolume.restore(this)
            caller = CallerInfo(null, null, false)
            currentRule = null
            lastGreetingFile = null
            lastGreetingLabel = ""
            SessionLog.add("$app call ended")
        }
    }

    /** Recording of WhatsApp / Telegram calls follows the Recording setting of "Calls & controls". */
    private fun shouldRecordVoip(auto: Boolean): Boolean =
        if (auto) Prefs.recordMode != RecordMode.OFF else Prefs.recordMode == RecordMode.ALL

    /** Starts the recording of the VoIP call that is running (the other person + what the app plays into it). */
    private fun startVoipRecordingNow(svc: ICallAudioService) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = if (voipIncoming) "in" else "out"
        val slug = voipApp.filter { it.isLetterOrDigit() }
        val pcm = File(Recordings.dir(this), "call_${stamp}_${dir}_$slug${Callers.fileTag(caller)}.pcm")
        sessionPcm = pcm
        var rp: ParcelFileDescriptor? = null
        try {
            rp = ParcelFileDescriptor.open(
                pcm,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
            )
            SessionLog.add(svc.startVoipRecording(rp))
        } catch (t: Throwable) {
            SessionLog.add("startVoipRecording error: ${t.message}")
        } finally {
            runCatching { rp?.close() }
        }
    }

    /** Auto-answered VoIP call: ring tone (ring screen) or the greeting, into the call through the virtual microphone. */
    private fun beginVoipAuto(ring: Boolean) {
        sessionActive = true
        if (Prefs.silenceCaller) CallVolume.duck(this)
        val c = caller
        val rule = currentRule
        worker.execute {
            val svc = ShizukuHelper.awaitService(3000)
            if (svc == null) {
                SessionLog.add("Shizuku service unavailable: nothing can be played into this call")
                return@execute
            }
            try {
                SessionLog.add(svc.startVoipSession(Prefs.voipKeepMuted))
            } catch (t: Throwable) {
                SessionLog.add("startVoipSession error: ${t.message}")
                return@execute
            }
            if (shouldRecordVoip(true)) startVoipRecordingNow(svc)
            val tone = if (ring && ringPhase) toneFile(Prefs.callerToneId) else null
            val (g, why) = if (ring) {
                Pair<File?, String>(tone, if (tone != null) "ring tone" else "no ring tone (silent ringing)")
            } else {
                GreetingResolver.resolve(this, c, rule)
            }
            SessionLog.add(if (ring) "Ring: $why" else "Greeting: $why")
            lastGreetingFile = if (ring) null else g
            lastGreetingLabel = if (ring) "" else why
            if (g == null) {
                // nothing to play, but an auto-answered call must still not hear your room
                if (Prefs.voipKeepMuted) runCatching { svc.muteNow() }
                if (!ring) startHangUpWatcher(false)
                return@execute
            }
            val delayMs = if (ring) 0 else (rule?.delaySec ?: Prefs.greetingDelaySec) * 1000
            val gapMs = (if (ring) Prefs.ringGapSec else Prefs.repeatGapSec) * 1000
            val repeats = if (ring) (if (Prefs.ringMaxRepeats > 0) Prefs.ringMaxRepeats else 100000) else Prefs.repeatCount
            var pfd: ParcelFileDescriptor? = null
            try {
                pfd = ParcelFileDescriptor.open(g, ParcelFileDescriptor.MODE_READ_ONLY)
                SessionLog.add(svc.playGreeting(pfd, delayMs, repeats, gapMs))
            } catch (t: Throwable) {
                SessionLog.add("playGreeting error: ${t.message}")
            } finally {
                runCatching { pfd?.close() }
            }
            val st = try { svc.playState() } catch (_: Throwable) { 0 }
            if (st == -1) SessionLog.add("The sound could not be injected into this $voipApp call (needs Android 13+, Shizuku and audio-routing permission)")
            if (!ring) startHangUpWatcher(true)
        }
    }

    private fun ctlStart(greetingId: String?) {
        worker.execute { startManualPlayback(greetingId) }
    }

    /** Plays a greeting from the start: the given library greeting, otherwise the last one / the one the rules choose. */
    private fun startManualPlayback(greetingId: String?, delayMs: Int = 0) {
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
        ensureSession(svc, voipActive && Prefs.voipKeepMuted)
        AcousticPlayer.stop()
        usedAcoustic = false
        val gapMs = Prefs.repeatGapSec * 1000
        var pfd: ParcelFileDescriptor? = null
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            SessionLog.add(svc.playGreeting(pfd, delayMs, Prefs.repeatCount, gapMs))
        } catch (t: Throwable) {
            SessionLog.add("playGreeting error: ${t.message}")
        } finally {
            runCatching { pfd?.close() }
        }
        val st = try { svc.playState() } catch (_: Throwable) { 0 }
        if (st == -1 && voipActive) {
            SessionLog.add("The greeting could not be injected into this $voipApp call (needs Android 13+, Shizuku and the audio-routing permission)")
        } else if (st == -1 && Prefs.speakerFallback) {
            SessionLog.add("Call-line injection is not available -> playing through the loudspeaker")
            usedAcoustic = true
            AcousticPlayer.start(this, file, 0L, Prefs.repeatCount, gapMs.toLong(), "Call")
        }
        val now = engineState()
        main.post { if (controlsWanted()) postControls(now) }
    }

    /** Controls-only calls have no Shizuku session yet: start one (no recording, microphone untouched). */
    private fun ensureSession(svc: ICallAudioService, muteMic: Boolean = false) {
        if (sessionActive) return
        sessionActive = true
        try {
            SessionLog.add(
                if (voipActive) svc.startVoipSession(muteMic)
                else svc.startSession(null, null, muteMic, false, Prefs.audioMode, Prefs.outputType, 0, 1, 0, false)
            )
        } catch (t: Throwable) {
            SessionLog.add("startSession error: ${t.message}")
        }
    }

    // ------------------------------------------------------------ notifications

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        // Older versions used LOW-importance channels: they never pop up and phones tuck them away. New ids replace them.
        runCatching { nm.deleteNotificationChannel("callcontrols") }
        runCatching { nm.deleteNotificationChannel("ringscreen") }
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Auto-answer", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CTL, "Call controls", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)               // silent, but allowed to pop up at the start of a call
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RING, "Incoming call screen", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)               // the app plays its own tone
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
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
