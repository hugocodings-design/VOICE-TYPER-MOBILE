package com.hugocodings.voicetyper.core

/**
 * What is worth reading aloud on a screen: the texts, not the interface around them (buttons, icons, tabs, menus,
 * toolbars, address bar). Pure Kotlin: the service copies the accessibility tree into [Element]s.
 */
object ScreenText {

    class Element(
        val text: String = "",
        val description: String = "",
        val className: String = "",
        /** View id without its package (« bottom_navigation »). */
        val id: String = "",
        /** Role given by Chrome / WebView for a web page element (« link », « navigation »…), else "". */
        val webRole: String = "",
        val clickable: Boolean = false,
        val longClickable: Boolean = false,
        val checkable: Boolean = false,
        val editable: Boolean = false,
        val password: Boolean = false,
        val visible: Boolean = true,
        /** The element the reading started from: [after] returns what follows it. */
        val start: Boolean = false,
        val children: List<Element> = emptyList(),
    ) {
        val label: String get() = text.trim().ifEmpty { description.trim() }
    }

    private val CONTROLS = setOf(
        "Button", "ToggleButton", "CompoundButton", "RadioButton", "CheckBox", "Switch", "Spinner", "SeekBar",
        "ProgressBar", "RatingBar", "TabWidget", "Tab", "MenuItem", "FloatingActionButton", "Chip",
    )
    private val IMAGES = setOf("Image", "ImageView", "ImageButton")
    private val BARS = setOf(
        "toolbar", "action_bar", "actionbar", "app_bar", "appbar", "bottom_bar", "bottom_navigation", "bottom_nav",
        "navigation_bar", "nav_bar", "navbar", "tab_bar", "tab_layout", "tabs", "control_container",
    )
    private val WEB_BARS = setOf("navigation", "toolbar", "menu", "menubar", "tablist", "search")
    private val WEB_CONTROLS = setOf(
        "button", "togglebutton", "popupbutton", "checkbox", "radiobutton", "switch", "tab", "menuitem", "slider", "combobox",
    )
    private val SPACES = Regex("\\s+")

    private fun words(s: String) = s.trim().split(SPACES).count { w -> w.any { it.isLetterOrDigit() } }

    /** « Partager », « Voir plus… »: a few words that are not a sentence. */
    private fun short(s: String) = words(s) <= 5 && (s.trimEnd().lastOrNull()?.let { it in ".!?" } != true || s.trimEnd().endsWith("..."))

    private fun isBar(e: Element): Boolean {
        val id = e.id.lowercase()
        return e.webRole.lowercase() in WEB_BARS || id in BARS || id.endsWith("_toolbar")
    }

    private fun hasStart(e: Element): Boolean = e.start || e.children.any(::hasStart)

    private fun leaves(e: Element): Int = if (e.children.isEmpty()) (if (e.label.isEmpty() || e.className.substringAfterLast('.') in IMAGES) 0 else 1) else e.children.sumOf(::leaves)

    /** [parents]: from the window down to the element's parent. */
    private fun worthReading(e: Element, parents: List<Element>): Boolean {
        val label = e.label
        if (label.isEmpty() || e.password || !e.visible) return false
        val cls = e.className.substringAfterLast('.')
        if (cls in IMAGES) return false
        // a field: what was written in it, not a hint nor an address bar
        if (e.editable || parents.lastOrNull()?.editable == true) return words(label) > 5
        // some apps (Messenger) describe a whole message on a "button": only a long one is a text
        val controls = (parents.takeLast(2) + e).any {
            it.checkable || it.className.substringAfterLast('.') in CONTROLS || it.webRole.lowercase() in WEB_CONTROLS
        }
        if (controls) return words(label) >= 8
        if (!short(label)) return true
        // the element to tap: this one, or the one around it (web link, tab, menu row, message)
        val at = if (e.clickable) parents.size else parents.indexOfLast { it.clickable }.takeIf { it >= parents.size - 2 && it >= 0 } ?: return true
        val tapped = if (e.clickable) e else parents[at]
        // a message can also be long-pressed; a row with several texts is content
        if (tapped.longClickable && !inWeb(tapped)) return true
        if (leaves(tapped) > 1) return true
        // a link in the middle of a web sentence is part of it; a link alone is a menu entry
        return inWeb(tapped) && parents.getOrNull(at - 1)?.children.orEmpty()
            .any { it !== tapped && !it.clickable && it.children.isEmpty() && words(it.label) >= 1 }
    }

    private fun inWeb(e: Element) = e.webRole.isNotEmpty() || e.className.substringAfterLast('.') == "View"

    private fun collect(root: Element, after: Boolean, limit: Int): String {
        val out = StringBuilder()
        var on = !after
        val parents = ArrayList<Element>()
        fun walk(e: Element) {
            if (out.length > limit) return
            if (!on && e.start) { on = true; return }
            if (isBar(e) && (on || !hasStart(e))) return
            if (on && e.children.isEmpty() && worthReading(e, parents)) out.append(e.label).append('\n')
            parents.add(e)
            e.children.forEach(::walk)
            parents.removeAt(parents.size - 1)
        }
        walk(root)
        return out.toString().take(limit)
    }

    /** Every text of [root], top to bottom. */
    fun all(root: Element, limit: Int = 30_000): String = collect(root, after = false, limit)

    /** The texts that follow the [Element.start] element. */
    fun after(root: Element, limit: Int = 30_000): String = collect(root, after = true, limit)
}
