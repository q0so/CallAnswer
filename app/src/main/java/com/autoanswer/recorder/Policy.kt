package com.autoanswer.recorder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Calendar
import java.util.Locale

enum class AnswerMode(val title: String, val desc: String) {
    ALL("Everyone", "Answer every call"),
    UNKNOWN_ONLY("Unsaved numbers only", "Answer numbers that are not in your contacts"),
    CONTACTS_ONLY("Saved contacts only", "Answer only people saved in your contacts"),
    ALL_EXCEPT("Everyone except...", "Answer everyone except the numbers you list"),
    CONTACTS_EXCEPT("Contacts except...", "Answer saved contacts except the numbers you list"),
    ONLY_NUMBERS("Specific numbers only", "Answer only the numbers you list"),
}

data class NumEntry(val number: String, val label: String)

/** Who is calling, as far as we can tell. [aliases] are extra strings (notification title/text) used to match name rules. */
data class CallerInfo(
    val number: String?,
    val name: String?,
    val isContact: Boolean,
    val aliases: List<String> = emptyList(),
) {
    fun describe(): String {
        val who = name ?: "unknown name"
        val num = number ?: "hidden number"
        return "$who, $num${if (isContact) " [saved contact]" else ""}"
    }
}

object Callers {
    private const val BIDI = "\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"

    fun hasContacts(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasCallLog(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /** Keeps digits (any script -> ASCII) and one leading '+'. */
    fun normalize(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            if (ch == '+' && sb.isEmpty()) sb.append('+')
            else if (Character.isDigit(ch)) sb.append(Character.digit(ch, 10))
        }
        return sb.toString()
    }

    fun isNumberLike(s: String): Boolean {
        val t = s.filter { !it.isWhitespace() && it !in "-().$BIDI" }
        return t.isNotEmpty() && t.all { it.isDigit() || it == '+' } && t.count { it.isDigit() } >= 6
    }

    /** Looks a phone number up in the address book. */
    fun resolveNumber(ctx: Context, number: String?): CallerInfo {
        if (number.isNullOrBlank()) return CallerInfo(null, null, false)
        var name: String? = null
        var contact = false
        if (hasContacts(ctx)) {
            try {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
                ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        contact = true
                        name = c.getString(0)
                    }
                }
            } catch (_: Throwable) { /* treat as unknown */ }
        }
        return CallerInfo(number, name, contact)
    }

    private fun isSavedName(ctx: Context, name: String): Boolean = try {
        ctx.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID),
            "${ContactsContract.Contacts.DISPLAY_NAME} = ? COLLATE NOCASE",
            arrayOf(name), null
        )?.use { it.moveToFirst() } ?: false
    } catch (_: Throwable) { false }

    /** WhatsApp / Telegram calls: only notification texts are available, either a saved name or a phone number. */
    fun resolveVoip(ctx: Context, candidates: List<String>): CallerInfo {
        var number: String? = null
        var name: String? = null
        var contact = false
        for (c in candidates) {
            if (isNumberLike(c)) {
                val n = normalize(c)
                if (number == null) number = n
                val info = resolveNumber(ctx, n)
                if (info.isContact) { contact = true; name = info.name ?: name; break }
            } else if (hasContacts(ctx) && c.length <= 60 && isSavedName(ctx, c)) {
                contact = true; name = c; break
            }
        }
        if (name == null) name = candidates.firstOrNull { !isNumberLike(it) }
        return CallerInfo(number, name, contact, candidates)
    }

    fun matches(e: NumEntry, c: CallerInfo): Boolean {
        val en = e.number
        if (en.isNotBlank()) {
            val cn = c.number
            if (cn != null && PhoneNumberUtils.compare(en, cn)) return true
            if (c.aliases.any { isNumberLike(it) && PhoneNumberUtils.compare(en, normalize(it)) }) return true
        }
        if (e.label.isNotBlank()) {
            if (c.name.equals(e.label, ignoreCase = true)) return true
            if (c.aliases.any { it.equals(e.label, ignoreCase = true) }) return true
        }
        return false
    }

    /** Short, file-name-safe tag for a recording. */
    fun fileTag(c: CallerInfo): String {
        val raw = c.number ?: c.name ?: return ""
        val clean = raw.replace(Regex("[^\\p{L}\\p{N}+]"), "").take(20)
        return if (clean.isEmpty()) "" else "_$clean"
    }
}

