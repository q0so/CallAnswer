package com.autoanswer.recorder

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.random.Random

private fun upd(f: (RingUi) -> RingUi) {
    Prefs.ringUi = f(Prefs.ringUi)
    Prefs.save()
}

private fun fmtDuration(s: Int): String = if (s <= 0) "no limit" else if (s < 60) "$s s" else "${s / 60} min ${s % 60} s"

@Composable
fun RingPage(a: Actions, tick: Int) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Appear(0) { PreviewCard() }
        Appear(1) { BehaviourCard(a, tick) }
        Appear(2) { TonesCard(a) }
        Appear(3) { StyleCard() }
        Appear(4) { NameCard(a) }
        Appear(5) { BackgroundCard(a) }
        Appear(6) { ButtonsCard() }
    }
}

// ---------------------------------------------------------------------- preview

@Composable
private fun PreviewCard() {
    var confirm by remember { mutableStateOf(false) }
    SectionCard("Preview", Icons.Rounded.Palette) {
        Box(Modifier.fillMaxWidth().height(470.dp).clip(MaterialTheme.shapes.extraLarge)) {
            IncomingCallScreen(Prefs.ringUi, "Alex Morgan", "+1 555 0100", preview = true, onAnswer = {}, onReject = {})
        }
        InfoText("This is how the call looks. Everything below changes it live.")
        OutlinedButton(onClick = { confirm = true }) {
            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Reset")
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Reset the ring screen?") },
            text = {
                Text(
                    "\"Look only\" sets colours, font, background, buttons and animations back to the defaults. " +
                        "\"Look and ringing\" also resets tone choices, ringing time, vibration, volume and the Reject / time-up actions. " +
                        "Your ring tones, and the on/off switch, stay as they are."
                )
            },
            confirmButton = {
                TextButton(onClick = { resetLook(); resetBehaviour(); confirm = false }) { Text("Look and ringing") }
            },
            dismissButton = {
                TextButton(onClick = { resetLook(); confirm = false }) { Text("Look only") }
            },
        )
    }
}

private fun resetLook() {
    Prefs.ringUi = RingUi()
    Prefs.save()
}

private fun resetBehaviour() {
    Prefs.ownerTone = OwnerTone.PHONE
    Prefs.ownerToneId = null
    Prefs.ringVibrate = true
    Prefs.ringVolume = 100
    Prefs.ringMaxRepeats = 0
    Prefs.ringMaxSeconds = 45
    Prefs.ringGapSec = 1
    Prefs.ringTimeoutAction = RingEnd.AUTO_REPLY
    Prefs.rejectAction = RingEnd.HANG_UP
    Prefs.save()
}

// ---------------------------------------------------------------------- behaviour

