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

/**
 * One time window. [days] is a bit mask (bit 0 = Monday ... bit 6 = Sunday); an overnight window belongs to the day it starts on.
 * [greetingId]: null = no override (normal greeting rules), NO_GREETING = silent, otherwise a library greeting.
 */
data class Schedule(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val fromMin: Int,
    val toMin: Int,
    val days: Int,
    val greetingId: String?,
)

enum class RecordMode(val title: String, val desc: String) {
    OFF("Do not record", "No recordings are made"),
    APP_ANSWERED("Calls the app answers", "Only calls answered automatically by this app"),
    ALL("All calls", "Incoming, outgoing and ongoing calls, including the ones you answer or make yourself"),
}

enum class RuleTarget(val title: String) {
    NUMBERS("Specific numbers"),
    CONTACTS("Saved contacts"),
    UNKNOWN("Unknown numbers"),
    EVERYONE("Everyone"),
}

enum class RuleAction(val title: String, val desc: String) {
    DEFAULT("Normal behaviour", "Follow the general settings"),
    ANSWER("Answer", "Answer even if the general rules would not"),
    REJECT("Reject", "Hang up while it rings"),
    RING("Leave ringing", "Do nothing, the phone just rings"),
    MANUAL("Manual only", "Nothing automatic; only the call-controls notification appears"),
}

/**
 * A per-number configuration. The first enabled rule that matches an incoming call decides what happens:
 * the action, which greeting is played and after how many seconds. [timed] limits it to certain days / hours.
 */
data class Rule(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val target: RuleTarget,
    val numbers: List<NumEntry>,
    val action: RuleAction,
    val greetingId: String?,          // null = normal greeting rules, NO_GREETING = silent, otherwise a library greeting
    val delaySec: Int?,               // null = the general start delay
    val timed: Boolean,
    val days: Int,
    val fromMin: Int,
    val toMin: Int,
    val ringScreen: Boolean? = null,  // null = general setting, true = always show the ring screen, false = never
)

object Prefs {
    private lateinit var sp: SharedPreferences
    private var ready = false

    // ---- core
    var serviceEnabled by mutableStateOf(false)
    var delayedMode by mutableStateOf(false)          // false = answer immediately
    var delaySeconds by mutableIntStateOf(15)         // used when delayedMode = true
    var muteMic by mutableStateOf(true)
    var diagnostic by mutableStateOf(false)

    // ---- calls I answer or make myself, controls, recording, rejecting
    var manualOnly by mutableStateOf(false)           // nothing automatic: only the call-controls notification
    var callControls by mutableStateOf(true)          // show the call-controls notification during calls
    var recordMode by mutableStateOf(RecordMode.APP_ANSWERED)
    var recordBothSides by mutableStateOf(true)       // own voice + the other party, not only the other party
    var rejectUnanswered by mutableStateOf(false)     // a call the rules say "don't answer" is rejected instead of left ringing

    // ---- ring screen: the app answers, but looks like an incoming call to the phone's owner
    var ringEnabled by mutableStateOf(false)
    var tones by mutableStateOf<List<GreetingItem>>(emptyList())     // tone library (separate from the greetings)
    var callerToneId by mutableStateOf<String?>(null)               // what the caller hears while "ringing"
    var ownerTone by mutableStateOf(OwnerTone.PHONE)                // what the owner hears
    var ownerToneId by mutableStateOf<String?>(null)
    var ringVibrate by mutableStateOf(true)
    var ringVolume by mutableIntStateOf(100)                        // 20..100 %
    var ringMaxRepeats by mutableIntStateOf(0)                      // 0 = no limit
    var ringMaxSeconds by mutableIntStateOf(45)                     // 0 = no limit
    var ringGapSec by mutableIntStateOf(1)                          // pause between two plays of the tone
    var ringTimeoutAction by mutableStateOf(RingEnd.AUTO_REPLY)     // nobody decided in time
    var rejectAction by mutableStateOf(RingEnd.HANG_UP)             // the owner pressed Reject
    var ringUi by mutableStateOf(RingUi())