/** Multiple time windows with days of the week. */
object Schedules {
    const val ALL_DAYS = 127                       // bits 0..6 = Mon..Sun
    const val WEEKDAYS = 31                        // Mon..Fri
    const val WEEKEND = 96                         // Sat, Sun
    val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    /** Calendar.DAY_OF_WEEK (Sun = 1 ... Sat = 7) -> 0 = Monday ... 6 = Sunday. */
    private fun dayIndex(cal: Calendar): Int = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7

    private fun has(days: Int, i: Int): Boolean = (days and (1 shl i)) != 0

    fun isActive(s: Schedule, cal: Calendar = Calendar.getInstance()): Boolean {
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val today = dayIndex(cal)
        val yesterday = (today + 6) % 7
        return when {
            s.fromMin == s.toMin -> has(s.days, today)                              // same start and end = all day
            s.fromMin < s.toMin -> has(s.days, today) && now >= s.fromMin && now < s.toMin
            else -> (has(s.days, today) && now >= s.fromMin) || (has(s.days, yesterday) && now < s.toMin)   // overnight
        }
    }

    /** First enabled schedule that is active right now (list order decides when windows overlap). */
    fun activeNow(): Schedule? {
        val cal = Calendar.getInstance()
        return Prefs.schedules.firstOrNull { it.enabled && isActive(it, cal) }
    }

    fun daysLabel(days: Int): String {
        if (days == ALL_DAYS) return "Every day"
        if (days == 0) return "No days"
        val runs = ArrayList<String>()
        var i = 0
        while (i < 7) {
            if (!has(days, i)) { i++; continue }
            var j = i
            while (j + 1 < 7 && has(days, j + 1)) j++
            runs.add(if (j - i >= 2) "${DAY_NAMES[i]}-${DAY_NAMES[j]}" else (i..j).joinToString(", ") { DAY_NAMES[it] })
            i = j + 1
        }
        return runs.joinToString(", ")
    }

    fun fmt(min: Int): String = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)

    fun summary(s: Schedule): String = "${daysLabel(s.days)} · ${fmt(s.fromMin)}-${fmt(s.toMin)}"
}

/** Per-number configurations (first enabled match wins). */
object Rules {
    private fun targetMatches(r: Rule, c: CallerInfo): Boolean = when (r.target) {
        RuleTarget.NUMBERS -> r.numbers.any { Callers.matches(it, c) }
        RuleTarget.CONTACTS -> c.isContact
        RuleTarget.UNKNOWN -> !c.isContact
        RuleTarget.EVERYONE -> true
    }

    fun matching(c: CallerInfo): Rule? {
        if (!Prefs.rulesEnabled) return null
        val cal = Calendar.getInstance()
        return Prefs.rules.firstOrNull { r ->
            r.enabled && targetMatches(r, c) &&
                (!r.timed || Schedules.isActive(Schedule(r.id, r.name, true, r.fromMin, r.toMin, r.days, null), cal))
        }
    }

