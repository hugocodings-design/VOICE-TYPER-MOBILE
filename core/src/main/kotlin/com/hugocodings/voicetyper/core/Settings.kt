package com.hugocodings.voicetyper.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class BubbleMode { WHEN_TYPING, ALWAYS }

/**
 * Where a bubble dictation goes: the focused field, the field + the clipboard (synced to a PC by « Lien avec
 * Windows »), or only the clipboard. With no field at all, the text always goes to the clipboard.
 */
@Serializable
enum class Output(val label: String) {
    FIELD("Dans le champ"),
    FIELD_AND_CLIPBOARD("Champ + presse-papiers"),
    CLIPBOARD("Presse-papiers seulement"),
}

@Serializable
data class Settings(
    val settingsVersion: Int = CURRENT_VERSION,
    /** null = auto (phone language). French by default, like the desktop app. */
    val language: Lang? = Lang.FR,
    val presets: List<Preset> = Defaults.presets(),
    val defaultPresetId: String = "normal",
    val appRules: List<AppRule> = Defaults.appRules(),
    val replacements: List<Replacement> = listOf(Replacement("chat GPT", "ChatGPT")),
    val appDictionaries: List<AppDictionary> = emptyList(),
    /** Words written as typed whenever something close is heard (no « entendu »), also hinted to Whisper. */
    val vocabulary: List<String> = emptyList(),
    /** French email signature (also used for English when [signatureEn] is empty). */
    val signature: String = "",
    /** English email signature, picked when the email is in English. */
    val signatureEn: String = "",
    /** Pasted client email (« Réponse à un client »): its names/terms are used by Courriel dictations while not empty. */
    val clientContext: String = "",
    /** Terms of the client email the user removed (wrongly detected). */
    val clientIgnoredTerms: List<String> = emptyList(),
    /** Preset selected in the client-reply card (null = first Courriel preset). */
    val replyPresetId: String? = null,
    val bubbleMode: BubbleMode = BubbleMode.WHEN_TYPING,
    /** Apps where the bubble never shows (long press → « Masquer la bulle ici »). */
    val hiddenApps: List<String> = emptyList(),
    val bubbleX: Int = -1,
    val bubbleY: Int = -1,
    val bubbleSizeDp: Int = 56,
    val trailingSpace: Boolean = true,
    val output: Output = Output.FIELD,
    /** ANDROID = the phone's speech service; WHISPER = a downloaded Whisper model run by the app; PC = Whisper on the user's home PC (Home Connections). */
    val engine: Engine = Engine.ANDROID,
    val whisperModel: String = ModelCatalog.RECOMMENDED,
    /** Home Connections address on the user's PC ("https://mon-pc.tailXXXX.ts.net", Tailscale Funnel). */
    val pcAddress: String = HomePc.DEFAULT_ADDRESS,
    /** Home Connections key (`Authorization: Bearer`, the same for every app). Address + key → [HomePc]; the older
     *  key-less server through Tailscale is retired, so the PC engine needs both. */
    val pcKey: String = "",
    /** « Lire à voix haute »: speech rate of the phone's voice (1 = normal). */
    val readRate: Float = 1.0f,
    /** Android voice names chosen in the Lecture tab ("" = the phone's default voice for the language). */
    val readVoiceFr: String = "",
    val readVoiceEn: String = "",
    /**
     * Which voices read: "natural" = Supertonic 3 on the phone (once downloaded), "pc" = the home PC's Kokoro / Qwen3-TTS
     * (Home Connections /v1/tts; natural, then system voice as backup), "system" = Android's own voices.
     */
    val readVoices: String = "natural",
    /** Supertonic voice (sid 0–2 women, 5–7 men) per language. */
    val readNaturalFr: Int = 0,
    val readNaturalEn: Int = 5,
    val readPcVoiceFr: String = "kokoro-siwis",
    val readPcVoiceEn: String = "kokoro-heart",
    /** Reading bubble (🔊) while text is selected anywhere. */
    val readBubble: Boolean = true,
    /** Reading bubble always on screen (true) or only while text is selected (false). */
    val readBubbleAlways: Boolean = false,
    /** « Lecture continue »: after the selection, go on with the rest of the text. */
    val readContinue: Boolean = false,
    /** Reading indicator: the sentence being read, current word highlighted. */
    val readPanel: Boolean = true,
    val readBubbleX: Int = -1,
    val readBubbleY: Int = -1,
    /** Only use the on-device recognizer (nothing leaves the phone). */
    val offlineOnly: Boolean = true,
    val haptics: Boolean = true,
    /** Tap = start, tap = stop (true) or stop automatically on silence (false). */
    val tapToStop: Boolean = true,
) {
    fun preset(id: String?): Preset? = presets.firstOrNull { it.id == id }

    /** The signature for an email in [lang]: the English one for English if set, else the French one. */
    fun signatureFor(lang: Lang): String = if (lang == Lang.EN && signatureEn.isNotBlank()) signatureEn else signature

    /** The client context, when one is pasted. */
    fun client(lang: Lang = language ?: Lang.FR): ClientContext? =
        if (clientContext.isBlank()) null else ClientContexts.extract(clientContext, lang, clientIgnoredTerms)

    /** Words to respect for [preset]: the user's vocabulary, plus the client's terms for Courriel presets. */
    fun vocabularyFor(preset: Preset?, useClient: Boolean = preset?.style == Style.EMAIL): List<String> =
        if (useClient) vocabulary + (client()?.terms ?: emptyList()) else vocabulary

    /** The preset chosen in the client-reply card: the saved one, else the first Courriel preset. */
    fun replyPreset(): Preset =
        preset(replyPresetId) ?: presets.firstOrNull { it.style == Style.EMAIL } ?: presetFor(null)

    /** The preset for [packageName]: its app rule, else the default preset. */
    fun presetFor(packageName: String?): Preset {
        val rule = appRules.firstOrNull { packageName != null && it.packageName == packageName }
        return preset(rule?.presetId) ?: preset(defaultPresetId) ?: presets.firstOrNull() ?: Defaults.presets().first()
    }

    /** Bubble menu switch: FR ↔ EN (auto → FR). */
    fun toggledLanguage(): Settings = copy(language = if (language == Lang.FR) Lang.EN else Lang.FR)

    fun withAppPreset(packageName: String, presetId: String?, label: String = ""): Settings {
        val others = appRules.filterNot { it.packageName == packageName }
        return copy(appRules = if (presetId == null) others else others + AppRule(packageName, presetId, label))
    }

    companion object {
        const val CURRENT_VERSION = 4
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

        fun decode(text: String?): Settings =
            if (text.isNullOrBlank()) Settings()
            else runCatching { json.decodeFromString<Settings>(text) }.getOrElse { Settings() }.migrated().sanitized()

        fun encode(settings: Settings): String = json.encodeToString(settings)
    }

    /**
     * v1 → v2: "auto" followed the phone language, so French speech failed on a phone set to English.
     * Version 0.1.x installs had auto by default: switch them to French once.
     */
    fun migrated(): Settings {
        var s = this
        if (s.settingsVersion < 2 && s.language == null) s = s.copy(language = Lang.FR)
        // v2 → v3: empty or old key-less server address (tailnet name, IP, :8766) → Home Connections address
        if (s.settingsVersion < 3 && (s.pcAddress.isBlank() || HomePc.isLegacyAddress(s.pcAddress))) {
            s = s.copy(pcAddress = HomePc.DEFAULT_ADDRESS)
        }
        // v3 → v4: the reading bubble was always on screen by default: only with selected text, unless chosen again
        if (s.settingsVersion < 4) s = s.copy(readBubbleAlways = false)
        return s.copy(settingsVersion = CURRENT_VERSION)
    }

    /** Never leave the app without presets or with a dangling default. */
    fun sanitized(): Settings {
        val ps = presets.ifEmpty { Defaults.presets() }.distinctBy { it.id }
        val def = if (ps.any { it.id == defaultPresetId }) defaultPresetId else ps.first().id
        return copy(presets = ps, defaultPresetId = def, appRules = appRules.filter { r -> ps.any { it.id == r.presetId } })
    }
}
