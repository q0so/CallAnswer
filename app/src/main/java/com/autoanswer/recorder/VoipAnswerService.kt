package com.autoanswer.recorder

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.Executors

/**
 * Answers incoming WhatsApp / Telegram calls by triggering the "Answer" action of their call notification,
 * then plays the greeting through the loudspeaker (these calls cannot be injected into) and can hang up afterwards.
 *
 * Answer layers, in order: (1) the notification's answer action sent with background-start permission,
 * (2) the optional accessibility fallback that taps the on-screen Answer button.
 *
 * The same listener is also used by [CallService] as a last-resort way to press "Answer" in the phone app's
 * incoming-call notification (some Samsung phones ignore the normal answer API).
 */
class VoipAnswerService : NotificationListenerService() {

    companion object {
        @Volatile private var instance: VoipAnswerService? = null

        /** Fires the Answer action of the phone app's incoming-call notification. Returns false if there is none. */
        fun answerDialerNotification(): Boolean = instance?.answerDialer() ?: false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val pending = HashMap<String, Runnable>()
    private val handled = HashSet<String>()
    private val logged = HashSet<String>()
    private val deciding = HashSet<String>()      // decision running on the worker thread (avoids double scheduling)
    private val callers = HashMap<String, CallerInfo>()
    private val greeted = HashSet<String>()       // calls whose greeting session has been started

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        SessionLog.init(this)
    }

    override fun onDestroy() {
        instance = null
        worker.shutdown()
        super.onDestroy()
    }

    override fun onListenerConnected() {
        instance = this
        SessionLog.add("Notification listener connected")
    }

