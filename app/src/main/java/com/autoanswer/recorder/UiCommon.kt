package com.autoanswer.recorder

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

// ---------------------------------------------------------------------- motion helpers

/** Fades + slides a block in when it first appears; [index] staggers a column of cards. */
@Composable
fun Appear(index: Int, content: @Composable () -> Unit) {
    val state = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = state,
        enter = fadeIn(tween(380, delayMillis = index * 50)) +
            slideInVertically(tween(380, delayMillis = index * 50)) { it / 8 },
    ) { content() }
}

/** Springy press feedback for tappable rows. */
fun Modifier.bouncyClick(onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "press"
    )
    this.scale(s).clickable(interactionSource = src, indication = LocalIndication.current, onClick = onClick)
}

/** Dot with an expanding ring while the service is active. */
@Composable
fun PulseDot(active: Boolean) {
    val inf = rememberInfiniteTransition(label = "pulse")
    val grow by inf.animateFloat(
        initialValue = 1f,
        targetValue = 2.6f,
        animationSpec = infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Restart),
        label = "grow"
    )
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
        if (active) {
            Box(
                Modifier.size(10.dp).scale(grow)
                    .background(color.copy(alpha = ((2.6f - grow) / 1.6f * 0.45f).coerceIn(0f, 0.45f)), CircleShape)
            )
        }
        Box(Modifier.size(10.dp).background(color, CircleShape))
    }
}

// ---------------------------------------------------------------------- building blocks

@Composable
fun SectionCard(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth().animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
fun InfoText(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
fun SwitchRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) InfoText(subtitle)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            thumbContent = if (checked) {
                { Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize)) }
            } else null
        )
    }
}

@Composable
fun RadioRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) InfoText(subtitle)
        }
    }
}

@Composable
fun CheckRow(ok: Boolean, text: String, action: String? = null, onClick: () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Crossfade(targetState = ok, animationSpec = tween(350), label = "check") { good ->
            if (good) Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
            else Icon(Icons.Rounded.Cancel, null, tint = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.width(12.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        AnimatedVisibility(visible = !ok && action != null) {
            TextButton(onClick = onClick) { Text(action ?: "") }
        }
    }
}

fun fmtSeconds(ms: Int): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

// ---------------------------------------------------------------------- dialogs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeDialog(title: String, initialMinutes: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    val st = rememberTimePickerState(initialHour = initialMinutes / 60, initialMinute = initialMinutes % 60, is24Hour = true)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
            modifier = Modifier.padding(24.dp)
        ) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.align(Alignment.Start).padding(bottom = 16.dp)
                )
                TimePicker(state = st)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(onClick = { onConfirm(st.hour * 60 + st.minute) }) { Text("OK") }
                }
            }
        }
    }
}

