package com.autoanswer.recorder

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ScrollState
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
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun SettingsTab(a: Actions, tick: Int, openGreetings: () -> Unit, openRing: () -> Unit, scroll: ScrollState) {
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Appear(0) { CallsCard() }
        Appear(1) { SchedulesCard() }
        Appear(2) { WhoCard(a, tick) }
        Appear(3) { RulesCard(a) }
        Appear(4) { RingLinkCard(openRing) }
        Appear(5) { TimingCard() }
        Appear(6) { PlaybackCard() }
        Appear(7) { SilenceCard() }
        Appear(8) { GreetingsLinkCard(openGreetings) }
        Appear(9) { VoipCard(a, tick) }
        Appear(10) { HelpersCard(a, tick) }
        Appear(11) { StorageCard(a) }
        Appear(12) { AdvancedCard() }
    }
}

// ---------------------------------------------------------------------- schedules

@Composable
private fun SchedulesCard() {
    var editing by remember { mutableStateOf<Schedule?>(null) }
    var creating by remember { mutableStateOf(false) }
    SectionCard("Schedules", Icons.Rounded.Schedule) {
        SwitchRow(
            "Only answer during schedules",
            "Off: calls are always answered and schedules only choose the greeting. " +
                "On: a call outside every enabled schedule keeps ringing.",
            Prefs.scheduleGate
        ) { Prefs.scheduleGate = it; Prefs.save() }

        if (Prefs.schedules.isEmpty()) {
            InfoText(
                "No schedules yet. For example 01:00-08:00 with an \"I am asleep\" greeting and " +
                    "14:00-20:00 with an \"I am at work\" greeting."
            )
        }
        Prefs.schedules.forEach { sc -> ScheduleRow(sc) { editing = sc } }

        FilledTonalButton(onClick = { creating = true }) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Add schedule")
        }
        InfoText("If two schedules overlap, the one higher in the list is used. Greeting priority: specific person, then schedule, then contacts/unknown group, then the default.")
    }

    if (creating) {
        ScheduleEditorDialog(
            initial = null,
            onDismiss = { creating = false },
            onSave = { sc -> Prefs.schedules = Prefs.schedules + sc; Prefs.save(); creating = false },
            onDelete = null,
        )
    }
    editing?.let { cur ->
        ScheduleEditorDialog(
            initial = cur,
            onDismiss = { editing = null },
            onSave = { sc ->
                Prefs.schedules = Prefs.schedules.map { if (it.id == sc.id) sc else it }
                Prefs.save(); editing = null
            },
            onDelete = {
                Prefs.schedules = Prefs.schedules.filter { it.id != cur.id }
                Prefs.save(); editing = null
            },
        )
    }
}

@Composable
private fun ScheduleRow(sc: Schedule, onEdit: () -> Unit) {
    val greetingText = when (sc.greetingId) {
        null -> "Normal greeting"
        NO_GREETING -> "No greeting (silent)"
        else -> Prefs.greetings.firstOrNull { it.id == sc.greetingId }?.name ?: "Missing greeting"
    }
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { onEdit() }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(sc.name, style = MaterialTheme.typography.bodyLarge)
            InfoText(Schedules.summary(sc))
            InfoText("Greeting: $greetingText")
        }
        Switch(
            checked = sc.enabled,
            onCheckedChange = { on ->
                Prefs.schedules = Prefs.schedules.map { if (it.id == sc.id) it.copy(enabled = on) else it }
                Prefs.save()
            }
        )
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
        SwitchRow(
            "Reject the calls I do not answer",
            "Off: those calls simply keep ringing. On: they are hung up while ringing (the caller hears a busy / declined tone).",
            Prefs.rejectUnanswered
        ) { Prefs.rejectUnanswered = it; Prefs.save() }
        InfoText("Hidden numbers count as unsaved. Calls you answer yourself are left alone (see Calls & controls).")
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

// ---------------------------------------------------------------------- greeting playback

