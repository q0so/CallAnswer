package com.autoanswer.recorder

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** id used in a greeting assignment to mean "answer silently, no greeting". */
const val NO_GREETING = "none"

data class GreetingItem(val id: String, val name: String, val seconds: Int)
data class NumGreeting(val number: String, val label: String, val greetingId: String)

object Prefs {
    private lateinit var sp: SharedPreferences
    private var ready = false

    // ---- core
    var serviceEnabled by mutableStateOf(false)
    var delayedMode by mutableStateOf(false)          // false = answer immediately
    var delaySeconds by mutableIntStateOf(15)         // used when delayedMode = true
    var muteMic by mutableStateOf(true)
    var diagnostic by mutableStateOf(false)

    // ---- VoIP apps
    var whatsappEnabled by mutableStateOf(false)
    var telegramEnabled by mutableStateOf(false)

    // ---- schedule (minutes since midnight)
    var scheduleEnabled by mutableStateOf(false)
    var scheduleFrom by mutableIntStateOf(22 * 60)
    var scheduleTo by mutableIntStateOf(7 * 60)

    // ---- who to answer
    var answerMode by mutableStateOf(AnswerMode.ALL)
    var excludeList by mutableStateOf<List<NumEntry>>(emptyList())
    var onlyList by mutableStateOf<List<NumEntry>>(emptyList())

    // ---- storage
    var storageMode by mutableStateOf("downloads")    // "downloads" | "tree"
    var downloadsFolder by mutableStateOf("CallAnswer")
    var treeUri by mutableStateOf<String?>(null)

    // ---- advanced audio
    var audioMode by mutableIntStateOf(-1)            // -1 default, 2 IN_CALL, 3 IN_COMMUNICATION
    var outputType by mutableIntStateOf(-1)           // -1 default (telephony 18), or an AudioDeviceInfo type

    // ---- caller audio on this phone
    var silenceCaller by mutableStateOf(true)
    var savedCallVolume: Int = -1                     // persisted so a crash can't leave the volume low

    // ---- greetings
    var greetings by mutableStateOf<List<GreetingItem>>(emptyList())
    var defaultGreetingId by mutableStateOf<String?>(null)
    var contactsGreetingId by mutableStateOf<String?>(null)   // null = same as default
    var unknownGreetingId by mutableStateOf<String?>(null)    // null = same as default
    var numberGreetings by mutableStateOf<List<NumGreeting>>(emptyList())

    @Synchronized
    fun init(ctx: Context) {
        if (ready) return
        sp = ctx.applicationContext.getSharedPreferences("prefs", Context.MODE_PRIVATE)
        serviceEnabled = sp.getBoolean("enabled", false)
        delayedMode = sp.getBoolean("delayed", false)
        delaySeconds = sp.getInt("delay", 15)
        muteMic = sp.getBoolean("muteMic", true)
        diagnostic = sp.getBoolean("diag", false)
        whatsappEnabled = sp.getBoolean("wa", false)
        telegramEnabled = sp.getBoolean("tg", false)
        scheduleEnabled = sp.getBoolean("schedOn", false)
        scheduleFrom = sp.getInt("schedFrom", 22 * 60)
        scheduleTo = sp.getInt("schedTo", 7 * 60)
        answerMode = runCatching { AnswerMode.valueOf(sp.getString("mode", "ALL") ?: "ALL") }.getOrDefault(AnswerMode.ALL)
        excludeList = numsFromJson(sp.getString("exclude", null))
        onlyList = numsFromJson(sp.getString("only", null))
        storageMode = sp.getString("storageMode", "downloads") ?: "downloads"
        downloadsFolder = sp.getString("dlFolder", "CallAnswer") ?: "CallAnswer"
        treeUri = sp.getString("treeUri", null)
        audioMode = sp.getInt("audioMode", -1)
        outputType = sp.getInt("outType", -1)
        silenceCaller = sp.getBoolean("silence", true)
        savedCallVolume = sp.getInt("savedVol", -1)
        greetings = greetingsFromJson(sp.getString("greetings", null))
        defaultGreetingId = sp.getString("gDefault", null)
        contactsGreetingId = sp.getString("gContacts", null)
        unknownGreetingId = sp.getString("gUnknown", null)
        numberGreetings = numGreetingsFromJson(sp.getString("gNumbers", null))
        migrateLegacyGreeting(ctx)
        ready = true
    }

