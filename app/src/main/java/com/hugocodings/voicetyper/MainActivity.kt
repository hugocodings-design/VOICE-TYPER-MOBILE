package com.hugocodings.voicetyper

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.speech.SpeechRecognizer
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hugocodings.voicetyper.core.BubbleMode
import com.hugocodings.voicetyper.core.Dictionary
import com.hugocodings.voicetyper.core.EmailSubject
import com.hugocodings.voicetyper.core.HomePc
import com.hugocodings.voicetyper.core.Engine
import com.hugocodings.voicetyper.core.ModelCatalog
import com.hugocodings.voicetyper.core.Output
import com.hugocodings.voicetyper.core.WhisperModel
import com.hugocodings.voicetyper.core.Lang
import com.hugocodings.voicetyper.core.Preset
import com.hugocodings.voicetyper.core.Replacement
import com.hugocodings.voicetyper.core.Settings
import com.hugocodings.voicetyper.core.Style
import com.hugocodings.voicetyper.core.Symbols
import com.hugocodings.voicetyper.core.VoiceCommands
import com.hugocodings.voicetyper.core.Text as CoreText
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val Green = Color(0xFF22C55E)
private val PRESET_COLORS = listOf(0xFF22C55E, 0xFF3B82F6, 0xFFF59E0B, 0xFFA855F7, 0xFFEC4899, 0xFF14B8A6, 0xFF6B7280)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsRepository.init(this)
        enableEdgeToEdge()
        setContent {
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            val scheme = if (dark) darkColorScheme(primary = Green, secondary = Green)
            else lightColorScheme(primary = Color(0xFF16A34A), secondary = Green)
            MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize()) { Screen() } }
        }
    }
}