@Composable
private fun PlaybackCard() {
    SectionCard("Greeting playback", Icons.Rounded.RecordVoiceOver) {
        SliderRow("Start the greeting after", "${Prefs.greetingDelaySec} s", Prefs.greetingDelaySec, 0, 30) {
            Prefs.greetingDelaySec = it
        }
        InfoText("Time between answering and the first word of the greeting. 0 = right away.")

        HorizontalDivider()
        SliderRow(
            "Play the greeting",
            if (Prefs.repeatCount == 1) "once" else "${Prefs.repeatCount} times",
            Prefs.repeatCount, 1, 10
        ) { Prefs.repeatCount = it }
        SliderRow(
            "Wait between repeats", "${Prefs.repeatGapSec} s", Prefs.repeatGapSec, 0, 30,
            enabled = Prefs.repeatCount > 1
        ) { Prefs.repeatGapSec = it }
        InfoText("The wait starts when the greeting has finished, then it plays again until the number of times is reached.")

        HorizontalDivider()
        SwitchRow(
            "Hang up after the greeting",
            "Ends the call when the last repetition has finished. Calls without a greeting are left open.",
            Prefs.hangUpAfter
        ) { Prefs.hangUpAfter = it; Prefs.save() }
        AnimatedVisibility(visible = Prefs.hangUpAfter) {
            SliderRow("Wait before hanging up", "${Prefs.hangUpDelaySec} s", Prefs.hangUpDelaySec, 0, 30) {
                Prefs.hangUpDelaySec = it
            }
        }

        HorizontalDivider()
        SwitchRow(
            "Loudspeaker fallback",
            "If this phone cannot send audio into the call line (some Samsung phones, for example), play the greeting " +
                "through the loudspeaker; the caller hears it through the microphone.",
            Prefs.speakerFallback
        ) { Prefs.speakerFallback = it; Prefs.save() }
        SliderRow("Loudspeaker volume", "${Prefs.speakerVolume}%", Prefs.speakerVolume, 20, 100) {
            Prefs.speakerVolume = it
        }
        InfoText("Used for the fallback above and for WhatsApp / Telegram calls.")
    }
}

// ---------------------------------------------------------------------- calls & controls

@Composable
private fun CallsCard() {
    SectionCard("Calls & controls", Icons.Rounded.Phone) {
        SwitchRow(
            "Manual mode",
            "Nothing is answered, rejected, played, muted or hung up automatically. Only the call-controls notification " +
                "appears during calls, so you decide when a greeting plays. Keep Auto-answer switched on for it to work.",
            Prefs.manualOnly
        ) { Prefs.manualOnly = it; Prefs.save() }
        SwitchRow(
            "Call controls notification",
            "During any call (incoming, outgoing, ongoing) a notification lets you play or pause the greeting, restart it " +
                "from the beginning or choose another greeting from your list.",
            Prefs.callControls
        ) { Prefs.callControls = it; Prefs.save() }

        HorizontalDivider()
        Text("Recording", style = MaterialTheme.typography.titleSmall)
        RecordMode.entries.forEach { m ->
            RadioRow(m.title, m.desc, Prefs.recordMode == m) { Prefs.recordMode = m; Prefs.save() }
        }
        SwitchRow(
            "Record both sides",
            "Your own voice and the other person's. Off: only the other person (plus the greeting). " +
                "If a recording comes out silent or one-sided on your phone, turn this off.",
            Prefs.recordBothSides
        ) { Prefs.recordBothSides = it; Prefs.save() }
        InfoText("Recordings are named call_date_time_in|out_number.")
    }
}

// ---------------------------------------------------------------------- per-number rules

@Composable
private fun RulesCard(a: Actions) {
    var editing by remember { mutableStateOf<Rule?>(null) }
    var creating by remember { mutableStateOf(false) }
    SectionCard("Rules per number", Icons.Rounded.Contacts) {
        SwitchRow("Use rules", "Master switch for all the rules below.", Prefs.rulesEnabled) {
            Prefs.rulesEnabled = it; Prefs.save()
        }
        if (Prefs.rules.isEmpty()) {
            InfoText(
                "No rules yet. For example: reject these numbers; a special greeting for family; start the greeting after " +
                    "10 seconds for a friend; another greeting for work calls on weekdays."
            )
        }
        Prefs.rules.forEachIndexed { i, r ->
            RuleRow(r, onUp = if (i > 0) ({ moveRuleUp(r.id) }) else null) { editing = r }
        }
        FilledTonalButton(onClick = { creating = true }) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Add rule")
        }
        InfoText(
            "The first enabled rule (top of the list) that matches an incoming call decides: answer / reject / leave ringing / " +
                "manual, which greeting plays and after how long. Rules need the caller's number, so grant contacts & call log access."
        )
    }

    if (creating) {
        RuleEditorDialog(
            a = a,
            initial = null,
            onDismiss = { creating = false },
            onSave = { r -> Prefs.rules = Prefs.rules + r; Prefs.save(); creating = false },
            onDelete = null,
        )
    }
    editing?.let { cur ->
        RuleEditorDialog(
            a = a,
            initial = cur,
            onDismiss = { editing = null },
            onSave = { r ->
                Prefs.rules = Prefs.rules.map { if (it.id == r.id) r else it }
                Prefs.save(); editing = null
            },
            onDelete = {
                Prefs.rules = Prefs.rules.filter { it.id != cur.id }
                Prefs.save(); editing = null
            },
        )
    }
}

private fun moveRuleUp(id: String) {
    val list = Prefs.rules.toMutableList()
    val i = list.indexOfFirst { it.id == id }
    if (i > 0) {
        list.add(i - 1, list.removeAt(i))
        Prefs.rules = list
        Prefs.save()
    }
}

