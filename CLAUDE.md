# Voice Typer Mobile — Android dictation bubble

## What this project is
The Android counterpart of Voice Typer (Windows, repo `hugocodings-design/Voice-Typer`): a floating mic
bubble over every app; tap → dictate → text is formatted by the app's preset and written into the focused
field. **Local only**: on-device recognition; INTERNET is used only to download Whisper models from Hugging
Face (audio/text never leave the phone). UI texts are in French.
Exception, opt-in: engine « PC (boosté) » sends the audio to the user's own PC: Home Connections through Tailscale Funnel (HTTPS + key; 0.10.0).
« Mises à jour » (0.12.0) reads this repo's GitHub releases (api.github.com, nothing sent) to install new versions.
Android only: iOS forbids overlays and writing into other apps (a custom keyboard would be the iOS route).

## Layout
- `core/` — pure Kotlin/JVM, unit-tested (`./gradlew -PcoreOnly :core:test`, works without Android SDK)
  - `VoiceCommands.kt` — port of desktop `commands.py` (FR/EN commands, `isUndo` « efface ça » said alone)
  - `Symbols.kt` (0.10.4) — port of desktop `symbols.py`: « arobase » / « a commercial » → @, spoken e-mail/web
    addresses joined, « tiret » / « trait d'union » → "-" (Jean-Pierre, list item at a line start, also when glued:
    « Jean-tiret-Pierre »); runs right BEFORE `VoiceCommands` (same switch); rows in the Commandes vocales card.
    **Never `(?U)` in a regex on Android** (0.10.5): ICU rejects it (PatternSyntaxException) — the JVM tests pass, but
    0.10.4 crashed the accessibility service at the first dictation (bubble shown as not activated). `Symbols.U/IU`
    are probed at runtime ((?U) on the JVM, nothing / (?iu) on Android, where \w and \b are already Unicode)
  - `Dictionary.kt` — replacements (+ per-app); `Settings.vocabulary` = words without « entendu »: `applyVocabulary`
    rewrites close spellings (case/accents/spaces/hyphens ignored; parts ≥ 5 letters may be split anywhere) as typed,
    then `soundsLike` (phonetic key C/K/QU, PH/F… + edit distance 0/1/2 by key length, same first sound, ±1 word),
    and they lead the Whisper prompt. `Text.kt` — capitalisation, fillers, sentences
  - `Preset.kt` (`Style`, `Preset`, `AppRule`, `Defaults`), `Styles.kt` — rule-based styles (EMAIL greeting/
    closing/signature — default « Merci, » only if neither the dictation nor the signature has a closing — MESSAGE, NOTES, CLEAN, RAW).
    Courriel language = `guessLang` of the text, else of the client email, else the dictation language; it picks greeting,
    closing and `Settings.signatureFor` (`signatureEn` for English if set, else `signature`). No LLM yet (roadmap: on-device LLM like desktop Qwen)
  - `Pipeline.kt` — raw → commands → dictionary → fillers → style → prefix/suffix (+ trailing space)
  - `EmailSubject.kt` — Courriel presets (`Preset.emailSubject`, on by default): rule-based subject (skips greeting,
    small talk, « je vous écris pour… », ≤ 8 words) → `Pipeline.Result.subject`/`subjectLine`. The service fills the app's
    empty subject field (view id/hint « subject »/« objet »), else puts « Objet : … » first in an empty body; dictating in
    the subject field writes only the subject
  - `ClientContext.kt` — pasted client email (`Settings.clientContext`, card « Réponse à un client »): rule-based sender
    name (De :/From:, else line after the closing, else address), address, « RE : » subject and proper nouns (capitalised
    mid-sentence, acronyms, signature lines; minus `clientIgnoredTerms`). While set, Courriel dictations everywhere use the
    terms as vocabulary (+ Whisper prompt, `Settings.vocabularyFor`), « Bonjour <prénom>, » and the RE subject.
    The card has preset chips (`Settings.replyPresetId`, default first Courriel) and « Dicter la réponse », which focuses its
    reply field and calls `VoiceAccessibilityService.instance.dictateFromApp(preset)`: the client context then applies to
    any preset (`Pipeline.process(useClient)`); « Corriger avec les termes » reapplies them to the reply text. Both fields have Coller/Copier/Couper (`EditButtons`: selection, else whole text); preset chips sit at the bottom of the card, under the dictation and Courriel buttons. Presets can be deleted (trash icon, never the last one)
  - Reading aloud + correction (0.11.0, from desktop 0.21): core `ReadAloudText` = port of desktop `reader.clean/split`
    (links → site, bullets/formatting dropped, wrapped lines joined, sentences ≤ 240 chars), core `Correction` = port of
    desktop `correction.py` (`pieces`, `plausible`, `compare`, `check` with an optional `Speller`, `apply`, `around`)
    + `SequenceMatcher` (difflib port), same tests as desktop. App: `ReadAloud` = Android TextToSpeech (phone voices,
    FR/EN by `guessLang`, `Settings.readRate`, queued pieces, `stop()` immediate; a dictation stops it);
    `TextCorrector` = Home Connections `POST /v1/correct` (`PcEngine.correct`, only with address + key; 404/unreachable →
    spell checker only) + `AndroidSpeller` (SpellCheckerSession on its own thread, blocking, own + other language).
    Entry points: ACTION_PROCESS_TEXT activities in every app's selection menu — `ReadActivity` (« Lire à voix haute »,
    small window, Arrêter / continue) and `CorrectActivity` (« Corriger »: review list, sure ticked, spell checker's
    unticked with options; result sent back as EXTRA_PROCESS_TEXT, read-only → clipboard); bubble long-press menu
    « Lire à voix haute » / « Arrêter la lecture » / « Corriger le texte » (selection else whole field, never a password
    field; `applyFieldCorrection` rewrites the field only if its text did not change, else clipboard). Card « Lecture et
    correction » (speed, try the voice, phone TTS settings). Texts are never logged
  - Reading v2 (0.13.0): `ReadAloud` speaks ONE piece at a time and exposes `state` (pieces, index, word range from
    `onRangeStart`, paused): pause resumes at the word, ⏮/⏭ by sentence, `append`/`truncate` for « Continu » toggled
    during a reading; voice per language `Settings.readVoiceFr/En` (Android voice names, else default fr-CA/en-US).
    `ReadingOverlay` (service): **reading bubble** (blue 🔊, own position `readBubbleX/Y`) shown while text is selected
    anywhere (TYPE_VIEW_TEXT_SELECTION_CHANGED, `Settings.readBubble`; forgotten 1.2 s after the selection collapses or
    the window changes; ■ while reading) and **reading indicator** (bottom panel, current sentence with the word
    highlighted, ⏮ ⏯ ⏭ ■, « Continu », `Settings.readPanel`) for every reading, also from the selection menu
    (`ReadActivity` then closes at once). `Settings.readContinue`: after the selection, the rest of the node's text +
    the leaf texts after it in the window (`textAfter`, ≤ 30 000 chars). Tab « Lecture »: switches, speed, live line,
    voice lists FR/EN (tap = choose + hear). Selection events depend on the app (native text and fields; web pages
    vary). 0.13.1: voices = `ReadAloud.choices` — Google TTS engine when installed (`com.google.android.tts`),
    QUALITY_HIGH only, local before network (same voice deduped), Canada/US first, at most 3 women + 3 men (gender from
    Google voice codes `-x-<code>-` tables, Samsung `smtf/smtm`, features), else the 6 best. The selection is NOT
    forgotten on TYPE_WINDOW_STATE_CHANGED (the Copier/Partager bar is a new window): `checkSelection` (watchdog +
    window changes) drops it when an editable field's selection collapsed, the node is gone, or after 30 s.
    `Settings.readBubbleAlways` (off by default since 0.14.3; settings v4 turns it off once): the 🔊 bubble stays on screen; tap without selection = `pickPoint`
    (see-through layer for one touch, 10 s) → `readAt` = deepest visible node with text at that point in the top app
    window, else its block's leaf texts (Messenger, where nothing can be selected); long press = menu
    (read the screen, always / only with a selection, hide). Hidden during a dictation, and in the official app while the
    test app's service is active. 0.14.3: core `ScreenText` picks the texts worth reading (whole screen and « Continu »):
    no buttons, icons, tabs, bars nor address bar; links inside a web sentence and short messages stay
  - PC AI voices (0.13.2): `Settings.readWithPc` + `readPcVoiceFr/En` (ids `qwen3-fr-f1`…, `ReadAloud.PC_VOICES` = the
    same 3 women + 3 men per language as TalkTome, names from its sherpa_tts_service.dart). `PcEngine.tts` = Home
    Connections `POST /v1/tts` {"kind":"qwen3","voice","text","speed","mood":"neutral","lang"} → TalkTome Boost →
    Qwen3-TTS (GPU) → 16-bit WAV (422 = Qwen3-TTS missing, 502/503 = Boost down). `ReadAloud` PC mode: one request per
    piece, the next 2 prefetched while one plays (cache `read-<session>-<i>.wav`, deleted at the end), MediaPlayer;
    word highlight estimated by core `ReadAloudText.wordAt` (letters + pauses, like desktop `pacing`); pause = player
    pause; any failure → same reading continues with the phone voice from that piece (`fallbackToPhone`). State
    `source` (« Camille · PC » / « Téléphone ») shown in the indicator header
    0.14.4: each reading sends `client` (random per app start) + `reading` (growing number); the PC drops what is left
    of the same client's older readings (409, even mid-sentence: TalkTome `qwen_tts_worker.py`). Voice samples only
    (`speak(keep = true)`): PC audio kept in cache `voice-samples/`, 30 days; the user's texts are never kept
    0.14.5: Kokoro voices of the PC (`PcVoice.sid` ≥ 0 = `fast`): {"kind":"kokoro","folder":"kokoro-multi-lang-v1_0",
    "modelFile":"model.onnx","sid","gb","lang": "fr" or "" in English} as TalkTome; ~0.4 s a sentence once loaded against
    several seconds for Qwen3. One French voice only (Siwis), 6 English. Default PC voices; saved Qwen3 choices are kept
  - Natural voices on the phone (0.14.0): `NaturalVoices` = sherpa-onnx 1.13.8 **Supertonic 3** (same model as desktop
    Voice Typer's default voices and TalkTome's), one model for FR + EN, women sid 0–2 / men 5–7, `GenerationConfig.extra
    = {"lang": fr|en}`, 4 threads, one sentence at a time (Mutex), released 5 min after the last reading. Model
    `sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2` (~123 Mo, github.com/k2-fsa/sherpa-onnx releases
    `tts-models`) downloaded from the Lecture tab into filesDir/tts, unpacked with commons-compress (path check),
    `.complete` marker. Kotlin API `app/src/main/java/com/k2fsa/sherpa/onnx/Tts.kt` = the release's file unchanged
    (package fixed by the JNI); native .so from `tools/fetch_sherpa_android.sh` (CI step; `app/src/main/jniLibs/` is
    git-ignored; never copies libc++_shared.so, Whisper's NDK one is used); ProGuard keeps `com.k2fsa.sherpa.onnx.**`.
    `Settings.readVoices` = "natural" (default) | "pc" | "system", `readNaturalFr/En` (sid). Chain: PC → natural voice
    (if installed) → Android voice, from the same sentence (`fallbackToPhone`, reason in `lastPcError` and the
    indicator). « Tester la voix du PC » (Lecture tab) calls `PcEngine.tts` once and shows the exact error. 0.14.1: natural voice failures were silent (Android's default FR female / EN male voice took over, so
    every choice sounded the same): `NaturalVoices.synthesize` turns any Throwable (UnsatisfiedLinkError included) into
    an IOException with a reason kept in `lastError` (shown in the Lecture tab and as « Voix Android (voix naturelle :
    …) » in the indicator); `speakers` = `numSpeakers()` of the loaded model (a sid beyond it wraps instead of the
    engine's silent sid 0); « Tester la voix naturelle » reports the voice count and timing
  - `Insertion.kt` — merge into the field at the cursor (spacing, mid-sentence lowercase, selection)
  - `Settings.kt` — kotlinx.serialization JSON, `sanitized()` keeps presets/default/app rules consistent
- `app/` — Android (minSdk 26, target 35, Compose)
  - `VoiceAccessibilityService` — tracks the focused editable node (`findFocus(FOCUS_INPUT)`, IME window),
    shows/hides the bubble (700 ms debounce), FR/EN badge, menu language switch, runs dictation, inserts. Long press: menu; during dictation: cancel.
    A style picked in the menu is remembered for that app (app rule) unless « Juste cette fois » is checked; a plain tap uses it
  - `OverlayController` / `BubbleView` — TYPE_ACCESSIBILITY_OVERLAY windows, FLAG_NOT_FOCUSABLE (the target
    keeps focus): bubble (drag/tap/long-press), caption (live transcript), preset menu. The bubble position is
    clamped on screen (show, rotation); a refused `addView` is retried once with a fresh view (diagnostic log)
  - Bubble self-healing (0.10.3): a 3 s watchdog in the service (screen on only) re-runs `refreshBubble` (works even
    if accessibility events stop) and, if the bubble should show but is not attached after 2 s, `restartBubble`
    recreates the `OverlayController` (at most every 15 s). « Remettre la bulle à sa place » resets the position and
    calls `restartBubble(preview = true)`: redrawn from scratch, shown 4 s with a caption even without a text field;
    service not running → Toast + Android accessibility settings. During a dictation only the position is fixed
  - `SpeechEngine` — SpeechRecognizer, on-device when available; tap-to-stop = segmented session (API 33+), else restart after each pause and
    concatenate segments. Main thread only. Offline language pack missing (error 12/13, or network errors when
    offline-only) → `onLanguageMissing`: the service continues the same dictation with a downloaded Whisper model
    (chosen one, else small > base > tiny > turbo); otherwise the error tells the user to download the language
  - Whisper transcription shows an elapsed-seconds caption; a slow run (> 10 s and > 3× the audio) suggests a lighter model
  - `TextInserter` — ACTION_SET_TEXT + ACTION_SET_SELECTION, fallback clipboard (EXTRA_IS_SENSITIVE) + ACTION_PASTE; undo of the last insert
  - `Settings.output` (Bulle card): FIELD, FIELD_AND_CLIPBOARD or CLIPBOARD — a plain, non-sensitive clip so « Lien avec
    Windows » syncs it to the PC. No field (bubble « Toujours ») → the dictation still runs and goes to the clipboard.
    The reply card's dictation always lands in its field. Silence stop (tap-to-stop off, Whisper/PC capture):
    core `SilenceDetector`, adaptive noise floor (speech ≥ 3 units above it; stop 1.6 s after speech, 10 s if none)
  - Whisper path (`Settings.engine == WHISPER` + downloaded model, else falls back to Android recognition):
    `app/src/main/cpp` (whisper.cpp v1.9.5 via CMake FetchContent, `whisper_jni.cpp`). arm64-v8a: shared libs with
    `GGML_BACKEND_DL` + `GGML_CPU_ALL_VARIANTS` → one `libggml-cpu-android_armv*.so` per ARM generation; `WhisperNative.
    ensureBackends` (called at service start and before the first model) runs `ggml_backend_load_all_from_path
    (nativeLibraryDir)`, which picks the best one (S24 Ultra: armv8.6_1 = dotprod+fp16+i8mm, measured ~2x faster than
    armv8.0: Small 14.6 s → 7.5 s for 4.7 s of audio). Needs `useLegacyPackaging = true` (libs extracted to disk) and
    `c++_shared`. ggml's log goes to logcat tag `VoiceTyperGgml`. armeabi-v7a: single static build. 4 threads (8 is slower:
    little cores),
    `WhisperNative` (JNI), `WhisperEngine` (one model kept loaded, preloaded by the service), `AudioCapture`
    (16 kHz AudioRecord, levels, silence auto-stop), `ModelManager` (download to filesDir/models, `.part` then rename).
    Silence (max level < 1) is never sent to Whisper; `Text.stripWhisperHallucinations` cleans the output;
    `Dictionary.whisperPrompt` = replacement targets as initial prompt. Catalog in core `Models.kt`
  - PC path (`Settings.engine == PC` + `pcAddress` + `pcKey`, 0.10.0): core `HomePc` = **Home Connections** (repo
    `Home-Connections`, the home PC's one front door for every app; it replaced Voice Typer Home at the same address and
    key) — `https://<pc>.<tailnet>.ts.net` (Funnel, public HTTPS, no Tailscale app needed on the phone),
    `Authorization: Bearer <key>`, `X-App: voicetyper-mobile`; `GET /v1/ping` → {"whisper","device","services"},
    `POST /v1/wake` `{"models":["whisper"]}` when a PC recording starts (Home Connections puts Whisper to sleep),
    `POST /v1/transcribe` body = zlib int16 PCM, header `X-VT-Options` (language, hotwords = Whisper prompt, mode auto)
    → {"text"}; 5 min max; `PcPresence` (0.10.2): while the bubble shows for typing (or a dictation runs) with the PC
    engine set up, `POST /v1/presence {"active":true}` every 15 s, `{"active":false}` 3 s after it goes — Home
    Connections wakes the models set to « à l'ouverture » for this app (its Applications tab) and lets them sleep after
    their delay; « Coller depuis Home Connections » (0.10.2) reads the clipboard: `HomePc.parseConnectionCode`
    (`<address>#key=<key>` → both fields; a bare key or a bare address → that field only), statuses → `HomePc.describeStatus` (401 key, 503 Whisper still loading → phone). The home PC
    uses its own Whisper model (no `model` sent: the phone's whisper.cpp names are not desktop names). The address is prefilled with `HomePc.DEFAULT_ADDRESS`; settings v3
    (`Settings.migrated`) replaces an empty or retired-server address (bare tailnet name, IP, `:8766`, http) with it. Address AND key
    are required (HTTPS only, no cleartext): the older key-less FLASH LINGO Whisper server through Tailscale (port 8766)
    is retired. `PcHealth`: a throttled (25 s) background `/v1/ping` whenever the bubble shows; if the last check failed
    < 90 s ago the dictation uses Android real-time recognition right away instead of recording for the PC. An instant
    connect failure (network switch) is retried once, a connect timeout is not. A failed PC request falls back to the
    fastest downloaded model (base > tiny > small > turbo). Results go to the PC card's history. Do not add a server to
    this repo or to desktop Voice Typer (that app must never open a network port: IT requirement, work PC)
  - `MicService` — foreground service type microphone while dictating (best effort); the recognizer starts 400 ms later
  - `SettingsRepository` — StateFlow shared by service and activity (same process), SharedPreferences JSON
  - `DiagnosticLog` — in-memory event log (never dictated text) shown/copied in the Diagnostic card (raw AudioRecord peak test + recognizer test)
  - `MainActivity` — Compose screen with a bottom bar (`Tab`, 0.12.1; each tab its own LazyColumn scroll state):
    Accueil (status, client reply), Dictée (engine/PC, language, bubble), Écriture (presets, per-app, signature,
    correction), Lecture (reading settings, voices), Mots (vocabulary, dictionary, voice commands), Système (updates,
    diagnostic)

## Build
- No Android SDK in cloud sessions (dl.google.com blocked): run core tests with `-PcoreOnly`; the APK is
  built by `.github/workflows/build.yml` (artifact + a GitHub release per new `versionName`, created by CI —
  cloud sessions may not push tags or create releases themselves). Release = bump `versionCode`/`versionName`.
- Signing: one fixed key from GitHub secrets `VT_KEYSTORE_B64` + `VT_KEYSTORE_PASSWORD` (alias `voicetyper`),
  never in the repo; without them CI signs with a random debug key and publishes no release. Never change the
  key (users would have to uninstall). ABIs: arm64-v8a + armeabi-v7a.
- Cloud sessions may not compile whisper.cpp (external code); the native part is only built by CI.
- Plugin versions live in `settings.gradle.kts` (`pluginManagement.plugins`), so `-PcoreOnly` never resolves AGP.
- **Test version (0.12.0)** — the loop from the phone: push a branch → CI builds `-PvtChannel=beta -PvtBuild=<run>`
  = « Voice Typer (test) » (applicationId `…mobile.test`, versionCode 100000+run, versionName `X-test.<run>`,
  own settings, same key) and replaces the pre-release `test` (notes: `versionCode:`, branch, commit, « Changement : »
  = last commit subject). Main → official release as before. `app_name`/`service_label` come from `resValue`
  (not strings.xml), `BuildConfig.CHANNEL` = official | beta. `Updater` + card « Mises à jour » (under the status card):
  official = `releases/latest`, test = `releases/tags/test`, download to cache/updates → **PackageInstaller session**
  (0.12.0: not ACTION_VIEW — Android does not mark session installs as sideloaded, so accessibility is not blocked by
  « restricted settings »; Samsung Auto Blocker may still refuse) → `InstallReceiver` opens the confirmation
  (STATUS_PENDING_USER_ACTION) and reports into `Updater.installStatus` (REQUEST_INSTALL_PACKAGES; « install unknown
  apps » asked first).
  While the test app's accessibility service is enabled, the official bubble hides (`Updater.testBubbleActive`, 5 s
  cache) so two bubbles never show. Every branch push now builds (concurrency: one run per ref, older cancelled).
