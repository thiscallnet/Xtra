package com.github.andreyasadchy.xtra.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.view.doOnLayout
import com.github.andreyasadchy.xtra.R
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal object ColorPickerDialog {

    class Session(val dialog: AlertDialog, val saveState: (Bundle) -> Unit)

    fun show(
        context: Context,
        title: CharSequence,
        @ColorInt initialColor: Int,
        @ColorInt defaultColor: Int?,
        allowAlpha: Boolean,
        onColorSelected: (String) -> Boolean,
        onDefault: (() -> Boolean)? = null,
    ): AlertDialog = create(context, title, initialColor, defaultColor, allowAlpha, onColorSelected, onDefault, previewName = true)
        .dialog.also { it.show() }

    fun create(
        context: Context,
        title: CharSequence,
        @ColorInt initialColor: Int,
        @ColorInt defaultColor: Int?,
        allowAlpha: Boolean,
        onColorSelected: (String) -> Boolean,
        onDefault: (() -> Boolean)? = null,
        savedState: Bundle? = null,
        previewAlternateRows: Boolean = false,
        previewName: Boolean = false,
        previewMessage: Boolean = false,
    ): Session {
        val state = PickerState(initialColor, allowAlpha)
        savedState?.getFloatArray("pickerHsv")?.takeIf { it.size == 4 }?.let {
            state.hue = it[0]
            state.saturation = it[1]
            state.value = it[2]
            state.alpha = it[3]
        }
        val density = context.resources.displayMetrics.density
        val screen = context.resources.configuration
        val wide = screen.screenWidthDp >= 600 && screen.screenHeightDp < 520
        val content = LinearLayout(context).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(density, 24), dp(density, 10), dp(density, 24), 0)
        }
        val wheel = ColorWheelView(context, state)
        val controls = if (wide) {
            content.addView(wheel, LinearLayout.LayoutParams(dp(density, 182), dp(density, 182)).apply {
                marginEnd = dp(density, 12)
            })
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                content.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        } else content

        val surface = MaterialColors.getColor(content, com.google.android.material.R.attr.colorSurface)
        val onSurface = MaterialColors.getColor(content, com.google.android.material.R.attr.colorOnSurface)
        val chatPreview = if (previewAlternateRows) ChatAppearancePreviewView(context).apply {
            setPadding(0, 0, 0, 0)
        } else null
        val sample = when {
            chatPreview != null -> null
            previewName || previewMessage -> ChatSampleLine(context, reply = true)
            else -> TextView(context).apply { setText(R.string.settings_color_picker_sample) }
        }?.apply {
            setPadding(dp(density, 14), dp(density, 10), dp(density, 14), dp(density, 10))
        }
        val sampleBackground = GradientDrawable().apply { cornerRadius = 12 * density }
        sample?.background = sampleBackground
        controls.addView(chatPreview ?: sample, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            if (wide) bottomMargin = dp(density, 4)
        })
        if (!wide) {
            val wheelHeight = (screen.screenHeightDp / 4).coerceIn(156, 222)
            controls.addView(wheel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(density, wheelHeight)))
        }

        val sliders = LinearLayout(context).also { controls.addView(it) }
        fun addSlider(opacity: Boolean): ColorSliderView {
            val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            sliders.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val label = TextView(context).apply {
                textSize = 13f
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            column.addView(label)
            return ColorSliderView(context, state, opacity, label).also {
                column.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(density, 48)))
            }
        }
        val brightness = addSlider(opacity = false)
        val alpha = if (allowAlpha) addSlider(opacity = true) else null

        val hexRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val chip = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(density, 1), ColorUtils.setAlphaComponent(onSurface, 85))
        }
        val swatch = View(context).apply {
            background = chip
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        hexRow.addView(swatch, LinearLayout.LayoutParams(dp(density, 40), dp(density, 40)).apply {
            marginEnd = dp(density, 12)
        })
        val inputLayout = TextInputLayout(context).apply {
            hint = context.getString(R.string.settings_color_picker_hex)
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        }
        val hexInput = TextInputEditText(inputLayout.context).apply {
            textDirection = View.TEXT_DIRECTION_LTR
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setSelectAllOnFocus(true)
        }
        inputLayout.addView(hexInput)
        hexRow.addView(inputLayout, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(hexRow)
        // Keep the touch targets stationary when the contrast warning appears mid-drag.
        val contrastWarning = TextView(context).apply {
            text = context.getString(R.string.settings_color_picker_low_contrast)
            setTextColor(context.getColor(R.color.accent))
            textSize = 12f
            visibility = View.INVISIBLE
        }
        controls.addView(contrastWarning)

        var updatingHex = false
        fun refreshControls(updateHex: Boolean) {
            val color = state.color()
            val hex = formatColor(color, allowAlpha)
            chip.setColor(color)
            swatch.contentDescription = context.getString(R.string.settings_color_picker_preview_value, hex)
            val contrast = if (chatPreview != null) {
                chatPreview.previewStripeColor(color)
                chatPreview.stripeContrast()
            } else {
                val background = if (allowAlpha) ColorUtils.compositeColors(color, surface) else surface
                val foreground = if (allowAlpha) onSurface else color
                sampleBackground.setColor(background)
                if (previewName && sample is ChatSampleLine) {
                    sample.setTextColor(onSurface)
                    sample.showNameColor(foreground)
                } else {
                    sample?.setTextColor(foreground)
                }
                ColorUtils.calculateContrast(foreground, background)
            }
            contrastWarning.visibility = if (contrast < 4.5) View.VISIBLE else View.INVISIBLE
            wheel.contentDescription = context.getString(
                R.string.settings_color_picker_wheel_value,
                state.hue.roundToInt().mod(360),
                (state.saturation * 100).roundToInt(),
            )
            wheel.invalidate()
            brightness.refresh()
            alpha?.refresh()
            if (updateHex) {
                updatingHex = true
                hexInput.setText(hex)
                hexInput.setSelection(hexInput.length())
                updatingHex = false
            }
        }

        val onStateChanged = {
            inputLayout.error = null
            refreshControls(updateHex = true)
        }
        wheel.onColorChanged = onStateChanged
        brightness.onColorChanged = onStateChanged
        alpha?.onColorChanged = onStateChanged
        hexInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (updatingHex) return
                parsePickerColor(s?.toString(), allowAlpha)?.let {
                    state.setColor(it)
                    inputLayout.error = null
                    refreshControls(updateHex = false)
                }
            }
        })

        refreshControls(updateHex = true)
        chatPreview?.doOnAttach { refreshControls(updateHex = false) }
        savedState?.getString("pickerHex")?.let {
            updatingHex = true
            hexInput.setText(it)
            updatingHex = false
        }
        inputLayout.error = savedState?.getString("pickerError")
        val scroll = ScrollView(context).apply {
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            addView(content)
        }
        val verticalInset = dp(density, if (wide) 6 else 12)
        val builder = MaterialAlertDialogBuilder(context)
            .setBackgroundInsetTop(verticalInset)
            .setBackgroundInsetBottom(verticalInset)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_color_picker_apply, null)
        if (defaultColor != null) {
            builder.setNeutralButton(R.string.settings_color_picker_default, null)
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            if (wide) {
                // Material's default landscape width leaves too little room for an eight-digit hex value.
                dialog.window?.setLayout(dp(density, 600), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            dialog.findViewById<ViewGroup>(androidx.appcompat.R.id.buttonPanel)?.doOnLayout { panel ->
                val actions = (panel as ViewGroup).getChildAt(0)
                // Reserve the stacked actions before the scrollable picker consumes the remaining height.
                if (actions != null && actions.height > panel.height) {
                    panel.minimumHeight = actions.height
                    panel.requestLayout()
                }
            }
            savedState?.let { saved ->
                scroll.doOnLayout {
                    scroll.scrollTo(0, saved.getInt("pickerScroll"))
                    if (saved.getBoolean("pickerHexFocused")) {
                        hexInput.setSelectAllOnFocus(false)
                        hexInput.requestFocus()
                        hexInput.setSelectAllOnFocus(true)
                    }
                    val start = saved.getInt("pickerSelectionStart", hexInput.length()).coerceIn(0, hexInput.length())
                    val end = saved.getInt("pickerSelectionEnd", start).coerceIn(0, hexInput.length())
                    hexInput.setSelection(start, end)
                    if (saved.getBoolean("pickerImeVisible")) {
                        dialog.window?.let { window ->
                            WindowCompat.getInsetsController(window, hexInput).show(WindowInsetsCompat.Type.ime())
                        }
                    }
                }
            }
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val parsed = parsePickerColor(hexInput.text?.toString(), allowAlpha)
                if (parsed == null) {
                    inputLayout.error = context.getString(
                        if (allowAlpha) R.string.settings_color_picker_invalid_alpha else R.string.settings_color_picker_invalid,
                    )
                    hexInput.requestFocus()
                    return@setOnClickListener
                }
                if (onColorSelected(formatColor(parsed, allowAlpha))) dialog.dismiss()
            }
            if (defaultColor != null) {
                dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                    if (onDefault?.invoke() != true) {
                        state.setColor(defaultColor)
                        inputLayout.error = null
                        refreshControls(updateHex = true)
                    } else {
                        dialog.dismiss()
                    }
                }
            }
        }
        return Session(dialog) { outState ->
            outState.putFloatArray("pickerHsv", floatArrayOf(state.hue, state.saturation, state.value, state.alpha))
            outState.putString("pickerHex", hexInput.text?.toString())
            outState.putString("pickerError", inputLayout.error?.toString())
            outState.putInt("pickerSelectionStart", hexInput.selectionStart)
            outState.putInt("pickerSelectionEnd", hexInput.selectionEnd)
            outState.putInt("pickerScroll", scroll.scrollY)
            outState.putBoolean("pickerHexFocused", hexInput.hasFocus())
            outState.putBoolean("pickerImeVisible", ViewCompat.getRootWindowInsets(hexInput)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
        }
    }

    private fun dp(density: Float, value: Int): Int = (value * density).roundToInt()
}