    override fun onListenerDisconnected() {
        instance = null
        SessionLog.add("Notification listener disconnected, asking the system to rebind")
        try { NotificationListenerService.requestRebind(ComponentName(this, VoipAnswerService::class.java)) } catch (_: Throwable) {}
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val app = VoipApps.of(sbn.packageName) ?: return
        val n = sbn.notification ?: return
        val chan = n.channelId.orEmpty()
        val callish = n.category == Notification.CATEGORY_CALL ||
            chan.contains("call", ignoreCase = true) || chan.contains("voip", ignoreCase = true)
        if (!callish) return

        val answer = findAnswer(n)
        val key = sbn.key
        if (logged.add(key)) SessionLog.add(describe(app, n, answer != null))

        CallBridge.voipCall = true          // telephony greeting/recording must stay out of VoIP calls
        if (answer == null) return          // ongoing call (no Answer button)
        if (!app.enabled()) return
        if (key in handled || key in pending || key in deciding) return
        deciding.add(key)

        val candidates = callerCandidates(n)
        worker.execute {
            val caller = Callers.resolveVoip(this, candidates)
            val d = AnswerPolicy.decide(caller)
            SessionLog.add("${app.name} caller: ${caller.describe()} -> ${if (d.answer) "answer" else "ignore"} (${d.reason})")
            main.post {
                deciding.remove(key)
                if (!d.answer) { handled.add(key); return@post }
                callers[key] = caller
                val delay = if (Prefs.delayedMode) Prefs.delaySeconds * 1000L else 400L
                val r = Runnable {
                    pending.remove(key)
                    handled.add(key)
                    val ok = fire(answer)
                    SessionLog.add(if (ok) "${app.name}: Answer action sent" else "${app.name}: Answer action failed")
                    main.postDelayed({ verify(key, app) }, 2500)
                }
                pending[key] = r
                main.postDelayed(r, delay)
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        pending.remove(sbn.key)?.let { main.removeCallbacks(it) }
        deciding.remove(sbn.key)
        handled.remove(sbn.key)
        logged.remove(sbn.key)
        callers.remove(sbn.key)
        greeted.remove(sbn.key)
        if (VoipApps.of(sbn.packageName) != null && !anyVoipCallActive()) {
            CallBridge.voipCall = false
            // The call is over: stop a greeting that may still be playing and give the in-call volume back.
            AcousticPlayer.stop()
            CallVolume.restore(this)
        }
    }

    private fun anyVoipCallActive(): Boolean = try {
        activeNotifications.any {
            VoipApps.of(it.packageName) != null && it.notification.category == Notification.CATEGORY_CALL
        }
    } catch (_: Throwable) { false }

    // ------------------------------------------------------------------ answering

    /** Sends the PendingIntent; on Android 14+ the sender must opt in to start an activity from the background. */
    private fun fire(pi: PendingIntent): Boolean = try {
        if (Build.VERSION.SDK_INT >= 34) {
            val opts = ActivityOptions.makeBasic()
            opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            pi.send(this, 0, null, null, null, null, opts.toBundle())
        } else {
            pi.send()
        }
        true
    } catch (t: Throwable) {
        SessionLog.add("PendingIntent.send failed: ${t.javaClass.simpleName}: ${t.message}")
        false
    }

    /** Still ringing after the action was sent -> escalate to the accessibility fallback. */
    private fun verify(key: String, app: VoipApps.App) {
        if (!stillRinging(key)) {
            SessionLog.add("${app.name}: call answered")
            onVoipAnswered(key, app)
            return
        }
        if (AnswerAccessibilityService.isRunning) {
            SessionLog.add("${app.name}: still ringing, trying the accessibility fallback")
            AnswerAccessibilityService.request(8000, AnswerAccessibilityService.Mode.ANSWER)
            main.postDelayed({
                if (stillRinging(key)) {
                    SessionLog.add("${app.name}: still ringing after the fallback (nothing tappable found)")
                } else {
                    SessionLog.add("${app.name}: call answered by the fallback")
                    onVoipAnswered(key, app)
                }
            }, 9000)
        } else {
            SessionLog.add(
                "${app.name}: still ringing. Open Settings > WhatsApp & Telegram calls and use " +
                    "'Fix Poco/Xiaomi/Samsung restrictions' to enable the fallback"
            )
        }
    }

    private fun stillRinging(key: String): Boolean = try {
        val n = activeNotifications.firstOrNull { it.key == key }?.notification
        n != null && findAnswer(n) != null
    } catch (_: Throwable) { false }

    // ------------------------------------------------------------------ greeting in the answered call

    private fun onVoipAnswered(key: String, app: VoipApps.App) {
        if (!greeted.add(key)) return
        val caller = callers[key] ?: CallerInfo(null, null, false)
        if (Prefs.silenceCaller) CallVolume.duck(this)
        if (!Prefs.voipGreeting) {
            SessionLog.add("${app.name}: greeting in VoIP calls is switched off")
            return
        }
        val (file, why) = GreetingResolver.resolve(this, caller)
        SessionLog.add("${app.name} greeting: $why")
        if (file == null) return
        AcousticPlayer.start(
            ctx = this,
            pcm = file,
            delayMs = Prefs.greetingDelaySec * 1000L,
            repeats = Prefs.repeatCount,
            gapMs = Prefs.repeatGapSec * 1000L,
            waitForConnect = true,
            tag = app.name,
        ) {
            if (Prefs.hangUpAfter) {
                SessionLog.add("${app.name}: greeting finished, hanging up in ${Prefs.hangUpDelaySec}s")
                main.postDelayed({ hangUpVoip(app) }, Prefs.hangUpDelaySec * 1000L)
            }
        }
    }

    private fun hangUpVoip(app: VoipApps.App) {
        try {
            for (sbn in activeNotifications) {
                if (VoipApps.of(sbn.packageName) == null) continue
                val pi = findHangUp(sbn.notification) ?: continue
                if (fire(pi)) {
                    SessionLog.add("${app.name}: hang-up action sent")
                    return
                }
            }
        } catch (t: Throwable) {
            SessionLog.add("${app.name}: hang-up via notification failed: ${t.message}")
        }
        if (AnswerAccessibilityService.isRunning) {
            SessionLog.add("${app.name}: no hang-up action in the notification, trying the accessibility fallback")
            AnswerAccessibilityService.request(6000, AnswerAccessibilityService.Mode.HANGUP)
        } else {
            SessionLog.add("${app.name}: could not hang up (no hang-up action, accessibility fallback is off)")
        }
    }

    // ------------------------------------------------------------------ phone app fallback

    private fun answerDialer(): Boolean {
        try {
            for (sbn in activeNotifications) {
                if (sbn.packageName !in VoipApps.dialerPackages) continue
                val pi = findAnswer(sbn.notification) ?: continue
                if (fire(pi)) {
                    SessionLog.add("Phone app (${sbn.packageName}): Answer action sent")
                    return true
                }
            }
        } catch (t: Throwable) {
            SessionLog.add("Phone app answer via notification failed: ${t.message}")
        }
        return false
    }

    // ------------------------------------------------------------------ notification parsing

    @Suppress("DEPRECATION")
    private fun findAnswer(n: Notification): PendingIntent? {
        // CallStyle notifications keep the intents in extras (and not always in the actions list).
        try {
            val pi = n.extras?.getParcelable<PendingIntent>("android.answerIntent")
            if (pi != null) return pi
        } catch (_: Throwable) {}
        val actions = n.actions ?: return null
        val titles = actions.map { it.title?.toString().orEmpty() }
        actions.forEachIndexed { i, a ->
            val t = titles[i]
            if (VoipApps.answerRx.containsMatchIn(t) && !VoipApps.declineRx.containsMatchIn(t)) return a.actionIntent
        }
        // Unknown language: two buttons, one of them clearly "decline" -> the other one is "answer".
        if (actions.size == 2) {
            val nonDecline = actions.indices.filter { !VoipApps.declineRx.containsMatchIn(titles[it]) }
            if (nonDecline.size == 1) return actions[nonDecline[0]].actionIntent
        }
        return null
    }

    /** The "hang up" button of an ongoing-call notification. */
    @Suppress("DEPRECATION")
    private fun findHangUp(n: Notification): PendingIntent? {
        try {
            val pi = n.extras?.getParcelable<PendingIntent>("android.hangUpIntent")
            if (pi != null) return pi
        } catch (_: Throwable) {}
        val actions = n.actions ?: return null
        for (a in actions) {
            val t = a.title?.toString().orEmpty()
            if (hangupRx.containsMatchIn(t) || VoipApps.declineRx.containsMatchIn(t)) return a.actionIntent
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun callerCandidates(n: Notification): List<String> {
        val e = n.extras ?: return emptyList()
        val out = ArrayList<String>()
        fun add(cs: CharSequence?) {
            val s = cs?.toString()?.trim()
            if (!s.isNullOrEmpty()) out.add(s)
        }
        try { add(e.getParcelable<android.app.Person>("android.callPerson")?.name) } catch (_: Throwable) {}
        add(e.getCharSequence(Notification.EXTRA_TITLE))
        add(e.getCharSequence(Notification.EXTRA_TEXT))
        add(e.getCharSequence(Notification.EXTRA_SUB_TEXT))
        add(e.getCharSequence(Notification.EXTRA_BIG_TEXT))
        return out.distinct()
    }

    /** One diagnostic line per call notification, so a failure on a new device can be understood from the log. */
    private fun describe(app: VoipApps.App, n: Notification, hasAnswer: Boolean): String {
        val acts = n.actions?.joinToString("|") { it.title?.toString().orEmpty() } ?: "-"
        val style = try { n.extras?.containsKey("android.answerIntent") == true } catch (_: Throwable) { false }
        return "${app.name} call notification: category=${n.category} channel=${n.channelId} " +
            "actions=[$acts] callStyle=$style answerFound=$hasAnswer enabled=${app.enabled()}"
    }
}
