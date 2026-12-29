package com.autoanswer.recorder

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun HomeTab(a: Actions, tick: Int, openGreetings: () -> Unit, scroll: ScrollState) {
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Appear(0) { StatusCard(a) }
        Appear(1) { SetupCard(a, tick) }
        Appear(2) { GreetingSummaryCard(openGreetings) }
        Appear(3) { TestCard(a) }
        Appear(4) { CapabilityCard() }
    }
}

private fun summaryLine(): String {
    val who = if (Prefs.manualOnly) "Manual mode" else Prefs.answerMode.title
    val whenText = if (Prefs.delayedMode) "after ${Prefs.delaySeconds}s" else "immediately"
    val active = Prefs.schedules.count { it.enabled }
    val sched = when {
        Prefs.scheduleGate && active > 0 -> " · $active schedule(s)"
        active > 0 -> " · $active greeting schedule(s)"
        else -> ""
    }
    return "$who · $whenText$sched"
}

@Composable
private fun StatusCard(a: Actions) {
    val active = Prefs.serviceEnabled
    val container by animateColorAsState(
        if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        tween(450), label = "statusBg"
    )
    val content by animateColorAsState(
        if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        tween(450), label = "statusFg"
    )
    Card(
        // the whole card is the switch: a tap anywhere on it turns the service on or off
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).clickable { a.onToggle(!active) },
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
    ) {
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
            PulseDot(active)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Auto-answer", style = MaterialTheme.typography.titleLarge)
                AnimatedContent(
                    targetState = if (active) "Active - waiting for calls" else "Off",
                    transitionSpec = {
                        (slideInVertically(tween(250)) { it / 2 } + fadeIn(tween(250))) togetherWith
                            (slideOutVertically(tween(200)) { -it / 2 } + fadeOut(tween(150)))
                    },
                    label = "statusText"
                ) { t -> Text(t, style = MaterialTheme.typography.bodyMedium) }
                Text(summaryLine(), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = active, onCheckedChange = a.onToggle)
        }
    }
}

@Composable
private fun SetupCard(a: Actions, tick: Int) {
    val phoneOk = remember(tick) { a.hasPhonePerms() }
    val contactsOk = remember(tick) { a.hasContactPerms() }
    val batteryOk = remember(tick) { a.batteryOk() }
    val notifOk = remember(tick, ShizukuHelper.prepareVersion) { a.notificationsOk() }
    SectionCard("Setup", Icons.Rounded.Security) {
        CheckRow(phoneOk, "Phone & notification permissions", "Grant") { a.requestPerms() }
        CheckRow(
            notifOk,
            "Notifications allowed (call controls and the ring screen are notifications)",
            "Allow"
        ) { a.openNotificationSettings() }
        CheckRow(contactsOk, "Contacts & call log (for who-to-answer rules)", "Grant") { a.requestContactPerms() }
        CheckRow(
            ShizukuHelper.running,
            if (ShizukuHelper.running) "Shizuku is running" else "Shizuku is not running (start it via Wireless debugging)",
            "Open Shizuku"
        ) { a.openShizuku() }
        CheckRow(ShizukuHelper.granted, "Shizuku access for this app", "Grant") { a.requestShizuku() }
        CheckRow(batteryOk, "Battery optimization disabled (recommended)", "Allow") { a.batterySettings() }
    }
}

@Composable
private fun GreetingSummaryCard(openGreetings: () -> Unit) {
    SectionCard("Greetings", Icons.Rounded.RecordVoiceOver) {
        val def = Prefs.greetings.firstOrNull { it.id == Prefs.defaultGreetingId }
        Text(
            def?.let { "Default: ${it.name} (${it.seconds}s)" } ?: "No default greeting yet",
            style = MaterialTheme.typography.bodyLarge
        )
        val custom = Prefs.numberGreetings.size +
            (if (Prefs.contactsGreetingId != null) 1 else 0) + (if (Prefs.unknownGreetingId != null) 1 else 0)
        InfoText(
            (if (custom > 0) "$custom custom rule(s) · " else "Everyone hears the same greeting · ") +
                "played into the call line only, never on the phone speaker."
        )
        Button(onClick = openGreetings) { Text(if (Prefs.greetings.isEmpty()) "Add a greeting" else "Manage greetings") }
    }
}

@Composable
private fun TestCard(a: Actions) {
    SectionCard("Injection test", Icons.Rounded.Science) {
        InfoText(
            "Start any call, wait until it connects, then press Run test. The app plays a 1 kHz tone into the call line " +
                "and checks whether it shows up in the call uplink. The other side may hear a short beep."
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = a.runSelfTest,
                enabled = ShizukuHelper.bound && !ShizukuHelper.testing,
            ) { Text(if (ShizukuHelper.testing) "Testing..." else "Run test") }
            AnimatedVisibility(visible = ShizukuHelper.testing) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            }
        }
        AnimatedVisibility(visible = ShizukuHelper.testResult.isNotEmpty()) {
            Text(ShizukuHelper.testResult, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
    }
}

@Composable
private fun CapabilityCard() {
    SectionCard("Device capability", Icons.Rounded.GraphicEq) {
        Text(ShizukuHelper.probe, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        OutlinedButton(onClick = { ShizukuHelper.bind(); ShizukuHelper.probeNow() }) {
            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Re-check")
        }
        InfoText("pstnCallAudioInterceptable=true is required for greeting injection. If it is false, the greeting cannot be sent to the caller on this device.")
    }
}