@Composable
fun AddNumberDialog(title: String, a: Actions, onDismiss: () -> Unit, onAdd: (NumEntry) -> Unit) {
    var number by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = number,
                    onValueChange = { number = it.take(32) },
                    label = { Text("Phone number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(40) },
                    label = { Text("Name (optional, also matches WhatsApp/Telegram names)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FilledTonalButton(onClick = {
                    a.pickContact { e ->
                        number = e.number
                        if (label.isBlank()) label = e.label
                    }
                }) {
                    Icon(Icons.Rounded.Contacts, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Pick from contacts")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = number.isNotBlank() || label.isNotBlank(),
                onClick = { onAdd(NumEntry(Callers.normalize(number), label.trim())) }
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun NumberListEditor(title: String, items: List<NumEntry>, onChange: (List<NumEntry>) -> Unit, a: Actions) {
    var adding by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (items.isEmpty()) InfoText("The list is empty.")
        items.forEachIndexed { i, e ->
            ListItem(
                headlineContent = { Text(e.label.ifBlank { e.number }) },
                supportingContent = if (e.label.isNotBlank() && e.number.isNotBlank()) {
                    { Text(e.number) }
                } else null,
                trailingContent = {
                    IconButton(onClick = { onChange(items.filterIndexed { j, _ -> j != i }) }) {
                        Icon(Icons.Rounded.Close, "Remove")
                    }
                },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            )
        }
        FilledTonalButton(onClick = { adding = true }) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Add number")
        }
    }
    if (adding) {
        AddNumberDialog(title, a, onDismiss = { adding = false }) { e ->
            adding = false
            onChange(items + e)
        }
    }
}

/** Drop-down that chooses one greeting of the library. [inheritLabel] != null adds a "same as ..." (null) option. */
@Composable
fun GreetingPicker(selectedId: String?, inheritLabel: String?, onSelect: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = when {
        selectedId == null -> inheritLabel ?: "Not set"
        selectedId == NO_GREETING -> "No greeting"
        else -> Prefs.greetings.firstOrNull { it.id == selectedId }?.name ?: "Missing file"
    }
    Box {
        FilledTonalButton(onClick = { open = true }) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (inheritLabel != null) {
                DropdownMenuItem(text = { Text(inheritLabel) }, onClick = { onSelect(null); open = false })
            }
            Prefs.greetings.forEach { g ->
                DropdownMenuItem(text = { Text("${g.name} (${g.seconds}s)") }, onClick = { onSelect(g.id); open = false })
            }
            DropdownMenuItem(text = { Text("No greeting (silent)") }, onClick = { onSelect(NO_GREETING); open = false })
        }
    }
}

// ---------------------------------------------------------------------- sliders

/** Integer slider with a title and the current value on the right. Saves when the finger is lifted. */
@Composable
fun SliderRow(
    title: String,
    valueText: String,
    value: Int,
    min: Int,
    max: Int,
    enabled: Boolean = true,
    onChange: (Int) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt().coerceIn(min, max)) },
            onValueChangeFinished = { Prefs.save() },
            valueRange = min.toFloat()..max.toFloat(),
            enabled = enabled,
        )
    }
}

// ---------------------------------------------------------------------- schedule editor

/** Create or edit one schedule: name, days, time window and an optional own greeting. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScheduleEditorDialog(
    initial: Schedule?,
    onDismiss: () -> Unit,
    onSave: (Schedule) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(initial?.name ?: "Schedule ${Prefs.schedules.size + 1}") }
    var days by remember { mutableStateOf(initial?.days ?: Schedules.ALL_DAYS) }
    var from by remember { mutableStateOf(initial?.fromMin ?: (1 * 60)) }
    var to by remember { mutableStateOf(initial?.toMin ?: (8 * 60)) }
    var greeting by remember { mutableStateOf(initial?.greetingId) }
    var editing by remember { mutableStateOf<String?>(null) }     // "from" | "to"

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
                Text(if (initial == null) "New schedule" else "Edit schedule", style = MaterialTheme.typography.titleLarge)

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(30) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Days", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Schedules.DAY_NAMES.forEachIndexed { i, d ->
                        val on = (days and (1 shl i)) != 0
                        FilterChip(selected = on, onClick = { days = days xor (1 shl i) }, label = { Text(d) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { days = Schedules.ALL_DAYS }) { Text("Every day") }
                    TextButton(onClick = { days = Schedules.WEEKDAYS }) { Text("Weekdays") }
                    TextButton(onClick = { days = Schedules.WEEKEND }) { Text("Weekend") }
                }

                Text("Time", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(onClick = { editing = "from" }) { Text("From  ${Schedules.fmt(from)}") }
                    FilledTonalButton(onClick = { editing = "to" }) { Text("To  ${Schedules.fmt(to)}") }
                }
                InfoText("Overnight windows work (22:00 to 07:00 belongs to the day it starts on). Same start and end = all day.")

                Text("Greeting during this schedule", style = MaterialTheme.typography.titleSmall)
                GreetingPicker(greeting, "Normal greeting (no override)") { greeting = it }
                InfoText("While this schedule is active its greeting replaces the main greeting. A greeting set for a specific person still wins.")

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (onDelete != null) {
                        TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                        Spacer(Modifier.weight(1f))
                    }
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(
                        enabled = days != 0 && name.isNotBlank(),
                        onClick = {
                            onSave(
                                Schedule(
                                    id = initial?.id ?: Prefs.newScheduleId(),
                                    name = name.trim(),
                                    enabled = initial?.enabled ?: true,
                                    fromMin = from,
                                    toMin = to,
                                    days = days,
                                    greetingId = greeting,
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
