package com.autoanswer.recorder

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun SettingsTab(a: Actions, tick: Int, openGreetings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Appear(0) { ScheduleCard() }
        Appear(1) { WhoCard(a, tick) }
        Appear(2) { TimingCard() }
        Appear(3) { VoipCard(a, tick) }
        Appear(4) { SilenceCard() }
        Appear(5) { GreetingsLinkCard(openGreetings) }
        Appear(6) { StorageCard(a) }
        Appear(7) { AdvancedCard() }
    }
}

// ---------------------------------------------------------------------- schedule

@Composable
private fun ScheduleCard() {
    var editing by remember { mutableStateOf<String?>(null) }    // "from" | "to"
    SectionCard("Schedule", Icons.Rounded.Schedule) {
        SwitchRow(
            "Only answer during these hours",
            "Outside the window the phone rings normally and nothing is answered.",
            Prefs.scheduleEnabled
        ) { Prefs.scheduleEnabled = it; Prefs.save() }
        AnimatedVisibility(visible = Prefs.scheduleEnabled) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(onClick = { editing = "from" }) { Text("From  ${AnswerPolicy.fmt(Prefs.scheduleFrom)}") }
                    FilledTonalButton(onClick = { editing = "to" }) { Text("To  ${AnswerPolicy.fmt(Prefs.scheduleTo)}") }
                }
                InfoText("Overnight ranges work too (for example 22:00 to 07:00). Same start and end = all day.")
            }
        }
    }
    when (editing) {
        "from" -> TimeDialog("Answer from", Prefs.scheduleFrom, { editing = null }) {
            Prefs.scheduleFrom = it; Prefs.save(); editing = null
        }
        "to" -> TimeDialog("Answer until", Prefs.scheduleTo, { editing = null }) {
            Prefs.scheduleTo = it; Prefs.save(); editing = null
        }
    }
}

// ---------------------------------------------------------------------- who to answer

@Composable
private fun WhoCard(a: Actions, tick: Int) {
    val contactsOk = remember(tick, ShizukuHelper.prepareVersion) { a.hasContactPerms() }
    SectionCard("Who to answer", Icons.Rounded.Contacts) {
        AnswerMode.entries.forEach { m ->
            RadioRow(m.title, m.desc, Prefs.answerMode == m) { Prefs.answerMode = m; Prefs.save() }
        }
        val mode = Prefs.answerMode
        val needsContacts = mode == AnswerMode.UNKNOWN_ONLY || mode == AnswerMode.CONTACTS_ONLY || mode == AnswerMode.CONTACTS_EXCEPT
        AnimatedVisibility(visible = needsContacts && !contactsOk) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Allow contacts & call log so saved numbers can be recognised.",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                FilledTonalButton(onClick = a.requestContactPerms) { Text("Grant") }
            }
        }
        AnimatedVisibility(visible = mode == AnswerMode.ALL_EXCEPT || mode == AnswerMode.CONTACTS_EXCEPT) {
            NumberListEditor("Never answer these", Prefs.excludeList, { Prefs.excludeList = it; Prefs.save() }, a)
        }
        AnimatedVisibility(visible = mode == AnswerMode.ONLY_NUMBERS) {
            NumberListEditor("Answer only these", Prefs.onlyList, { Prefs.onlyList = it; Prefs.save() }, a)
        }
        InfoText("Hidden numbers count as unsaved. Calls you answer yourself are never touched or recorded.")
    }
}

// ---------------------------------------------------------------------- timing

@Composable
private fun TimingCard() {
    SectionCard("When to answer", Icons.Rounded.Phone) {
        RadioRow("Immediately", null, !Prefs.delayedMode) { Prefs.delayedMode = false; Prefs.save() }
        RadioRow("After ringing for ${Prefs.delaySeconds} seconds", null, Prefs.delayedMode) {
            Prefs.delayedMode = true; Prefs.save()
        }
        Slider(
            value = Prefs.delaySeconds.toFloat(),
            onValueChange = { Prefs.delaySeconds = it.roundToInt() },
            onValueChangeFinished = { Prefs.save() },
            valueRange = 3f..60f,
            enabled = Prefs.delayedMode,
        )
    }
}

// ---------------------------------------------------------------------- WhatsApp / Telegram

@Composable
private fun VoipCard(a: Actions, tick: Int) {
    val listenerOk = remember(tick, ShizukuHelper.prepareVersion) { a.listenerEnabled() }
    val a11yOk = remember(tick, ShizukuHelper.prepareVersion) { a.accessibilityEnabled() }
    SectionCard("WhatsApp & Telegram calls", Icons.Rounded.Phone) {
        SwitchRow("Auto-answer WhatsApp calls", null, Prefs.whatsappEnabled) {
            Prefs.whatsappEnabled = it; Prefs.save()
            if (it && ShizukuHelper.bound) a.fixDevice()
        }
        SwitchRow("Auto-answer Telegram calls", null, Prefs.telegramEnabled) {
            Prefs.telegramEnabled = it; Prefs.save()
            if (it && ShizukuHelper.bound) a.fixDevice()
        }
        CheckRow(listenerOk, "Notification access", "Grant") { a.openListenerSettings() }
        CheckRow(a11yOk, "Accessibility fallback (taps the Answer button)", "Enable") { a.openAccessibilitySettings() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = a.fixDevice, enabled = ShizukuHelper.bound && !ShizukuHelper.preparing) {
                Text(if (ShizukuHelper.preparing) "Working..." else "Fix Poco/Xiaomi restrictions")
            }
            AnimatedVisibility(visible = ShizukuHelper.preparing) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            }
        }
        AnimatedVisibility(visible = ShizukuHelper.prepareResult.isNotEmpty()) {
            Text(ShizukuHelper.prepareResult, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
        InfoText(
            "The fix button uses Shizuku to switch off battery limits, allow background start / lock-screen display, " +
                "grant notification access and turn on the accessibility fallback. " +
                "Answer only: the greeting cannot be played into, and the call cannot be recorded for, WhatsApp/Telegram calls. " +
                "Uses the same timing and who-to-answer rules."
        )
    }
}