private class PickerState(initialColor: Int, private val allowAlpha: Boolean) {
    var hue = 0f
    var saturation = 0f
    var value = 0f
    var alpha = 1f

    init {
        setColor(initialColor)
    }

    fun color(): Int = Color.HSVToColor((alpha * 255).roundToInt().coerceIn(0, 255), floatArrayOf(hue, saturation, value))

    fun setColor(color: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hue = hsv[0]
        saturation = hsv[1]
        value = hsv[2]
        alpha = if (allowAlpha) Color.alpha(color) / 255f else 1f
    }
}

private abstract class PickerControlView(
    context: Context,
    protected val state: PickerState,
) : View(context) {
    var onColorChanged: (() -> Unit)? = null
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isFocusable = true
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    protected val density = resources.displayMetrics.density
    protected val inset = 12f * density

    protected open fun hitTest(x: Float, y: Float) = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!hitTest(event.x, event.y)) return false
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> Unit
            MotionEvent.ACTION_UP -> parent.requestDisallowInterceptTouchEvent(false)
            MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                return true
            }
            else -> return true
        }
        updateFromTouch(event.x, event.y)
        onColorChanged?.invoke()
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    protected fun drawSelector(canvas: Canvas, x: Float, y: Float, color: Int) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(x, y, 9f * density, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f * density
        paint.color = 0x80000000.toInt()
        canvas.drawCircle(x, y, 9f * density, paint)
        paint.strokeWidth = 2.5f * density
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, 9f * density, paint)
        paint.style = Paint.Style.FILL
    }

    override fun performClick(): Boolean {
        super.performClick()
        announceAccessibilityState()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MINUS -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> 1
            else -> 0
        }
        if (direction != 0) {
            adjustForAccessibility(direction, event)
            onColorChanged?.invoke()
            invalidate()
            announceAccessibilityState()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val direction = when (action) {
            android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
            android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
            else -> 0
        }
        if (direction == 0) return super.performAccessibilityAction(action, arguments)
        adjustForAccessibility(direction)
        onColorChanged?.invoke()
        invalidate()
        announceAccessibilityState()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.isScrollable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        accessibilityRangeInfo()?.let { info.rangeInfo = it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            info.stateDescription = contentDescription
        }
    }

    protected abstract fun updateFromTouch(x: Float, y: Float)
    protected abstract fun adjustForAccessibility(direction: Int)
    protected open fun adjustForAccessibility(direction: Int, event: KeyEvent) = adjustForAccessibility(direction)
    protected open fun accessibilityRangeInfo(): AccessibilityNodeInfo.RangeInfo? = null

    private fun announceAccessibilityState() {
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED)
        announceForAccessibility(contentDescription)
    }
}

