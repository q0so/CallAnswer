package com.autoanswer.recorder

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class Actions(
    val hasPhonePerms: () -> Boolean,
    val requestPerms: () -> Unit,
    val hasContactPerms: () -> Boolean,
    val requestContactPerms: () -> Unit,
    val onToggle: (Boolean) -> Unit,
    val addGreeting: () -> Unit,
    val openShizuku: () -> Unit,
    val requestShizuku: () -> Unit,
    val batteryOk: () -> Boolean,
    val batterySettings: () -> Unit,
    val share: (Rec) -> Unit,
    val listenerEnabled: () -> Boolean,
    val openListenerSettings: () -> Unit,
    val accessibilityEnabled: () -> Boolean,
    val openAccessibilitySettings: () -> Unit,
    val runSelfTest: () -> Unit,
    val pickContact: ((NumEntry) -> Unit) -> Unit,
    val pickFolder: () -> Unit,
    val fixDevice: () -> Unit,
    val addTone: () -> Unit,
    val pickBackground: () -> Unit,
    val pickFont: () -> Unit,
    val fullScreenOk: () -> Boolean,
    val openFullScreenSettings: () -> Unit,
    val notificationsOk: () -> Boolean,
    val openNotificationSettings: () -> Unit,
)

enum class Dest(val title: String) {
    HOME("Home"),
    RECORDINGS("Recordings"),
    LOG("Log"),
    SETTINGS("Settings"),
    GREETINGS("Greetings"),
    RINGSCREEN("Ring screen"),
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(a: Actions, tick: Int, importing: Boolean) {
    var dest by rememberSaveable { mutableStateOf(Dest.HOME) }
    var back by rememberSaveable { mutableStateOf(Dest.HOME) }       // where a sub page returns to
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // Scroll positions live here (outside the page transition) so coming back from a sub page restores the place.
    val homeScroll = rememberScrollState()
    val settingsScroll = rememberScrollState()

    val isSub = dest == Dest.GREETINGS || dest == Dest.RINGSCREEN
    val openSub: (Dest) -> Unit = { target ->
        if (dest != Dest.GREETINGS && dest != Dest.RINGSCREEN) back = dest
        dest = target
    }
    val openGreetings: () -> Unit = { openSub(Dest.GREETINGS) }
    val openRing: () -> Unit = { openSub(Dest.RINGSCREEN) }
    BackHandler(enabled = isSub) { dest = back }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(dest.title) },
                navigationIcon = {
                    if (isSub) {
                        IconButton(onClick = { dest = back }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    }
                },
                scrollBehavior = scroll,
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = !isSub,
                enter = slideInVertically(tween(300)) { it } + fadeIn(tween(300)),
                exit = slideOutVertically(tween(250)) { it } + fadeOut(tween(200)),
            ) {
                NavigationBar {
                    NavItem(Dest.HOME, dest, Icons.Rounded.Home) { dest = it }
                    NavItem(Dest.RECORDINGS, dest, Icons.Rounded.LibraryMusic) { dest = it }
                    NavItem(Dest.LOG, dest, Icons.Rounded.Description) { dest = it }
                    NavItem(Dest.SETTINGS, dest, Icons.Rounded.Settings) { dest = it }
                }
            }
        },
    ) { pad ->
        AnimatedContent(
            targetState = dest,
            modifier = Modifier.padding(pad),
            transitionSpec = {
                val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                (fadeIn(tween(260, delayMillis = 60)) + slideInHorizontally(tween(320)) { dir * it / 8 }) togetherWith
                    (fadeOut(tween(160)) + slideOutHorizontally(tween(320)) { -dir * it / 8 })
            },
            label = "dest"
        ) { d ->
            when (d) {
                Dest.HOME -> HomeTab(a, tick, openGreetings, homeScroll)
                Dest.RECORDINGS -> RecordingsTab(a)
                Dest.LOG -> LogTab()
                Dest.SETTINGS -> SettingsTab(a, tick, openGreetings, openRing, settingsScroll)
                Dest.GREETINGS -> GreetingsPage(a, importing)
                Dest.RINGSCREEN -> RingPage(a, tick)
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.NavItem(
    d: Dest, current: Dest, icon: androidx.compose.ui.graphics.vector.ImageVector, onSelect: (Dest) -> Unit
) {
    NavigationBarItem(
        selected = current == d,
        onClick = { onSelect(d) },
        icon = { Icon(icon, d.title) },
        label = { Text(d.title) },
        alwaysShowLabel = true,
    )
}

@Composable
private fun LogTab() {
    val clip = LocalClipboardManager.current
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = {
                clip.setText(AnnotatedString(SessionLog.lines.joinToString("\n")))
            }) {
                Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Copy")
            }
            OutlinedButton(onClick = { SessionLog.clear() }) {
                Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Clear")
            }
        }
        LazyColumn(Modifier.padding(top = 8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(SessionLog.lines.reversed()) { l ->
                Text(
                    l,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 1.dp)
                )
            }
        }
    }
}