private fun update(f: (Settings) -> Settings) = SettingsRepository.update(f)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Screen() {
    val s by SettingsRepository.state.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Preset?>(null) }
    var pickingApp by remember { mutableStateOf(false) }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    val lists = Tab.entries.map { rememberLazyListState() }   // each tab keeps its own scroll position

    Scaffold(
        topBar = { TopAppBar(title = { Text(Tab.entries[tab].title, fontWeight = FontWeight.Bold) }) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i },
                        icon = { Icon(t.icon, null) }, label = { Text(t.label, maxLines = 1) })
                }
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            state = lists[tab],
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (Tab.entries[tab]) {
                Tab.HOME -> {
                    item { StatusCard() }
                    item { ClientReplyCard(s) }
                }
                Tab.DICTATION -> {
                    item { EngineCard(s) }
                    item { LanguageCard(s) }
                    item { BubbleCard(s) }
                }
                Tab.WRITING -> {
                    item { PresetsCard(s, onEdit = { editing = it }) }
                    item { AppRulesCard(s, onAdd = { pickingApp = true }) }
                    item { SignatureCard(s) }
                    item { CorrectionCard() }
                }
                Tab.READING -> {
                    item { ReadingCard(s) }
                    item { VoiceEngineCard(s) }
                    if (s.readVoices == "system") {
                        item { VoicesCard(s, Lang.FR) }
                        item { VoicesCard(s, Lang.EN) }
                    }
                }
                Tab.WORDS -> {
                    item { VocabularyCard(s) }
                    item { DictionaryCard(s) }
                    item { CommandsCard() }
                }
                Tab.SYSTEM -> {
                    item { UpdatesCard() }
                    item { DiagnosticCard(s) }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
    editing?.let { p -> PresetDialog(p, isNew = s.preset(p.id) == null, onDismiss = { editing = null }) }
    if (pickingApp) AppPickerDialog(s, onDismiss = { pickingApp = false })
}

/** The app's sections (bottom bar), instead of one long scrolling list. */
private enum class Tab(val label: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    HOME("Accueil", "Voice Typer", Icons.Filled.Home),
    DICTATION("Dictée", "Dictée", Icons.Filled.Mic),
    WRITING("Écriture", "Écriture", Icons.Filled.Edit),
    READING("Lecture", "Lecture à voix haute", Icons.Filled.RecordVoiceOver),
    WORDS("Mots", "Mots et commandes", Icons.Filled.Spellcheck),
    SYSTEM("Système", "Mises à jour et diagnostic", Icons.Filled.Settings),
}

@Composable
private fun Section(title: String, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

// ---------------- status / setup ----------------

private fun accessibilityEnabled(context: Context): Boolean {
    val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
    val me = ComponentName(context, VoiceAccessibilityService::class.java)
    return am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { it.resolveInfo.serviceInfo.let { si -> ComponentName(si.packageName, si.name) == me } }
}

@Composable
private fun StatusCard() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    key(tick) {
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val service = accessibilityEnabled(context)
        val notif = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val onDevice = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

        Section("Mise en route", "Trois étapes, une seule fois.") {
            StepRow("1. Micro", mic, "Autoriser") { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            StepRow("2. Bulle de dictée (accessibilité)", service, "Activer") {
                context.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            if (Build.VERSION.SDK_INT >= 33) {
                StepRow("3. Notification pendant la dictée", notif, "Autoriser") {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            HorizontalDivider()
            Text(
                if (onDevice) "✓ Reconnaissance vocale sur l'appareil disponible : rien ne quitte le téléphone."
                else "Reconnaissance sur l'appareil non détectée. Installez la langue hors ligne ci-dessous " +
                    "ou désactivez « Hors ligne seulement » dans Bulle.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = { openOfflineLanguages(context) }) { Text("Reconnaissance hors ligne (langues)…") }
            if (!service) {
                Text(
                    "Android affiche un avertissement en activant un service d'accessibilité : Voice Typer ne lit " +
                        "que le champ de texte actif et le nom de l'application ; ni l'audio ni le texte ne quittent le téléphone.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (Build.VERSION.SDK_INT >= 33) {
                    HorizontalDivider()
                    Text("« Accès refusé » / « Paramètre restreint » ?", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Android bloque l'accessibilité des apps installées hors Play Store. Touchez le bouton, " +
                            "puis ⋮ (en haut à droite) → « Autoriser les paramètres restreints », confirmez, " +
                            "et revenez activer la bulle (étape 2). Sur Samsung, si l'option n'apparaît pas : " +
                            "Paramètres → Sécurité et confidentialité → Blocage automatique → désactiver le temps de l'activer.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = {
                        context.startActivity(
                            Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }) { Text("Ouvrir les infos de Voice Typer") }
                }
            }
        }
    }
}

private fun openOfflineLanguages(context: Context) {
    val tries = listOf(
        Intent("com.google.android.settings.SPEECH_RECOGNITION_SETTINGS"),
        Intent().setComponent(ComponentName("com.google.android.googlequicksearchbox",
            "com.google.android.voicesearch.greco3.languagepack.InstallActivity")),
        Intent(AndroidSettings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(AndroidSettings.ACTION_SETTINGS),
    )
    for (i in tries) {
        if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}

@Composable
private fun StepRow(label: String, done: Boolean, action: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
            tint = if (done) Green else MaterialTheme.colorScheme.outline)
        Spacer(Modifier.width(10.dp))
        Text(label, Modifier.weight(1f))
        if (!done) FilledTonalButton(onClick = onClick) { Text(action) }
    }
}

// ---------------- client reply ----------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClientReplyCard(s: Settings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pastedValue by remember { mutableStateOf(TextFieldValue(s.clientContext)) }
    var replyValue by remember { mutableStateOf(TextFieldValue("")) }
    val pasted = pastedValue.text
    val reply = replyValue.text
    var dictating by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val client = remember(s.clientContext, s.clientIgnoredTerms, s.language) { s.client() }
    val lang = s.language ?: Lang.FR
    val replyPreset = s.replyPreset()
    val isEmail = replyPreset.style == Style.EMAIL
    val subject = if (!isEmail) null else client?.replySubject ?: reply.takeIf { it.isNotBlank() }?.let { EmailSubject.generate(it, lang) }

    LaunchedEffect(dictating) {
        while (dictating) {
            kotlinx.coroutines.delay(300)
            dictating = VoiceAccessibilityService.instance?.isDictating == true
        }
    }

    fun setContext(v: TextFieldValue) {
        val changed = v.text != pastedValue.text
        pastedValue = v
        if (changed) update { it.copy(clientContext = v.text, clientIgnoredTerms = if (v.text.isBlank()) emptyList() else it.clientIgnoredTerms) }
    }
    fun setReply(text: String) { replyValue = TextFieldValue(text, TextRange(text.length)) }

    Section("Réponse à un client", "Collez le courriel reçu : le nom du client, l'objet et ses termes (personnes, entreprises, " +
        "sigles) sont respectés dans la réponse dictée ici (tout préréglage) et dans vos dictées Courriel dans Gmail ou Outlook, " +
        "tant que ce champ est rempli. Tout reste sur le téléphone.") {
        OutlinedTextField(pastedValue, { setContext(it) }, Modifier.fillMaxWidth().heightIn(min = 90.dp, max = 220.dp),
            label = { Text("Courriel du client") }, placeholder = { Text("Collez le courriel reçu ici…") })
        EditButtons(pastedValue, { setContext(it) }, onHint = { hint = it })
        if (pasted.isNotEmpty()) TextButton(onClick = { setContext(TextFieldValue("")); setReply("") }) { Text("Effacer le contexte") }
        if (client != null) {
            Text("À : " + (client.name ?: "?") + (client.email?.let { " <$it>" } ?: ""), style = MaterialTheme.typography.bodyMedium)
            if (client.terms.isNotEmpty()) {
                Text("Termes respectés (touchez pour retirer) :", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    client.terms.forEach { t ->
                        InputChip(selected = false, onClick = { update { it.copy(clientIgnoredTerms = it.clientIgnoredTerms + t) } },
                            label = { Text(t) }, trailingIcon = { Icon(Icons.Filled.Close, "Retirer", Modifier.size(16.dp)) })
                    }
                }
            }
            if (s.clientIgnoredTerms.isNotEmpty()) TextButton(onClick = { update { it.copy(clientIgnoredTerms = emptyList()) } }) {
                Text("Remettre les ${s.clientIgnoredTerms.size} terme(s) retiré(s)")
            }
        }
        if (subject != null) Text("Objet : $subject", fontWeight = FontWeight.SemiBold)
        OutlinedTextField(replyValue, { replyValue = it }, Modifier.fillMaxWidth().heightIn(min = 140.dp).focusRequester(focus),
            label = { Text("Réponse") }, placeholder = { Text("Touchez « Dicter la réponse » et parlez…") })
        EditButtons(replyValue, { replyValue = it }, onHint = { hint = it })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = {
                val svc = VoiceAccessibilityService.instance
                if (svc == null) { hint = "Activez d'abord Voice Typer dans Accessibilité (étape 1 en haut)."; return@Button }
                if (dictating) { svc.dictateFromApp(replyPreset); return@Button }
                hint = null
                focus.requestFocus()
                scope.launch {
                    kotlinx.coroutines.delay(350) // let the service see the focused field
                    dictating = svc.dictateFromApp(replyPreset)
                    if (!dictating) hint = "Touchez le champ Réponse, puis réessayez."
                }
            }) {
                Icon(if (dictating) Icons.Filled.Stop else Icons.Filled.Mic, null)
                Spacer(Modifier.width(6.dp))
                Text(if (dictating) "Terminer" else "Dicter la réponse")
            }
        }
        if (reply.isNotBlank()) TextButton(onClick = {
            val fixed = Dictionary.applyVocabulary(reply, s.vocabularyFor(replyPreset, useClient = true))
            hint = if (fixed == reply) "Rien à corriger : les termes sont déjà respectés." else "Termes corrigés."
            setReply(fixed)
        }) { Icon(Icons.Filled.Spellcheck, null); Spacer(Modifier.width(6.dp)); Text("Corriger avec les termes") }
        if (reply.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + (client?.email ?: ""))).apply {
                    putExtra(Intent.EXTRA_SUBJECT, subject.orEmpty())
                    putExtra(Intent.EXTRA_TEXT, reply)
                }
                runCatching { context.startActivity(Intent.createChooser(intent, "Envoyer la réponse")) }
                    .onFailure { hint = "Aucune application de courriel trouvée : utilisez Copier." }
            }) { Icon(Icons.Filled.Send, null); Spacer(Modifier.width(6.dp)); Text("Courriel") }
        }
        hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        HorizontalDivider()
        Text("Préréglage de la réponse", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            s.presets.forEach { p ->
                FilterChip(selected = p.id == replyPreset.id, onClick = { update { it.copy(replyPresetId = p.id) } },
                    label = { Text(p.name) }, leadingIcon = { ColorDot(p.color, 10) })
            }
        }
        Text(replyPreset.style.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Coller / Copier / Couper for a text field: on the selection when there is one, else the whole text;
 * Coller inserts at the cursor (replacing the selection).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditButtons(value: TextFieldValue, onChange: (TextFieldValue) -> Unit, onHint: (String) -> Unit) {
    val context = LocalContext.current
    val cm = remember { context.getSystemService(android.content.ClipboardManager::class.java) }
    val sel = value.selection
    val hasSel = !sel.collapsed
    val start = minOf(sel.start, sel.end).coerceIn(0, value.text.length)
    val end = maxOf(sel.start, sel.end).coerceIn(0, value.text.length)
    fun chosen() = if (hasSel) value.text.substring(start, end) else value.text
    fun copy(): Boolean {
        val t = chosen()
        if (t.isEmpty()) return false
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Voice Typer", t))
        return true
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = {
            val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            if (clip.isEmpty()) { onHint("Le presse-papiers est vide."); return@OutlinedButton }
            val text = value.text.substring(0, start) + clip + value.text.substring(end)
            onChange(TextFieldValue(text, TextRange(start + clip.length)))
        }) { Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(4.dp)); Text("Coller") }
        OutlinedButton(enabled = value.text.isNotEmpty(), onClick = {
            if (copy()) onHint(if (hasSel) "Sélection copiée." else "Tout le texte est copié.")
        }) { Icon(Icons.Filled.ContentCopy, null); Spacer(Modifier.width(4.dp)); Text("Copier") }
        OutlinedButton(enabled = value.text.isNotEmpty(), onClick = {
            if (!copy()) return@OutlinedButton
            onChange(if (hasSel) TextFieldValue(value.text.removeRange(start, end), TextRange(start)) else TextFieldValue(""))
            onHint(if (hasSel) "Sélection coupée." else "Tout le texte est coupé (dans le presse-papiers).")
        }) { Icon(Icons.Filled.ContentCut, null); Spacer(Modifier.width(4.dp)); Text("Couper") }
    }
}

