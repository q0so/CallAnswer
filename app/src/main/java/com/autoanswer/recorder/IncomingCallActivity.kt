package com.autoanswer.recorder

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/**
 * Full-screen incoming-call look, opened by the system through the full-screen notification when the phone is
 * locked or idle (while another app is in use only the heads-up notification is shown, like a real call).
 */
class IncomingCallActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        setContent {
            AppTheme { Gate() }
        }
    }

    @Composable
    private fun Gate() {
        val active = RingCall.active
        LaunchedEffect(active) { if (!active) finish() }
        if (active) {
            IncomingCallScreen(
                ui = Prefs.ringUi,
                name = RingCall.name,
                number = RingCall.number,
                preview = false,
                onAnswer = {
                    CallService.sendAction(this, CallService.ACTION_RING_ANSWER)
                    finish()
                },
                onReject = {
                    CallService.sendAction(this, CallService.ACTION_RING_DECLINE)
                    finish()
                },
            )
        }
    }
}