@Composable
private fun BehaviourCard(a: Actions, tick: Int) {
    val fullOk = remember(tick, ShizukuHelper.prepareVersion) { a.fullScreenOk() }
    SectionCard("Ringing before the greeting", Icons.Rounded.Notifications) {
        SwitchRow(
            "Look like an incoming call",
            "The app answers, but you see an incoming-call screen with Answer / Reject while the caller hears a ring tone. " +
                "Answer: you talk to the caller. Reject: hang up or hand over to the auto-reply. Rules can override this per number.",
            Prefs.ringEnabled
        ) { Prefs.ringEnabled = it; Prefs.save() }

        CheckRow(fullOk, "Full-screen call notifications allowed", "Allow") { a.openFullScreenSettings() }
        InfoText("Phone locked or idle: the whole screen opens. Another app in use: a call notification slides in from the top, like a real call.")

        HorizontalDivider()
        Text("Tone the caller hears", style = MaterialTheme.typography.titleSmall)
        TonePicker(Prefs.callerToneId, "No tone (silence)") { Prefs.callerToneId = it; Prefs.save() }

        Text("Tone you hear", style = MaterialTheme.typography.titleSmall)
        ChipRow(OwnerTone.entries, Prefs.ownerTone, { it.title }) { Prefs.ownerTone = it; Prefs.save() }
        AnimatedVisibility(visible = Prefs.ownerTone == OwnerTone.OWN) {
            TonePicker(Prefs.ownerToneId, "Choose a tone") { Prefs.ownerToneId = it; Prefs.save() }
        }
        SwitchRow("Vibrate", null, Prefs.ringVibrate) { Prefs.ringVibrate = it; Prefs.save() }
        SliderRow("Ring volume (your side)", "${Prefs.ringVolume}%", Prefs.ringVolume, 20, 100) { Prefs.ringVolume = it }

        HorizontalDivider()
        Text("How long it rings", style = MaterialTheme.typography.titleSmall)
        SliderRow(
            "Repeat the tone",
            if (Prefs.ringMaxRepeats == 0) "no limit" else "${Prefs.ringMaxRepeats} times",
            Prefs.ringMaxRepeats, 0, 50
        ) { Prefs.ringMaxRepeats = it }
        SliderRow("Ring for up to", fmtDuration(Prefs.ringMaxSeconds), Prefs.ringMaxSeconds, 0, 600) { Prefs.ringMaxSeconds = it }
        SliderRow("Pause between repeats", "${Prefs.ringGapSec} s", Prefs.ringGapSec, 0, 10) { Prefs.ringGapSec = it }
        InfoText("Whichever limit comes first ends the ringing. With both set to \"no limit\" it rings until you decide or the caller hangs up.")

        Text("When the time is up", style = MaterialTheme.typography.titleSmall)
        RingEnd.entries.forEach { e ->
            RadioRow(e.title, null, Prefs.ringTimeoutAction == e) { Prefs.ringTimeoutAction = e; Prefs.save() }
        }
        Text("When you press Reject", style = MaterialTheme.typography.titleSmall)
        RingEnd.entries.forEach { e ->
            RadioRow(e.title, null, Prefs.rejectAction == e) { Prefs.rejectAction = e; Prefs.save() }
        }
    }
}

@Composable
private fun TonesCard(a: Actions) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    SectionCard("Ring tones", Icons.Rounded.LibraryMusic) {
        if (Prefs.tones.isEmpty()) InfoText("No tones yet. Add an MP3 (or any audio file). These are separate from your greetings.")
        Prefs.tones.forEach { t ->
            ListItem(
                headlineContent = { Text(t.name) },
                supportingContent = { Text("${t.seconds}s") },
                trailingContent = {
                    IconButton(onClick = { Prefs.deleteTone(ctx, t.id) }) { Icon(Icons.Rounded.Delete, "Delete tone") }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
        }
        Button(onClick = a.addTone) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Add tone")
        }
    }
}

@Composable
private fun TonePicker(selectedId: String?, noneLabel: String, onSelect: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = Prefs.tones.firstOrNull { it.id == selectedId }?.name ?: noneLabel
    Box {
        FilledTonalButton(onClick = { open = true }) { Text(label, maxLines = 1) }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            androidx.compose.material3.DropdownMenuItem(text = { Text(noneLabel) }, onClick = { onSelect(null); open = false })
            Prefs.tones.forEach { t ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text("${t.name} (${t.seconds}s)") },
                    onClick = { onSelect(t.id); open = false }
                )
            }
        }
    }
}

// ---------------------------------------------------------------------- style

@Composable
private fun StyleCard() {
    SectionCard("Style preset", Icons.Rounded.Palette) {
        ChipRow(RingPreset.entries, Prefs.ringUi.preset, { it.title }) { p -> upd { it.withPreset(p) } }
        InfoText("A preset only sets a starting look (colours, shapes, layout). Change anything afterwards below.")
    }
}

