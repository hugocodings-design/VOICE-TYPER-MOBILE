package com.hugocodings.voicetyper.core

import com.hugocodings.voicetyper.core.ScreenText.Element
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenTextTest {
    private fun text(t: String, clickable: Boolean = false, start: Boolean = false) =
        Element(text = t, className = "android.widget.TextView", clickable = clickable, start = start)
    private fun button(t: String) = Element(text = t, className = "android.widget.Button", clickable = true)
    private fun icon(d: String) = Element(description = d, className = "android.widget.ImageView")
    private fun group(vararg c: Element, id: String = "", clickable: Boolean = false, long: Boolean = false, role: String = "") =
        Element(className = "android.view.ViewGroup", id = id, clickable = clickable, longClickable = long, webRole = role, children = c.toList())
    private fun web(t: String, link: Boolean = false) = Element(text = t, className = "android.view.View", clickable = link)

    @Test fun `buttons, icons, tabs and bars are not read`() {
        val screen = group(
            group(text("Actualités"), icon("Rechercher"), id = "toolbar"),
            text("Le projet avance bien."),
            group(icon("J'aime"), button("Partager"), text("Voir plus", clickable = true)),
            text("Titre court"),
            group(icon("Accueil"), text("Accueil"), clickable = true),
            group(group(text("Menu"), clickable = true), id = "bottom_navigation"),
        )
        // the « Accueil » tab holds an icon and a label
        assertFalse("Partager" in ScreenText.all(screen))
        assertEquals("Le projet avance bien.\nTitre court\n", ScreenText.all(screen))
    }

    @Test fun `short messages are read`() {
        val chat = group(group(text("Ok merci"), clickable = true, long = true), group(text("Marie"), text("À demain"), clickable = true))
        assertEquals("Ok merci\nMarie\nÀ demain\n", ScreenText.all(chat))
    }

    @Test fun `a message described on a button is read`() {
        val m = Element(description = "Marie, on se voit demain matin à dix heures au bureau", className = "android.widget.Button", clickable = true)
        assertTrue("demain matin" in ScreenText.all(group(m, button("Envoyer"))))
    }

    @Test fun `web - links inside a sentence stay, menus go`() {
        val page = group(
            group(web("Politique", link = true), role = "navigation"),
            group(web("Contact", link = true)),
            group(web("Selon le"), web("rapport annuel", link = true), web("publié hier, tout va bien.")),
        )
        assertEquals("Selon le\nrapport annuel\npublié hier, tout va bien.\n", ScreenText.all(page))
    }

    @Test fun `web - the way Chrome nests a link`() {
        fun link(t: String) = Element(description = t, className = "android.view.View", clickable = true, children = listOf(text(t)))
        val page = group(
            group(link("Politique"), text(" "), link("Sports")),
            group(text("Selon le "), link("rapport annuel"), text(" publié hier, tout va bien.")),
            group(link("Contact")),
        )
        assertEquals("Selon le\nrapport annuel\npublié hier, tout va bien.\n", ScreenText.all(page))
    }

    @Test fun `address bar and passwords are not read, a written field is`() {
        val s = group(
            Element(text = "exemple.com/page", className = "android.widget.EditText", editable = true),
            Element(className = "android.widget.EditText", editable = true, children = listOf(text("Courriel du client"))),
            text("Langues hors ligne…", clickable = true),
            Element(text = "un secret de plus de cinq mots ici", editable = true, password = true),
            Element(text = "Voici le brouillon que je suis en train d'écrire", editable = true),
        )
        assertEquals("Voici le brouillon que je suis en train d'écrire\n", ScreenText.all(s))
    }

    @Test fun `after starts behind the element, even inside a bar`() {
        val s = group(text("Avant."), text("Ici.", start = true), button("Répondre"), text("La suite du texte."))
        assertEquals("La suite du texte.\n", ScreenText.after(s))
        assertEquals("La suite.\n", ScreenText.after(group(group(text("Titre", start = true), id = "toolbar"), text("La suite."))))
    }

    @Test fun `the reading bubble is no longer always on screen, once`() {
        assertFalse(Settings.decode("""{"settingsVersion":3,"readBubbleAlways":true}""").readBubbleAlways)
        assertTrue(Settings.decode("""{"settingsVersion":4,"readBubbleAlways":true}""").readBubbleAlways)
        assertFalse(Settings().readBubbleAlways)
    }
}