// ---------------- language ----------------

@Composable
private fun LanguageCard(s: Settings) {
    Section("Langue de dictée") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(null to "Auto", Lang.FR to "Français", Lang.EN to "English").forEach { (lang, label) ->
                FilterChip(selected = s.language == lang, onClick = { update { it.copy(language = lang) } }, label = { Text(label) })
            }
        }
        Text("Auto = la langue du téléphone (${SpeechEngine.languageTag(null)}). Changement rapide : appui long " +
            "sur la bulle → Langue. La langue choisie doit être téléchargée pour la reconnaissance hors ligne.",
            style = MaterialTheme.typography.bodySmall)
    }
}

// ---------------- presets ----------------

@Composable
private fun ColorDot(color: Long, size: Int = 14) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(color)))
}

@Composable
private fun PresetsCard(s: Settings, onEdit: (Preset) -> Unit) {
    var deleting by remember { mutableStateOf<Preset?>(null) }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Supprimer « ${p.name} » ?") },
            text = { Text("Les applications qui l'utilisaient reprendront le préréglage par défaut.") },
            confirmButton = {
                TextButton(onClick = { update { st -> st.copy(presets = st.presets.filterNot { it.id == p.id }) }; deleting = null }) {
                    Text("Supprimer", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Annuler") } },
        )
    }
    Section("Préréglages", "La façon d'écrire. Le préréglage par défaut sert partout où aucune règle d'application ne s'applique.") {
        s.presets.forEach { p ->
            Row(Modifier.fillMaxWidth().clickable { onEdit(p) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                ColorDot(p.color)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontWeight = if (p.id == s.defaultPresetId) FontWeight.Bold else FontWeight.Normal)
                    Text(p.style.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (p.id == s.defaultPresetId) AssistChip(onClick = {}, label = { Text("Par défaut") })
                else TextButton(onClick = { update { it.copy(defaultPresetId = p.id) } }) { Text("Défaut") }
                if (s.presets.size > 1) IconButton(onClick = { deleting = p }) { Icon(Icons.Filled.Delete, "Supprimer ${p.name}") }
            }
        }
        OutlinedButton(onClick = {
            onEdit(Preset(id = "p" + System.currentTimeMillis().toString(36), name = "Nouveau", style = Style.CLEAN, color = PRESET_COLORS[4]))
        }) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("Nouveau préréglage") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetDialog(initial: Preset, isNew: Boolean, onDismiss: () -> Unit) {
    var p by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Nouveau préréglage" else "Modifier « ${initial.name} »") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("Nom") }, singleLine = true)
                Text("Style", style = MaterialTheme.typography.labelLarge)
                Style.entries.forEach { st ->
                    Row(Modifier.fillMaxWidth().clickable { p = p.copy(style = st) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = p.style == st, onClick = { p = p.copy(style = st) })
                        Column { Text(st.label); Text(st.description, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                Text("Langue", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(null to "Comme réglé", Lang.FR to "FR", Lang.EN to "EN").forEach { (l, label) ->
                        FilterChip(selected = p.language == l, onClick = { p = p.copy(language = l) }, label = { Text(label) })
                    }
                }
                SwitchRow("Commandes vocales (« à la ligne », « virgule »…)", p.voiceCommands) { p = p.copy(voiceCommands = it) }
                SwitchRow("Retirer les hésitations (euh, hum…)", p.removeFillers) { p = p.copy(removeFillers = it) }
                if (p.style == Style.EMAIL) {
                    SwitchRow("Objet automatique (rempli dans le champ Objet, sinon « Objet : » en première ligne)", p.emailSubject) {
                        p = p.copy(emailSubject = it)
                    }
                }
                OutlinedTextField(p.prefix, { p = p.copy(prefix = it) }, label = { Text("Texte avant (optionnel)") })
                OutlinedTextField(p.suffix, { p = p.copy(suffix = it) }, label = { Text("Texte après (optionnel)") })
                Text("Couleur de la bulle", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PRESET_COLORS.forEach { c ->
                        Box(Modifier.size(if (p.color == c) 30.dp else 24.dp).clip(CircleShape).background(Color(c)).clickable { p = p.copy(color = c) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = p.name.isNotBlank(), onClick = {
                update { st ->
                    val list = if (st.presets.any { it.id == p.id }) st.presets.map { if (it.id == p.id) p else it } else st.presets + p
                    st.copy(presets = list)
                }
                onDismiss()
            }) { Text("Enregistrer") }
        },
        dismissButton = {
            Row {
                if (!isNew && SettingsRepository.state.value.presets.size > 1) TextButton(onClick = {
                    update { st -> st.copy(presets = st.presets.filterNot { it.id == p.id }) }
                    onDismiss()
                }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Annuler") }
            }
        },
    )
}

// ---------------- updates (official + test versions, from GitHub) ----------------

@Composable
private fun UpdatesCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var official by remember { mutableStateOf<Updater.Release?>(null) }
    var test by remember { mutableStateOf<Updater.Release?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(-1) }
    var tick by remember { mutableIntStateOf(0) }
    val installStatus by Updater.installStatus.collectAsStateWithLifecycle()
    LaunchedEffect(installStatus) { if (installStatus?.startsWith("✓") == true) tick++ }

    fun check() {
        busy = true; status = "Vérification…"
        scope.launch {
            status = try {
                official = Updater.latest(test = false)
                test = Updater.latest(test = true)
                null
            } catch (e: Exception) {
                "✗ ${e.message}"
            }
            busy = false; tick++
        }
    }
    LaunchedEffect(Unit) { check() }

    fun install(r: Updater.Release) {
        busy = true; progress = 0; status = "Téléchargement…"
        scope.launch {
            status = try {
                val apk = Updater.download(context, r) { progress = it }
                Updater.install(context, apk)
            } catch (e: Exception) {
                "✗ Téléchargement impossible : ${e.message}"
            }
            busy = false; progress = -1
        }
    }

    val here = if (Updater.isTestBuild) "Version test ${BuildConfig.VERSION_NAME}" else "Version ${BuildConfig.VERSION_NAME}"
    Section("Mises à jour", "$here. Installez la version officielle ou la version test directement depuis le téléphone, " +
        "sans le PC. La version test (« Voice Typer (test) ») s'installe à côté de la vraie, avec ses propres réglages : " +
        "activez-la dans Accessibilité pour l'essayer, la bulle officielle se cache pendant ce temps.") {
        key(tick) {
            official?.let { r ->
                val newer = Updater.isNewer(context, r)
                val inst = Updater.installed(context, test = false)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Officielle : ${r.name}", fontWeight = FontWeight.SemiBold)
                        Text(if (inst == null) "Pas installée" else if (newer) "Installée : ${inst.first} — nouvelle version" else "À jour",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (newer || inst == null) Button(enabled = !busy, onClick = { install(r) }) { Text("Installer") }
                }
            }
            test?.let { r ->
                val newer = Updater.isNewer(context, r)
                val inst = Updater.installed(context, test = true)
                val what = r.notes.lineSequence().firstOrNull { it.startsWith("Changement :") }?.removePrefix("Changement :")?.trim()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Test : ${r.name}", fontWeight = FontWeight.SemiBold)
                        what?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2) }
                        Text(if (inst == null) "Pas installée" else if (newer) "Installée : ${inst.first} — nouvelle version" else "À jour",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (newer || inst == null) OutlinedButton(enabled = !busy, onClick = { install(r) }) { Text("Installer") }
                }
            }
            if (official == null && test == null && status == null && !busy) Text("Aucune version trouvée sur GitHub.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (progress >= 0) LinearProgressIndicator(progress = { progress / 100f }, Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !busy, onClick = { check() }) { Text("Vérifier") }
            (status ?: installStatus)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

// ---------------- reading aloud / correction (desktop 0.21) ----------------

@Composable
private fun ReadingCard(s: Settings) {
    val context = LocalContext.current
    val st by ReadAloud.state.collectAsStateWithLifecycle()
    var hint by remember { mutableStateOf<String?>(null) }
    Section("Lecture à voix haute", "Bulle bleue 🔊 : avec du texte sélectionné, touchez-la pour l'entendre. Sans " +
        "sélection (ou dans une app où on ne peut pas sélectionner, comme Messenger), touchez-la puis touchez le texte à " +
        "lire. Appui long sur la bulle : lire l'écran (sans les boutons), ou choisir quand elle s'affiche. Le menu de sélection propose aussi « Lire à voix haute ».") {
        SwitchRow("Afficher la bulle de lecture 🔊", s.readBubble) { v -> update { it.copy(readBubble = v) } }
        if (s.readBubble) SwitchRow("Toujours à l'écran (désactivé : seulement quand du texte est sélectionné)", s.readBubbleAlways) { v ->
            update { it.copy(readBubbleAlways = v) }
        }
        SwitchRow("Lecture continue : la suite du texte après la sélection", s.readContinue) { v -> update { it.copy(readContinue = v) } }
        SwitchRow("Indicateur de lecture (le mot lu, en temps réel)", s.readPanel) { v -> update { it.copy(readPanel = v) } }
        Text("Vitesse : ${"%.1f".format(s.readRate)}×", style = MaterialTheme.typography.labelLarge)
        Slider(s.readRate, { v -> update { it.copy(readRate = (v * 10).roundToInt() / 10f) } }, valueRange = 0.5f..2f, steps = 14)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = {
                if (st.active) ReadAloud.stop()
                else ReadAloud.speak(context, "Bonjour, ceci est la voix de lecture de Voice Typer. Chaque mot est surligné pendant la lecture.",
                    Lang.FR, s.readRate) { msg -> hint = msg }
            }) { Text(if (st.active) "Arrêter" else "Essayer") }
            if (st.active) OutlinedButton(onClick = { ReadAloud.togglePause() }) { Text(if (st.paused) "Reprendre" else "Pause") }
        }
        if (st.active) Text(buildAnnotatedString {
            val t = st.piece
            if (st.wordStart in 0 until st.wordEnd && st.wordEnd <= t.length) {
                append(t.substring(0, st.wordStart))
                withStyle(SpanStyle(background = Color(0xFFFACC15), color = Color.Black, fontWeight = FontWeight.Bold)) {
                    append(t.substring(st.wordStart, st.wordEnd))
                }
                append(t.substring(st.wordEnd))
            } else append(t)
        }, style = MaterialTheme.typography.bodyMedium)
        hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

/**
 * « Voix de lecture »: natural voices on the phone (Supertonic 3, downloaded once), the home PC's AI voices (Kokoro, Qwen3-TTS
 * through Home Connections), or Android's own voices. 3 women + 3 men per language for the first two.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceEngineCard(s: Settings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(NaturalVoices.installed(context)) }
    var progress by remember { mutableIntStateOf(-1) }
    var status by remember { mutableStateOf<String?>(null) }
    val pcReady = com.hugocodings.voicetyper.core.HomePc.usesHome(s.pcAddress, s.pcKey)
    // what REALLY spoke the last sample (a failing PC or natural voice falls back silently otherwise)
    val reading by ReadAloud.state.collectAsStateWithLifecycle()
    var heard by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reading.source) { if (reading.active && reading.source.isNotBlank()) heard = reading.source }

    fun hear(lang: Lang) {
        val sample = if (lang == Lang.EN) "Hello, this is your reading voice. Every word is highlighted as it is read."
            else "Bonjour, voici votre voix de lecture. Chaque mot est surligné pendant la lecture."
        main.postDelayed({ ReadAloud.speak(context, sample, lang, s.readRate, keep = true) { msg -> status = msg } }, 150)
    }

    Section("Voix de lecture", "Les voix naturelles du téléphone sont les mêmes que celles de Voice Typer PC (Supertonic) : " +
        "bien meilleures que les voix d'Android, et elles fonctionnent sans Internet.") {
        listOf(
            "natural" to "Voix naturelles du téléphone (recommandé)",
            "pc" to "Voix IA du PC (Home Connections, carte graphique)",
            "system" to "Voix d'Android",
        ).forEach { (id, label) ->
            Row(Modifier.fillMaxWidth().clickable { update { it.copy(readVoices = id) } }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = s.readVoices == id, onClick = { update { it.copy(readVoices = id) } })
                Text(label)
            }
        }
        HorizontalDivider()
        when (s.readVoices) {
            "natural", "pc" -> {
                if (!installed) {
                    Text(if (s.readVoices == "natural") "Les voix naturelles ne sont pas encore installées (${NaturalVoices.SIZE_MB} Mo, une seule fois)."
                        else "Conseil : installez aussi les voix naturelles, elles prennent le relais quand le PC ne répond pas.",
                        style = MaterialTheme.typography.bodySmall)
                    Button(enabled = progress < 0, onClick = {
                        progress = 0; status = null
                        scope.launch {
                            status = try {
                                NaturalVoices.install(context) { progress = it }
                                installed = true; "✓ Voix naturelles installées"
                            } catch (e: Exception) {
                                "✗ Installation impossible : ${e.message}"
                            }
                            progress = -1
                        }
                    }) { Text(if (progress >= 0) "Installation… $progress %" else "Installer les voix naturelles") }
                    if (progress >= 0) LinearProgressIndicator(progress = { progress / 100f }, Modifier.fillMaxWidth())
                }
            }
        }
        if (s.readVoices == "natural" && installed) {
            OutlinedButton(onClick = {
                status = "Test de la voix naturelle…"
                scope.launch {
                    val t0 = System.currentTimeMillis()
                    status = try {
                        val f = java.io.File(context.cacheDir, "natural-test.wav")
                        NaturalVoices.synthesize(context, "Bonjour, ceci est un essai.", s.readNaturalFr, Lang.FR, 1f, f)
                        f.delete()
                        "✓ Voix naturelle OK : ${NaturalVoices.speakers ?: "?"} voix dans le modèle, phrase prête en " +
                            "${(System.currentTimeMillis() - t0) / 100 / 10.0} s"
                    } catch (e: Exception) {
                        "✗ La voix naturelle ne fonctionne pas : ${e.message}"
                    }
                }
            }) { Text("Tester la voix naturelle") }
            NaturalVoices.lastError?.let {
                Text("Dernier problème : $it (la voix d'Android a pris le relais)", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
        }
        if (s.readVoices == "natural" && installed) for (lang in listOf(Lang.FR, Lang.EN)) {
            val chosen = if (lang == Lang.EN) s.readNaturalEn else s.readNaturalFr
            Text(if (lang == Lang.EN) "Anglais" else "Français", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NaturalVoices.VOICES.forEach { v ->
                    FilterChip(selected = chosen == v.sid, onClick = {
                        update { if (lang == Lang.EN) it.copy(readNaturalEn = v.sid) else it.copy(readNaturalFr = v.sid) }
                        hear(lang)
                    }, label = { Text((if (v.female) "♀ " else "♂ ") + v.label) })
                }
            }
        }
        if (s.readVoices == "pc") {
            if (!pcReady) Text("Entrez d'abord l'adresse et la clé du PC : onglet Dictée → Moteur → PC (boosté).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            for (lang in listOf(Lang.FR, Lang.EN)) {
                val chosen = ReadAloud.pcVoice(if (lang == Lang.EN) s.readPcVoiceEn else s.readPcVoiceFr, lang).id
                Text(if (lang == Lang.EN) "Anglais" else "Français", style = MaterialTheme.typography.labelLarge)
                for (fast in listOf(true, false)) {
                    Text(if (fast) "Rapides (Kokoro)" else "Lentes (Qwen3) : plusieurs secondes par phrase",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ReadAloud.PC_VOICES.filter { it.lang == lang && it.fast == fast }.forEach { v ->
                            FilterChip(selected = chosen == v.id, onClick = {
                                update { if (lang == Lang.EN) it.copy(readPcVoiceEn = v.id) else it.copy(readPcVoiceFr = v.id) }
                                hear(lang)
                            }, label = { Text((if (v.female) "♀ " else "♂ ") + v.name) })
                        }
                    }
                }
            }
            OutlinedButton(enabled = pcReady, onClick = {
                status = "Test de la voix du PC…"
                scope.launch {
                    val t0 = System.currentTimeMillis()
                    status = try {
                        PcEngine.tts(s.pcAddress, s.pcKey, "Bonjour.", ReadAloud.pcVoice(s.readPcVoiceFr, Lang.FR), 1f)
                        "✓ Le PC répond : voix reçue en ${(System.currentTimeMillis() - t0) / 100 / 10.0} s"
                    } catch (e: Exception) {
                        "✗ Le PC ne lit pas : ${e.message}. La lecture utilise alors la voix du téléphone."
                    }
                }
            }) { Text("Tester la voix du PC") }
            Text("Les voix du PC viennent de TalkTome Boost sur le PC de la maison : il doit être allumé. La première phrase " +
                "après une pause prend quelques secondes de plus. Les voix Qwen3 demandent aussi l'installation de Qwen3-TTS " +
                "(pc_server\\install_qwen_tts.ps1 de TalkTome).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        heard?.let {
            val fellBack = it.contains("Android") || it.contains("PC :")
            Text("Voix entendue : $it", style = MaterialTheme.typography.bodyMedium,
                color = if (fellBack) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            if (fellBack) Text("La voix choisie n'a pas fonctionné : c'est une voix de secours qui a parlé, toujours la même. " +
                "La raison est entre parenthèses.", style = MaterialTheme.typography.bodySmall)
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

private val main = android.os.Handler(android.os.Looper.getMainLooper())

/** High-quality voices for one language (3 women, 3 men); tapping one chooses it and lets you hear it. */
@Composable
private fun VoicesCard(s: Settings, lang: Lang) {
    val context = LocalContext.current
    var voices by remember { mutableStateOf<List<ReadAloud.Choice>?>(null) }
    LaunchedEffect(lang) { ReadAloud.voices(context, lang) { voices = it } }
    val chosen = if (lang == Lang.EN) s.readVoiceEn else s.readVoiceFr
    val sample = if (lang == Lang.EN) "Hello, this is the voice you chose for English." else "Bonjour, voici la voix choisie pour le français."
    fun choose(name: String) {
        update { if (lang == Lang.EN) it.copy(readVoiceEn = name) else it.copy(readVoiceFr = name) }
        ReadAloud.speak(context, sample, lang, s.readRate)
    }
    Section(if (lang == Lang.EN) "Voix anglaise du téléphone" else "Voix française du téléphone",
        "Voix de haute qualité seulement (aussi utilisées si le PC ne répond pas). Touchez une voix pour la choisir et l'entendre.") {
        val list = voices
        when {
            list == null -> Text("Chargement des voix…", style = MaterialTheme.typography.bodySmall)
            list.isEmpty() -> Text("Aucune voix de haute qualité installée pour cette langue : touchez « Voix du téléphone » " +
                "et installez les données vocales.", style = MaterialTheme.typography.bodySmall)
            else -> {
                Row(Modifier.fillMaxWidth().clickable { choose("") }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = chosen.isBlank() || list.none { it.voice.name == chosen }, onClick = { choose("") })
                    Text("Automatique (voix par défaut)")
                }
                list.forEach { c ->
                    Row(Modifier.fillMaxWidth().clickable { choose(c.voice.name) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = chosen == c.voice.name, onClick = { choose(c.voice.name) })
                        Text(c.label)
                    }
                }
            }
        }
        TextButton(onClick = {
            runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) { Text("Voix du téléphone…") }
    }
}

@Composable
private fun CorrectionCard() {
    Section("Correction", "Sélectionnez du texte dans n'importe quelle application → « Corriger » dans le menu de " +
        "sélection, ou appui long sur la bulle de dictée → « Corriger le texte ». L'IA d'écriture du PC (Home Connections, " +
        "onglet Dictée → Moteur) corrige les fautes sans changer vos mots ; le correcteur orthographique du téléphone ajoute " +
        "ses propositions, décochées. Sans le PC, seul ce correcteur.") {}
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onChange)
    }
}

// ---------------- per-app ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetPicker(s: Settings, selectedId: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val sel = s.preset(selectedId)
    Box {
        AssistChip(onClick = { open = true }, label = { Text(sel?.name ?: "?") }, leadingIcon = { sel?.let { ColorDot(it.color, 10) } })
        DropdownMenu(open, { open = false }) {
            s.presets.forEach { p ->
                DropdownMenuItem(text = { Text(p.name) }, leadingIcon = { ColorDot(p.color, 10) }, onClick = { onPick(p.id); open = false })
            }
        }
    }
}

@Composable
private fun AppRulesCard(s: Settings, onAdd: () -> Unit) {
    Section("Par application", "Le préréglage choisi automatiquement selon l'app (comme Outlook → Courriel sur PC). " +
        "Aussi possible depuis la bulle : appui long → « Toujours dans … ».") {
        s.appRules.sortedBy { it.label.ifEmpty { it.packageName }.lowercase() }.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.label.ifEmpty { r.packageName }, Modifier.weight(1f))
                PresetPicker(s, r.presetId) { id -> update { it.withAppPreset(r.packageName, id, r.label) } }
                IconButton(onClick = { update { it.withAppPreset(r.packageName, null) } }) { Icon(Icons.Filled.Close, "Retirer") }
            }
        }
        OutlinedButton(onClick = onAdd) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("Ajouter une application") }
        if (s.hiddenApps.isNotEmpty()) {
            HorizontalDivider()
            Text("Bulle masquée dans :", style = MaterialTheme.typography.labelLarge)
            s.hiddenApps.forEach { pkg ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(pkg, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { update { it.copy(hiddenApps = it.hiddenApps - pkg) } }) { Text("Réafficher") }
                }
            }
        }
    }
}

@Composable
private fun AppPickerDialog(s: Settings, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val apps = remember {
        val pm = context.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .filter { it.first != context.packageName }
            .sortedBy { it.second.lowercase() }
    }
    var query by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choisir une application") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, placeholder = { Text("Rechercher") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None))
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(apps.filter { query.isBlank() || it.second.contains(query, true) }) { (pkg, label) ->
                        Text(label, Modifier.fillMaxWidth().clickable {
                            update { it.withAppPreset(pkg, s.defaultPresetId, label) }
                            onDismiss()
                        }.padding(vertical = 10.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
    )
}

// ---------------- dictionary / signature ----------------

@Composable
private fun DictionaryCard(s: Settings) {
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    Section("Dictionnaire", "Remplacements automatiques après la dictée (« chat GPT » → « ChatGPT »).") {
        s.replacements.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${r.from}  →  ${r.to}", Modifier.weight(1f))
                IconButton(onClick = { update { it.copy(replacements = it.replacements - r) } }) { Icon(Icons.Filled.Close, "Retirer") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(from, { from = it }, Modifier.weight(1f), label = { Text("Entendu") }, singleLine = true)
            OutlinedTextField(to, { to = it }, Modifier.weight(1f), label = { Text("Écrire") }, singleLine = true)
            IconButton(enabled = from.isNotBlank(), onClick = {
                update { it.copy(replacements = it.replacements + Replacement(from.trim(), to)) }
                from = ""; to = ""
            }) { Icon(Icons.Filled.Add, "Ajouter") }
        }
    }
}

@Composable
private fun VocabularyCard(s: Settings) {
    var word by remember { mutableStateOf("") }
    fun add() {
        val w = word.trim()
        if (w.isNotEmpty()) update { st -> st.copy(vocabulary = (st.vocabulary.filterNot { it.equals(w, ignoreCase = true) } + w)) }
        word = ""
    }
    Section("Mots à reconnaître", "Écrivez juste le mot comme il doit apparaître (Tailscale, Éric, FLASH LINGO). " +
        "Quand la dictée donne quelque chose de proche (majuscules, accents, espaces : « tail scale »), il est écrit ainsi. " +
        "Fonctionne avec tous les moteurs ; Whisper sur le téléphone s'attend en plus à ces mots.") {
        s.vocabulary.forEach { w ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(w, Modifier.weight(1f))
                IconButton(onClick = { update { it.copy(vocabulary = it.vocabulary - w) } }) { Icon(Icons.Filled.Close, "Retirer") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(word, { word = it }, Modifier.weight(1f), label = { Text("Mot ou nom") }, singleLine = true)
            IconButton(enabled = word.isNotBlank(), onClick = { add() }) { Icon(Icons.Filled.Add, "Ajouter") }
        }
    }
}

@Composable
private fun SignatureCard(s: Settings) {
    var text by remember { mutableStateOf(s.signature) }
    var textEn by remember { mutableStateOf(s.signatureEn) }
    Section("Signature des courriels", "Ajoutée à la fin du préréglage Courriel. La bonne est choisie selon la langue du " +
        "courriel dicté (sinon celle du courriel du client, sinon la langue de dictée). Sans signature anglaise, la " +
        "française sert aussi en anglais.") {
        OutlinedTextField(text, { text = it; update { st -> st.copy(signature = it) } }, Modifier.fillMaxWidth(),
            label = { Text("Signature en français") }, placeholder = { Text("Hugo\n514 555-0123") }, minLines = 2)
        OutlinedTextField(textEn, { textEn = it; update { st -> st.copy(signatureEn = it) } }, Modifier.fillMaxWidth(),
            label = { Text("Signature en anglais") }, placeholder = { Text("Hugo\nCall me at 514 555-0123") }, minLines = 2)
    }
}

// ---------------- bubble ----------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BubbleCard(s: Settings) {
    Section("Bulle") {
        Text("Afficher la bulle", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(s.bubbleMode == BubbleMode.WHEN_TYPING, { update { it.copy(bubbleMode = BubbleMode.WHEN_TYPING) } }, { Text("Quand j'écris") })
            FilterChip(s.bubbleMode == BubbleMode.ALWAYS, { update { it.copy(bubbleMode = BubbleMode.ALWAYS) } }, { Text("Toujours") })
        }
        Text("Taille : ${s.bubbleSizeDp} dp", style = MaterialTheme.typography.labelLarge)
        Slider(s.bubbleSizeDp.toFloat(), { v -> update { it.copy(bubbleSizeDp = v.toInt()) } }, valueRange = 40f..80f, steps = 7)
        SwitchRow("Toucher pour arrêter (sinon arrêt au silence)", s.tapToStop) { v -> update { it.copy(tapToStop = v) } }
        SwitchRow("Hors ligne seulement (recommandé)", s.offlineOnly) { v -> update { it.copy(offlineOnly = v) } }
        SwitchRow("Espace après chaque dictée", s.trailingSpace) { v -> update { it.copy(trailingSpace = v) } }
        Text("Où va le texte dicté", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Output.entries.forEach { o ->
                FilterChip(s.output == o, { update { it.copy(output = o) } }, { Text(o.label) })
            }
        }
        Text("« Champ + presse-papiers » ou « Presse-papiers seulement » : chaque dictée est aussi copiée, donc " +
            "collable sur votre PC avec Lien avec Windows (presse-papiers partagé activé). Sans champ de texte, la " +
            "dictée va toujours dans le presse-papiers. La réponse à un client reste écrite dans son champ.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SwitchRow("Vibrations", s.haptics) { v -> update { it.copy(haptics = v) } }
        val context = LocalContext.current
        // Back to the default spot AND redrawn from scratch (it used to only forget the saved position, which did
        // nothing if the bubble windows were stuck). Service stopped → Android's accessibility settings.
        TextButton(onClick = {
            update { it.copy(bubbleX = -1, bubbleY = -1) }
            val service = VoiceAccessibilityService.instance
            if (service != null) {
                service.restartBubble(preview = true)
                android.widget.Toast.makeText(context, "Bulle relancée et remise à sa place", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                android.widget.Toast.makeText(context, "Le service de la bulle est arrêté : réactivez « Voice Typer — bulle de dictée »",
                    android.widget.Toast.LENGTH_LONG).show()
                context.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }) { Text("Remettre la bulle à sa place") }
    }
}

@Composable
private fun CommandsCard() {
    var lang by remember { mutableStateOf(Lang.FR) }
    Section("Commandes vocales", "Dites-les pendant la dictée. « efface ça » dit seul efface la dernière dictée.") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(lang == Lang.FR, { lang = Lang.FR }, { Text("Français") })
            FilterChip(lang == Lang.EN, { lang = Lang.EN }, { Text("English") })
        }
        VoiceCommands.COMMANDS.getValue(lang).forEach { c ->
            Row {
                Text(c.phrases.first(), Modifier.weight(1f))
                Text(c.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text("Symboles et adresses", style = MaterialTheme.typography.titleSmall)
        Symbols.reference(lang).forEach { (said, typed) ->
            Row {
                Text(said, Modifier.weight(1f))
                Text(typed, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text("Appui long sur la bulle pendant la dictée = annuler.", style = MaterialTheme.typography.bodySmall)
    }
}

// ---------------- diagnostic ----------------

/** Peak level (0…1) of 3 s of raw microphone audio, or null if the mic could not be opened. */
@android.annotation.SuppressLint("MissingPermission")
private suspend fun rawMicPeak(onLevel: (Float) -> Unit): Float? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val rate = 16000
    val min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
    val rec = runCatching {
        android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
            android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 3200) * 2)
    }.getOrNull() ?: return@withContext null
    if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) { rec.release(); return@withContext null }
    val buf = ShortArray(1600)
    var peak = 0f
    try {
        rec.startRecording()
        val end = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < end) {
            val n = rec.read(buf, 0, buf.size)
            if (n <= 0) continue
            var m = 0
            for (i in 0 until n) m = maxOf(m, kotlin.math.abs(buf[i].toInt()))
            val lvl = m / 32768f
            peak = maxOf(peak, lvl)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { onLevel(lvl) }
        }
    } finally {
        runCatching { rec.stop() }
        rec.release()
    }
    peak
}

@Composable
private fun DiagnosticCard(s: Settings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val log by DiagnosticLog.lines.collectAsStateWithLifecycle()
    var micLevel by remember { mutableFloatStateOf(0f) }
    var micResult by remember { mutableStateOf<String?>(null) }
    var micRunning by remember { mutableStateOf(false) }
    var recoStatus by remember { mutableStateOf<String?>(null) }
    var recoLevel by remember { mutableFloatStateOf(0f) }
    val engine = remember {
        SpeechEngine(context, object : SpeechEngine.Listener {
            override fun onListening() { recoStatus = "J'écoute… parlez puis attendez" }
            override fun onLevel(rmsDb: Float) { recoLevel = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onPartial(text: String) { recoStatus = "« $text »" }
            override fun onFinal(text: String) {
                recoLevel = 0f
                recoStatus = if (text.isNotBlank()) "✓ Reconnu : « $text »" else "✗ Rien reconnu"
            }
            override fun onError(message: String) { recoLevel = 0f; recoStatus = "✗ $message" }
        })
    }
    DisposableEffect(Unit) { onDispose { engine.cancel() } }
    val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    Section("Diagnostic", "Si le micro ne vous entend pas : faites les deux tests ici, puis une dictée avec la bulle, " +
        "et copiez le journal.") {
        if (!hasMic) Text("✗ Le micro n'est pas autorisé (étape 1 de Mise en route).", color = MaterialTheme.colorScheme.error)

        Text("1. Micro brut (3 s, parlez)", style = MaterialTheme.typography.labelLarge)
        LinearProgressIndicator(progress = { micLevel }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(enabled = hasMic && !micRunning, onClick = {
                micRunning = true; micResult = null
                scope.launch {
                    val peak = rawMicPeak { micLevel = it }
                    micLevel = 0f; micRunning = false
                    micResult = when {
                        peak == null -> "✗ Impossible d'ouvrir le micro (une autre app l'utilise ?)"
                        peak < 0.02f -> "✗ Silence total : le micro ne capte rien"
                        else -> "✓ Le micro fonctionne (pic ${(peak * 100).toInt()} %)"
                    }
                    DiagnosticLog.add("Test micro brut : ${micResult}")
                }
            }) { Text(if (micRunning) "Écoute…" else "Tester le micro") }
            Spacer(Modifier.width(10.dp))
            micResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }

        Text("2. Reconnaissance vocale (${SpeechEngine.languageTag(s.language)})", style = MaterialTheme.typography.labelLarge)
        LinearProgressIndicator(progress = { recoLevel }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(enabled = hasMic, onClick = {
                recoStatus = "Démarrage…"
                engine.start(s.language, s.offlineOnly, continuous = false)
            }) { Text("Tester") }
            Spacer(Modifier.width(10.dp))
            recoStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }

        Text("3. Journal (sans le texte dicté)", style = MaterialTheme.typography.labelLarge)
        Text(
            if (log.isEmpty()) "Vide. Faites une dictée avec la bulle dans une autre app, puis revenez ici." else log.takeLast(25).joinToString("\n"),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val info = "Voice Typer ${context.packageManager.getPackageInfo(context.packageName, 0).versionName} · " +
                    "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n"
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Diagnostic Voice Typer", info + DiagnosticLog.text()))
            }) { Text("Copier le journal") }
            TextButton(onClick = { DiagnosticLog.clear() }) { Text("Effacer") }
        }
    }
}

// ---------------- engine / Whisper models ----------------

private fun dots(n: Int) = "●".repeat(n) + "○".repeat(5 - n)

@Composable
private fun EngineCard(s: Settings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val progress by ModelManager.progress.collectAsStateWithLifecycle()
    val version by ModelManager.version.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<WhisperModel?>(null) }

    Section("Moteur de reconnaissance",
        "Whisper = le même moteur d'IA que Voice Typer sur PC, exécuté sur le téléphone, hors ligne. " +
            "Téléchargez un modèle une fois (Wi-Fi conseillé), puis choisissez-le. " +
            "PC (boosté) = votre PC de la maison fait le calcul avec sa carte graphique (Home Connections).") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(s.engine == Engine.WHISPER, { update { it.copy(engine = Engine.WHISPER) } }, { Text("Whisper (local)") })
            FilterChip(s.engine == Engine.PC, { update { it.copy(engine = Engine.PC) } }, { Text("PC (boosté)") })
        }
        FilterChip(s.engine == Engine.ANDROID, { update { it.copy(engine = Engine.ANDROID) } }, { Text("Reconnaissance Android") })
        if (s.engine == Engine.PC) PcBoostSettings(s)
        if (!WhisperNative.available) {
            Text("Whisper n'est pas pris en charge sur ce téléphone (processeur non 64 bits).", color = MaterialTheme.colorScheme.error)
        }
        key(version) {
            ModelCatalog.MODELS.forEach { m ->
                val downloaded = ModelManager.isDownloaded(context, m)
                val p = progress[m.id]
                val selected = s.whisperModel == m.id
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected, enabled = downloaded,
                            onClick = { update { it.copy(whisperModel = m.id, engine = if (it.engine == Engine.PC) Engine.PC else Engine.WHISPER) } })
                        Column(Modifier.weight(1f)) {
                            Text(m.name + (if (m.id == ModelCatalog.RECOMMENDED) "  (recommandé)" else ""),
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                            Text("${m.sizeMb} Mo · vitesse ${dots(m.speed)} · précision ${dots(m.accuracy)}",
                                style = MaterialTheme.typography.bodySmall)
                            Text(m.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        when {
                            p != null -> TextButton(onClick = { ModelManager.cancel(m) }) { Text("Annuler") }
                            downloaded -> IconButton(onClick = { confirmDelete = m }) { Icon(Icons.Filled.Delete, "Supprimer") }
                            else -> FilledTonalButton(onClick = {
                                error = null
                                scope.launch {
                                    val err = ModelManager.download(context, m)
                                    if (err != null) error = err
                                    else if (!ModelManager.isDownloaded(context, ModelCatalog.byId(s.whisperModel) ?: m) || s.engine == Engine.ANDROID) {
                                        update { it.copy(whisperModel = m.id, engine = if (it.engine == Engine.PC) Engine.PC else Engine.WHISPER) }
                                    }
                                }
                            }) { Text("Télécharger") }
                        }
                    }
                    if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        val active = ModelCatalog.byId(s.whisperModel)
        if (s.engine == Engine.WHISPER && active != null && !ModelManager.isDownloaded(context, active)) {
            Text("Le modèle choisi n'est pas téléchargé : la bulle utilise la reconnaissance Android en attendant.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (s.engine == Engine.WHISPER && active != null && ModelManager.isDownloaded(context, active)) WhisperTest(s, active)
    }
    confirmDelete?.let { m ->
        AlertDialog(onDismissRequest = { confirmDelete = null },
            title = { Text("Supprimer ${m.name} ?") },
            text = { Text("Libère ${m.sizeMb} Mo. Vous pourrez le retélécharger.") },
            confirmButton = { TextButton(onClick = { ModelManager.delete(context, m); confirmDelete = null }) { Text("Supprimer") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Annuler") } })
    }
}

/** The PC link: Home Connections through Tailscale Funnel (address + key, nothing to install on the phone),
 *  plus a connection test. */
@Composable
private fun PcBoostSettings(s: Settings) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var address by remember { mutableStateOf(s.pcAddress) }
    var key by remember { mutableStateOf(s.pcKey) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var historyTick by remember { mutableIntStateOf(0) }
    HorizontalDivider()
    Text("Le téléphone envoie l'audio à votre PC de la maison, qui le transcrit avec sa carte graphique. " +
        "Le plus simple : dans Home Connections, « Copier le code de connexion » (fenêtre → Connexion, ou la page " +
        "/admin ouverte sur ce téléphone), puis « Coller depuis Home Connections » ci-dessous — les mêmes pour toutes vos apps, rien à installer sur le téléphone, liaison " +
        "chiffrée, en Wi-Fi comme en LTE. PC éteint ou injoignable → la reconnaissance du téléphone prend le relais " +
        "tout de suite.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FilledTonalButton(onClick = {
        // the code Home Connections copies (« Copier le code de connexion »): address#key=… → both fields at once
        val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        val parsed = HomePc.parseConnectionCode(text)
        status = if (parsed == null) {
            "Rien à coller : dans Home Connections, « Copier le code de connexion » (fenêtre → Connexion, ou la page " +
                "/admin sur ce téléphone), puis réessayez."
        } else {
            val (a, k) = parsed
            if (a.isNotEmpty()) address = a
            if (k.isNotEmpty()) key = k
            update { st -> st.copy(pcAddress = address, pcKey = key) }
            when {
                a.isNotEmpty() && k.isNotEmpty() -> "Adresse et clé collées : touchez « Tester la connexion »."
                k.isNotEmpty() -> "Clé collée (l'adresse n'était pas dans le presse-papiers)."
                else -> "Adresse collée (la clé n'était pas dans le presse-papiers)."
            }
        }
    }, Modifier.fillMaxWidth()) { Text("Coller depuis Home Connections") }
    OutlinedTextField(address, {
        address = it.trim()
        update { st -> st.copy(pcAddress = address) }
    }, Modifier.fillMaxWidth(), label = { Text("Adresse du PC") }, placeholder = { Text("https://mon-pc.tailXXXX.ts.net") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
            autoCorrectEnabled = false))
    OutlinedTextField(key, {
        key = it.trim()
        update { st -> st.copy(pcKey = key) }
    }, Modifier.fillMaxWidth(), label = { Text("Clé de Home Connections") },
        singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
            autoCorrectEnabled = false))
    when {
        address.isBlank() || key.isBlank() -> Text("Entrez l'adresse et la clé : sans elles, la bulle n'utilise pas le PC.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        HomePc.baseUrl(address) == null -> Text("Adresse invalide (exemple : https://mon-pc.tail1234.ts.net)",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(enabled = !busy && HomePc.usesHome(address, key), onClick = {
            busy = true
            status = "Connexion…"
            scope.launch {
                status = try {
                    val model = PcEngine.ping(address, key)
                    PcHealth.record(true, "Test : PC joignable ($model)")
                    "✓ Connecté : $model sur le PC"
                } catch (e: Exception) {
                    PcHealth.record(false, "Test : ${e.message}")
                    "✗ ${e.message}"
                }
                historyTick++
                busy = false
            }
        }) { Text("Tester la connexion") }
        Spacer(Modifier.width(10.dp))
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    PcHistory(historyTick)
    HorizontalDivider()
    Text("Modèle de secours sur le téléphone (si une dictée envoyée au PC échoue, le plus rapide téléchargé est utilisé : " +
        "Base conseillé) :", style = MaterialTheme.typography.labelLarge)
}

/** Recent PC link results (background checks, dictations, tests) to see when and why it drops. */
@Composable
private fun PcHistory(tick: Int) {
    var open by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val events = remember(tick, refresh, open) { PcHealth.history }
    if (events.isEmpty()) return
    val fmt = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CANADA_FRENCH) }
    val last = events.first()
    Text((if (last.ok) "● PC joignable" else "● PC injoignable") + " — vérifié à ${fmt.format(java.util.Date(last.at))}",
        color = if (last.ok) Green else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { open = !open; refresh++ }) { Text(if (open) "Masquer l'historique" else "Historique de connexion (${events.size})") }
    if (open) {
        events.forEach { e ->
            Text("${fmt.format(java.util.Date(e.at))}  ${if (e.ok) "✓" else "✗"}  ${e.what}", style = MaterialTheme.typography.bodySmall,
                color = if (e.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        }
        Text("Les vérifications se font quand la bulle apparaît (au plus toutes les 25 s). Si le PC est injoignable, la " +
            "dictée suivante utilise directement la reconnaissance du téléphone, sans attendre.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Records 5 s and transcribes with the selected model: checks speed and accuracy on this phone. */
@Composable
private fun WhisperTest(s: Settings, model: WhisperModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var level by remember { mutableFloatStateOf(0f) }
    var busy by remember { mutableStateOf(false) }
    val capture = remember {
        AudioCapture(object : AudioCapture.Listener {
            override fun onLevel(level0: Float) { level = ((level0 + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onSilenceStop() {}
            override fun onCaptureError(message: String) { status = "✗ $message"; busy = false }
        })
    }
    DisposableEffect(Unit) { onDispose { capture.stop() } }
    HorizontalDivider()
    Text("Tester ${model.name}", style = MaterialTheme.typography.labelLarge)
    LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                status = "Chargement du modèle…"
                WhisperEngine.ensureLoaded(context, model)?.let { status = "✗ $it"; busy = false; return@launch }
                status = "Parlez pendant 5 secondes…"
                capture.start(stopOnSilence = false)
                kotlinx.coroutines.delay(5000)
                val pcm = capture.stop()
                level = 0f
                status = "Transcription…"
                val t0 = System.currentTimeMillis()
                status = try {
                    val text = CoreText.stripWhisperHallucinations(
                        WhisperEngine.transcribe(context, model, pcm, s.language?.tag ?: "auto", null))
                    val secs = (System.currentTimeMillis() - t0) / 1000f
                    if (text.isBlank()) "✗ Rien reconnu (niveau max ${"%.1f".format(capture.maxLevel)})"
                    else "✓ « $text » (${"%.1f".format(secs)} s)"
                } catch (e: Exception) {
                    "✗ ${e.message}"
                }
                busy = false
            }
        }) { Text(if (busy) "…" else "Tester") }
        Spacer(Modifier.width(10.dp))
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