    fun save() {
        sp.edit()
            .putBoolean("enabled", serviceEnabled)
            .putBoolean("delayed", delayedMode)
            .putInt("delay", delaySeconds)
            .putBoolean("muteMic", muteMic)
            .putBoolean("diag", diagnostic)
            .putBoolean("wa", whatsappEnabled)
            .putBoolean("tg", telegramEnabled)
            .putBoolean("schedOn", scheduleEnabled)
            .putInt("schedFrom", scheduleFrom)
            .putInt("schedTo", scheduleTo)
            .putString("mode", answerMode.name)
            .putString("exclude", numsToJson(excludeList))
            .putString("only", numsToJson(onlyList))
            .putString("storageMode", storageMode)
            .putString("dlFolder", downloadsFolder)
            .putString("treeUri", treeUri)
            .putInt("audioMode", audioMode)
            .putInt("outType", outputType)
            .putBoolean("silence", silenceCaller)
            .putString("greetings", greetingsToJson(greetings))
            .putString("gDefault", defaultGreetingId)
            .putString("gContacts", contactsGreetingId)
            .putString("gUnknown", unknownGreetingId)
            .putString("gNumbers", numGreetingsToJson(numberGreetings))
            .apply()
    }

    fun saveCallVolume() {
        sp.edit().putInt("savedVol", savedCallVolume).apply()
    }

    // ------------------------------------------------------------------ greetings library

    fun greetingFile(ctx: Context, id: String): File {
        val dir = File(ctx.filesDir, "greetings").apply { mkdirs() }
        return File(dir, "$id.pcm")
    }

    fun addGreeting(item: GreetingItem) {
        greetings = greetings + item
        if (defaultGreetingId == null) defaultGreetingId = item.id
        save()
    }

    fun deleteGreeting(ctx: Context, id: String) {
        runCatching { greetingFile(ctx, id).delete() }
        greetings = greetings.filter { it.id != id }
        if (defaultGreetingId == id) defaultGreetingId = greetings.firstOrNull()?.id
        if (contactsGreetingId == id) contactsGreetingId = null
        if (unknownGreetingId == id) unknownGreetingId = null
        val fallback = defaultGreetingId ?: NO_GREETING
        numberGreetings = numberGreetings.map { if (it.greetingId == id) it.copy(greetingId = fallback) else it }
        save()
    }

    /** Older versions stored one greeting in greeting_16k.pcm; move it into the library once. */
    private fun migrateLegacyGreeting(ctx: Context) {
        val legacyName = sp.getString("gName", null) ?: return
        val legacy = File(ctx.filesDir, "greeting_16k.pcm")
        if (greetings.isEmpty() && legacy.exists()) {
            val id = "g_legacy"
            runCatching {
                legacy.copyTo(greetingFile(ctx, id), overwrite = true)
                greetings = listOf(GreetingItem(id, legacyName, sp.getInt("gSec", 0)))
                defaultGreetingId = id
            }
        }
        sp.edit().remove("gName").remove("gSec").apply()
        save()
    }

    // ------------------------------------------------------------------ json helpers

    private fun numsToJson(l: List<NumEntry>): String {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("n", it.number).put("l", it.label)) }
        return a.toString()
    }

    private fun numsFromJson(s: String?): List<NumEntry> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            NumEntry(o.optString("n", ""), o.optString("l", ""))
        }
    } catch (_: Throwable) { emptyList() }

    private fun greetingsToJson(l: List<GreetingItem>): String {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("i", it.id).put("n", it.name).put("s", it.seconds)) }
        return a.toString()
    }

    private fun greetingsFromJson(s: String?): List<GreetingItem> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            GreetingItem(o.getString("i"), o.optString("n", "greeting"), o.optInt("s", 0))
        }
    } catch (_: Throwable) { emptyList() }

    private fun numGreetingsToJson(l: List<NumGreeting>): String {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("n", it.number).put("l", it.label).put("g", it.greetingId)) }
        return a.toString()
    }

    private fun numGreetingsFromJson(s: String?): List<NumGreeting> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            NumGreeting(o.optString("n", ""), o.optString("l", ""), o.optString("g", NO_GREETING))
        }
    } catch (_: Throwable) { emptyList() }
}
