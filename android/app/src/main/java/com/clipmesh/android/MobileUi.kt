package com.clipmesh.android

import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.DecelerateInterpolator
import android.widget.*

/** Small native view kit. No web runtime, bitmap icons or perpetual animations. */
internal class MobileUi(val context: Context) {
    companion object {
        val background = Color.rgb(245, 245, 243)
        val ink = Color.rgb(32, 33, 31)
        val muted = Color.rgb(100, 102, 98)
        val accent = Color.rgb(32, 33, 31)
        val active = Color.rgb(233, 234, 230)
        val line = Color.rgb(220, 222, 217)
    }
    fun dp(n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
    fun shape(color: Int = Color.WHITE, radius: Int = 24, border: Boolean = false) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (border) setStroke(dp(1), line)
    }
    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun space(parent: LinearLayout, height: Int) { parent.addView(View(context), LinearLayout.LayoutParams(1, dp(height))) }
    fun text(value: String, size: Float = 14f, color: Int = ink, bold: Boolean = false) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color); includeFontPadding = false
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    fun heading(parent: LinearLayout, title: String, subtitle: String) {
        val brand = row()
        brand.addView(ImageView(context).apply { setImageResource(R.drawable.clipmesh_brand); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(dp(36), dp(36)))
        brand.addView(text("  ClipMesh", 17f, ink, true))
        parent.addView(brand); space(parent, 20)
        parent.addView(text(title, 26f, ink, true)); space(parent, 8)
        parent.addView(text(subtitle, 14f, muted)); space(parent, 26)
    }
    fun card(parent: LinearLayout, color: Int = Color.WHITE): LinearLayout = column().apply {
        background = shape(color)
        setPadding(dp(22), dp(22), dp(22), dp(22))
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
    }
    fun field(hint: String, secret: Boolean = false) = EditText(context).apply {
        this.hint = hint; textSize = 16f; setTextColor(ink); setHintTextColor(muted)
        isSingleLine = true; isSaveEnabled = false
        inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_NORMAL
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        background = shape(MobileUi.background, 14, true); setPadding(dp(16), dp(15), dp(16), dp(15))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); height = dp(56) }
    }
    fun addField(parent: LinearLayout, title: String, secret: Boolean = false, viewId: Int = View.generateViewId()): EditText {
        val input = FloatingEditText(context).apply {
            id = viewId; textSize = 16f; setTextColor(ink); hint = null
            isSingleLine = true; isSaveEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_NORMAL
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            background = null; minimumHeight = dp(68); setPadding(dp(16), dp(26), dp(16), dp(8))
        }
        val box = FrameLayout(context).apply {
            background = shape(MobileUi.background, 14, true); minimumHeight = dp(68)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14); bottomMargin = dp(4) }
        }
        val label = text(title, 16f, muted).apply {
            labelFor = input.id; isClickable = false; isFocusable = false
            isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        box.addView(input, FrameLayout.LayoutParams(-1, -2))
        box.addView(label, FrameLayout.LayoutParams(-1, -2).apply { leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(23) })
        fun update() {
            val floating = input.hasFocus() || input.text.isNotEmpty()
            label.textSize = if (floating) 12f else 16f
            (label.layoutParams as FrameLayout.LayoutParams).apply { topMargin = dp(if (floating) 8 else 23) }.also { label.layoutParams = it }
            label.setTextColor(if (input.hasFocus()) ink else muted)
            box.background = shape(MobileUi.background, 14, true).apply { setStroke(dp(if (input.hasFocus()) 2 else 1), if (input.hasFocus()) ink else line) }
        }
        input.labelStateChanged = { update() }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { update() }
            override fun afterTextChanged(s: Editable?) {}
        })
        parent.addView(box); update(); return input
    }
    fun button(title: String, primary: Boolean = false, clicked: () -> Unit) = Button(context).apply {
        text = title; textSize = 15f; isAllCaps = false; setTextColor(if (primary) Color.WHITE else accent)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = RippleDrawable(ColorStateList.valueOf(0x18333333), shape(if (primary) ink else active, 24), null)
        stateListAnimator = null; minimumHeight = dp(50); minHeight = dp(50)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        setOnClickListener { clicked() }
    }
    fun caption(parent: LinearLayout, text: String): TextView = text(text, 13f, muted).also {
        parent.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }
    fun disclosure(parent: LinearLayout, title: String, subtitle: String, icon: String = "settings", expanded: Boolean = false, onExpand: (() -> Unit)? = null, onCollapse: (() -> Unit)? = null): LinearLayout {
        val card = card(parent)
        val header = row().apply { minimumHeight = dp(52); isFocusable = true }
        header.addView(Icon(context, icon, muted), LinearLayout.LayoutParams(dp(22), dp(22)))
        val titles = column().apply { setPadding(dp(14), 0, dp(8), 0) }
        titles.addView(text(title, 16f, ink, true)); space(titles, 5); titles.addView(text(subtitle, 12f, muted))
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        val arrow = Icon(context, "chevron", muted).apply { rotation = if (expanded) 90f else 0f }
        header.addView(arrow, LinearLayout.LayoutParams(dp(20), dp(20)))
        card.addView(header)
        val body = column().apply { visibility = if (expanded) View.VISIBLE else View.GONE }
        space(body, 14); card.addView(body)
        header.contentDescription = "$title，${if (expanded) "已展开" else "已折叠"}"
        header.background = RippleDrawable(ColorStateList.valueOf(0x10333333), shape(), null)
        header.setOnClickListener {
            val opening = body.visibility != View.VISIBLE
            if (ValueAnimator.areAnimatorsEnabled()) {
                card.layoutTransition = LayoutTransition().apply { setDuration(200) }
                arrow.animate().rotation(if (opening) 90f else 0f).setDuration(200).start()
            } else arrow.rotation = if (opening) 90f else 0f
            body.visibility = if (opening) View.VISIBLE else View.GONE
            if (opening) onExpand?.invoke() else onCollapse?.invoke()
            header.contentDescription = "$title，${if (opening) "已展开" else "已折叠"}"
        }
        return body
    }
}

