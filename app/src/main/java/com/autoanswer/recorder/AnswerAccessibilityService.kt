package com.autoanswer.recorder

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Optional fallback for VoIP calls: when the notification action did not answer, tap the on-screen
 * Answer button of WhatsApp / Telegram (full-screen call UI or heads-up notification).
 * It only acts during a short window opened by [request] and only inside a few known packages.
 */
class AnswerAccessibilityService : AccessibilityService() {

    enum class Mode { ANSWER, HANGUP, DECLINE }

    companion object {
        @Volatile var instance: AnswerAccessibilityService? = null
        @Volatile private var wantUntil = 0L
        @Volatile private var mode = Mode.ANSWER

        val isRunning: Boolean get() = instance != null

        fun request(ms: Long, m: Mode = Mode.ANSWER) {
            mode = m
            wantUntil = SystemClock.uptimeMillis() + ms
            instance?.kick()
        }

        private val ALLOWED = CallWords.dialerPackages + CallWords.voipPackages.keys +
            setOf("com.android.systemui", "com.miui.systemui", "com.miui.notification")
    }

    private val h = Handler(Looper.getMainLooper())
    private var lastClick = 0L
    private val loop = object : Runnable {
        override fun run() {
            if (SystemClock.uptimeMillis() < wantUntil) {
                tryAnswer()
                h.postDelayed(this, 600)
            }
        }
    }

    private fun kick() {
        h.removeCallbacks(loop)
        h.post(loop)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Prefs.init(this)
        SessionLog.init(this)
        SessionLog.add("Accessibility fallback connected")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        h.removeCallbacks(loop)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (SystemClock.uptimeMillis() < wantUntil) tryAnswer()
    }

    private fun tryAnswer(): Boolean {
        if (SystemClock.uptimeMillis() - lastClick < 1500) return false
        val roots = ArrayList<AccessibilityNodeInfo>()
        try { windows?.forEach { w -> w.root?.let { roots.add(it) } } } catch (_: Throwable) {}
        try { rootInActiveWindow?.let { roots.add(it) } } catch (_: Throwable) {}
        for (root in roots) {
            val pkg = root.packageName?.toString() ?: continue
            if (pkg !in ALLOWED) continue
            val node = findAnswerNode(root, 0) ?: continue
            if (click(node)) {
                lastClick = SystemClock.uptimeMillis()
                wantUntil = 0
                SessionLog.add("Accessibility: tapped ${when (mode) { Mode.ANSWER -> "Answer"; Mode.HANGUP -> "Hang up"; Mode.DECLINE -> "Decline" }} in $pkg")
                return true
            }
        }
        return false
    }

    private fun findAnswerNode(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        val text = (n.text?.toString().orEmpty() + " " + n.contentDescription?.toString().orEmpty()).trim()
        val id = n.viewIdResourceName.orEmpty()
        val byText = text.isNotEmpty() && text.length <= 40 && when (mode) {
            Mode.ANSWER -> CallWords.answerRx.containsMatchIn(text) && !CallWords.declineRx.containsMatchIn(text)
            Mode.HANGUP -> hangupRx.containsMatchIn(text)
            Mode.DECLINE -> CallWords.declineRx.containsMatchIn(text)
        }
        val byId = when (mode) {
            Mode.ANSWER -> id.contains("accept", ignoreCase = true) || id.contains("answer", ignoreCase = true)
            Mode.HANGUP -> id.contains("end_call", ignoreCase = true) || id.contains("hangup", ignoreCase = true) ||
                id.contains("hang_up", ignoreCase = true) || id.contains("endcall", ignoreCase = true)
            Mode.DECLINE -> id.contains("decline", ignoreCase = true) || id.contains("reject", ignoreCase = true)
        }
        if (n.isVisibleToUser && (byText || byId)) return n
        for (i in 0 until n.childCount) {
            val r = findAnswerNode(n.getChild(i), depth + 1)
            if (r != null) return r
        }
        return null
    }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var i = 0
        while (cur != null && i < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
            i++
        }
        return false
    }
}
