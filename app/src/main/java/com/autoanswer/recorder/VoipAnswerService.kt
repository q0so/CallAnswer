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

/**
 * Notification listener with three jobs:
 *  1. WhatsApp / Telegram calls: tells [CallService] when such a call is RINGING (so it can be answered, rejected or
 *     left alone by the same rules as a normal call) and when it is CONNECTED (so the greeting controls can be offered);
 *  2. finds the Answer / Decline / Hang-up buttons of those notifications for [CallService];
 *  3. last-resort way to answer a normal call on phones that ignore the regular answer API (some Samsung phones).
 *
 * The class keeps its old name so notification access that was already granted stays valid.
 */
class VoipAnswerService : NotificationListenerService() {

    companion object {
        @Volatile private var instance: VoipAnswerService? = null

        /** Fires the Answer action of the phone app's incoming-call notification. Returns false if there is none. */
        fun answerDialerNotification(): Boolean = instance?.answerDialer() ?: false

        /** Is the call notification with this key still showing an Answer button? */
        fun isRinging(key: String): Boolean = instance?.stillRinging(key) ?: false

        /** Presses "hang up" in the ongoing WhatsApp / Telegram call (notification action, then the accessibility fallback). */
        fun hangUpVoip(): Boolean = instance?.hangUpVoipNow() ?: false
    }

    private val main = Handler(Looper.getMainLooper())
    private val ringingKeys = HashSet<String>()
    private val voipKeys = HashSet<String>()
    private val logged = HashSet<String>()

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        SessionLog.init(this)
    }

    override fun onDestroy() {
        instance = null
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
        val app = CallWords.voipPackages[sbn.packageName] ?: return
        val n = sbn.notification ?: return
        val chan = n.channelId.orEmpty()
        val callish = n.category == Notification.CATEGORY_CALL ||
            chan.contains("call", ignoreCase = true) || chan.contains("voip", ignoreCase = true)
        if (!callish) return
        val key = sbn.key
        val answer = findAnswer(n)

        if (answer != null) {
            // ringing: the notification still has an Answer button
            if (ringingKeys.add(key)) {
                SessionLog.add(describe(app, n, true))
                val candidates = callerCandidates(n)
                val decline = findDecline(n)
                main.post { CallService.instance?.onVoipIncoming(app, key, candidates, answer, decline) }
            }
            return
        }

        // no Answer button any more: the call is connected
        if (logged.add(key)) SessionLog.add(describe(app, n, false))
        ringingKeys.remove(key)
        if (voipKeys.add(key)) main.post { CallService.instance?.onVoipCall(true, app) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val app = CallWords.voipPackages[sbn.packageName] ?: return
        val key = sbn.key
        logged.remove(key)
        if (ringingKeys.remove(key)) main.post { CallService.instance?.onVoipRingEnded(key) }
        if (voipKeys.remove(key) && voipKeys.isEmpty()) main.post { CallService.instance?.onVoipCall(false, app) }
    }

    // ------------------------------------------------------------------ helpers used by CallService

    private fun stillRinging(key: String): Boolean = try {
        val n = activeNotifications.firstOrNull { it.key == key }?.notification
        n != null && findAnswer(n) != null
    } catch (_: Throwable) { false }

    private fun hangUpVoipNow(): Boolean {
        try {
            for (sbn in activeNotifications) {
                if (CallWords.voipPackages[sbn.packageName] == null) continue
                val pi = findHangUp(sbn.notification) ?: continue
                if (fire(pi)) {
                    SessionLog.add("${sbn.packageName}: hang-up action sent")
                    return true
                }
            }
        } catch (t: Throwable) {
            SessionLog.add("Hang-up through the notification failed: ${t.message}")
        }
        if (AnswerAccessibilityService.isRunning) {
            SessionLog.add("No hang-up action in the notification -> trying the accessibility fallback")
            AnswerAccessibilityService.request(6000, AnswerAccessibilityService.Mode.HANGUP)
            return true
        }
        return false
    }

    // ------------------------------------------------------------------ phone app fallback

    private fun answerDialer(): Boolean {
        try {
            for (sbn in activeNotifications) {
                if (sbn.packageName !in CallWords.dialerPackages) continue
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
            if (CallWords.answerRx.containsMatchIn(t) && !CallWords.declineRx.containsMatchIn(t)) return a.actionIntent
        }
        // Unknown language: two buttons, one of them clearly "decline" -> the other one is "answer".
        if (actions.size == 2) {
            val nonDecline = actions.indices.filter { !CallWords.declineRx.containsMatchIn(titles[it]) }
            if (nonDecline.size == 1) return actions[nonDecline[0]].actionIntent
        }
        return null
    }

    /** The "decline" button of a ringing-call notification. */
    @Suppress("DEPRECATION")
    private fun findDecline(n: Notification): PendingIntent? {
        try {
            val pi = n.extras?.getParcelable<PendingIntent>("android.declineIntent")
            if (pi != null) return pi
        } catch (_: Throwable) {}
        val actions = n.actions ?: return null
        for (a in actions) {
            val t = a.title?.toString().orEmpty()
            if (CallWords.declineRx.containsMatchIn(t) && !CallWords.answerRx.containsMatchIn(t)) return a.actionIntent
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
            if (hangupRx.containsMatchIn(t) || CallWords.declineRx.containsMatchIn(t)) return a.actionIntent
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
    private fun describe(app: String, n: Notification, ringing: Boolean): String {
        val acts = n.actions?.joinToString("|") { it.title?.toString().orEmpty() } ?: "-"
        val style = try { n.extras?.containsKey("android.answerIntent") == true } catch (_: Throwable) { false }
        return "$app call notification (${if (ringing) "ringing" else "connected"}): category=${n.category} " +
            "channel=${n.channelId} actions=[$acts] callStyle=$style"
    }
}
