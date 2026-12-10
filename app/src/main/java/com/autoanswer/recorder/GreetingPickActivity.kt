package com.autoanswer.recorder

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Small dialog opened from the call-controls notification: pick one of the greetings of the library and
 * it is played from the start in the current call. It floats over whatever is on screen (the call screen).
 */
class GreetingPickActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        setContent {
            AppTheme {
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text("Play which greeting?") },
                    text = {
                        Column {
                            if (Prefs.greetings.isEmpty()) {
                                Text("No greetings yet. Add one in the Greetings page of the app.")
                            }
                            Prefs.greetings.forEachIndexed { i, g ->
                                if (i > 0) HorizontalDivider()
                                Text(
                                    "${g.name}  (${g.seconds}s)",
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            CallService.sendAction(this@GreetingPickActivity, CallService.ACTION_PLAY_GREETING, g.id)
                                            finish()
                                        }
                                        .padding(vertical = 14.dp)
                                )
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { finish() }) { Text("Cancel") } },
                )
            }
        }
    }
}
