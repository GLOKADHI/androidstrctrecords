@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.TextView

/** Presentation only. No task, notification, preference, or scheduling decisions. */
internal object ReminderUiStyle {
    val text = Color.rgb(239, 244, 251)
    val secondary = Color.rgb(167, 184, 204)
    val blue = Color.rgb(113, 177, 239)
    val border = Color.rgb(45, 61, 80)
    fun dp(context: Context, value: Int) = (context.resources.displayMetrics.density * value + .5f).toInt()
    fun background(context: Context, top: String, bottom: String = top, radius: Int = 18, stroke: Boolean = true) =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor(top), Color.parseColor(bottom))).apply {
            cornerRadius = dp(context, radius).toFloat()
            if (stroke) setStroke(dp(context, 1), border)
        }
    fun label(context: Context, size: Float, color: Int = text, bold: Boolean = false) = TextView(context).apply {
        textSize = size; setTextColor(color)
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        includeFontPadding = false
        setLineSpacing(dp(context, 2).toFloat(), 1f)
    }
    fun buttonBackground(context: Context, primary: Boolean): Drawable {
        val states = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), background(context, "#202B39", radius = 15))
            addState(intArrayOf(), if (primary) background(context, "#2D6FB5", "#245D9D", 15, false)
                else background(context, "#1A2634", "#17212E", 15))
        }
        return RippleDrawable(ColorStateList.valueOf(Color.parseColor("#247EB7ED")), states,
            background(context, "#FFFFFF", radius = 15, stroke = false))
    }
    fun styleButton(button: Button, primary: Boolean) {
        val context = button.context
        button.apply {
            isAllCaps = false
            minWidth = 0; minimumWidth = 0
            minHeight = dp(context, 52); minimumHeight = dp(context, 52)
            setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(Color.rgb(122, 141, 161), ReminderUiStyle.text)))
            background = buttonBackground(context, primary)
            stateListAnimator = null
            elevation = if (primary) dp(context, 2).toFloat() else 0f
            compoundDrawablePadding = dp(context, 8)
            setHorizontallyScrolling(false)
            maxLines = 3
        }
    }
    fun icon(button: Button, kind: ReminderIconDrawable.Kind, end: Boolean = false) {
        val drawable = ReminderIconDrawable(button.context, kind, text)
        if (end) button.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, drawable, null)
        else button.setCompoundDrawablesRelativeWithIntrinsicBounds(drawable, null, null, null)
    }
    /** Each control owns its guard: muting immediately after Speak always works. */
    fun click(button: Button, action: () -> Unit) {
        var last = -1L
        button.setOnClickListener {
            val now = SystemClock.uptimeMillis()
            if (last >= 0L && now - last < 600L) return@setOnClickListener
            last = now
            action()
        }
    }
}

internal class ReminderActionButton(context: Context) : Button(context) {
    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        if (!isEnabled) return
        if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) {
            scaleX = 1f; scaleY = 1f; translationZ = 0f
        } else {
            animate().scaleX(if (pressed) .985f else 1f).scaleY(if (pressed) .985f else 1f)
                .translationZ(if (pressed) 1f else 0f).setDuration(if (pressed) 80L else 130L).start()
        }
    }
}

/** Small native line icons, drawn independently of the reference image. */
internal class ReminderIconDrawable(context: Context, private val kind: Kind, color: Int) : Drawable() {
    enum class Kind { CALENDAR, CLOCK, SPEAK, MUTE, INFO, ARROW, CLOSE }
    private val size = ReminderUiStyle.dp(context, 20)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    override fun draw(canvas: Canvas) {
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        when (kind) {
            Kind.CALENDAR -> {
                canvas.drawRoundRect(3f, 5f, 21f, 21f, 3f, 3f, paint)
                canvas.drawLine(3f, 10f, 21f, 10f, paint)
                canvas.drawLine(8f, 3f, 8f, 7f, paint); canvas.drawLine(16f, 3f, 16f, 7f, paint)
                canvas.drawPath(Path().apply { moveTo(8f, 15f); lineTo(11f, 18f); lineTo(16f, 13f) }, paint)
            }
            Kind.CLOCK -> {
                canvas.drawCircle(12f, 12f, 9f, paint)
                canvas.drawLine(12f, 6f, 12f, 12f, paint); canvas.drawLine(12f, 12f, 16f, 15f, paint)
            }
            Kind.SPEAK, Kind.MUTE -> {
                canvas.drawPath(Path().apply {
                    moveTo(3f, 9f); lineTo(7f, 9f); lineTo(12f, 5f); lineTo(12f, 19f)
                    lineTo(7f, 15f); lineTo(3f, 15f); close()
                }, paint)
                if (kind == Kind.SPEAK) {
                    canvas.drawArc(9f, 6f, 20f, 18f, -55f, 110f, false, paint)
                    canvas.drawArc(6f, 2f, 24f, 22f, -55f, 110f, false, paint)
                } else {
                    canvas.drawLine(17f, 9f, 22f, 15f, paint); canvas.drawLine(22f, 9f, 17f, 15f, paint)
                }
            }
            Kind.INFO -> {
                canvas.drawCircle(12f, 12f, 9f, paint)
                canvas.drawLine(12f, 11f, 12f, 17f, paint); canvas.drawPoint(12f, 7f, paint)
            }
            Kind.ARROW -> {
                canvas.drawLine(4f, 12f, 20f, 12f, paint)
                canvas.drawLine(14f, 6f, 20f, 12f, paint); canvas.drawLine(20f, 12f, 14f, 18f, paint)
            }
            Kind.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, paint); canvas.drawLine(18f, 6f, 6f, 18f, paint)
            }
        }
        canvas.restore()
    }
}