    // ---- WhatsApp / Telegram calls: greeting injected into the call through the virtual microphone
    var voipInject by mutableStateOf(false)
    var voipAuto by mutableStateOf(false)
    var voipKeepMuted by mutableStateOf(true)        // after the greeting the other person keeps hearing silence (press Talk to speak)
    var voipAnswer by mutableStateOf(false)           // answer these calls automatically (same rules as normal calls)

    // ---- per-number rules
    var rulesEnabled by mutableStateOf(true)
    var rules by mutableStateOf<List<Rule>>(emptyList())

    // ---- schedules
    var scheduleGate by mutableStateOf(false)         // true = only answer while one of the enabled schedules is active
    var schedules by mutableStateOf<List<Schedule>>(emptyList())

    // ---- who to answer
    var answerMode by mutableStateOf(AnswerMode.ALL)
    var excludeList by mutableStateOf<List<NumEntry>>(emptyList())
    var onlyList by mutableStateOf<List<NumEntry>>(emptyList())

    // ---- greeting playback
    var greetingDelaySec by mutableIntStateOf(0)      // 0..30: wait after answering before the greeting starts
    var repeatCount by mutableIntStateOf(1)           // 1..10: how many times the greeting is played
    var repeatGapSec by mutableIntStateOf(3)          // 0..30: wait between two plays
    var hangUpAfter by mutableStateOf(false)          // end the call after the greeting finished
    var hangUpDelaySec by mutableIntStateOf(1)        // 0..30: wait before hanging up
    var speakerFallback by mutableStateOf(true)       // no uplink injection on this phone -> play through the loudspeaker
    var speakerVolume by mutableIntStateOf(100)       // 20..100 %: loudspeaker greeting volume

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
        manualOnly = sp.getBoolean("manualOnly", false)
        callControls = sp.getBoolean("callControls", true)
        recordMode = runCatching { RecordMode.valueOf(sp.getString("recordMode", "APP_ANSWERED") ?: "APP_ANSWERED") }
            .getOrDefault(RecordMode.APP_ANSWERED)
        recordBothSides = sp.getBoolean("recordBoth", true)
        rejectUnanswered = sp.getBoolean("rejectUnanswered", false)
        ringEnabled = sp.getBoolean("ringOn", false)
        tones = greetingsFromJson(sp.getString("tones", null))
        callerToneId = sp.getString("callerTone", null)
        ownerTone = runCatching { OwnerTone.valueOf(sp.getString("ownerTone", "PHONE") ?: "PHONE") }.getOrDefault(OwnerTone.PHONE)
        ownerToneId = sp.getString("ownerToneId", null)
        ringVibrate = sp.getBoolean("ringVibrate", true)
        ringVolume = sp.getInt("ringVol", 100).coerceIn(20, 100)
        ringMaxRepeats = sp.getInt("ringReps", 0).coerceIn(0, 50)
        ringMaxSeconds = sp.getInt("ringSecs", 45).coerceIn(0, 600)
        ringGapSec = sp.getInt("ringGap", 1).coerceIn(0, 10)
        ringTimeoutAction = runCatching { RingEnd.valueOf(sp.getString("ringTimeout", "AUTO_REPLY") ?: "AUTO_REPLY") }
            .getOrDefault(RingEnd.AUTO_REPLY)
        rejectAction = runCatching { RingEnd.valueOf(sp.getString("rejectAction", "HANG_UP") ?: "HANG_UP") }
            .getOrDefault(RingEnd.HANG_UP)
        ringUi = ringUiFromJson(sp.getString("ringUi", null))
        voipInject = sp.getBoolean("voipInject", false)
        voipAuto = sp.getBoolean("voipAuto", false)
        voipAnswer = sp.getBoolean("voipAnswer", false)
        voipKeepMuted = sp.getBoolean("voipKeepMuted", true)
        rulesEnabled = sp.getBoolean("rulesOn", true)
        rules = rulesFromJson(sp.getString("rules", null))
        scheduleGate = sp.getBoolean("schedOn", false)
        val rawSchedules = sp.getString("schedules", null)
        schedules = if (rawSchedules != null) schedulesFromJson(rawSchedules) else migrateSchedule()
        answerMode = runCatching { AnswerMode.valueOf(sp.getString("mode", "ALL") ?: "ALL") }.getOrDefault(AnswerMode.ALL)
        excludeList = numsFromJson(sp.getString("exclude", null))
        onlyList = numsFromJson(sp.getString("only", null))
        greetingDelaySec = sp.getInt("gDelay", 0).coerceIn(0, 30)
        repeatCount = sp.getInt("repeatCount", 1).coerceIn(1, 10)
        repeatGapSec = sp.getInt("repeatGap", 3).coerceIn(0, 30)
        hangUpAfter = sp.getBoolean("hangUp", false)
        hangUpDelaySec = sp.getInt("hangUpDelay", 1).coerceIn(0, 30)
        speakerFallback = sp.getBoolean("spkFallback", true)
        speakerVolume = sp.getInt("spkVol", 100).coerceIn(20, 100)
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
        if (rawSchedules == null) save()          // writes the migrated schedule list once
        ready = true
    }

    fun save() {
        sp.edit()
            .putBoolean("enabled", serviceEnabled)
            .putBoolean("delayed", delayedMode)
            .putInt("delay", delaySeconds)
            .putBoolean("muteMic", muteMic)
            .putBoolean("diag", diagnostic)
            .putBoolean("manualOnly", manualOnly)
            .putBoolean("callControls", callControls)
            .putString("recordMode", recordMode.name)
            .putBoolean("recordBoth", recordBothSides)
            .putBoolean("rejectUnanswered", rejectUnanswered)
            .putBoolean("ringOn", ringEnabled)
            .putString("tones", greetingsToJson(tones))
            .putString("callerTone", callerToneId)
            .putString("ownerTone", ownerTone.name)
            .putString("ownerToneId", ownerToneId)
            .putBoolean("ringVibrate", ringVibrate)
            .putInt("ringVol", ringVolume)
            .putInt("ringReps", ringMaxRepeats)
            .putInt("ringSecs", ringMaxSeconds)
            .putInt("ringGap", ringGapSec)
            .putString("ringTimeout", ringTimeoutAction.name)
            .putString("rejectAction", rejectAction.name)
            .putString("ringUi", ringUiToJson(ringUi))
            .putBoolean("voipInject", voipInject)
            .putBoolean("voipAuto", voipAuto)
            .putBoolean("voipAnswer", voipAnswer)
            .putBoolean("voipKeepMuted", voipKeepMuted)
            .putBoolean("rulesOn", rulesEnabled)
            .putString("rules", rulesToJson(rules))
            .remove("wa").remove("tg").remove("voipGreeting")
            .putBoolean("schedOn", scheduleGate)
            .putString("schedules", schedulesToJson(schedules))
            .putString("mode", answerMode.name)
            .putString("exclude", numsToJson(excludeList))
            .putString("only", numsToJson(onlyList))
            .putInt("gDelay", greetingDelaySec)
            .putInt("repeatCount", repeatCount)
            .putInt("repeatGap", repeatGapSec)
            .putBoolean("hangUp", hangUpAfter)
            .putInt("hangUpDelay", hangUpDelaySec)
            .putBoolean("spkFallback", speakerFallback)
            .putInt("spkVol", speakerVolume)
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

    // ------------------------------------------------------------------ schedules

    fun newScheduleId(): String = "s" + System.currentTimeMillis()

    /** Versions before 3.0 had one schedule (from/to) behind a switch: turn it into the first entry of the list. */
    private fun migrateSchedule(): List<Schedule> {
        if (!sp.getBoolean("schedOn", false)) return emptyList()
        return listOf(
            Schedule(
                id = "s_legacy", name = "Schedule 1", enabled = true,
                fromMin = sp.getInt("schedFrom", 22 * 60), toMin = sp.getInt("schedTo", 7 * 60),
                days = Schedules.ALL_DAYS, greetingId = null
            )
        )
    }

    private fun schedulesToJson(l: List<Schedule>): String {
        val a = JSONArray()
        l.forEach {
            val o = JSONObject().put("i", it.id).put("n", it.name).put("e", it.enabled)
                .put("f", it.fromMin).put("t", it.toMin).put("d", it.days)
            if (it.greetingId != null) o.put("g", it.greetingId)
            a.put(o)
        }
        return a.toString()
    }

    private fun schedulesFromJson(s: String?): List<Schedule> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Schedule(
                id = o.optString("i", "s$i"),
                name = o.optString("n", "Schedule"),
                enabled = o.optBoolean("e", true),
                fromMin = o.optInt("f", 0),
                toMin = o.optInt("t", 0),
                days = o.optInt("d", Schedules.ALL_DAYS),
                greetingId = if (o.has("g")) o.optString("g") else null,
            )
        }
    } catch (_: Throwable) { emptyList() }

    // ------------------------------------------------------------------ rules

    fun newRuleId(): String = "r" + System.currentTimeMillis()

    private fun rulesToJson(l: List<Rule>): String {
        val a = JSONArray()
        l.forEach { r ->
            val o = JSONObject()
                .put("i", r.id).put("n", r.name).put("e", r.enabled)
                .put("t", r.target.name).put("nums", JSONArray().also { arr ->
                    r.numbers.forEach { arr.put(JSONObject().put("n", it.number).put("l", it.label)) }
                })
                .put("a", r.action.name)
                .put("tm", r.timed).put("dy", r.days).put("f", r.fromMin).put("to", r.toMin)
            if (r.greetingId != null) o.put("g", r.greetingId)
            if (r.delaySec != null) o.put("d", r.delaySec)
            if (r.ringScreen != null) o.put("rs", r.ringScreen)
            a.put(o)
        }
        return a.toString()
    }

    private fun rulesFromJson(s: String?): List<Rule> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val nums = o.optJSONArray("nums")
            Rule(
                id = o.optString("i", "r$i"),
                name = o.optString("n", "Rule"),
                enabled = o.optBoolean("e", true),
                target = runCatching { RuleTarget.valueOf(o.optString("t", "NUMBERS")) }.getOrDefault(RuleTarget.NUMBERS),
                numbers = if (nums == null) emptyList() else (0 until nums.length()).map { j ->
                    val x = nums.getJSONObject(j)
                    NumEntry(x.optString("n", ""), x.optString("l", ""))
                },
                action = runCatching { RuleAction.valueOf(o.optString("a", "DEFAULT")) }.getOrDefault(RuleAction.DEFAULT),
                greetingId = if (o.has("g")) o.optString("g") else null,
                delaySec = if (o.has("d")) o.optInt("d") else null,
                timed = o.optBoolean("tm", false),
                days = o.optInt("dy", Schedules.ALL_DAYS),
                fromMin = o.optInt("f", 0),
                toMin = o.optInt("to", 0),
                ringScreen = if (o.has("rs")) o.optBoolean("rs") else null,
            )
        }
    } catch (_: Throwable) { emptyList() }

    // ------------------------------------------------------------------ greetings library

    fun greetingFile(ctx: Context, id: String): File {
        val dir = File(ctx.filesDir, "greetings").apply { mkdirs() }
        return File(dir, "$id.pcm")
    }

    fun toneFile(ctx: Context, id: String): File {
        val dir = File(ctx.filesDir, "tones").apply { mkdirs() }
        return File(dir, "$id.pcm")
    }

    fun addTone(item: GreetingItem) {
        tones = tones + item
        if (callerToneId == null) callerToneId = item.id
        save()
    }

    fun deleteTone(ctx: Context, id: String) {
        runCatching { toneFile(ctx, id).delete() }
        tones = tones.filter { it.id != id }
        if (callerToneId == id) callerToneId = tones.firstOrNull()?.id
        if (ownerToneId == id) ownerToneId = null
        save()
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
        schedules = schedules.map { if (it.greetingId == id) it.copy(greetingId = null) else it }
        rules = rules.map { if (it.greetingId == id) it.copy(greetingId = null) else it }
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
