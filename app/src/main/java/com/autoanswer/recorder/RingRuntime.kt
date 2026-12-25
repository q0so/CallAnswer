package com.autoanswer.recorder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/** What the incoming-call screen shows right now (the screen closes itself when [active] turns false). */
object RingCall {
    var active by mutableStateOf(false)
        private set
    var name by mutableStateOf("")
        private set
    var number by mutableStateOf("")
        private set

    private val main = Handler(Looper.getMainLooper())

    fun show(callerName: String, callerNumber: String) {
        main.post {
            name = callerName
            number = callerNumber
            active = true
        }
    }

    fun hide() {
        main.post { active = false }
    }
}

/**
 * What the phone's owner hears while the call "rings": the phone's own ringtone, a tone of the library
 * or the same tone as the caller, plus vibration. Everything stops when the owner decides.
 */
object OwnerRinger {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var savedAlarm = -1

    @Synchronized
    fun start(ctx: Context) {
        stop()
        val app = ctx.applicationContext
        if (Prefs.ringVibrate) startVibration(app)
        when (Prefs.ownerTone) {
            OwnerTone.PHONE -> startPhoneRingtone(app)
            OwnerTone.OWN -> playTone(app, Prefs.ownerToneId)
            OwnerTone.SAME -> playTone(app, Prefs.callerToneId ?: Prefs.tones.firstOrNull()?.id)
        }
    }

    private fun playTone(app: Context, id: String?) {
        val f = id?.let { Prefs.toneFile(app, it) }?.takeIf { it.exists() && it.length() > 0 }
        if (f == null) {
            startPhoneRingtone(app)
            return
        }
        AcousticPlayer.start(app, f, 0L, 100000, Prefs.ringGapSec * 1000L, "Ring", Prefs.ringVolume)
    }

    private fun startPhoneRingtone(app: Context) {
        val am = app.getSystemService(AudioManager::class.java)
        try {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_RINGTONE)
                ?: Settings.System.DEFAULT_RINGTONE_URI
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)          // normal media is muted while a call is active
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val mp = MediaPlayer()
            mp.setAudioAttributes(attrs)
            try {
                mp.setDataSource(app, uri)
            } catch (_: Throwable) {
                mp.reset()
                mp.setAudioAttributes(attrs)
                mp.setDataSource(app, Settings.System.DEFAULT_RINGTONE_URI)
            }
            mp.isLooping = true
            mp.prepare()
            val maxV = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            savedAlarm = am.getStreamVolume(AudioManager.STREAM_ALARM)
            runCatching {
                am.setStreamVolume(AudioManager.STREAM_ALARM, (maxV * Prefs.ringVolume / 100f).roundToInt().coerceIn(1, maxV), 0)
            }
            mp.start()
            player = mp
        } catch (t: Throwable) {
            SessionLog.add("Phone ringtone could not be played: ${t.message}")
            restoreAlarm(am)
        }
    }

    private fun startVibration(app: Context) {
        val v = app.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        vibrator = v
        runCatching { v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 900, 800), 0)) }
    }

    private fun restoreAlarm(am: AudioManager?) {
        if (savedAlarm >= 0 && am != null) runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarm, 0) }
        savedAlarm = -1
    }

    @Synchronized
    fun stop() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        AcousticPlayer.stop()
        // a context is not needed to restore: use the application-wide one through the player's AudioManager only when set
        if (savedAlarm >= 0) {
            val saved = savedAlarm
            savedAlarm = -1
            App.instance?.getSystemService(AudioManager::class.java)?.let { am ->
                runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, saved, 0) }
            }
        }
    }
}

/** Copies a chosen background image / font into the app's private folder. */
object RingAssets {
    private fun dir(ctx: Context): File = File(ctx.filesDir, "ring").apply { mkdirs() }

    /** Returns the saved image path or null if the file is not a readable image. Large photos are scaled down. */
    fun importBackground(ctx: Context, uri: android.net.Uri): String? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > 1800 || bounds.outHeight / sample > 1800) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            val f = File(dir(ctx), "bg_${System.currentTimeMillis()}.jpg")
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            dir(ctx).listFiles { x -> x.name.startsWith("bg_") && x != f }?.forEach { it.delete() }
            f.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    /** Returns the saved font path or null if the file is not a usable font. */
    fun importFont(ctx: Context, uri: android.net.Uri): String? {
        return try {
            val f = File(dir(ctx), "font_${System.currentTimeMillis()}.ttf")
            val ok = ctx.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(f).use { out -> input.copyTo(out) }
                true
            } ?: false
            if (!ok) return null
            val tf = runCatching { Typeface.Builder(f).build() }.getOrNull()
            if (tf == null) {
                f.delete()
                return null
            }
            dir(ctx).listFiles { x -> x.name.startsWith("font_") && x != f }?.forEach { it.delete() }
            f.absolutePath
        } catch (_: Throwable) {
            null
        }
    }
}