internal data class WheelSelection(val hue: Float, val saturation: Float) {
    companion object {
        fun fromTouch(dx: Float, dy: Float, radius: Float, previousHue: Float): WheelSelection {
            val distance = hypot(dx, dy)
            // Preserve hue at the neutral center so saturation can be raised again by keyboard.
            val hue = if (distance == 0f) previousHue else Math.toDegrees(atan2(dy, dx).toDouble()).toFloat().mod(360f)
            return WheelSelection(hue, (distance / radius).coerceIn(0f, 1f))
        }
    }
}

private class ColorWheelView(context: Context, state: PickerState) : PickerControlView(context, state) {
    private var radius = 1f
    private lateinit var hues: SweepGradient
    private lateinit var saturation: RadialGradient

    init {
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.settings_color_picker_more_saturation)) { _, _ ->
            adjustSaturation(1)
            onColorChanged?.invoke()
            true
        }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.settings_color_picker_less_saturation)) { _, _ ->
            adjustSaturation(-1)
            onColorChanged?.invoke()
            true
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        radius = (minOf(w, h) / 2f - inset).coerceAtLeast(1f)
        hues = SweepGradient(w / 2f, h / 2f, intArrayOf(
            Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED,
        ), null)
        saturation = RadialGradient(w / 2f, h / 2f, radius, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        paint.color = Color.WHITE
        paint.shader = hues
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = saturation
        canvas.drawCircle(cx, cy, radius, paint)
        val radians = Math.toRadians(state.hue.toDouble())
        val distance = state.saturation * radius
        drawSelector(canvas, cx + cos(radians).toFloat() * distance, cy + sin(radians).toFloat() * distance,
            state.color() or Color.BLACK)
    }

    override fun hitTest(x: Float, y: Float) = hypot(x - width / 2f, y - height / 2f) <= radius + inset

    override fun updateFromTouch(x: Float, y: Float) {
        val selection = WheelSelection.fromTouch(x - width / 2f, y - height / 2f, radius, state.hue)
        state.hue = selection.hue
        state.saturation = selection.saturation
    }

    private fun adjustSaturation(direction: Int) {
        state.saturation = (state.saturation + direction * 0.05f).coerceIn(0f, 1f)
    }

    override fun adjustForAccessibility(direction: Int) {
        state.hue = (state.hue + direction * 5f).mod(360f)
    }

    override fun adjustForAccessibility(direction: Int, event: KeyEvent) {
        // Leave up/down available for moving between the wheel, sliders and text field.
        if (event.isShiftPressed || event.keyCode == KeyEvent.KEYCODE_MINUS ||
            event.keyCode == KeyEvent.KEYCODE_PLUS || event.keyCode == KeyEvent.KEYCODE_EQUALS
        ) {
            adjustSaturation(direction)
        } else {
            adjustForAccessibility(direction)
        }
    }

    override fun accessibilityRangeInfo(): AccessibilityNodeInfo.RangeInfo =
        AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0f, 360f, state.hue)
}