@Composable
private fun NameCard(a: Actions) {
    val ui = Prefs.ringUi
    SectionCard("Caller name", Icons.Rounded.Palette) {
        ColorChoice("Colour", ui.nameColor, "Automatic") { c -> upd { it.copy(nameColor = c) } }
        Text("Style", style = MaterialTheme.typography.titleSmall)
        ChipRow(NameStyle.entries, ui.nameStyle, { it.title }) { s -> upd { it.copy(nameStyle = s) } }
        Text("Font", style = MaterialTheme.typography.titleSmall)
        InfoText(if (ui.fontPath != null) "Using: ${ui.fontName.ifBlank { "custom font" }}" else "Using the default font")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = a.pickFont) { Text("Upload .ttf") }
            if (ui.fontPath != null) {
                OutlinedButton(onClick = { upd { it.copy(fontPath = null, fontName = "") } }) { Text("Default font") }
            }
        }
    }
}

@Composable
private fun BackgroundCard(a: Actions) {
    val ui = Prefs.ringUi
    SectionCard("Background", Icons.Rounded.Palette) {
        ChipRow(BgMode.entries, ui.bgMode, { it.title }) { m -> upd { it.copy(bgMode = m) } }
        AnimatedVisibility(visible = ui.bgMode == BgMode.COLOR) {
            ColorChoice("Background colour", ui.bgColor, null) { c -> upd { it.copy(bgColor = if (c == 0) 0xFF14161A.toInt() else c) } }
        }
        AnimatedVisibility(visible = ui.bgMode == BgMode.IMAGE) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoText(if (ui.bgImage != null) "An image is selected." else "No image chosen yet.")
                FilledTonalButton(onClick = a.pickBackground) { Text("Choose image") }
            }
        }
        AnimatedVisibility(visible = ui.bgMode == BgMode.GENERATED) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Artwork", style = MaterialTheme.typography.titleSmall)
                ChipRow(BgGen.entries, ui.bgGen, { it.title }) { g -> upd { it.copy(bgGen = g) } }
                FilledTonalButton(onClick = { upd { it.copy(bgSeed = Random.nextInt()) } }) { Text("New random picture") }
                InfoText("Drawn from your Material You colours. The same picture is kept until you ask for a new one.")
            }
        }
        AnimatedVisibility(visible = ui.bgMode == BgMode.IMAGE || ui.bgMode == BgMode.GENERATED) {
            SliderRow("Blur", "${ui.bgBlur}", ui.bgBlur, 0, 25) { v -> Prefs.ringUi = Prefs.ringUi.copy(bgBlur = v) }
        }
    }
}

@Composable
private fun ButtonsCard() {
    val ui = Prefs.ringUi
    val cs = MaterialTheme.colorScheme
    SectionCard("Answer and Reject buttons", Icons.Rounded.Palette) {
        Text("Answer button shape", style = MaterialTheme.typography.titleSmall)
        ShapePicker(ui.answerShape, if (ui.answerColor != 0) Color(ui.answerColor) else cs.primary) { s -> upd { it.copy(answerShape = s) } }
        ColorChoice("Answer colour", ui.answerColor, "Theme") { c -> upd { it.copy(answerColor = c) } }
        ColorChoice("Answer phone icon colour", ui.answerIconColor, "Automatic") { c -> upd { it.copy(answerIconColor = c) } }

        HorizontalDivider()
        Text("Reject button shape", style = MaterialTheme.typography.titleSmall)
        ShapePicker(ui.rejectShape, if (ui.rejectColor != 0) Color(ui.rejectColor) else cs.error) { s -> upd { it.copy(rejectShape = s) } }
        ColorChoice("Reject colour", ui.rejectColor, "Theme") { c -> upd { it.copy(rejectColor = c) } }
        ColorChoice("Reject phone icon colour", ui.rejectIconColor, "Automatic") { c -> upd { it.copy(rejectIconColor = c) } }

        HorizontalDivider()
        SliderRow("Button size", "${ui.btnSize} dp", ui.btnSize, 56, 120) { v -> Prefs.ringUi = Prefs.ringUi.copy(btnSize = v) }

        Text("How you answer", style = MaterialTheme.typography.titleSmall)
        ChipRow(Interaction.entries, ui.interaction, { it.title }) { i -> upd { it.copy(interaction = i) } }
        InfoText("Tap: one touch. Swipe up: drag the button up to confirm, so a pocket touch cannot answer or reject.")

        Text("Answer button animation", style = MaterialTheme.typography.titleSmall)
        ChipRow(BtnAnim.entries, ui.answerAnim, { it.title }) { x -> upd { it.copy(answerAnim = x) } }
        Text("Reject button animation", style = MaterialTheme.typography.titleSmall)
        ChipRow(BtnAnim.entries, ui.rejectAnim, { it.title }) { x -> upd { it.copy(rejectAnim = x) } }

        HorizontalDivider()
        SwitchRow("Buttons in the corners", "Off: both buttons together in the middle.", ui.spread) { v -> upd { it.copy(spread = v) } }
        SwitchRow("Show labels under the buttons", null, ui.showLabels) { v -> upd { it.copy(showLabels = v) } }
        SwitchRow("Show the round contact picture", null, ui.showAvatar) { v -> upd { it.copy(showAvatar = v) } }
    }
}

