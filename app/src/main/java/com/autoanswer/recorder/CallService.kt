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

/**
 * Foreground service that watches call state, decides (schedule + who-to-answer rules) whether to answer,
 * answers (immediately or after N seconds of ringing) and drives the Shizuku service that injects the
 * greeting into the uplink and records. Only calls answered by this app are ever recorded.
 * This app never touches the microphone.
 */
class CallService : Service() {

    companion object {
        private const val CHANNEL = "autoanswer"
        private const val NOTIF_ID = 1
        private const val PCM_RATE = 16000

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, CallService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, CallService::class.java))
        }
    }

    private lateinit var tm: TelephonyManager
    private lateinit var telecom: TelecomManager
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var lastState = TelephonyManager.CALL_STATE_IDLE
    private var answeredByUs = false
    private var sessionActive = false
    private var pending: Runnable? = null
    private var sessionPcm: File? = null

    @Volatile private var incomingNumber: String? = null
    @Volatile private var caller = CallerInfo(null, null, false)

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

        createChannel()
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        runCatching { tm.unregisterTelephonyCallback(callback) }
        runCatching { unregisterReceiver(phoneReceiver) }
        pending?.let { main.removeCallbacks(it) }
        if (sessionActive) endSession()
        CallVolume.restore(this)
        worker.shutdown()
        SessionLog.add("Service stopped")
        super.onDestroy()
    }

    // ------------------------------------------------------------ call logic

    private fun handleState(state: Int) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                if (lastState == TelephonyManager.CALL_STATE_IDLE) {
                    SessionLog.add("Incoming call")
                    scheduleAnswer()
                }
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                cancelPending()
                if (answeredByUs && !sessionActive) beginSession()
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                cancelPending()
                if (sessionActive) endSession()
                answeredByUs = false
                incomingNumber = null
                caller = CallerInfo(null, null, false)
                CallVolume.restore(this)
            }
        }
        lastState = state
    }

    private fun scheduleAnswer() {
        val delay = if (Prefs.delayedMode) Prefs.delaySeconds * 1000L else 400L
        val r = Runnable { answerNow() }
        pending = r
        main.postDelayed(r, delay)
        if (Prefs.delayedMode) SessionLog.add("Will answer in ${Prefs.delaySeconds}s if still ringing")
    }

    private fun cancelPending() {
        pending?.let { main.removeCallbacks(it) }
        pending = null
    }

    /** Applies the schedule and who-to-answer rules, then answers. */
    private fun answerNow() {
        pending = null
        if (lastState != TelephonyManager.CALL_STATE_RINGING) return
        if (CallBridge.voipCall) { SessionLog.add("VoIP call: telephony answer skipped"); return }
        val number = incomingNumber
        worker.execute {
            val c = Callers.resolveNumber(this, number)
            val d = AnswerPolicy.decide(c)
            SessionLog.add("Caller: ${c.describe()} -> ${if (d.answer) "answer" else "leave ringing"} (${d.reason})")
            if (d.answer) main.post { acceptCall(c) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun acceptCall(c: CallerInfo) {
        if (lastState != TelephonyManager.CALL_STATE_RINGING) return
        caller = c
        answeredByUs = true
        try {
            telecom.acceptRingingCall()
        } catch (t: Throwable) {
            SessionLog.add("acceptRingingCall failed: ${t.message}")
        }
        // Fallback through Shizuku if the call is still ringing shortly after.
        main.postDelayed({
            if (answeredByUs && !CallBridge.voipCall && lastState == TelephonyManager.CALL_STATE_RINGING) {
                SessionLog.add("Still ringing -> Shizuku key-event fallback")
                worker.execute { runCatching { ShizukuHelper.service?.answerWithKeyEvent() } }
            }
        }, 1500)
    }

    private fun beginSession() {
        if (CallBridge.voipCall) {
            SessionLog.add("VoIP call: greeting/recording not possible, skipped")
            return
        }
        sessionActive = true
        if (Prefs.silenceCaller) CallVolume.duck(this)
        SessionLog.add("Call answered by app -> starting greeting + recording")
        val c = caller
        worker.execute {
            val svc = ShizukuHelper.awaitService(3000)
            if (svc == null) {
                SessionLog.add("Shizuku service unavailable: no greeting, no recording for this call")
                return@execute
            }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val pcm = File(Recordings.dir(this), "call_$stamp${Callers.fileTag(c)}.pcm")
            sessionPcm = pcm
            val (g, why) = GreetingResolver.resolve(this, c)
            SessionLog.add("Greeting: $why")
            var gp: ParcelFileDescriptor? = null
            var rp: ParcelFileDescriptor? = null
            try {
                if (g != null) gp = ParcelFileDescriptor.open(g, ParcelFileDescriptor.MODE_READ_ONLY)
                rp = ParcelFileDescriptor.open(
                    pcm,
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
                )
                SessionLog.add(svc.startSession(gp, rp, Prefs.muteMic, Prefs.diagnostic, Prefs.audioMode, Prefs.outputType))
            } catch (t: Throwable) {
                SessionLog.add("startSession error: ${t.message}")
            } finally {
                runCatching { gp?.close() }
                runCatching { rp?.close() }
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

    // ------------------------------------------------------------ notification

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Auto-answer", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val mode = if (Prefs.delayedMode) "after ${Prefs.delaySeconds}s of ringing" else "immediately"
        val sched = if (Prefs.scheduleEnabled) " (${AnswerPolicy.fmt(Prefs.scheduleFrom)}-${AnswerPolicy.fmt(Prefs.scheduleTo)})" else ""
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Auto-answer is active")
            .setContentText("Answers calls $mode$sched and records them")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}