private class ColorSliderView(
    context: Context,
    state: PickerState,
    private val opacity: Boolean,
    private val label: TextView,
) : PickerControlView(context, state) {
    private val track = RectF()
    private val clip = Path()
    private var progress: Float
        get() = if (opacity) state.alpha else state.value
        set(value) {
            if (opacity) state.alpha = value else state.value = value
        }

    fun refresh() {
        val description = if (opacity) R.string.settings_color_picker_alpha_value else R.string.settings_color_picker_brightness_value
        label.text = context.getString(description, (progress * 100).roundToInt())
        contentDescription = label.text
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val halfHeight = 8f * density
        track.set(inset, h / 2f - halfHeight, w - inset, h / 2f + halfHeight)
        clip.rewind()
        clip.addRoundRect(track, halfHeight, halfHeight, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.clipPath(clip)
        if (opacity) {
            val tile = track.height() / 2
            canvas.drawColor(Color.WHITE)
            paint.color = 0xFFBBBBBB.toInt()
            for (i in 0..(track.width() / tile).toInt()) {
                val x = track.left + i * tile
                val y = track.top + (i % 2) * tile
                canvas.drawRect(x, y, x + tile, y + tile, paint)
            }
        }
        val opaque = state.color() or Color.BLACK
        val start = if (opacity) ColorUtils.setAlphaComponent(opaque, 0) else Color.BLACK
        val end = if (opacity) opaque else Color.HSVToColor(floatArrayOf(state.hue, state.saturation, 1f))
        paint.shader = LinearGradient(track.left, 0f, track.right, 0f, start, end, Shader.TileMode.CLAMP)
        canvas.drawRect(track, paint)
        canvas.restore()
        drawSelector(canvas, track.left + progress * track.width(), track.centerY(), if (opacity) Color.TRANSPARENT else opaque)
    }

    override fun updateFromTouch(x: Float, y: Float) {
        progress = ((x - track.left) / track.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    override fun adjustForAccessibility(direction: Int) {
        progress = (progress + direction * 0.05f).coerceIn(0f, 1f)
    }

    override fun accessibilityRangeInfo(): AccessibilityNodeInfo.RangeInfo =
        AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0f, 1f, progress)
}

private val hexDigits = Regex("[0-9a-fA-F]+")

internal fun parsePickerColor(raw: String?, allowAlpha: Boolean): Int? {
    val value = raw?.trim()?.removePrefix("#") ?: return null
    val validLength = if (allowAlpha) value.length == 6 || value.length == 8 else value.length == 6
    if (!validLength || !value.matches(hexDigits)) return null
    return if (value.length == 8) {
        (value.toLong(16).toInt())
    } else {
        (value.toLong(16).toInt() or 0xFF000000.toInt())
    }
}

internal fun formatColor(@ColorInt color: Int, allowAlpha: Boolean): String = if (allowAlpha) {
    "#%08X".format(color)
} else {
    "#%06X".format(color and 0xFFFFFF)
}
