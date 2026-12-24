package com.hugocodings.voicetyper

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * « Lire à voix haute » in the text-selection menu of any app (ACTION_PROCESS_TEXT). Reading starts at once; the
 * small window can stop it or be closed while the phone keeps reading (« Arrêter la lecture » is then in the bubble
 * menu). Nothing is sent back to the app.
 */
class ReadActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsRepository.init(this)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        val s = SettingsRepository.state.value
        val started = ReadAloud.speak(this, text, s.language, s.readRate) { msg ->
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); finish() }
        }
        if (!started) { Toast.makeText(this, "Rien à lire dans ce texte.", Toast.LENGTH_SHORT).show(); finish(); return }
        // the bubble service shows the reading indicator with its controls: no window needed
        if (VoiceAccessibilityService.instance != null && s.readPanel) { finish(); return }
        setContent {
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFF22C55E)) else lightColorScheme(primary = Color(0xFF16A34A))) {
                val speaking by ReadAloud.speaking.collectAsState()
                var seen by remember { mutableStateOf(false) }
                LaunchedEffect(speaking) { if (speaking) seen = true else if (seen) finish() }
                Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("🔊", style = MaterialTheme.typography.headlineSmall)
                            Spacer(Modifier.width(10.dp))
                            Text("Lecture en cours…", style = MaterialTheme.typography.titleMedium)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { ReadAloud.stop(); finish() }) { Text("Arrêter") }
                            OutlinedButton(onClick = { finish() }) { Text("Continuer en arrière-plan") }
                        }
                    }
                }
            }
        }
    }
}
