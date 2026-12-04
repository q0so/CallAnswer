package com.autoanswer.recorder

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

/**
 * Keeps the caller's voice from being heard on this phone: when the app answers, the in-call volume
 * is pushed to its minimum (0 through Shizuku when the system allows it) and is restored after the call.
 * The original volume is stored in Prefs so a crash can never leave the phone silent.
 */
object CallVolume {
    private val main = Handler(Looper.getMainLooper())
    private var loop: Runnable? = null
    private var ticks = 0

    fun duck(ctx: Context) {
        val am = ctx.applicationContext.getSystemService(AudioManager::class.java) ?: return
        if (Prefs.savedCallVolume < 0) {
            Prefs.savedCallVolume = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            Prefs.saveCallVolume()
        }
        ticks = 0
        lower(am)
        loop?.let { main.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                lower(am)
                main.postDelayed(this, 700)
            }
        }
        loop = r
        main.postDelayed(r, 300)     // the system re-applies its own volume when the call audio starts
    }

    private fun lower(am: AudioManager) {
        val v = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
        if (v <= 0) return
        if (ticks++ < 6) {
            ShizukuHelper.service?.let { s -> thread { runCatching { s.setVoiceCallVolume(0) } } }
        }
        val min = am.getStreamMinVolume(AudioManager.STREAM_VOICE_CALL)
        if (v > min) runCatching { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, min, 0) }
    }

    fun restore(ctx: Context) {
        loop?.let { main.removeCallbacks(it) }
        loop = null
        val saved = Prefs.savedCallVolume
        if (saved < 0) return
        val am = ctx.applicationContext.getSystemService(AudioManager::class.java) ?: return
        val set = { runCatching { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, saved, 0) } }
        set()
        main.postDelayed({ set() }, 700)     // once more: the mode change at the end of the call can reset it
        Prefs.savedCallVolume = -1
        Prefs.saveCallVolume()
    }
}
