package com.hugocodings.voicetyper.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Same cases as desktop tests/test_symbols.py. */
class SymbolsTest {
    private fun check(said: String, typed: String, lang: Lang?) =
        assertEquals(typed, Symbols.apply(said, lang), "« $said »")

    @Test fun spokenSymbols() {
        check("Mon courriel est jean point tremblay a commercial gmail point com.", "Mon courriel est jean.tremblay@gmail.com.", Lang.FR)
        check("Écrivez à Jean point Tremblay, a commercial, Gmail. com merci", "Écrivez à jean.tremblay@gmail.com merci", Lang.FR)
        check("mon adresse c'est hugo arobase exemple point ca", "mon adresse c'est hugo@exemple.ca", Lang.FR)
        check("Envoie-le à marie-eve tiret bas lavoie A commercial videotron point ca, merci.",
            "Envoie-le à marie-eve_lavoie@videotron.ca, merci.", Lang.FR)
        check("Mon courriel : sophie, à commercial, outlook point com. Merci.", "Mon courriel : sophie@outlook.com. Merci.", Lang.FR)
        check("Mon courriel est jean123 a commercial hotmail.com.", "Mon courriel est jean123@hotmail.com.", Lang.FR)
        check("Visitez notre site exemple point com pour plus d'info.", "Visitez notre site exemple.com pour plus d'info.", Lang.FR)
        check("Allez sur www point gouv point qc point ca", "Allez sur www.gouv.qc.ca", Lang.FR)
        check("Mentionne arobase Marie dans le message", "Mentionne @Marie dans le message", Lang.FR)
        check("Tom et Jerry esperluette Cie", "Tom et Jerry & Cie", Lang.FR)
        check("le dossier 2024 barre oblique 15", "le dossier 2024/15", Lang.FR)
        check("john dot smith at gmail dot com", "john.smith@gmail.com", Lang.EN)
        check("email me at john at example dot com please", "email me at john@example.com please", Lang.EN)
        check("Hugo point Martin à commercial Desjardins point com", "hugo.martin@desjardins.com", null)
    }

    @Test fun ordinarySpeechUntouched() {
        check("C'est le point important de la réunion.", "C'est le point important de la réunion.", Lang.FR)
        check("Il est à la maison, on se voit à midi.", "Il est à la maison, on se voit à midi.", null)
        check("Meet me at the office at noon.", "Meet me at the office at noon.", Lang.EN)
        check("Écris à info@exemple.com demain", "Écris à info@exemple.com demain", Lang.FR)
        check("J'ai trois points à voir avec toi, point final.", "J'ai trois points à voir avec toi, point final.", Lang.FR)
        for (t in listOf("J'ai fini. Ca va bien.", "Le rapport 2024-2025 est prêt.", "Elle a parlé à Robert, puis à Marie.",
            "Le prix est de 5.50 $ par mois.", "M. Tremblay arrive à 9 h.", "Version 0.20.12 publiée.")) check(t, t, null)
    }

    @Test fun voiceCommandsAfterSymbolsKeepTheAddress() {
        val text = Symbols.apply("Bonjour virgule écris à luc point roy a commercial bell point ca point final", Lang.FR)
        assertEquals("Bonjour, écris à luc.roy@bell.ca.", VoiceCommands.apply(text, Lang.FR))
    }

    @Test fun webAddressWithPath() {
        for (said in listOf("Allez sur www.clover.com, slash, dashboard.", "Allez sur www.clover.com barre oblique dashboard.",
            "Allez sur WWW.Clover.com. Slash dashboard.", "Allez sur www, point, clover, point, com, barre oblique, dashboard."))
            check(said, "Allez sur www.clover.com/dashboard.", Lang.FR)
        for (said in listOf("Allez sur w w w point clover point com barre oblique dashboard", "Allez sur www. clover. com slash dashboard",
            "Allez sur double v double v double v point clover point com slash dashboard"))
            check(said, "Allez sur www.clover.com/dashboard", Lang.FR)
    }

    @Test fun atAsRecognizersWriteIt() {
        for (said in listOf("Écris à jean.tremblay @gmail.com", "Écris à jean point tremblay @gmail.com",
            "Écris à Jean, point, Tremblay, arobas, gmail, point, com", "Écris à jean point tremblay à robas gmail point com",
            "Écris à jean point tremblay arroba gmail point com", "Écris à jean point tremblay, A commercial. Gmail point com",
            "Écris à jean point tremblay A. Commercial, gmail point com"))
            check(said, "Écris à jean.tremblay@gmail.com", Lang.FR)
    }

    @Test fun hyphensFr() {
        listOf(
            "Jean tiret Pierre est arrivé." to "Jean-Pierre est arrivé.",
            "Jean, tiret, Pierre." to "Jean-Pierre.",
            "C'est un porte trait d'union monnaie." to "C'est un porte-monnaie.",
            "Le numéro est A tiret 12." to "Le numéro est A-12.",
            "Ajoute un tiret ici." to "Ajoute un tiret ici.",
            "tiret acheter du lait" to "- acheter du lait",
            "Liste:\nTiret pain\ntiret lait" to "Liste:\n- pain\n- lait",
            "Liste à la ligne tiret pain" to "Liste à la ligne - pain",
            "jean tiret bas tremblay a commercial gmail point com" to "jean_tremblay@gmail.com",
            "marie tiret eve a commercial gmail point com" to "marie-eve@gmail.com",
            "Jean-Tiret-Pierre est arrivé." to "Jean-Pierre est arrivé.",
            "Marie-tiret-Ève Tremblay" to "Marie-Ève Tremblay",
            "C'est un porte-trait-d'union-monnaie." to "C'est un porte-monnaie.",
            "Jean-trait d'union-Pierre" to "Jean-Pierre",
            "Saint-tiret Jérôme" to "Saint-Jérôme",
            "Est-ce que ça marche?" to "Est-ce que ça marche?",
        ).forEach { (said, typed) -> check(said, typed, Lang.FR) }
    }

    @Test fun hyphensEnAndAuto() {
        check("a well hyphen known fact", "a well-known fact", Lang.EN)
        check("the hyphen is long", "the hyphen is long", Lang.EN)
        check("Jean tiret Pierre", "Jean-Pierre", null)
    }

    @Test fun pipelineAppliesSymbols() {
        val s = Settings()
        val preset = s.presets.first { it.voiceCommands }
        val out = Pipeline.process("mon ami Jean tiret Pierre écrit à jean point tremblay arobase gmail point com", preset, s).text
        assertTrue("Jean-Pierre" in out && "jean.tremblay@gmail.com" in out, out)
    }

    @Test fun helpRows() {
        assertEquals("@", Symbols.reference(Lang.FR)[0].second)
        assertTrue(Symbols.reference(Lang.EN).isNotEmpty())
    }
}