private class FloatingEditText(context: Context) : EditText(context) {
    var labelStateChanged: (() -> Unit)? = null
    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect); labelStateChanged?.invoke()
    }
}

internal class Icon @JvmOverloads constructor(context: Context, private val kind: String = "mesh", color: Int = MobileUi.ink) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val stroke = Path()
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save(); canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        canvas.scale((width - paddingLeft - paddingRight) / 24f, (height - paddingTop - paddingBottom) / 24f)
        fun path(vararg points: Float) { stroke.reset(); stroke.moveTo(points[0], points[1]); for (i in 2 until points.size step 2) stroke.lineTo(points[i], points[i + 1]); canvas.drawPath(stroke, paint) }
        when (kind) {
            "home" -> { path(3f, 12f, 12f, 3f, 21f, 11f); path(5f, 10f, 5f, 21f, 10f, 21f, 10f, 15f, 14f, 15f, 14f, 21f, 19f, 21f, 19f, 10f) }
            "history" -> { canvas.drawCircle(12f, 12f, 8.5f, paint); path(12f, 7f, 12f, 12f, 16f, 14f) }
            "chevron" -> path(9f, 5f, 16f, 12f, 9f, 19f)
            "copy" -> { canvas.drawRoundRect(8f, 8f, 20f, 21f, 2f, 2f, paint); path(15f, 4f, 4f, 4f, 4f, 16f) }
            "wifi" -> { canvas.drawArc(2f, 5f, 22f, 23f, 225f, 90f, false, paint); canvas.drawArc(6f, 10f, 18f, 22f, 225f, 90f, false, paint); canvas.drawCircle(12f, 19f, .9f, paint) }
            "mesh" -> { canvas.drawRoundRect(2f, 3f, 14f, 16f, 3f, 3f, paint); canvas.drawRoundRect(10f, 9f, 22f, 22f, 3f, 3f, paint) }
            "shield" -> { path(12f, 2f, 21f, 6f, 19f, 16f, 12f, 22f, 5f, 16f, 3f, 6f, 12f, 2f); path(8f, 12f, 12f, 15f, 16f, 9f) }
            else -> { canvas.drawCircle(12f, 12f, 7f, paint); canvas.drawCircle(12f, 12f, 2.5f, paint); for (a in 0..7) { canvas.save(); canvas.rotate(a * 45f, 12f, 12f); canvas.drawLine(12f, 2f, 12f, 5f, paint); canvas.restore() } }
        }
        canvas.restore()
    }
}

/** Fixed navigation with system-bar and keyboard safe areas on Android 12–16+. */
abstract class MobileActivity : Activity() {
    internal val ui by lazy { MobileUi(this) }
    override fun onResume() { super.onResume(); BackgroundRecovery.applyRecents(this) }
    internal fun showPage(tab: String, content: LinearLayout) {
        window.setDecorFitsSystemWindows(false)
        val root = ui.column().apply { setBackgroundColor(MobileUi.background) }
        val scroll = ScrollView(this).apply {
            isFillViewport = true; clipToPadding = false; isVerticalScrollBarEnabled = false
            content.setPadding(ui.dp(22), ui.dp(24), ui.dp(22), ui.dp(24))
            addView(content)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = ui.row().apply { setBackgroundColor(Color.WHITE); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10)); elevation = 0f }
        listOf(Triple("home", "首页", MainActivity::class.java), Triple("history", "历史", HistoryActivity::class.java), Triple("settings", "设置", SettingsActivity::class.java)).forEach { (key, title, target) ->
            val active = key == tab
            val item = ui.column().apply {
                gravity = Gravity.CENTER; isFocusable = true; minimumHeight = ui.dp(58)
                contentDescription = title; isSelected = active
                background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x18333333), ui.shape(if (active) MobileUi.active else Color.WHITE, 18), null)
            }
            item.addView(Icon(this, key, if (active) MobileUi.accent else MobileUi.muted), LinearLayout.LayoutParams(ui.dp(23), ui.dp(23)))
            ui.space(item, 5); item.addView(ui.text(title, 12f, if (active) MobileUi.accent else MobileUi.muted, active).apply { gravity = Gravity.CENTER })
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(5); marginEnd = ui.dp(5) })
            item.setOnClickListener {
                if (javaClass == target) { scroll.smoothScrollTo(0, 0); return@setOnClickListener }
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
                startActivity(Intent(this, target).addFlags(if (key == "home") Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP else Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                if (this !is MainActivity) finish()
                if (ValueAnimator.areAnimatorsEnabled()) @Suppress("DEPRECATION") overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            }
        }
        root.addView(nav)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            root.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            nav.visibility = if (keyboard.bottom > bars.bottom) View.GONE else View.VISIBLE
            insets
        }
        setContentView(root); root.requestApplyInsets()
        root.post {
            val lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(lightBars, lightBars)
        }
        if (ValueAnimator.areAnimatorsEnabled()) {
            content.alpha = 0f
            content.animate().alpha(1f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
        }
    }
}
