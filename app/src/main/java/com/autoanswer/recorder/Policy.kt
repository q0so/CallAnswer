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

    /** VoIP calls (WhatsApp/Telegram): only a notification text is available, either a name or a number. */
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

object AnswerPolicy {
    data class Decision(val answer: Boolean, val reason: String)

    fun fmt(min: Int): String = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)

    fun withinSchedule(): Boolean {
        val cal = Calendar.getInstance()
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val f = Prefs.scheduleFrom
        val t = Prefs.scheduleTo
        return when {
            f == t -> true
            f < t -> now in f until t
            else -> now >= f || now < t         // overnight range
        }
    }

    private fun inList(list: List<NumEntry>, c: CallerInfo) = list.any { Callers.matches(it, c) }

    fun decide(c: CallerInfo): Decision {
        if (Prefs.scheduleEnabled && !withinSchedule()) {
            return Decision(false, "outside schedule ${fmt(Prefs.scheduleFrom)}-${fmt(Prefs.scheduleTo)}")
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
    /** Picks the greeting for this caller: specific number > contacts/unknown group > default. null file = no greeting. */
    fun resolve(ctx: Context, c: CallerInfo): Pair<File?, String> {
        val chain = ArrayList<Pair<String, String?>>()
        Prefs.numberGreetings.firstOrNull { Callers.matches(NumEntry(it.number, it.label), c) }?.let {
            chain.add("number rule (${it.label.ifBlank { it.number }})" to it.greetingId)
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
