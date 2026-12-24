package com.hugocodings.voicetyper

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.hugocodings.voicetyper.core.Correction

/**
 * « Corriger » — from the text-selection menu of any app (ACTION_PROCESS_TEXT) or from the bubble menu (the focused
 * field). Shows the mistakes one by one, like desktop « Corriger mon texte »: sure ones ticked, the spell checker's
 * ideas unticked with their other suggestions; « Appliquer » sends the corrected text back (selection replaced, or
 * the field rewritten by the accessibility service), else it is copied.
 */
class CorrectActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsRepository.init(this)
        val fromField = intent.getBooleanExtra(EXTRA_FROM_FIELD, false)
        val text = (if (fromField) intent.getStringExtra(EXTRA_TEXT)
        else intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()).orEmpty()
        val readOnly = !fromField && intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
        setContent {
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            val green = Color(0xFF22C55E)
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = green) else lightColorScheme(primary = Color(0xFF16A34A))) {
                Surface(Modifier.fillMaxSize()) { Review(text, readOnly, fromField) }
            }
        }
    }

    @Composable
    private fun Review(text: String, readOnly: Boolean, fromField: Boolean) {
        var found by remember { mutableStateOf<TextCorrector.Found?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        val ticked = remember { mutableStateMapOf<Int, Boolean>() }
        val chosen = remember { mutableStateMapOf<Int, String>() }
        LaunchedEffect(text) {
            if (text.isBlank()) { error = "Aucun texte à corriger."; return@LaunchedEffect }
            try {
                val f = TextCorrector.find(this@CorrectActivity, text, SettingsRepository.state.value)
                f.changes.forEachIndexed { i, c -> ticked[i] = c.sure }
                found = f
            } catch (e: Exception) {
                error = e.message ?: "La correction a échoué."
            }
        }
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Corriger le texte", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            val f = found
            when {
                error != null -> { Text(error!!); Spacer(Modifier.weight(1f)); OutlinedButton(onClick = { finish() }) { Text("Fermer") } }
                f == null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp)); Spacer(Modifier.width(10.dp)); Text("Recherche des fautes…")
                    }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = { finish() }) { Text("Annuler") }
                }
                else -> {
                    f.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (f.changes.isEmpty()) {
                        Text("Aucune faute trouvée.")
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick = { finish() }) { Text("Fermer") }
                    } else {
                        Text("${f.changes.size} correction(s) proposée(s). Les cases non cochées viennent du seul correcteur " +
                            "orthographique : à vérifier.", style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(f.changes) { i, c -> ChangeRow(f.text, c, ticked[i] == true, chosen[i] ?: c.new,
                                onTick = { ticked[i] = it }, onChoose = { chosen[i] = it; ticked[i] = true }) }
                        }
                        val n = ticked.count { it.value }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = n > 0, onClick = {
                                val picked = f.changes.mapIndexedNotNull { i, c ->
                                    if (ticked[i] == true) c.copy(new = chosen[i] ?: c.new) else null
                                }
                                deliver(Correction.apply(f.text, picked), readOnly, fromField, picked.size)
                            }) { Text("Appliquer ($n)") }
                            OutlinedButton(onClick = { finish() }) { Text("Annuler") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ChangeRow(text: String, c: Correction.Change, ticked: Boolean, new: String,
                          onTick: (Boolean) -> Unit, onChoose: (String) -> Unit) {
        val (left, right) = Correction.around(text, c.start, c.end)
        ElevatedCard(Modifier.fillMaxWidth().clickable { onTick(!ticked) }) {
            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
                Checkbox(ticked, onTick)
                Column(Modifier.weight(1f)) {
                    Text(buildAnnotatedString {
                        append(left)
                        withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = Color(0xFFDC2626))) { append(c.old) }
                        append(" ")
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color(0xFF16A34A))) { append(new) }
                        append(right)
                    })
                    if (!c.sure) Text("Correcteur orthographique seulement", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (c.options.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        c.options.take(4).forEach { o ->
                            FilterChip(selected = o == new, onClick = { onChoose(o) }, label = { Text(o) })
                        }
                    }
                }
            }
        }
    }

    private fun deliver(corrected: String, readOnly: Boolean, fromField: Boolean, count: Int) {
        val done = when {
            fromField -> VoiceAccessibilityService.instance?.applyFieldCorrection(corrected) == true
            !readOnly -> { setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, corrected)); true }
            else -> false
        }
        if (!done) {
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voice Typer", corrected))
            Toast.makeText(this, "Texte non modifiable ici : la version corrigée est copiée, collez-la.", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "$count correction(s) appliquée(s)", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    companion object {
        const val EXTRA_TEXT = "com.hugocodings.voicetyper.TEXT"
        const val EXTRA_FROM_FIELD = "com.hugocodings.voicetyper.FROM_FIELD"

        fun forField(context: Context, text: String) = Intent(context, CorrectActivity::class.java)
            .putExtra(EXTRA_TEXT, text).putExtra(EXTRA_FROM_FIELD, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}
