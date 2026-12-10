package com.autoanswer.recorder

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

private val NAME_RX = Regex("""^call_(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})(?:_(.+))?\.wav$""")

/** "in" / "out" and the number from the file name tag -> "Incoming 0501234567", "Outgoing". */
private fun prettyTag(raw: String): String? {
    if (raw.isEmpty()) return null
    val parts = raw.split("_", limit = 2)
    val dir = when (parts[0]) {
        "in" -> "Incoming"
        "out" -> "Outgoing"
        else -> null
    }
    val who = if (dir == null) raw else parts.getOrNull(1).orEmpty()
    return listOfNotNull(dir, who.ifEmpty { null }).joinToString(" ").ifEmpty { null }
}

/** "2025-12-03  15:30:05" and an optional caller tag, taken from the file name (falls back to the modified time). */
private fun titleOf(r: Rec): Pair<String, String?> {
    val m = NAME_RX.matchEntire(r.name)
    if (m != null) {
        val g = m.groupValues
        return "${g[1]}-${g[2]}-${g[3]}  ${g[4]}:${g[5]}:${g[6]}" to prettyTag(g[7])
    }
    return SimpleDateFormat("yyyy-MM-dd  HH:mm:ss", Locale.US).format(Date(r.modified)) to null
}

@Composable
fun RecordingsTab(a: Actions) {
    val ctx = LocalContext.current
    var recs by remember { mutableStateOf<List<Rec>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Recordings.version, Prefs.storageMode, Prefs.downloadsFolder, Prefs.treeUri) {
        recs = withContext(Dispatchers.IO) { Recordings.list(ctx) }
        loaded = true
    }
    Box(Modifier.fillMaxSize()) {
        if (loaded && recs.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    Icons.Rounded.LibraryMusic, null, Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
                Spacer(Modifier.size(12.dp))
                Text("No recordings yet", style = MaterialTheme.typography.titleMedium)
                InfoText("New ones are saved to ${Recordings.describeDestination()}")
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, if (RecordingPlayer.current != null) 220.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "dest") { InfoText("Saved to ${Recordings.describeDestination()}", Modifier.padding(bottom = 4.dp)) }
                items(recs, key = { it.key }) { r -> RecItem(r, a, Modifier.animateItem()) }
            }
        }
        AnimatedVisibility(
            visible = RecordingPlayer.current != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(350)) { it } + fadeIn(tween(350)),
            exit = slideOutVertically(tween(250)) { it } + fadeOut(tween(200)),
        ) { PlayerBar() }
    }
}

@Composable
private fun RecItem(r: Rec, a: Actions, modifier: Modifier) {
    val ctx = LocalContext.current
    val isCurrent = RecordingPlayer.current?.key == r.key
    val container by animateColorAsState(
        if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        tween(300), label = "recBg"
    )
    var confirm by remember { mutableStateOf(false) }
    val (title, tag) = titleOf(r)
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Row(
            Modifier.clickable { RecordingPlayer.play(ctx, r) }.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (tag != null) Text(tag, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                InfoText("${r.seconds}s  -  ${r.size / 1024} KB")
            }
            FilledTonalIconButton(onClick = { RecordingPlayer.play(ctx, r) }) {
                Icon(if (isCurrent && RecordingPlayer.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play")
            }
            IconButton(onClick = { a.share(r) }) { Icon(Icons.Rounded.Share, "Share") }
            IconButton(onClick = { confirm = true }) { Icon(Icons.Rounded.Delete, "Delete") }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete recording?") },
            text = { Text(r.name) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    if (isCurrent) RecordingPlayer.close()
                    thread { Recordings.delete(ctx, r); Recordings.bump() }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}

private val SPEEDS = listOf(1f, 1.5f, 2f)
private val SPEED_LABELS = listOf("x1", "x1.5", "x2")

@Composable
private fun PlayerBar() {
    val cur = RecordingPlayer.current ?: return
    var drag by remember { mutableStateOf<Float?>(null) }
    val dur = RecordingPlayer.durationMs.coerceAtLeast(1)
    val pos = (drag ?: RecordingPlayer.positionMs.toFloat()).coerceIn(0f, dur.toFloat())
    val (title, tag) = titleOf(cur)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(onClick = { RecordingPlayer.toggle() }) {
                    Icon(if (RecordingPlayer.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play / pause")
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (tag != null) "$title  $tag" else title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    InfoText("${fmtSeconds(pos.toInt())} / ${fmtSeconds(dur)}")
                }
                IconButton(onClick = { RecordingPlayer.close() }) { Icon(Icons.Rounded.Close, "Close player") }
            }
            Slider(
                value = pos,
                onValueChange = { drag = it },
                onValueChangeFinished = {
                    drag?.let { RecordingPlayer.seek(it.toInt()) }
                    drag = null
                },
                valueRange = 0f..dur.toFloat(),
                modifier = Modifier.padding(end = 8.dp)
            )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(end = 8.dp)) {
                SPEEDS.forEachIndexed { i, s ->
                    SegmentedButton(
                        selected = RecordingPlayer.speed == s,
                        onClick = { RecordingPlayer.updSpeed(s) },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = SPEEDS.size),
                        label = { Text(SPEED_LABELS[i]) }
                    )
                }
            }
        }
    }
}