    fun summary(r: Rule): String {
        val who = when (r.target) {
            RuleTarget.NUMBERS -> when {
                r.numbers.isEmpty() -> "no numbers yet"
                r.numbers.size == 1 -> r.numbers[0].label.ifBlank { r.numbers[0].number }
                else -> "${r.numbers[0].label.ifBlank { r.numbers[0].number }} +${r.numbers.size - 1}"
            }
            else -> r.target.title
        }
        val parts = ArrayList<String>()
        parts.add(who)
        parts.add(r.action.title)
        if (r.greetingId != null) {
            parts.add(
                if (r.greetingId == NO_GREETING) "no greeting"
                else "greeting: " + (Prefs.greetings.firstOrNull { it.id == r.greetingId }?.name ?: "missing")
            )
        }
        if (r.delaySec != null) parts.add("after ${r.delaySec}s")
        if (r.ringScreen != null) parts.add(if (r.ringScreen) "ring screen" else "no ring screen")
        if (r.timed) parts.add("${Schedules.daysLabel(r.days)} ${Schedules.fmt(r.fromMin)}-${Schedules.fmt(r.toMin)}")
        return parts.joinToString(" · ")
    }
}

object AnswerPolicy {
    data class Decision(val answer: Boolean, val reason: String)

    fun fmt(min: Int): String = Schedules.fmt(min)

    private fun inList(list: List<NumEntry>, c: CallerInfo) = list.any { Callers.matches(it, c) }

    fun decide(c: CallerInfo): Decision {
        // "Only answer during schedules": with no enabled schedule there is nothing to gate on, so everything is answered.
        if (Prefs.scheduleGate && Prefs.schedules.any { it.enabled } && Schedules.activeNow() == null) {
            return Decision(false, "outside all schedules")
        }
        return when (Prefs.answerMode) {
            AnswerMode.ALL -> Decision(true, "everyone")
            AnswerMode.UNKNOWN_ONLY ->
                if (c.isContact) Decision(false, "saved contact") else Decision(true, "not in contacts")
            AnswerMode.CONTACTS_ONLY ->
                if (c.isContact) Decision(true, "saved contact") else Decision(false, "not a saved contact")
            AnswerMode.ALL_EXCEPT ->
                if (inList(Prefs.excludeList, c)) Decision(false, "in the exclusion list") else Decision(true, "not excluded")
            AnswerMode.CONTACTS_EXCEPT -> when {
                !c.isContact -> Decision(false, "not a saved contact")
                inList(Prefs.excludeList, c) -> Decision(false, "in the exclusion list")
                else -> Decision(true, "saved contact, not excluded")
            }
            AnswerMode.ONLY_NUMBERS ->
                if (inList(Prefs.onlyList, c)) Decision(true, "in the allowed list") else Decision(false, "not in the allowed list")
        }
    }
}

object GreetingResolver {
    /** Picks the greeting: matching rule > specific number > active schedule > contacts/unknown group > default. null file = no greeting. */
    fun resolve(ctx: Context, c: CallerInfo, rule: Rule? = null): Pair<File?, String> {
        val chain = ArrayList<Pair<String, String?>>()
        if (rule != null && rule.greetingId != null) chain.add("rule \"${rule.name}\"" to rule.greetingId)
        Prefs.numberGreetings.firstOrNull { Callers.matches(NumEntry(it.number, it.label), c) }?.let {
            chain.add("number rule (${it.label.ifBlank { it.number }})" to it.greetingId)
        }
        Schedules.activeNow()?.let { sc ->
            if (sc.greetingId != null) chain.add("schedule \"${sc.name}\"" to sc.greetingId)
        }
        if (c.isContact) chain.add("saved contacts" to Prefs.contactsGreetingId)
        else chain.add("unknown numbers" to Prefs.unknownGreetingId)
        chain.add("default" to Prefs.defaultGreetingId)

        for ((why, id) in chain) {
            if (id == null) continue
            if (id == NO_GREETING) return Pair(null, "no greeting ($why)")
            val g = Prefs.greetings.firstOrNull { it.id == id } ?: continue
            val f = Prefs.greetingFile(ctx, id)
            if (f.exists() && f.length() > 0) return Pair(f, "${g.name} ($why)")
        }
        return Pair(null, "none configured")
    }
}
