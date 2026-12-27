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
 * Notification listener with two jobs:
 *  1. last-resort way to answer a normal call on phones that ignore the regular answer API (some Samsung phones):
 *     it presses "Answer" in the phone app's incoming-call notification;
 *  2. notices when a WhatsApp / Telegram call is connected (their ongoing-call notification), so the greeting
 *     controls can be offered for that call.
 *
 * The class keeps its old name so notification access that was already granted stays valid.
 */
class VoipAnswerService : NotificationListenerService() {

    companion object {
        @Volatile private var instance: VoipAnswerService? = null

        /** Fires the Answer action of the phone app's incoming-call notification. Returns false if there is none. */
        fun answerDialerNotification(): Boolean = instance?.answerDialer() ?: false
    }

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
    }

    override fun onListenerDisconnected() {
        instance = null
        try { NotificationListenerService.requestRebind(ComponentName(this, VoipAnswerService::class.java)) } catch (_: Throwable) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val voipKeys = HashSet<String>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val app = CallWords.voipPackages[sbn.packageName] ?: return
        val n = sbn.notification ?: return
        val chan = n.channelId.orEmpty()
        val callish = n.category == Notification.CATEGORY_CALL ||
            chan.contains("call", ignoreCase = true) || chan.contains("voip", ignoreCase = true)
        if (!callish) return
        if (findAnswer(n) != null) return                       // still ringing: only a connected call counts
        if (voipKeys.add(sbn.key)) main.post { CallService.instance?.onVoipCall(true, app) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val app = CallWords.voipPackages[sbn.packageName] ?: return
        if (voipKeys.remove(sbn.key) && voipKeys.isEmpty()) main.post { CallService.instance?.onVoipCall(false, app) }
    }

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
}
