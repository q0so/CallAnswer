package com.autoanswer.recorder

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun GreetingsPage(a: Actions, importing: Boolean) {
    val ctx = LocalContext.current
    var addNumber by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Appear(0) {
            SectionCard("Library", Icons.Rounded.LibraryMusic) {
                if (Prefs.greetings.isEmpty()) InfoText("No greetings yet. Add an MP3 (or any audio file); it is converted for the call line.")
                Prefs.greetings.forEach { g ->
                    ListItem(
                        headlineContent = { Text(g.name) },
                        supportingContent = { Text("${g.seconds}s") },
                        trailingContent = {
                            IconButton(onClick = { Prefs.deleteGreeting(ctx, g.id) }) { Icon(Icons.Rounded.Delete, "Delete greeting") }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
                Button(onClick = a.addGreeting, enabled = !importing) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (importing) "Importing..." else "Add greeting")
                }
                InfoText("Greetings are played into the call line only. They are never played on the phone speaker.")
            }
        }

        Appear(1) {
            SectionCard("Who hears what", Icons.Rounded.RecordVoiceOver) {
                AssignRow("Everyone (default)") {
                    GreetingPicker(Prefs.defaultGreetingId, null) { Prefs.defaultGreetingId = it; Prefs.save() }
                }
                AssignRow("Saved contacts") {
                    GreetingPicker(Prefs.contactsGreetingId, "Same as default") { Prefs.contactsGreetingId = it; Prefs.save() }
                }
                AssignRow("Unknown numbers") {
                    GreetingPicker(Prefs.unknownGreetingId, "Same as default") { Prefs.unknownGreetingId = it; Prefs.save() }
                }
                HorizontalDivider()
                Text("Specific people / numbers", style = MaterialTheme.typography.titleSmall)
                if (Prefs.numberGreetings.isEmpty()) InfoText("None yet. Add a friend or family member to give them their own greeting.")
                Prefs.numberGreetings.forEachIndexed { i, ng ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(ng.label.ifBlank { ng.number }, style = MaterialTheme.typography.bodyLarge)
                                if (ng.label.isNotBlank() && ng.number.isNotBlank()) InfoText(ng.number)
                            }
                            IconButton(onClick = {
                                Prefs.numberGreetings = Prefs.numberGreetings.filterIndexed { j, _ -> j != i }; Prefs.save()
                            }) { Icon(Icons.Rounded.Close, "Remove") }
                        }
                        GreetingPicker(ng.greetingId, null) { id ->
                            Prefs.numberGreetings = Prefs.numberGreetings.mapIndexed { j, x ->
                                if (j == i) x.copy(greetingId = id ?: NO_GREETING) else x
                            }
                            Prefs.save()
                        }
                    }
                }
                OutlinedButton(onClick = { addNumber = true }) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Add person / number")
                }
                InfoText("Order of priority: a specific number first, then the active schedule (Settings > Schedules), then saved contacts or unknown numbers, then the default.")
            }
        }
    }

    if (addNumber) {
        AddNumberDialog("Custom greeting for a person", a, onDismiss = { addNumber = false }) { e ->
            addNumber = false
            val first = Prefs.defaultGreetingId ?: Prefs.greetings.firstOrNull()?.id ?: NO_GREETING
            Prefs.numberGreetings = Prefs.numberGreetings + NumGreeting(e.number, e.label, first)
            Prefs.save()
        }
    }
}

@Composable
private fun AssignRow(title: String, picker: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        picker()
    }
}