@Composable
private fun RuleRow(r: Rule, onUp: (() -> Unit)?, onEdit: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { onEdit() }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(r.name, style = MaterialTheme.typography.bodyLarge)
            InfoText(Rules.summary(r))
        }
        if (onUp != null) {
            IconButton(onClick = onUp) { Icon(Icons.Rounded.ExpandLess, "Move up") }
        }
        Switch(
            checked = r.enabled,
            onCheckedChange = { on ->
                Prefs.rules = Prefs.rules.map { if (it.id == r.id) it.copy(enabled = on) else it }
                Prefs.save()
            }
        )
    }
}

// ---------------------------------------------------------------------- WhatsApp / Telegram

@Composable
private fun VoipCard(a: Actions, tick: Int) {
    val listenerOk = remember(tick, ShizukuHelper.prepareVersion) { a.listenerEnabled() }
    SectionCard("WhatsApp & Telegram calls", Icons.Rounded.Phone) {
        SwitchRow(
            "Greeting controls in these calls",
            "When a WhatsApp or Telegram call connects, a notification lets you play a greeting INTO the call " +
                "(Play / Pause, Talk, Other greeting). The other person hears it as if it came from your microphone.",
            Prefs.voipInject
        ) { Prefs.voipInject = it; Prefs.save() }
        AnimatedVisibility(visible = Prefs.voipInject) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchRow(
                    "Answer these calls automatically",
                    "Same rules as normal calls: rules per number, schedules, who to answer, reject, ring screen, greeting, " +
                        "delays, repeats and hang-up. The greeting or ring tone then goes into the call.",
                    Prefs.voipAnswer
                ) { Prefs.voipAnswer = it; Prefs.save(); if (it && ShizukuHelper.bound) a.fixDevice() }
                SwitchRow(
                    "Play the greeting automatically",
                    "For calls you answer yourself: it starts as soon as the call connects (after the greeting start delay).",
                    Prefs.voipAuto
                ) { Prefs.voipAuto = it; Prefs.save() }
                SwitchRow(
                    "Keep my microphone muted after the greeting",
                    "Like a normal auto-answered call: once the greeting or ring tone is over the other person keeps hearing " +
                        "silence (not your room) until you press Talk in the notification or answer on the ring screen.",
                    Prefs.voipKeepMuted
                ) { Prefs.voipKeepMuted = it; Prefs.save() }
                CheckRow(listenerOk, "Notification access (detects the connected call)", "Grant") { a.openListenerSettings() }
                CheckRow(ShizukuHelper.bound, "Shizuku connected (needed for the audio routing)", "Open Shizuku") { a.openShizuku() }
            }
        }
        InfoText(
            "Works like the VirtuMic virtual microphone: Android 13 or newer, Shizuku running. While the greeting plays, your own " +
                "microphone is replaced; press Talk to get it back. Recording follows Calls & controls > Recording (the other person " +
                "and the greeting are recorded, not your own voice). " +
                "Answering uses the call notification's Answer button (and the accessibility fallback if the phone blocks it), " +
                "so Notification access is required; the Fix button in Answering helpers sets up the phone for it."
        )
    }
}

// ---------------------------------------------------------------------- answering helpers

@Composable
private fun HelpersCard(a: Actions, tick: Int) {
    val listenerOk = remember(tick, ShizukuHelper.prepareVersion) { a.listenerEnabled() }
    val a11yOk = remember(tick, ShizukuHelper.prepareVersion) { a.accessibilityEnabled() }
    SectionCard("Answering helpers", Icons.Rounded.Phone) {
        InfoText("Only needed on phones that ignore the normal answer command (some Samsung phones). The Log tab shows which step answered.")
        CheckRow(listenerOk, "Notification access (presses Answer in the phone app's notification)", "Grant") { a.openListenerSettings() }
        CheckRow(a11yOk, "Accessibility fallback (taps the Answer button)", "Enable") { a.openAccessibilitySettings() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = a.fixDevice, enabled = ShizukuHelper.bound && !ShizukuHelper.preparing) {
                Text(if (ShizukuHelper.preparing) "Working..." else "Fix Poco/Xiaomi/Samsung restrictions")
            }
            AnimatedVisibility(visible = ShizukuHelper.preparing) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            }
        }
        AnimatedVisibility(visible = ShizukuHelper.prepareResult.isNotEmpty()) {
            Text(ShizukuHelper.prepareResult, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
        InfoText(
            "The fix button uses Shizuku to switch off battery limits, allow background start and lock-screen display, " +
                "grant notification access and turn on the accessibility fallback."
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

// ---------------------------------------------------------------------- ring screen link

@Composable
private fun RingLinkCard(openRing: () -> Unit) {
    SectionCard("Ring screen", Icons.Rounded.Notifications) {
        SwitchRow(
            "Look like an incoming call",
            if (Prefs.ringEnabled) "On: the app answers, you see Answer / Reject and the caller hears a ring tone."
            else "Off: the app answers and plays the greeting straight away.",
            Prefs.ringEnabled
        ) { Prefs.ringEnabled = it; Prefs.save() }
        FilledTonalButton(onClick = openRing) { Text("Customise the ring screen") }
        InfoText("Tones, ringing time, what Reject does, and the look: colours, font, background, button shapes and animations.")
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
