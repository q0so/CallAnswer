package com.autoanswer.recorder

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SessionLog {
    val lines = mutableStateListOf<String>()
    private var file: File? = null
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun init(ctx: Context) {
        if (file != null) return          // services call init too: never load the log twice
        val f = File(ctx.filesDir, "log.txt")
        file = f
        runCatching { lines.addAll(f.readLines().takeLast(300)) }
    }

    @Synchronized
    fun add(msg: String) {
        val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
        val entries = msg.trim().lines().filter { it.isNotBlank() }.map { "$ts  $it" }
        if (entries.isEmpty()) return
        runCatching { file?.appendText(entries.joinToString("\n", postfix = "\n")) }
        main.post {
            lines.addAll(entries)
            while (lines.size > 300) lines.removeAt(0)
        }
    }

    fun clear() {
        runCatching { file?.writeText("") }
        main.post { lines.clear() }
    }
}
