package com.hugocodings.voicetyper

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Reading overlays, separate from the dictation bubble:
 * - the **reading bubble** (blue, 🔊): shown while text is selected anywhere (accessibility selection events); tap =
 *   read the selection (and, with « Lecture continue », the rest of the text after it); draggable, position saved;
 * - the **reading indicator**: a panel at the bottom of the screen while reading — the sentence being said with the
 *   current word highlighted (live, from the voice's word callbacks), ⏮ ⏯ ⏭ ■ and the « Continu » switch.
 * TYPE_ACCESSIBILITY_OVERLAY + FLAG_NOT_FOCUSABLE: the app underneath keeps focus and its selection.
 */
class ReadingOverlay(private val context: Context, private val callbacks: Callbacks) {

    interface Callbacks {
        fun onReadBubbleTap()
        fun onReadBubbleLongPress()
        fun onReadMenuScreen()
        fun onReadMenuAlways(always: Boolean)
        fun onReadMenuHide()
        fun onReadBubbleMoved(x: Int, y: Int)
        fun onToggleContinuous()
    }

    private val wm = context.getSystemService(WindowManager::class.java)!!
    private var bubble: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panel: LinearLayout? = null
    private var sentence: TextView? = null
    private var playButton: TextView? = null
    private var continuousButton: TextView? = null
    private var headerView: TextView? = null

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    private fun params(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    )

    val isBubbleShown: Boolean get() = bubble?.isAttachedToWindow == true

    // ---- reading bubble ----

    @SuppressLint("ClickableViewAccessibility")
    fun showBubble(x: Int, y: Int, reading: Boolean) {
        val m = context.resources.displayMetrics
        val size = dp(48)
        if (bubble == null) {
            val view = TextView(context).apply {
                gravity = Gravity.CENTER
                textSize = 20f
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#2563EB")) }
                elevation = dp(6).toFloat()
                contentDescription = "Lire à voix haute"
            }
            val p = params(size, size).apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = (if (x >= 0) x else dp(12)).coerceIn(0, m.widthPixels - size)
                this.y = (if (y >= 0) y else (m.heightPixels * 0.45f).toInt()).coerceIn(0, m.heightPixels - size)
            }
            view.setOnTouchListener(Drag(p, view))
            bubble = view; bubbleParams = p
            runCatching { wm.addView(view, p) }.onFailure { bubble = null; DiagnosticLog.add("Bulle de lecture refusée (${it.javaClass.simpleName})") }
        }
        bubble?.text = if (reading) "■" else "🔊"
        bubble?.setTextColor(Color.WHITE)
    }

    fun hideBubble() {
        hideMenu()
        bubble?.let { if (it.isAttachedToWindow) runCatching { wm.removeView(it) } }
        bubble = null
    }

    private inner class Drag(private val p: WindowManager.LayoutParams, private val view: View) : View.OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0
        private var dragging = false
        private var longPressed = false
        private val longPress = Runnable {
            longPressed = true
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            callbacks.onReadBubbleLongPress()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; dragging = false; longPressed = false
                    view.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; view.removeCallbacks(longPress) }
                    if (dragging) {
                        val m = context.resources.displayMetrics
                        p.x = (startX + dx.toInt()).coerceIn(0, m.widthPixels - view.width)
                        p.y = (startY + dy.toInt()).coerceIn(0, m.heightPixels - view.height)
                        runCatching { wm.updateViewLayout(view, p) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(longPress)
                    when {
                        dragging -> callbacks.onReadBubbleMoved(p.x, p.y)
                        !longPressed -> { v.performClick(); callbacks.onReadBubbleTap() }
                    }
                }
                MotionEvent.ACTION_CANCEL -> view.removeCallbacks(longPress)
            }
            return true
        }
    }

    // ---- menu (long press on the reading bubble) ----

    private var menu: View? = null

    @SuppressLint("ClickableViewAccessibility")
    fun showMenu(always: Boolean) {
        hideMenu()
        val m = context.resources.displayMetrics
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.argb(240, 32, 33, 36)) }
        }
        fun item(label: String, onClick: () -> Unit) = list.addView(TextView(context).apply {
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            setOnClickListener { hideMenu(); onClick() }
        })
        item("🔊  Lire le texte de l'écran") { callbacks.onReadMenuScreen() }
        if (always) item("Afficher seulement avec du texte sélectionné") { callbacks.onReadMenuAlways(false) }
        else item("Toujours afficher la bulle") { callbacks.onReadMenuAlways(true) }
        item("✕  Masquer la bulle de lecture") { callbacks.onReadMenuHide() }
        list.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) { hideMenu(); true } else false }
        val width = dp(270)
        val p = params(width, WindowManager.LayoutParams.WRAP_CONTENT).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            gravity = Gravity.TOP or Gravity.START
            x = (bubbleParams?.x ?: 0).coerceIn(dp(8), (m.widthPixels - width - dp(8)).coerceAtLeast(dp(8)))
            y = (bubbleParams?.y ?: 0).coerceIn(dp(24), (m.heightPixels - dp(220)).coerceAtLeast(dp(24)))
        }
        menu = list
        runCatching { wm.addView(list, p) }.onFailure { menu = null }
    }

    fun hideMenu() {
        menu?.let { if (it.isAttachedToWindow) runCatching { wm.removeView(it) } }
        menu = null
    }

    // ---- « touch the text to read » (no selection possible, e.g. Messenger) ----

    private var picker: View? = null

    /** A see-through layer over the whole screen for ONE touch: [onPick] gets where (screen pixels). */
    @SuppressLint("ClickableViewAccessibility")
    fun pickPoint(onPick: (Int, Int) -> Unit) {
        cancelPick()
        val layer = android.widget.FrameLayout(context).apply { setBackgroundColor(Color.argb(40, 37, 99, 235)) }
        val hint = TextView(context).apply {
            text = "🔊  Touchez le texte à lire"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(Color.argb(230, 37, 99, 235)) }
        }
        layer.addView(hint, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(48) })
        layer.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val x = e.rawX.toInt(); val y = e.rawY.toInt()
                cancelPick()
                onPick(x, y)
            }
            true
        }
        val p = params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        picker = layer
        runCatching { wm.addView(layer, p) }.onFailure { picker = null }
        layer.postDelayed({ cancelPick() }, 10_000)   // nothing touched: give the screen back
    }

    fun cancelPick() {
        picker?.let { if (it.isAttachedToWindow) runCatching { wm.removeView(it) } }
        picker = null
    }

    // ---- reading indicator ----

    private fun button(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 18f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
    }

    fun update(s: ReadAloud.State, continuous: Boolean, showPanel: Boolean) {
        if (!s.active || !showPanel) { hidePanel(); return }
        if (panel == null) buildPanel()
        val text = s.piece
        val span = SpannableString(text)
        if (s.wordStart in 0 until s.wordEnd && s.wordEnd <= text.length) {
            span.setSpan(BackgroundColorSpan(Color.parseColor("#FACC15")), s.wordStart, s.wordEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span.setSpan(ForegroundColorSpan(Color.BLACK), s.wordStart, s.wordEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            span.setSpan(StyleSpan(Typeface.BOLD), s.wordStart, s.wordEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        sentence?.text = span
        headerView?.text = if (s.source.isBlank()) "🔊  Lecture" else "🔊  Lecture · ${s.source}"
        playButton?.text = if (s.paused) "▶" else "⏸"
        continuousButton?.text = if (continuous) "Continu ✓" else "Continu ✗"
        continuousButton?.alpha = if (continuous) 1f else 0.6f
    }

    private fun buildPanel() {
        val m = context.resources.displayMetrics
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(6))
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.argb(238, 24, 24, 27)) }
            elevation = dp(8).toFloat()
        }
        val header = TextView(context).apply {
            text = "🔊  Lecture"
            textSize = 12f
            setTextColor(Color.LTGRAY)
        }
        val line = TextView(context).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            maxLines = 4
            setPadding(0, dp(4), 0, dp(6))
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(button("⏮") { ReadAloud.skip(-1) })
        val play = button("⏸") { ReadAloud.togglePause() }
        row.addView(play)
        row.addView(button("⏭") { ReadAloud.skip(+1) })
        row.addView(button("■") { ReadAloud.stop() })
        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        val cont = button("Continu ✗") { callbacks.onToggleContinuous() }.apply { textSize = 14f }
        row.addView(cont)
        root.addView(header); root.addView(line); root.addView(row)
        val p = params(m.widthPixels - dp(24), WindowManager.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(56)
        }
        panel = root; sentence = line; playButton = play; continuousButton = cont; headerView = header
        runCatching { wm.addView(root, p) }.onFailure { panel = null; DiagnosticLog.add("Indicateur de lecture refusé (${it.javaClass.simpleName})") }
    }

    fun hidePanel() {
        panel?.let { if (it.isAttachedToWindow) runCatching { wm.removeView(it) } }
        panel = null; sentence = null; playButton = null; continuousButton = null; headerView = null
    }

    fun hideAll() { cancelPick(); hideBubble(); hidePanel() }
}
