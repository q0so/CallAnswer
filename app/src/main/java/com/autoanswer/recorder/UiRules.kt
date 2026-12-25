package com.autoanswer.recorder

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Create or edit one per-number rule: who, what to do, which greeting, after how long, and when. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RuleEditorDialog(
    a: Actions,
    initial: Rule?,
    onDismiss: () -> Unit,
    onSave: (Rule) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(initial?.name ?: "Rule ${Prefs.rules.size + 1}") }
    var target by remember { mutableStateOf(initial?.target ?: RuleTarget.NUMBERS) }
    var numbers by remember { mutableStateOf(initial?.numbers ?: emptyList()) }
    var action by remember { mutableStateOf(initial?.action ?: RuleAction.DEFAULT) }
    var greeting by remember { mutableStateOf(initial?.greetingId) }
    var customDelay by remember { mutableStateOf(initial?.delaySec != null) }
    var delaySec by remember { mutableIntStateOf(initial?.delaySec ?: 5) }
    var ringScreen by remember { mutableStateOf(initial?.ringScreen) }
    var timed by remember { mutableStateOf(initial?.timed ?: false) }
    var days by remember { mutableStateOf(initial?.days ?: Schedules.ALL_DAYS) }
    var from by remember { mutableIntStateOf(initial?.fromMin ?: (8 * 60)) }
    var to by remember { mutableIntStateOf(initial?.toMin ?: (17 * 60)) }
    var editing by remember { mutableStateOf<String?>(null) }      // "from" | "to"

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
            modifier = Modifier.padding(20.dp)
        ) {
            Column(
                Modifier.padding(24.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(if (initial == null) "New rule" else "Edit rule", style = MaterialTheme.typography.titleLarge)

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(30) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Applies to", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuleTarget.entries.forEach { t ->
                        FilterChip(selected = target == t, onClick = { target = t }, label = { Text(t.title) })
                    }
                }
                AnimatedVisibility(visible = target == RuleTarget.NUMBERS) {
                    NumberListEditor("Numbers for this rule", numbers, { numbers = it }, a)
                }

                HorizontalDivider()
                Text("What to do", style = MaterialTheme.typography.titleSmall)
                RuleAction.entries.forEach { act ->
                    RadioRow(act.title, act.desc, action == act) { action = act }
                }

                HorizontalDivider()
                Text("Greeting for these calls", style = MaterialTheme.typography.titleSmall)
                GreetingPicker(greeting, "Normal greeting (no override)") { greeting = it }
                SwitchRow("Custom start delay", "Wait this long after answering before the greeting starts.", customDelay) { customDelay = it }
                AnimatedVisibility(visible = customDelay) {
                    SliderRow("Start the greeting after", "$delaySec s", delaySec, 0, 30) { delaySec = it }
                }

                HorizontalDivider()
                Text("Ring screen for these calls", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = ringScreen == null, onClick = { ringScreen = null }, label = { Text("General setting") })
                    FilterChip(selected = ringScreen == true, onClick = { ringScreen = true }, label = { Text("Always") })
                    FilterChip(selected = ringScreen == false, onClick = { ringScreen = false }, label = { Text("Never") })
                }
                InfoText("Always: the call looks like an incoming call to you before the greeting. Never: the greeting starts at once.")

                HorizontalDivider()
                SwitchRow("Only at certain times", "The rule is ignored outside these days and hours.", timed) { timed = it }
                AnimatedVisibility(visible = timed) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Schedules.DAY_NAMES.forEachIndexed { i, d ->
                                val on = (days and (1 shl i)) != 0
                                FilterChip(selected = on, onClick = { days = days xor (1 shl i) }, label = { Text(d) })
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            FilledTonalButton(onClick = { editing = "from" }) { Text("From  ${Schedules.fmt(from)}") }
                            FilledTonalButton(onClick = { editing = "to" }) { Text("To  ${Schedules.fmt(to)}") }
                        }
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (onDelete != null) {
                        TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                        Spacer(Modifier.weight(1f))
                    }
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(
                        enabled = name.isNotBlank() && (target != RuleTarget.NUMBERS || numbers.isNotEmpty()) && (!timed || days != 0),
                        onClick = {
                            onSave(
                                Rule(
                                    id = initial?.id ?: Prefs.newRuleId(),
                                    name = name.trim(),
                                    enabled = initial?.enabled ?: true,
                                    target = target,
                                    numbers = if (target == RuleTarget.NUMBERS) numbers else emptyList(),
                                    action = action,
                                    greetingId = greeting,
                                    delaySec = if (customDelay) delaySec else null,
                                    timed = timed,
                                    days = days,
                                    fromMin = from,
                                    toMin = to,
                                    ringScreen = ringScreen,
                                )
                            )
                        }
                    ) { Text("Save") }
                }
            }
        }
    }

    when (editing) {
        "from" -> TimeDialog("Starts at", from, { editing = null }) { from = it; editing = null }
        "to" -> TimeDialog("Ends at", to, { editing = null }) { to = it; editing = null }
    }
}