// ---------------------------------------------------------------------- small controls

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChipRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShapePicker(selected: BtnShape, color: Color, onSelect: (BtnShape) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BtnShape.entries.forEach { s ->
            val on = s == selected
            Box(
                Modifier
                    .size(48.dp)
                    .clip(PolarShape(s))
                    .background(if (on) color else color.copy(alpha = 0.28f))
                    .clickable { onSelect(s) },
                contentAlignment = Alignment.Center
            ) {
                if (on) Icon(Icons.Rounded.Check, s.title, Modifier.size(22.dp), tint = Color.White)
            }
        }
    }
}

private val SWATCHES = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFFE5484D, 0xFFFF8A3D, 0xFFFFC53D, 0xFF2BB673,
    0xFF1FC4C4, 0xFF3D8BFF, 0xFF7C5CFF, 0xFFD65CFF, 0xFFFF5C9E,
).map { it.toInt() }

/** A row of colour dots: "automatic / theme" (value 0), some fixed colours and a custom HSV picker. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorChoice(title: String, color: Int, autoLabel: String?, onChange: (Int) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (autoLabel != null) {
                FilterChip(selected = color == 0, onClick = { onChange(0) }, label = { Text(autoLabel) })
            }
            SWATCHES.forEach { c ->
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(c))
                        .border(if (c == color) 3.dp else 1.dp, if (c == color) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                        .clickable { onChange(c) }
                )
            }
            FilledTonalButton(onClick = { custom = true }) { Text("Custom") }
        }
    }
    if (custom) {
        ColorDialog(color, onDismiss = { custom = false }) { picked -> custom = false; onChange(picked) }
    }
}

@Composable
private fun ColorDialog(initial: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val hsv = remember {
        FloatArray(3).also { android.graphics.Color.colorToHSV(if (initial == 0) 0xFF6750A4.toInt() else initial, it) }
    }
    var h by remember { mutableFloatStateOf(hsv[0]) }
    var s by remember { mutableFloatStateOf(hsv[1]) }
    var v by remember { mutableFloatStateOf(hsv[2]) }
    val argb = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom colour") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.fillMaxWidth().height(56.dp).clip(MaterialTheme.shapes.large).background(Color(argb)))
                Text("Hue", style = MaterialTheme.typography.labelMedium)
                Slider(value = h, onValueChange = { h = it }, valueRange = 0f..360f)
                Text("Saturation", style = MaterialTheme.typography.labelMedium)
                Slider(value = s, onValueChange = { s = it }, valueRange = 0f..1f)
                Text("Brightness", style = MaterialTheme.typography.labelMedium)
                Slider(value = v, onValueChange = { v = it }, valueRange = 0f..1f)
            }
        },
        confirmButton = { TextButton(onClick = { onPick(argb) }) { Text("Use") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