// ---------------------------------------------------------------------- caller audio on the phone

@Composable
private fun SilenceCard() {
    SectionCard("Caller's voice on this phone", Icons.Rounded.GraphicEq) {
        SwitchRow(
            "Silence it while the app handles the call",
            "When the app answers, the in-call volume drops to its lowest level (0 when the system allows it via Shizuku) " +
                "and returns to normal after the call. If recordings come out too quiet on your phone, turn this off.",
            Prefs.silenceCaller
        ) { Prefs.silenceCaller = it; Prefs.save() }
    }
}

// ---------------------------------------------------------------------- greetings link

@Composable
private fun GreetingsLinkCard(openGreetings: () -> Unit) {
    SectionCard("Greetings & custom voices", Icons.Rounded.RecordVoiceOver) {
        InfoText("Choose one greeting for everyone, or different ones for saved contacts, unknown numbers and specific people.")
        FilledTonalButton(onClick = openGreetings) { Text("Open greetings") }
    }
}

// ---------------------------------------------------------------------- storage

@Composable
private fun StorageCard(a: Actions) {
    SectionCard("Recordings location", Icons.Rounded.Folder) {
        RadioRow("Downloads folder", "Download/${Prefs.downloadsFolder.trim().ifEmpty { "CallAnswer" }}", Prefs.storageMode == "downloads") {
            Prefs.storageMode = "downloads"; Prefs.save(); Recordings.bump()
        }
        AnimatedVisibility(visible = Prefs.storageMode == "downloads") {
            OutlinedTextField(
                value = Prefs.downloadsFolder,
                onValueChange = { Prefs.downloadsFolder = it.take(40).replace("\\", "/"); Prefs.save(); Recordings.bump() },
                label = { Text("Folder name inside Downloads") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        RadioRow("Custom folder", Recordings.treeLabel() ?: "Pick any folder, including an SD card", Prefs.storageMode == "tree") {
            if (Prefs.treeUri == null) a.pickFolder()
            else { Prefs.storageMode = "tree"; Prefs.save(); Recordings.bump() }
        }
        AnimatedVisibility(visible = Prefs.storageMode == "tree") {
            OutlinedButton(onClick = a.pickFolder) { Text("Choose folder") }
        }
        InfoText(
            "Saving to: ${Recordings.describeDestination()}. Recordings made before a change stay where they were " +
                "and still show in the Recordings tab."
        )
    }
}

// ---------------------------------------------------------------------- advanced

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdvancedCard() {
    var open by rememberSaveable { mutableStateOf(false) }
    SectionCard("Advanced", Icons.Rounded.Tune) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Audio routing, microphone and diagnostics", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
        }
        AnimatedVisibility(visible = open) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Audio mode", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(-1 to "Default", 2 to "2", 3 to "3").forEach { (v, l) ->
                        FilterChip(selected = Prefs.audioMode == v, onClick = { Prefs.audioMode = v; Prefs.save() }, label = { Text(l) })
                    }
                }
                InfoText("2 = MODE_IN_CALL, 3 = MODE_IN_COMMUNICATION. Applied while the greeting is injected. Leave on Default unless the injection stays silent.")

                Text("Output type", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(-1 to "Default", 1 to "1", 2 to "2", 18 to "18", 14 to "14").forEach { (v, l) ->
                        FilterChip(selected = Prefs.outputType == v, onClick = { Prefs.outputType = v; Prefs.save() }, label = { Text(l) })
                    }
                }
                InfoText(
                    "Android output-device type the greeting track must reach: 18 = telephony (call line), 1 = earpiece, 2 = speaker. " +
                        "Default tries 18 automatically. 1, 2 and 14 are experiments and may play on the phone itself. " +
                        "The app still refuses to play unless the track really reached the chosen type."
                )

                SwitchRow(
                    "Mute phone microphone during the call",
                    "This app has no microphone permission. If the greeting is silent on your device, try turning this off once.",
                    Prefs.muteMic
                ) { Prefs.muteMic = it; Prefs.save() }

                SwitchRow(
                    "Diagnostic recording",
                    "Record without mixing the greeting. Have someone call you, then play the saved recording: " +
                        "if you hear the greeting in it, it reached the call line.",
                    Prefs.diagnostic
                ) { Prefs.diagnostic = it; Prefs.save() }
            }
        }
    }
}
