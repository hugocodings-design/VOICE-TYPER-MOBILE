package com.hugocodings.voicetyper

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.hugocodings.voicetyper.core.BubbleMode
import com.hugocodings.voicetyper.core.Dictionary
import com.hugocodings.voicetyper.core.Engine
import com.hugocodings.voicetyper.core.HomePc
import com.hugocodings.voicetyper.core.Output
import com.hugocodings.voicetyper.core.ModelCatalog
import com.hugocodings.voicetyper.core.ScreenText
import com.hugocodings.voicetyper.core.Settings
import com.hugocodings.voicetyper.core.Text
import com.hugocodings.voicetyper.core.WhisperModel
import kotlinx.coroutines.Job
import com.hugocodings.voicetyper.core.Lang
import com.hugocodings.voicetyper.core.Pipeline
import com.hugocodings.voicetyper.core.Preset
import com.hugocodings.voicetyper.core.Style
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The heart of the app: watches which text field has focus (any app), shows the floating mic bubble,
 * runs the dictation and writes the result into that field with the app's preset.
 */
class VoiceAccessibilityService : AccessibilityService(), OverlayController.Callbacks, SpeechEngine.Listener,
    AudioCapture.Listener, ReadingOverlay.Callbacks {

    private val scope = MainScope()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var overlay: OverlayController
    private lateinit var speech: SpeechEngine
    private lateinit var inserter: TextInserter

    private var target: AccessibilityNodeInfo? = null
    private var targetPkg: String? = null
    private var dictationPreset: Preset? = null
    /** Started from the client-reply card: the client context applies whatever the preset. */
    private var dictationFromApp = false
    private var dictationPkg: String? = null
    /** The field the dictation started in: the result goes there, never into a field focused later. */
    private var dictationTarget: AccessibilityNodeInfo? = null
    private var lastDictation: String = ""
    /** Dictation about to start (waiting for the mic service): a tap or long press cancels it. */
    private var pendingStart: Runnable? = null
    /** Whisper path: recording with [capture], then [transcribing] in the background. */
    private lateinit var capture: AudioCapture
    private var capturing = false
    private var transcribing: Job? = null
    private var dictationLang: Lang? = null
    /** Whisper model of the current dictation (chosen one, or the fallback when the offline language is missing). */
    private var dictationModel: WhisperModel? = null
    /** This dictation is transcribed by Whisper on the user's home PC (Home Connections). */
    private var dictationPc = false
    /** Updates the "Transcription… N s" caption while Whisper works. */
    private var transcribeTicker: Job? = null
    /** Loudest level of the last dictation (either engine): tells "mic hears nothing" from "nothing recognized". */
    private var lastMaxLevel = -100f

    /** The bubble should be on screen (and since when): the watchdog checks it really is. */
    private var bubbleWanted = false
    private var bubbleWantedSince = 0L
    private var lastAutoRestart = 0L
    /** After « Remettre la bulle à sa place »: the bubble shows a few seconds even without a text field. */
    private var previewUntil = 0L

    /**
     * Every few seconds while the screen is on: re-reads the focused field (so the bubble still appears if
     * accessibility events stop coming) and recreates the bubble windows if the bubble should be visible but
     * is not attached — the case that used to need turning the service off and on in Android's settings.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val interactive = getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
            if (interactive && ::overlay.isInitialized) {
                refreshBubble()
                checkSelection()
                refreshReadBubble()   // also hides it during a dictation and brings it back after
                val now = System.currentTimeMillis()
                if (bubbleWanted && !overlay.isBubbleShown && now - bubbleWantedSince > BUBBLE_GRACE_MS &&
                    now - lastAutoRestart > AUTO_RESTART_EVERY_MS) {
                    lastAutoRestart = now
                    DiagnosticLog.add("Bulle absente alors qu'elle devrait s'afficher : relance automatique")
                    restartBubble(preview = false)
                }
            }
            main.postDelayed(this, WATCHDOG_MS)
        }
    }

    /** True during any dictation step (listening, recording, transcribing). */
    private val busy: Boolean get() = speech.isActive || capturing || transcribing?.isActive == true

    /** Listening, about to listen or transcribing (the in-app button shows « Arrêter »). */
    val isDictating: Boolean get() = pendingStart != null || (::speech.isInitialized && busy)

    private fun cancelPendingStart(): Boolean {
        val p = pendingStart ?: return false
        main.removeCallbacks(p)
        pendingStart = null
        MicService.stop(this)
        overlay.bubble.state = BubbleView.State.IDLE
        overlay.showCaption("Dictée annulée", 1200)
        return true
    }

    private val settings get() = SettingsRepository.current

    private lateinit var reading: ReadingOverlay

    override fun onServiceConnected() {
        super.onServiceConnected()
        SettingsRepository.init(this)
        reading = ReadingOverlay(this, this)
        scope.launch {
            kotlinx.coroutines.flow.combine(ReadAloud.state, SettingsRepository.state) { r, st -> r to st }.collect { (r, st) ->
                reading.update(r, st.readContinue, st.readPanel)
                refreshReadBubble()
            }
        }
        overlay = OverlayController(this, this)
        speech = SpeechEngine(this, this)
        capture = AudioCapture(this)
        inserter = TextInserter(this)
        running = true
        instance = this
        // pick the fastest Whisper build for this processor now (cheap), so the first dictation does not wait
        scope.launch(kotlinx.coroutines.Dispatchers.Default) { WhisperNative.ensureBackends(this@VoiceAccessibilityService) }
        scope.launch {
            SettingsRepository.state.collect {
                if (::overlay.isInitialized) {
                    overlay.resizeBubble(it.bubbleSizeDp)
                    refreshBubble()
                }
                preloadWhisper(it)
            }
        }
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, WATCHDOG_MS)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::overlay.isInitialized) overlay.keepBubbleOnScreen()
    }

    /**
     * Throws away the bubble windows and draws them again from scratch, at the saved position (or the default
     * one), then shows the bubble right away. Used by « Remettre la bulle à sa place » ([preview]: the bubble
     * stays a few seconds even outside a text field, with a caption) and by the watchdog. During a dictation
     * only the position is fixed, so the dictation is not lost.
     */
    fun restartBubble(preview: Boolean) {
        if (!::overlay.isInitialized) return
        val s = settings
        if (busy) {
            overlay.keepBubbleOnScreen()
            return
        }
        main.removeCallbacks(hideLater)
        overlay.destroy()
        overlay = OverlayController(this, this)
        bubbleWanted = false
        if (preview) previewUntil = System.currentTimeMillis() + PREVIEW_MS
        refreshBubble()
        if (preview) {
            overlay.showCaption(if (s.bubbleMode == BubbleMode.ALWAYS) "Bulle relancée" else
                "Bulle relancée : elle apparaît quand vous écrivez", PREVIEW_MS)
            DiagnosticLog.add("Bulle relancée et remise à sa place")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> { onSelection(event); refreshBubble() }
            // the « Copier / Partager » bar that opens with a selection is a new window: never forget the selection
            // here, [checkSelection] does it when it is really gone
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> { checkSelection(); refreshBubble() }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                val src = event.source
                if (src != null && src.isEditable) setTarget(src)
                refreshBubble()
            }
            else -> refreshBubble()
        }
    }

    private fun setTarget(node: AccessibilityNodeInfo) {
        target = node
        targetPkg = node.packageName?.toString()
    }

    /** Show / hide the bubble for the current screen; never hides it in the middle of a dictation. */
    private fun refreshBubble() {
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focused != null && focused.isEditable) setTarget(focused)
        val imeVisible = runCatching { windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }.getOrDefault(false)
        val typing = (focused?.isEditable == true) || (imeVisible && target != null)
        val activePkg = focused?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString()
        val s = settings
        // « Voice Typer (test) » enabled in Accessibility: the official bubble steps aside (never two bubbles)
        val hiddenHere = (activePkg != null && activePkg in s.hiddenApps) || Updater.testBubbleActive(this)
        val preview = System.currentTimeMillis() < previewUntil
        val show = busy || preview || (!hiddenHere && (s.bubbleMode == BubbleMode.ALWAYS || typing))
        if (show && !bubbleWanted) bubbleWantedSince = System.currentTimeMillis()
        bubbleWanted = show

        main.removeCallbacks(hideLater)
        // Home Connections loads Whisper while the user is typing with the PC engine (Applications, on the PC)
        PcPresence.update(scope, s.engine == Engine.PC && (busy || (!hiddenHere && typing)), s.pcAddress, s.pcKey)
        if (show) {
            if (s.engine == Engine.PC && HomePc.usesHome(s.pcAddress, s.pcKey) && !busy) {
                scope.launch { PcHealth.warmUp(s.pcAddress, s.pcKey) }
            }
            overlay.showBubble(s.bubbleSizeDp, s.bubbleX, s.bubbleY)
            if (!busy) overlay.bubble.label = languageBadge()
        } else {
            main.postDelayed(hideLater, 700) // the keyboard flickers between fields/screens: don't blink
        }
    }

    private val hideLater = Runnable { if (!busy) overlay.hideBubble() }

    // ---- bubble ----

    override fun onBubbleTap() {
        if (cancelPendingStart()) return
        if (capturing) { finishWhisperRecording(); return }
        if (transcribing?.isActive == true) {
            if (sameFieldAsDictation()) {
                overlay.showCaption("Transcription en cours… (appui long = annuler)", 2500)
                return
            }
            // the user moved on to another field: drop the old dictation instead of blocking the bubble
            cancelTranscription()
            DiagnosticLog.add("Transcription précédente annulée (nouveau champ)")
            overlay.showCaption("Dictée précédente annulée", 1200)
        }
        if (speech.isActive) {
            overlay.bubble.state = BubbleView.State.WORKING
            speech.stop()
            return
        }
        startDictation(settings.presetFor(targetPkg))
    }

    override fun onBubbleLongPress() {
        if (cancelPendingStart()) return
        if (capturing || transcribing?.isActive == true) {
            capturing = false
            capture.stop()
            cancelTranscription()
            MicService.stop(this)
            overlay.bubble.state = BubbleView.State.IDLE
            overlay.showCaption("Dictée annulée", 1500)
            return
        }
        if (speech.isActive) { // long press while listening = cancel (like Esc on desktop)
            speech.cancel()
            MicService.stop(this)
            overlay.bubble.state = BubbleView.State.IDLE
            overlay.showCaption("Dictée annulée", 1500)
            return
        }
        val pkg = targetPkg
        val menuPkg = pkg ?: rootInActiveWindow?.packageName?.toString()
        overlay.showMenu(settings.presets, settings.presetFor(menuPkg).id, appLabel(menuPkg), lastDictation.isNotEmpty(), languageName(),
            hasText = captureField()?.part?.isNotBlank() == true, reading = ReadAloud.isSpeaking)
    }

    override fun onBubbleMoved(x: Int, y: Int) = SettingsRepository.update { it.copy(bubbleX = x, bubbleY = y) }

    override fun onMenuPreset(preset: Preset, remember: Boolean) {
        val pkg = targetPkg ?: rootInActiveWindow?.packageName?.toString()
        if (remember && pkg != null && settings.presetFor(pkg).id != preset.id) {
            SettingsRepository.update { it.withAppPreset(pkg, preset.id, appLabel(pkg)) }
            DiagnosticLog.add("Style « ${preset.name} » mémorisé pour ${appLabel(pkg)}")
            startDictation(preset, note = "mémorisé pour ${appLabel(pkg)} · ")
            return
        }
        startDictation(preset)
    }

    // ---- reading bubble: text selected anywhere ----

    /** The text selected right now in any app (accessibility selection events), for the reading bubble. */
    private data class Selection(val node: AccessibilityNodeInfo, val text: String, val start: Int, val end: Int,
                                 val at: Long = System.currentTimeMillis())

    private var selection: Selection? = null
    private var readingRest: String? = null          // what « Continu » adds after the selection
    private var readingSelectionPieces = 0
    private val forgetSelection = Runnable { selection = null; refreshReadBubble() }

    /** (With « Voice Typer (test) » active, the official one steps aside, like the dictation bubble.)
     *  Shown while reading, else (setting on) always or while something is selected; never during a dictation. */
    private fun refreshReadBubble() {
        if (!::reading.isInitialized) return
        val s = settings
        val active = ReadAloud.isSpeaking
        val show = active || (s.readBubble && !busy && !Updater.testBubbleActive(this) && (s.readBubbleAlways || selection != null))
        if (show) reading.showBubble(s.readBubbleX, s.readBubbleY, reading = active) else reading.hideBubble()
    }

    /** Drops the selection once it is really gone: a field whose selection collapsed, the node gone, or 30 s old. */
    private fun checkSelection() {
        val sel = selection ?: return
        val gone = when {
            !sel.node.refresh() -> true
            sel.node.isEditable -> sel.node.textSelectionStart == sel.node.textSelectionEnd
            else -> System.currentTimeMillis() - sel.at > 30_000
        }
        if (gone) { selection = null; refreshReadBubble() }
    }

    private fun forgetSelectionSoon() { main.removeCallbacks(forgetSelection); main.postDelayed(forgetSelection, 1200) }

    private fun onSelection(event: AccessibilityEvent) {
        val node = event.source
        val text = node?.text?.toString()
        var a = event.fromIndex; var b = event.toIndex
        if (node != null && (a < 0 || b < 0)) { a = node.textSelectionStart; b = node.textSelectionEnd }
        val s = settings
        if (node == null || text.isNullOrEmpty() || node.isPassword || a == b || !s.readBubble) { forgetSelectionSoon(); return }
        val start = minOf(a, b).coerceIn(0, text.length)
        val end = maxOf(a, b).coerceIn(0, text.length)
        if (start == end || text.substring(start, end).isBlank()) { forgetSelectionSoon(); return }
        main.removeCallbacks(forgetSelection)
        selection = Selection(node, text, start, end)
        DiagnosticLog.add("Sélection de texte vue (${end - start} caractères)")
        refreshReadBubble()
    }

    /** Copy of the accessibility tree for [ScreenText], which leaves out buttons, icons, menus and bars. */
    private fun elements(root: AccessibilityNodeInfo, start: AccessibilityNodeInfo? = null): ScreenText.Element {
        var count = 0
        fun copy(n: AccessibilityNodeInfo, depth: Int): ScreenText.Element {
            count++
            val children = if (depth >= 60) emptyList() else (0 until n.childCount).mapNotNull { i ->
                if (count > MAX_NODES) null else n.getChild(i)?.let { copy(it, depth + 1) }
            }
            return ScreenText.Element(
                text = n.text?.toString().orEmpty(),
                description = n.contentDescription?.toString().orEmpty(),
                className = n.className?.toString().orEmpty(),
                id = n.viewIdResourceName?.substringAfterLast('/').orEmpty(),
                webRole = n.extras?.getCharSequence("AccessibilityNodeInfo.chromeRole")?.toString().orEmpty(),
                clickable = n.isClickable, longClickable = n.isLongClickable, checkable = n.isCheckable,
                editable = n.isEditable, password = n.isPassword,
                visible = start != null || n.isVisibleToUser,   // « Lecture continue » also reads further down the page
                start = start != null && n == start,
                children = children,
            )
        }
        return copy(root, 0)
    }

    /** The text after [node] in its window (other paragraphs of the page), for « Lecture continue ». */
    private fun textAfter(node: AccessibilityNodeInfo): String {
        val root = node.window?.root ?: rootInActiveWindow ?: return ""
        return runCatching { ScreenText.after(elements(root, node)) }.getOrDefault("")
    }

    override fun onReadBubbleTap() {
        if (ReadAloud.isSpeaking) { ReadAloud.stop(); return }
        checkSelection()
        val sel = selection
        if (sel != null) {
            readFrom(sel.text.substring(sel.start, sel.end), sel.text.substring(sel.end) + "\n" + textAfter(sel.node))
            return
        }
        // nothing selected (or the app does not let you select, like Messenger): touch the text to read
        reading.pickPoint { x, y -> readAt(x, y) }
    }

    /** Long press on the reading bubble: read the screen, or choose when the bubble shows. */
    override fun onReadBubbleLongPress() {
        if (ReadAloud.isSpeaking) { ReadAloud.stop(); return }
        reading.showMenu(settings.readBubbleAlways)
    }

    override fun onReadMenuAlways(always: Boolean) {
        SettingsRepository.update { it.copy(readBubbleAlways = always) }
        refreshReadBubble()
        overlay.showCaption(if (always) "La bulle de lecture reste à l'écran" else "La bulle de lecture apparaît quand du texte est sélectionné", 3000)
    }

    override fun onReadMenuHide() {
        SettingsRepository.update { it.copy(readBubble = false) }
        refreshReadBubble()
        overlay.showCaption("Bulle de lecture masquée. Pour la remettre : Voice Typer → Lecture", 4000)
    }

    /** Everything on the screen, top to bottom (texts only). */
    override fun onReadMenuScreen() {
        val root = appWindowRoots().firstOrNull() ?: return overlay.showCaption("Rien à lire à l'écran", 1500)
        val text = leafTexts(root)
        if (text.isBlank()) return overlay.showCaption("Rien à lire à l'écran", 1500)
        readFrom(text, "")
    }

    private fun readFrom(part: String, rest: String) {
        val s = settings
        readingRest = rest.trim()
        readingSelectionPieces = com.hugocodings.voicetyper.core.ReadAloudText.split(part).size
        val text = if (s.readContinue && !readingRest.isNullOrBlank()) part + "\n" + readingRest else part
        val ok = ReadAloud.speak(this, text, s.language, s.readRate) { msg -> main.post { overlay.showCaption(msg, 4000) } }
        if (!ok) overlay.showCaption("Rien à lire ici", 1500)
    }

    /** The apps' windows on screen, top first (never our own overlays nor the keyboard). */
    private fun appWindowRoots(): List<AccessibilityNodeInfo> = runCatching {
        windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .sortedByDescending { it.layer }
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.isActive }
            .mapNotNull { it.root }
    }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(rootInActiveWindow) }

    private fun leafTexts(root: AccessibilityNodeInfo): String =
        runCatching { ScreenText.all(elements(root)) }.getOrDefault("")

    /** The text touched at (x, y): the deepest visible element there that has text, else its whole block. */
    private fun readAt(x: Int, y: Int) {
        val rect = android.graphics.Rect()
        var best: AccessibilityNodeInfo? = null
        var container: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60) return
            n.getBoundsInScreen(rect)
            if (!rect.contains(x, y) || !n.isVisibleToUser) return
            container = n
            val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
            if (t.isNotEmpty() && !n.isPassword) best = n
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        for (root in appWindowRoots()) {
            root.getBoundsInScreen(rect)
            if (!rect.contains(x, y)) continue
            runCatching { walk(root, 0) }
            break
        }
        val node = best
        val text = node?.let { (it.text ?: it.contentDescription)?.toString() }?.takeIf { it.isNotBlank() }
            ?: container?.let { leafTexts(it) }?.takeIf { it.isNotBlank() }
        if (text == null) return overlay.showCaption("Pas de texte à cet endroit", 1500)
        readFrom(text, node?.let { textAfter(it) }.orEmpty())
    }

    override fun onReadBubbleMoved(x: Int, y: Int) = SettingsRepository.update { it.copy(readBubbleX = x, readBubbleY = y) }

    override fun onToggleContinuous() {
        val on = !settings.readContinue
        SettingsRepository.update { it.copy(readContinue = on) }
        if (!ReadAloud.isSpeaking) return
        val rest = readingRest
        if (on && !rest.isNullOrBlank() && ReadAloud.state.value.pieces.size <= readingSelectionPieces) ReadAloud.append(rest)
        if (!on && readingSelectionPieces > 0) ReadAloud.truncate(readingSelectionPieces)
    }

    // ---- reading aloud and correction (desktop 0.21) ----

    /** The selection of the focused field, else its whole text. */
    private data class FieldCapture(val node: AccessibilityNodeInfo, val full: String, val start: Int, val end: Int) {
        val part: String get() = full.substring(start, end)
    }

    private var pendingCorrection: FieldCapture? = null

    private fun captureField(): FieldCapture? {
        val node = currentTarget() ?: return null
        if (node.isPassword) return null
        val full = inserter.textOf(node)
        if (full.isEmpty()) return null
        val a = node.textSelectionStart.coerceIn(0, full.length)
        val b = node.textSelectionEnd.coerceIn(0, full.length)
        return if (a != b) FieldCapture(node, full, minOf(a, b), maxOf(a, b)) else FieldCapture(node, full, 0, full.length)
    }

    override fun onMenuRead() {
        if (ReadAloud.isSpeaking) { ReadAloud.stop(); overlay.showCaption("Lecture arrêtée", 1200); return }
        val cap = captureField() ?: return overlay.showCaption("Aucun texte à lire dans ce champ", 2000)
        val s = settings
        val rest = cap.full.substring(cap.end).trim()
        readingRest = rest
        readingSelectionPieces = com.hugocodings.voicetyper.core.ReadAloudText.split(cap.part).size
        val text = if (s.readContinue && rest.isNotEmpty()) cap.part + "\n" + rest else cap.part
        val ok = ReadAloud.speak(this, text, s.language, s.readRate) { msg -> main.post { overlay.showCaption(msg, 4000) } }
        if (!ok) overlay.showCaption("Rien à lire", 2000)
    }

    override fun onMenuCorrect() {
        val cap = captureField() ?: return overlay.showCaption("Aucun texte à corriger dans ce champ", 2000)
        if (cap.part.length > com.hugocodings.voicetyper.core.Correction.MAX_CHARS) {
            return overlay.showCaption("Texte trop long : sélectionnez au plus deux pages", 3000)
        }
        pendingCorrection = cap
        startActivity(CorrectActivity.forField(this, cap.part))
    }

    /** Called by [CorrectActivity]: the corrected part goes back into the field it came from, if it did not change. */
    fun applyFieldCorrection(corrected: String): Boolean {
        val cap = pendingCorrection ?: return false
        pendingCorrection = null
        if (!cap.node.refresh() || inserter.textOf(cap.node) != cap.full) {
            DiagnosticLog.add("Correction : le champ a changé entre-temps, texte copié")
            return false
        }
        val text = cap.full.substring(0, cap.start) + corrected + cap.full.substring(cap.end)
        val ok = inserter.replaceAll(cap.node, text, cap.start + corrected.length)
        DiagnosticLog.add(if (ok) "Correction écrite dans le champ" else "Correction refusée par le champ : texte copié")
        return ok
    }

    override fun onMenuRepaste() {
        if (lastDictation.isNotEmpty()) write(lastDictation, keepCase = true, node = currentTarget())
    }

    override fun onMenuToggleLanguage() {
        SettingsRepository.update { it.toggledLanguage() }
        overlay.bubble.label = languageBadge()
        overlay.showCaption("Langue de dictée : ${languageName()}", 1500)
    }

    private fun languageBadge(): String = when (settings.language) {
        Lang.FR -> "FR"; Lang.EN -> "EN"; null -> "AUTO"
    }

    private fun languageName(): String = when (settings.language) {
        Lang.FR -> "Français"; Lang.EN -> "English"; null -> "Auto (${SpeechEngine.languageTag(null)})"
    }

    override fun onMenuHideHere() {
        val pkg = rootInActiveWindow?.packageName?.toString() ?: targetPkg ?: return
        SettingsRepository.update { it.copy(hiddenApps = (it.hiddenApps + pkg).distinct()) }
        overlay.hideBubble()
        overlay.showCaption("Bulle masquée dans ${appLabel(pkg)} (réactivable dans Voice Typer)", 2500)
    }

    // ---- dictation ----

    private fun startDictationStopReading() { if (ReadAloud.isSpeaking) ReadAloud.stop() }

    private fun startDictation(preset: Preset, note: String = "", fromApp: Boolean = false) {
        startDictationStopReading() // like desktop: a dictation stops the reading first
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            overlay.showCaption("Autorisez le micro dans Voice Typer", 3000)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (target == null) DiagnosticLog.add("Aucun champ de texte : la dictée ira dans le presse-papiers")
        dictationPreset = preset
        dictationFromApp = fromApp
        dictationPkg = targetPkg
        dictationTarget = target
        lastMaxLevel = -100f
        DiagnosticLog.add("Dictée dans ${targetPkg ?: "?"} (préréglage ${preset.id})")
        overlay.hideMenu()
        MicService.start(this)
        haptic()
        overlay.bubble.state = BubbleView.State.LISTENING
        val s = settings
        val lang = preset.language ?: s.language
        dictationLang = lang
        val pcChosen = s.engine == Engine.PC && HomePc.usesHome(s.pcAddress, s.pcKey)
        // PC known unreachable (the last check failed): don't record for it and wait for a timeout,
        // use the phone's real-time recognition now (Whisper takes over there if the language pack is missing)
        val pcDown = pcChosen && PcHealth.knownDown()
        if (pcChosen) scope.launch { PcHealth.warmUp(s.pcAddress, s.pcKey, force = pcDown) }
        val usePc = pcChosen && !pcDown
        // Home Connections puts Whisper to sleep when idle: wake it now, it loads while the user speaks
        if (usePc) scope.launch { PcEngine.wake(s.pcAddress, s.pcKey) }
        if (pcDown) DiagnosticLog.add("PC injoignable (${PcHealth.lastError ?: "?"}) : reconnaissance du téléphone")
        dictationPc = usePc
        // PC chosen but not set up yet: say so, and use Whisper on the phone meanwhile (Android recognition otherwise)
        val pcMissing = s.engine == Engine.PC && !usePc
        val model = if (usePc) null else whisperModelIfReady(s) ?: if (pcMissing) downloadedWhisperFallback() else null
        dictationModel = model
        if (s.engine == Engine.WHISPER && model == null) {
            DiagnosticLog.add("Whisper choisi mais modèle ${s.whisperModel} absent : reconnaissance Android")
        }
        if (pcMissing && !pcDown) DiagnosticLog.add("PC choisi mais adresse ou clé manquante : " +
            (model?.let { "Whisper ${it.id} sur le téléphone" } ?: "reconnaissance Android"))
        val engineName = when {
            pcDown -> "PC injoignable : téléphone"
            usePc -> "PC (boosté)"
            model != null -> "Whisper ${model.name}"
            else -> SpeechEngine.languageTag(lang)
        }
        overlay.showCaption((if (pcMissing && !pcDown) "PC non configuré (adresse + clé dans Voice Typer) · " else "") +
            "${preset.name} · $note$engineName · ${lang?.tag ?: "auto"} — parlez…")
        // give the microphone foreground service time to be up before the mic is opened:
        // Android hands silence to a background app that opens it too early
        val start = Runnable {
            pendingStart = null
            if (usePc || model != null) { capturing = true; capture.start(stopOnSilence = !s.tapToStop) }
            else speech.start(lang, s.offlineOnly, s.tapToStop)
        }
        pendingStart = start
        main.postDelayed(start, 400)
    }

    override fun onListening() {}

    /**
     * Android recognition failed because the language pack is not installed offline: if a Whisper model is
     * downloaded, record with it instead of failing (the user keeps talking, nothing to set up).
     */
    override fun onLanguageMissing(langTag: String): Boolean {
        val model = downloadedWhisperFallback() ?: return false
        dictationModel = model
        capturing = true
        capture.start(stopOnSilence = !settings.tapToStop)
        overlay.bubble.state = BubbleView.State.LISTENING
        overlay.showCaption("« $langTag » non installé hors ligne : Whisper ${model.name} à la place — parlez…")
        return true
    }

    /** The chosen Whisper model if downloaded, else the most useful downloaded one (fast before slow). */
    private fun downloadedWhisperFallback(): WhisperModel? {
        if (!WhisperNative.available) return null
        val downloaded = ModelCatalog.MODELS.filter { ModelManager.isDownloaded(this, it) }
        downloaded.firstOrNull { it.id == settings.whisperModel }?.let { return it }
        return listOf("small", "base", "tiny", "turbo").firstNotNullOfOrNull { id -> downloaded.firstOrNull { it.id == id } }
    }

    /** After a failed PC request the user is already waiting: the quickest downloaded model, not the most accurate. */
    private fun fastWhisperFallback(): WhisperModel? {
        if (!WhisperNative.available) return null
        val downloaded = ModelCatalog.MODELS.filter { ModelManager.isDownloaded(this, it) }
        return listOf("base", "tiny", "small", "turbo").firstNotNullOfOrNull { id -> downloaded.firstOrNull { it.id == id } }
            ?: downloaded.firstOrNull()
    }

    // ---- Whisper path ----

    private fun whisperModelIfReady(s: Settings): WhisperModel? {
        if (s.engine != Engine.WHISPER || !WhisperNative.available) return null
        return ModelCatalog.byId(s.whisperModel)?.takeIf { ModelManager.isDownloaded(this, it) }
    }

    private var preloaded: String? = null

    /** Load the model as soon as Whisper is chosen, so the first dictation does not wait for it. */
    private fun preloadWhisper(s: Settings) {
        val model = whisperModelIfReady(s) ?: return
        if (preloaded == model.id) return
        preloaded = model.id
        scope.launch { WhisperEngine.ensureLoaded(this@VoiceAccessibilityService, model)?.let { DiagnosticLog.add(it) } }
    }

    override fun onSilenceStop() { if (capturing) finishWhisperRecording() }

    override fun onCaptureError(message: String) {
        capturing = false
        onError(message)
    }

    private fun finishWhisperRecording() {
        capturing = false
        val pcm = capture.stop()
        lastMaxLevel = capture.maxLevel
        MicService.stop(this)
        val pc = dictationPc
        val phoneModel = dictationModel ?: ModelCatalog.byId(settings.whisperModel)
        if (!pc && phoneModel == null) return onError("Modèle inconnu")
        if (lastMaxLevel < 1f) { // pure silence: Whisper would only invent captions
            DiagnosticLog.add("Capture : silence (niveau max ${"%.1f".format(lastMaxLevel)})")
            return deliverFinal("")
        }
        overlay.bubble.state = BubbleView.State.WORKING
        val audioSecs = pcm.size / AudioCapture.RATE.toFloat()
        val lang = dictationLang?.tag ?: "auto"
        val prompt = Dictionary.whisperPrompt(settings.replacements, settings.vocabularyFor(dictationPreset, dictationFromApp || dictationPreset?.style == Style.EMAIL))
        val s = settings
        transcribing = scope.launch {
            val t0 = System.currentTimeMillis()
            var usedModel: WhisperModel? = null
            val text = try {
                if (pc) {
                    try {
                        timed("PC") { PcEngine.transcribe(s.pcAddress, pcm, lang, s.pcKey, prompt) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // PC off / other network: Whisper on the phone takes over, if a model is downloaded
                        val fb = fastWhisperFallback()
                            ?: throw IllegalStateException("PC : ${e.message}")
                        DiagnosticLog.add("PC indisponible (${e.message}) : Whisper ${fb.id} sur le téléphone")
                        usedModel = fb
                        timed("PC indisponible · Whisper ${fb.name}") {
                            WhisperEngine.transcribe(this@VoiceAccessibilityService, fb, pcm, lang, prompt)
                        }
                    }
                } else {
                    val m = phoneModel!!
                    usedModel = m
                    timed("Whisper ${m.name}") { WhisperEngine.transcribe(this@VoiceAccessibilityService, m, pcm, lang, prompt) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                transcribing = null
                onError(e.message ?: "La transcription a échoué")
                return@launch
            }
            transcribing = null
            deliverFinal(Text.stripWhisperHallucinations(text))
            val model = usedModel ?: return@launch
            val tookSecs = (System.currentTimeMillis() - t0) / 1000f
            if (text.isNotBlank() && tookSecs > 10f && tookSecs > audioSecs * 3 && model.id != "tiny") {
                overlay.showCaption("Whisper ${model.name} est lent sur ce téléphone " +
                    "(${tookSecs.toInt()} s pour ${audioSecs.toInt()} s) : essayez un modèle plus léger dans Voice Typer", 5000)
            }
        }
    }

    /** Runs [block] while the caption shows "Transcription (label)… N s": a slow model must not look stuck. */
    private suspend fun timed(label: String, block: suspend () -> String): String {
        val t0 = System.currentTimeMillis()
        transcribeTicker?.cancel()
        transcribeTicker = scope.launch {
            while (true) {
                val secs = (System.currentTimeMillis() - t0) / 1000
                overlay.showCaption("Transcription ($label)…" + if (secs >= 2) " $secs s" else "")
                kotlinx.coroutines.delay(1000)
            }
        }
        try {
            return block()
        } finally {
            transcribeTicker?.cancel()
        }
    }

    override fun onLevel(rmsDb: Float) = overlay.bubble.setLevel(rmsDb)

    override fun onPartial(text: String) {
        if (text.isNotBlank()) overlay.showCaption(text)
    }

    override fun onFinal(text: String) {
        if (!capturing && transcribing == null) lastMaxLevel = maxOf(lastMaxLevel, speech.maxRms)
        deliverFinal(text)
    }

    private fun deliverFinal(text: String) {
        MicService.stop(this)
        overlay.bubble.state = BubbleView.State.IDLE
        val preset = dictationPreset ?: settings.presetFor(targetPkg)
        val result = Pipeline.process(text, preset, settings, dictationPkg,
            useClient = dictationFromApp || preset.style == Style.EMAIL)
        DiagnosticLog.add("Résultat : ${result.text.length} caractères" + if (result.undo) " (efface ça)" else "")
        when {
            result.undo -> {
                val node = dictationNode()
                val ok = node != null && inserter.undo(node)
                overlay.showCaption(if (ok) "Dernière dictée effacée" else "Rien à effacer ici", 1500)
            }
            // -100 = no level reported at all (Android's on-device recognizer often sends none): not proof of silence
            result.text.isBlank() -> overlay.showCaption(
                if (lastMaxLevel > -100f && lastMaxLevel < 1f) "Le micro ne capte rien (voir Diagnostic dans Voice Typer)"
                else "Rien reconnu (langue de dictée : ${languageName()})", 3500)
            else -> {
                lastDictation = result.text
                overlay.hideCaption()
                val keepCase = preset.style in setOf(Style.EMAIL, Style.NOTES, Style.RAW)
                if (result.subject != null) writeEmail(result, keepCase) else write(result.text, keepCase)
                haptic()
            }
        }
        refreshBubble()
    }

    override fun onError(message: String) {
        MicService.stop(this)
        overlay.bubble.state = BubbleView.State.ERROR
        overlay.showCaption(message, 4000)
        main.postDelayed({ overlay.bubble.state = BubbleView.State.IDLE; refreshBubble() }, 1500)
    }

    private fun currentTarget(): AccessibilityNodeInfo? {
        val t = target
        if (t != null && t.refresh() && t.isEditable) return t
        return runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.takeIf { it.isEditable }
    }

    /**
     * The field the dictation was made for: the same node if it is still there, else the focused field of the
     * same app (the app may have rebuilt it). Never a field of another app the user switched to meanwhile.
     */
    private fun dictationNode(): AccessibilityNodeInfo? {
        val t = dictationTarget
        if (t != null && t.refresh() && t.isEditable) return t
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.takeIf { it.isEditable }
        return focused?.takeIf { dictationPkg == null || it.packageName?.toString() == dictationPkg }
    }

    private fun sameFieldAsDictation(): Boolean {
        val t = dictationTarget ?: return true
        val now = target ?: return true
        return now == t || (now.packageName == t.packageName && now.viewIdResourceName == t.viewIdResourceName)
    }

    private fun cancelTranscription() {
        transcribing?.cancel()
        transcribing = null
        WhisperEngine.abort()
        transcribeTicker?.cancel()
    }

    /** Output setting for this dictation: the in-app reply card always gets the text in its field. */
    private fun output(): Output = settings.output.let { if (dictationFromApp && it == Output.CLIPBOARD) Output.FIELD_AND_CLIPBOARD else it }

    /**
     * Plain clipboard copy, not marked sensitive, so « Lien avec Windows » / Phone Link can sync it to the PC.
     * (The paste fallback of [TextInserter] marks its own temporary clip sensitive and restores the old one.)
     */
    private fun copyToClipboard(text: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voice Typer", text.trimEnd()))
    }

    private fun write(text: String, keepCase: Boolean, node: AccessibilityNodeInfo? = dictationNode()) {
        val out = output()
        if (out == Output.CLIPBOARD) {
            copyToClipboard(text)
            DiagnosticLog.add("Texte copié (réglage : presse-papiers seulement)")
            overlay.showCaption("Copié dans le presse-papiers", 1500)
            return
        }
        val alsoCopy = out == Output.FIELD_AND_CLIPBOARD
        if (node != null && inserter.insert(node, text, keepCase, restoreClipboard = !alsoCopy)) {
            DiagnosticLog.add("Texte écrit dans le champ" + if (alsoCopy) " et copié" else "")
            if (alsoCopy) copyToClipboard(text)
            return
        }
        // no field (bubble shown everywhere), field gone (user left the app) or not writable: the clipboard
        copyToClipboard(text)
        DiagnosticLog.add(if (node == null) "Aucun champ : texte copié" else "Champ refusé : texte copié")
        overlay.showCaption(when {
            dictationTarget == null -> "Copié dans le presse-papiers"
            node == null && dictationPkg != null -> "Champ de ${appLabel(dictationPkg)} plus accessible : le texte est copié, collez-le"
            else -> "Champ non modifiable : le texte est copié, collez-le"
        }, 3000)
    }

    /**
     * Courriel with a generated subject: dictating in the subject field writes only the subject; otherwise the
     * app's empty subject field (Gmail, Outlook…) is filled, else « Objet : … » goes first in an empty body.
     */
    private fun writeEmail(result: Pipeline.Result, keepCase: Boolean) {
        val subject = result.subject ?: return write(result.text, keepCase)
        if (dictationPkg == packageName) return write(result.text, keepCase) // Voice Typer's reply card shows its own subject
        if (output() == Output.CLIPBOARD || dictationTarget == null) { // clipboard only: subject as first line
            return write((result.subjectLine?.let { it + "\n\n" } ?: "") + result.text, keepCase)
        }
        val node = dictationNode()
        if (node != null && isSubjectField(node)) { write(subject, keepCase = true, node = node); return }
        var text = result.text
        when (fillSubjectField(node, subject)) {
            SubjectFill.FILLED -> overlay.showCaption("Objet : $subject", 2000)
            SubjectFill.ALREADY_SET -> Unit
            SubjectFill.NO_FIELD -> {
                val empty = node == null || node.isShowingHintText || node.text.isNullOrEmpty()
                if (empty && result.subjectLine != null) text = result.subjectLine + "\n\n" + text
            }
        }
        DiagnosticLog.add("Objet généré (${subject.length} caractères)")
        write(text, keepCase, node)
    }

    private enum class SubjectFill { FILLED, ALREADY_SET, NO_FIELD }

    private fun fillSubjectField(body: AccessibilityNodeInfo?, subject: String): SubjectFill {
        val root = body?.window?.root ?: rootInActiveWindow ?: return SubjectFill.NO_FIELD
        val field = findNode(root) { it.isEditable && it != body && isSubjectField(it) } ?: return SubjectFill.NO_FIELD
        if (!field.isShowingHintText && !field.text.isNullOrBlank()) return SubjectFill.ALREADY_SET
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, subject) }
        return if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) SubjectFill.FILLED else SubjectFill.NO_FIELD
    }

    private fun isSubjectField(n: AccessibilityNodeInfo): Boolean {
        val id = n.viewIdResourceName?.substringAfter(":id/")?.lowercase().orEmpty()
        if ("subject" in id || "objet" in id) return true
        val hint = (n.hintText ?: if (n.isShowingHintText) n.text else null)?.toString()?.trim()?.lowercase().orEmpty()
        val desc = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        return listOf(hint, desc).any { it == "objet" || it == "subject" || it == "add a subject" || it == "ajouter un objet" }
    }

    private fun findNode(root: AccessibilityNodeInfo, depth: Int = 0, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (match(root)) return root
        if (depth > 40) return null
        for (i in 0 until root.childCount) {
            val c = root.getChild(i) ?: continue
            findNode(c, depth + 1, match)?.let { return it }
        }
        return null
    }

    private fun haptic() {
        if (!settings.haptics) return
        overlay.bubble.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
        )
    }

    private fun appLabel(pkg: String?): String {
        if (pkg == null) return "cette application"
        settings.appRules.firstOrNull { it.packageName == pkg && it.label.isNotEmpty() }?.let { return it.label }
        return runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    override fun onInterrupt() {
        if (::speech.isInitialized) speech.cancel()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        ReadAloud.stop()
        if (::reading.isInitialized) reading.hideAll()
        main.removeCallbacks(watchdog)
        running = false
        if (instance === this) instance = null
        if (::speech.isInitialized) speech.cancel()
        if (::capture.isInitialized) { capturing = false; capture.stop() }
        transcribing?.cancel()
        transcribeTicker?.cancel()
        if (::overlay.isInitialized) overlay.hideBubble()
        MicService.stop(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        main.removeCallbacks(watchdog)
        running = false
        if (instance === this) instance = null
        if (::overlay.isInitialized) overlay.destroy()
        scope.cancel()
        super.onDestroy()
    }

    /**
     * « Dicter la réponse » button of Voice Typer's client-reply card: same as a bubble tap on the focused reply
     * field, with the preset chosen in the card. A second press stops (like the bubble). False if no field is focused.
     */
    fun dictateFromApp(preset: Preset): Boolean {
        if (isDictating) { onBubbleTap(); return true }
        refreshBubble()
        if (currentTarget() == null) return false
        startDictation(preset, fromApp = true)
        return true
    }

    companion object {
        /** True while the service is connected (shown on the app's status card). */
        @Volatile var running: Boolean = false
            private set

        /** The connected service, for the in-app dictation button (same process). */
        @Volatile var instance: VoiceAccessibilityService? = null
            private set

        private const val MAX_NODES = 5_000
        private const val WATCHDOG_MS = 3_000L
        /** A shown bubble is attached within a frame or two: past this, it is really missing. */
        private const val BUBBLE_GRACE_MS = 2_000L
        private const val AUTO_RESTART_EVERY_MS = 15_000L
        private const val PREVIEW_MS = 4_000L
    }
}
