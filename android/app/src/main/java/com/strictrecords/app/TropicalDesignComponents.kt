@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * Reusable Android View component library implementing the EverydayIsUseful tropical design
 * language across both Light Mode (Summer Day) and Dark Mode (Tropical Monsoon).
 */
object TropicalDesignComponents {

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    // ── 1. Theme-Aware Scenic Background Container ───────────────────────

    /**
     * Renders an oil-painted tropical scene with screen-specific focal framing and a restrained
     * atmospheric scrim so text and cards always maintain high contrast without losing artistry.
     */
    class TropicalBackdropView(
        context: Context,
        initialScene: EverydayTropicalTheme.TropicalScene = EverydayTropicalTheme.TropicalScene.HOME_DASHBOARD
    ) : FrameLayout(context) {

        companion object {
            // Retain up to 4 decoded opaque backdrop bitmaps (RGB_565 ~ 2MB each) across tab switches
            // so switching scenes never blocks the UI thread with synchronous JPEG decode while
            // keeping memory bounded on 1-2 GB constrained devices.
            private val backdropBitmapCache = object : android.util.LruCache<Int, android.graphics.Bitmap>(4) {}
            private val inFlightDecodeCallbacks =
                java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.CopyOnWriteArrayList<(android.graphics.Bitmap?) -> Unit>>()

            init {
                runCatching {
                    ResourceAwareTaskCoordinator.registerMemoryTrimListener("tropical_backdrop") { level ->
                        when (level) {
                            ResourceAwareTaskCoordinator.MemoryPressureLevel.MODERATE -> trimCache(2)
                            ResourceAwareTaskCoordinator.MemoryPressureLevel.LOW,
                            ResourceAwareTaskCoordinator.MemoryPressureLevel.CRITICAL -> clearCache()
                            ResourceAwareTaskCoordinator.MemoryPressureLevel.NORMAL -> Unit
                        }
                    }
                }
            }

            fun trimCache(maxEntries: Int = 2) {
                runCatching {
                    backdropBitmapCache.trimToSize(maxEntries.coerceAtLeast(0))
                }
            }

            fun clearCache() {
                runCatching {
                    backdropBitmapCache.evictAll()
                }
            }

            fun prewarmDefaultSceneAsync(context: Context) {
                val appCtx = context.applicationContext ?: context
                runCatching {
                    ResourceAwareTaskCoordinator.initialize(appCtx)
                    val light = EverydayTropicalTheme.isLight(appCtx)
                    val spec = EverydayTropicalTheme.backdropFor(
                        EverydayTropicalTheme.TropicalScene.HOME_DASHBOARD,
                        light
                    )
                    loadBackdropBitmapAsync(appCtx, spec.drawableResId) { _ -> }
                }
            }

            private fun getCachedBackdropBitmap(resId: Int): android.graphics.Bitmap? {
                val bmp = backdropBitmapCache.get(resId)
                return if (bmp != null && !bmp.isRecycled) bmp else null
            }

            private fun loadBackdropBitmapAsync(
                context: Context,
                resId: Int,
                targetWidthPx: Int = 0,
                targetHeightPx: Int = 0,
                onDecoded: (android.graphics.Bitmap?) -> Unit
            ) {
                getCachedBackdropBitmap(resId)?.let { cached ->
                    onDecoded(cached)
                    return
                }
                var isFirst = false
                val callbacks = inFlightDecodeCallbacks.compute(resId) { _, existing ->
                    if (existing == null) {
                        isFirst = true
                        java.util.concurrent.CopyOnWriteArrayList<(android.graphics.Bitmap?) -> Unit>().apply {
                            add(onDecoded)
                        }
                    } else {
                        existing.add(onDecoded)
                        existing
                    }
                }!!
                if (!isFirst && callbacks.size > 1) return

                val appCtx = context.applicationContext ?: context
                ResourceAwareTaskCoordinator.executeDbOrUi(
                    taskKey = "backdrop_decode_$resId",
                    priority = ResourceAwareTaskCoordinator.TaskPriority.P1_INTERACTIVE
                ) {
                    val bmp = decodeSampledBackdropBitmapBlocking(appCtx, resId, targetWidthPx, targetHeightPx)
                    val waiters = inFlightDecodeCallbacks.remove(resId)?.toList().orEmpty()
                    for (cb in waiters) {
                        runCatching { cb(bmp) }
                    }
                }
            }

            private fun decodeSampledBackdropBitmapBlocking(
                context: Context,
                resId: Int,
                targetWidthPx: Int = 0,
                targetHeightPx: Int = 0
            ): android.graphics.Bitmap? {
                getCachedBackdropBitmap(resId)?.let { return it }
                return runCatching {
                    val res = context.resources
                    val dm = res.displayMetrics
                    val reqW = (if (targetWidthPx > 0) targetWidthPx else dm.widthPixels).coerceIn(360, 1440)
                    val reqH = (if (targetHeightPx > 0) targetHeightPx else dm.heightPixels).coerceIn(640, 2560)

                    val bounds = android.graphics.BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    android.graphics.BitmapFactory.decodeResource(res, resId, bounds)

                    val sample = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                        ImageDecodeOptimizer.calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH)
                    } else {
                        1
                    }
                    val opts = android.graphics.BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    }
                    android.graphics.BitmapFactory.decodeResource(res, resId, opts)?.also { bmp ->
                        backdropBitmapCache.put(resId, bmp)
                    }
                }.getOrNull()
            }
        }

        private val imageView: ImageView
        val livingScenicOverlay: LivingScenicOverlayView
        private val scrimView: View
        private var currentScene: EverydayTropicalTheme.TropicalScene = initialScene
        private var currentLight: Boolean = EverydayTropicalTheme.isLight(context)
        private var currentSpec: EverydayTropicalTheme.SceneBackdropSpec =
            EverydayTropicalTheme.backdropFor(initialScene, currentLight)
        private var loadedResId: Int = 0

        init {
            setBackgroundColor(Color.parseColor(EverydayTropicalTheme.palette(context).bg))
            imageView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.MATRIX
                contentDescription = null
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            livingScenicOverlay = LivingScenicOverlayView(context).apply {
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            scrimView = View(context).apply {
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            addView(imageView)
            addView(livingScenicOverlay)
            addView(scrimView)
            applyScene(initialScene, force = true)
        }

        fun onHostResume() {
            livingScenicOverlay.onHostResume()
        }

        fun onHostPause() {
            livingScenicOverlay.onHostPause()
        }

        fun applyScene(scene: EverydayTropicalTheme.TropicalScene, force: Boolean = false) {
            val light = EverydayTropicalTheme.isLight(context)
            val spec = EverydayTropicalTheme.backdropFor(scene, light)
            if (!force && scene == currentScene && light == currentLight &&
                loadedResId == spec.drawableResId && imageView.alpha == spec.imageAlpha
            ) {
                return
            }
            currentScene = scene
            currentLight = light
            currentSpec = spec
            setBackgroundColor(Color.parseColor(EverydayTropicalTheme.palette(context).bg))

            imageView.alpha = spec.imageAlpha
            livingScenicOverlay.setSceneMode(scene, light)
            scrimView.background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                spec.scrimColors
            )

            val targetResId = spec.drawableResId
            if (loadedResId != targetResId || imageView.drawable == null) {
                loadedResId = targetResId
                this.tag = targetResId
                imageView.tag = targetResId
                val cached = getCachedBackdropBitmap(targetResId)
                if (cached != null) {
                    imageView.setImageBitmap(cached)
                    updateCropMatrix()
                    imageView.post { updateCropMatrix() }
                } else {
                    imageView.setImageDrawable(null)
                    loadBackdropBitmapAsync(
                        context = context,
                        resId = targetResId,
                        targetWidthPx = width,
                        targetHeightPx = height
                    ) { decoded ->
                        if (decoded == null || decoded.isRecycled) return@loadBackdropBitmapAsync
                        post {
                            if (isAttachedToWindow &&
                                loadedResId == targetResId &&
                                this@TropicalBackdropView.tag == targetResId &&
                                imageView.tag == targetResId &&
                                !decoded.isRecycled
                            ) {
                                imageView.setImageBitmap(decoded)
                                updateCropMatrix()
                            }
                        }
                    }
                }
            } else {
                updateCropMatrix()
                imageView.post { updateCropMatrix() }
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateCropMatrix()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (changed) {
                updateCropMatrix()
            }
        }

        private fun updateCropMatrix() {
            val d = imageView.drawable ?: return
            val vw = width.toFloat()
            val vh = height.toFloat()
            val dw = d.intrinsicWidth.toFloat()
            val dh = d.intrinsicHeight.toFloat()
            if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) {
                imageView.scaleType = ImageView.ScaleType.CENTER_CROP
                return
            }

            imageView.scaleType = ImageView.ScaleType.MATRIX
            val baseScale = maxOf(vw / dw, vh / dh)
            val scale = baseScale * currentSpec.zoom.coerceAtLeast(1.0f)
            val scaledW = dw * scale
            val scaledH = dh * scale
            val dx = -(scaledW - vw) * currentSpec.cropBiasX.coerceIn(0f, 1f)
            val dy = -(scaledH - vh) * currentSpec.cropBiasY.coerceIn(0f, 1f)

            val m = Matrix()
            m.setScale(scale, scale)
            m.postTranslate(dx, dy)
            imageView.imageMatrix = m
            imageView.invalidate()
        }
    }

    // ── 2. Standard Cards & Surfaces ─────────────────────────────────────

    fun cardDrawable(
        context: Context,
        fillHex: String? = null,
        strokeHex: String? = null,
        cornerDp: Float = 16f,
        strokeWidthDp: Float = 1f
    ): GradientDrawable {
        val p = EverydayTropicalTheme.palette(context)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, cornerDp).toFloat()
            setColor(Color.parseColor(fillHex ?: p.surface))
            if (strokeWidthDp > 0f) {
                setStroke(dp(context, strokeWidthDp), Color.parseColor(strokeHex ?: p.border))
            }
        }
    }

    fun standardCard(
        context: Context,
        paddingDp: Float = EverydayTropicalTheme.Spacing.CARD_PADDING_DP,
        cornerDp: Float = EverydayTropicalTheme.Spacing.CORNER_CARD_DP,
        accentGoldBorder: Boolean = false,
        bottomMarginDp: Float = EverydayTropicalTheme.Spacing.INNER_GAP_DP
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, paddingDp), dp(context, paddingDp), dp(context, paddingDp), dp(context, paddingDp))
            background = cardDrawable(
                context = context,
                fillHex = p.surface,
                strokeHex = if (accentGoldBorder) p.borderFocus else p.border,
                cornerDp = cornerDp
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, bottomMarginDp)
            }
        }
    }

    // ── 3. Section Header ────────────────────────────────────────────────

    fun sectionHeader(
        context: Context,
        title: String,
        subtitle: String? = null,
        actionLabel: String? = null,
        useGoldAccent: Boolean = false,
        onAction: (() -> Unit)? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(context, 16f)
                bottomMargin = dp(context, 10f)
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 99f).toFloat()
                    setColor(Color.parseColor(if (useGoldAccent) p.accentGold else p.green))
                }
                layoutParams = LinearLayout.LayoutParams(dp(context, 3.5f), dp(context, 20f)).apply {
                    rightMargin = dp(context, 10f)
                }
            })
            topRow.addView(TextView(context).apply {
                text = title
                textSize = EverydayTropicalTheme.Typography.SECTION_HEADING_SP
                typeface = EverydayTropicalTheme.serifBold(context)
                tag = "editorial_serif"
                setTextColor(Color.parseColor(p.textPrimary))
                includeFontPadding = false
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (actionLabel != null && onAction != null) {
                topRow.addView(TextView(context).apply {
                    text = actionLabel
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansBold(context)
                    setTextColor(Color.parseColor(p.accentGoldText))
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(context, EverydayTropicalTheme.Spacing.MIN_TOUCH_TARGET_DP)
                    setPadding(dp(context, 10f), dp(context, 8f), dp(context, 4f), dp(context, 8f))
                    contentDescription = actionLabel
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onAction() }
                })
            }
            addView(topRow)

            if (!subtitle.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textSecondary))
                    setLineSpacing(dp(context, 2f).toFloat(), 1f)
                    setPadding(dp(context, 13f), dp(context, 4f), 0, 0)
                })
            }
        }
    }

    // ── 4. Compact Status Badge & Status Indicator ──────────────────────

    enum class BadgeTone { SUCCESS, GOLD, WARNING, ERROR, NEUTRAL }

    fun statusIndicator(
        context: Context,
        label: String,
        tone: BadgeTone = BadgeTone.NEUTRAL
    ): TextView {
        val p = EverydayTropicalTheme.palette(context)
        val (fg, bg, prefix) = when (tone) {
            BadgeTone.SUCCESS -> Triple(p.green, p.greenSoft, "✓")
            BadgeTone.GOLD -> Triple(p.accentGoldText, p.accentGoldSoft, "★")
            BadgeTone.WARNING -> Triple(p.amber, p.amberSoft, "▲")
            BadgeTone.ERROR -> Triple(p.error, p.errorSoft, "✕")
            BadgeTone.NEUTRAL -> Triple(p.textSecondary, p.elevated, "●")
        }
        val clean = label.trim()
        val hasLeadingSymbol = clean.startsWith("✓") || clean.startsWith("★") ||
            clean.startsWith("▲") || clean.startsWith("✕") || clean.startsWith("●") ||
            clean.startsWith("○") || clean.startsWith("◐")
        val finalLabel = if (hasLeadingSymbol || clean.isEmpty()) clean else "$prefix $clean"
        return TextView(context).apply {
            text = finalLabel
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(fg))
            gravity = Gravity.CENTER
            includeFontPadding = false
            contentDescription = clean
            setPadding(dp(context, 10f), dp(context, 5f), dp(context, 10f), dp(context, 5f))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 99f).toFloat()
                setColor(Color.parseColor(bg))
                setStroke(dp(context, 1f), Color.parseColor(fg))
            }
        }
    }

    fun statusBadge(
        context: Context,
        label: String,
        tone: BadgeTone = BadgeTone.NEUTRAL
    ): TextView = statusIndicator(context, label, tone)

    // ── 5. Primary & Secondary Buttons (>= 48dp accessible height) ───────

    fun primaryButton(
        context: Context,
        label: String,
        useGold: Boolean = false,
        enabled: Boolean = true,
        onClick: () -> Unit
    ): TextView {
        val p = EverydayTropicalTheme.palette(context)
        val fill = if (useGold) p.accentGold else p.surfaceForest
        val textCol = if (useGold) p.onAccent else p.onForest
        val normalBg = GradientDrawable().apply {
            cornerRadius = dp(context, 99f).toFloat()
            setColor(Color.parseColor(fill))
            setStroke(dp(context, 1f), Color.parseColor(if (useGold) p.borderFocus else p.green))
        }
        val pressedBg = GradientDrawable().apply {
            cornerRadius = dp(context, 99f).toFloat()
            setColor(Color.parseColor(if (useGold) p.amber else p.green))
            setStroke(dp(context, 1f), Color.parseColor(p.borderFocus))
        }
        val disabledBg = GradientDrawable().apply {
            cornerRadius = dp(context, 99f).toFloat()
            setColor(Color.parseColor(p.elevated))
            setStroke(dp(context, 1f), Color.parseColor(p.border))
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), disabledBg)
            addState(intArrayOf(android.R.attr.state_pressed), pressedBg)
            addState(intArrayOf(), normalBg)
        }
        return TextView(context).apply {
            text = label
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(if (enabled) textCol else p.textDim))
            gravity = Gravity.CENTER
            includeFontPadding = false
            letterSpacing = 0.02f
            minimumHeight = dp(context, EverydayTropicalTheme.Spacing.MIN_TOUCH_TARGET_DP)
            setPadding(dp(context, 18f), dp(context, 12f), dp(context, 18f), dp(context, 12f))
            background = states
            contentDescription = label
            isEnabled = enabled
            isClickable = enabled
            isFocusable = enabled
            if (enabled) setOnClickListener { onClick() }
        }
    }

    fun secondaryButton(
        context: Context,
        label: String,
        accentGold: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val p = EverydayTropicalTheme.palette(context)
        val stroke = if (accentGold) p.accentGoldText else p.borderInput
        val fg = if (accentGold) p.accentGoldText else p.textPrimary
        val normalBg = GradientDrawable().apply {
            cornerRadius = dp(context, 99f).toFloat()
            setColor(Color.parseColor(p.surfaceSolid))
            setStroke(dp(context, 1f), Color.parseColor(stroke))
        }
        val pressedBg = GradientDrawable().apply {
            cornerRadius = dp(context, 99f).toFloat()
            setColor(Color.parseColor(p.elevated))
            setStroke(dp(context, 1f), Color.parseColor(p.accentGold))
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedBg)
            addState(intArrayOf(), normalBg)
        }
        return TextView(context).apply {
            text = label
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(fg))
            gravity = Gravity.CENTER
            includeFontPadding = false
            minimumHeight = dp(context, EverydayTropicalTheme.Spacing.MIN_TOUCH_TARGET_DP)
            setPadding(dp(context, 16f), dp(context, 12f), dp(context, 16f), dp(context, 12f))
            background = states
            contentDescription = label
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun destructiveButton(
        context: Context,
        label: String,
        enabled: Boolean = true,
        onClick: () -> Unit
    ): TextView = TropicalFeedbackAndSheetComponents.destructiveButton(context, label, enabled, onClick)

    // ── 6. Summary Metric Tile & Progress Bar ────────────────────────────

    fun summaryMetricTile(
        context: Context,
        label: String,
        value: String,
        accentHex: String? = null,
        subtitle: String? = null
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 14f), dp(context, 12f), dp(context, 14f), dp(context, 12f))
            background = cardDrawable(context, fillHex = p.surfaceAlt, strokeHex = p.border, cornerDp = 14f)
            addView(TextView(context).apply {
                text = label
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textSecondary))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(context).apply {
                text = value
                textSize = EverydayTropicalTheme.Typography.KEY_NUMBER_SP
                typeface = EverydayTropicalTheme.monoBold(context)
                tag = "telemetry_type"
                setTextColor(Color.parseColor(accentHex ?: p.textPrimary))
                setPadding(0, dp(context, 4f), 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = EverydayTropicalTheme.Typography.METADATA_SP
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    setTextColor(Color.parseColor(p.textDim))
                    setPadding(0, dp(context, 3f), 0, 0)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }
    }

    fun tropicalProgressBar(
        context: Context,
        progressFraction: Float,
        useGoldFill: Boolean = false
    ): FrameLayout {
        val p = EverydayTropicalTheme.palette(context)
        val clamped = progressFraction.coerceIn(0f, 1f)
        val track = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 99f).toFloat()
                setColor(Color.parseColor(p.floating))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 7f)
            )
        }
        val fillRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        if (clamped > 0f) {
            fillRow.addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 99f).toFloat()
                    setColor(Color.parseColor(if (useGoldFill) p.accentGold else p.green))
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, clamped)
            })
        }
        if (clamped < 1f) {
            fillRow.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - clamped)
            })
        }
        track.addView(fillRow)
        return track
    }

    // ── 7. Empty, Loading, and Error States ──────────────────────────────

    fun emptyState(context: Context, title: String, message: String): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return standardCard(context, paddingDp = 18f, cornerDp = 16f).apply {
            gravity = Gravity.CENTER
            addView(TextView(context).apply {
                text = title
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.serifBold(context)
                tag = "editorial_serif"
                setTextColor(Color.parseColor(p.textPrimary))
                gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = message
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                gravity = Gravity.CENTER
                setPadding(0, dp(context, 6f), 0, 0)
            })
        }
    }

    fun loadingState(context: Context, message: String = "Loading..."): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return standardCard(context, paddingDp = 18f, cornerDp = 16f).apply {
            gravity = Gravity.CENTER
            addView(ProgressBar(context).apply {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.parseColor(p.green))
                layoutParams = LinearLayout.LayoutParams(dp(context, 28f), dp(context, 28f))
            })
            addView(TextView(context).apply {
                text = message
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(context, 8f), 0, 0)
            })
        }
    }

    fun errorState(context: Context, title: String, message: String, onRetry: (() -> Unit)? = null): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18f), dp(context, 16f), dp(context, 18f), dp(context, 16f))
            background = cardDrawable(context, fillHex = p.errorSoft, strokeHex = p.error, cornerDp = 16f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }

            addView(TextView(context).apply {
                text = "✕ $title"
                textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(p.error))
            })
            addView(TextView(context).apply {
                text = message
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(p.textPrimary))
                setLineSpacing(dp(context, 2f).toFloat(), 1f)
                setPadding(0, dp(context, 6f), 0, 0)
            })
            if (onRetry != null) {
                addView(secondaryButton(context, "Retry", accentGold = false, onClick = onRetry).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(context, 12f) }
                })
            }
        }
    }

    // ── 8. Extended Reusable System Components (Part 2) ──────────────────

    fun appHeader(
        context: Context,
        title: String,
        subtitle: String? = null,
        badgeLabel: String? = null,
        badgeTone: BadgeTone = BadgeTone.NEUTRAL,
        onBack: (() -> Unit)? = null,
        trailingActionLabel: String? = null,
        onTrailingAction: (() -> Unit)? = null
    ): LinearLayout = TropicalFeedbackAndSheetComponents.appHeader(
        context, title, subtitle, badgeLabel, badgeTone, onBack, trailingActionLabel, onTrailingAction
    )

    fun pageTitle(
        context: Context,
        title: String,
        subtitle: String? = null
    ): LinearLayout = TropicalFeedbackAndSheetComponents.pageTitle(context, title, subtitle)

    fun permissionRow(
        context: Context,
        title: String,
        statusLabel: String,
        tone: BadgeTone,
        explanation: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout = TropicalFeedbackAndSheetComponents.permissionRow(
        context, title, statusLabel, tone, explanation, actionLabel, onAction
    )

    fun deviceStatusCard(
        context: Context,
        deviceName: String,
        platformLabel: String,
        statusLabel: String,
        tone: BadgeTone,
        details: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout = TropicalFeedbackAndSheetComponents.deviceStatusCard(
        context, deviceName, platformLabel, statusLabel, tone, details, actionLabel, onAction
    )

    fun diagnosticRow(
        context: Context,
        categoryName: String,
        statusLabel: String,
        tone: BadgeTone,
        explanation: String,
        lastCheckedLabel: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        technicalDetails: String? = null
    ): LinearLayout = TropicalFeedbackAndSheetComponents.diagnosticRow(
        context, categoryName, statusLabel, tone, explanation, lastCheckedLabel, actionLabel, onAction, technicalDetails
    )

    fun progressIndicator(
        context: Context,
        label: String,
        valueText: String,
        progressFraction: Float,
        useGoldFill: Boolean = false
    ): LinearLayout = TropicalFeedbackAndSheetComponents.progressIndicator(
        context, label, valueText, progressFraction, useGoldFill
    )

    fun timelineEntry(
        context: Context,
        timeLabel: String,
        title: String,
        description: String,
        statusLabel: String,
        tone: BadgeTone,
        isHighlighted: Boolean = false,
        onClick: (() -> Unit)? = null
    ): LinearLayout = TropicalFeedbackAndSheetComponents.timelineEntry(
        context, timeLabel, title, description, statusLabel, tone, isHighlighted, onClick
    )

    fun expandableDetails(
        context: Context,
        title: String,
        body: View,
        initiallyExpanded: Boolean = false
    ): LinearLayout = TropicalFeedbackAndSheetComponents.expandableDetails(
        context, title, body, initiallyExpanded
    )

    fun connectionStatusIndicator(
        context: Context,
        label: String,
        tone: BadgeTone
    ): TextView = TropicalFeedbackAndSheetComponents.connectionStatusIndicator(context, label, tone)

    fun offlineState(
        context: Context,
        title: String = "Offline",
        message: String = "No active network connection. Cached data stays preserved until reconnection.",
        onRetry: (() -> Unit)? = null
    ): LinearLayout = TropicalFeedbackAndSheetComponents.offlineState(context, title, message, onRetry)

    fun permissionDeniedState(
        context: Context,
        permissionTitle: String,
        explanation: String,
        actionLabel: String = "Open Settings",
        onGrant: () -> Unit
    ): LinearLayout = TropicalFeedbackAndSheetComponents.permissionDeniedState(
        context, permissionTitle, explanation, actionLabel, onGrant
    )

    fun bottomSheet(
        context: Context,
        title: String,
        subtitle: String? = null,
        bodyContent: View,
        footerContent: View? = null,
        onDismiss: (() -> Unit)? = null
    ) = TropicalFeedbackAndSheetComponents.bottomSheet(
        context, title, subtitle, bodyContent, footerContent, onDismiss
    )

    // ── 9. Theme Switcher Card (Summer Day <-> Tropical Monsoon) ─────────

    fun themeSwitcherCard(
        context: Context,
        onSelectMode: (EverydayTropicalTheme.ThemeMode) -> Unit
    ): LinearLayout {
        val p = EverydayTropicalTheme.palette(context)
        val isLight = p.isLight
        val card = standardCard(context, paddingDp = 16f, cornerDp = 18f, accentGoldBorder = true)

        card.addView(TextView(context).apply {
            text = "Coastal Atmosphere"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
        })
        card.addView(TextView(context).apply {
            text = "Switch smoothly between sunlit Summer Day and Tropical Monsoon without interrupting active sessions."
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
            setPadding(0, dp(context, 4f), 0, dp(context, 12f))
        })

        val toggleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        fun modeOption(
            title: String,
            subtitle: String,
            selected: Boolean,
            mode: EverydayTropicalTheme.ThemeMode
        ): LinearLayout {
            val fill = if (selected) p.surfaceForest else p.surfaceAlt
            val stroke = if (selected) p.accentGold else p.borderInput
            val titleCol = if (selected) p.onForest else p.textPrimary
            val subCol = if (selected) p.onForest else p.textSecondary
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(context, 56f)
                setPadding(dp(context, 12f), dp(context, 12f), dp(context, 12f), dp(context, 12f))
                background = cardDrawable(context, fillHex = fill, strokeHex = stroke, cornerDp = 14f, strokeWidthDp = if (selected) 1.5f else 1f)
                contentDescription = "$title, $subtitle"
                isClickable = true
                isFocusable = true
                setOnClickListener { onSelectMode(mode) }
                addView(TextView(context).apply {
                    text = title
                    textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                    typeface = EverydayTropicalTheme.sansBold(context)
                    tag = "tropical_preserve_color"
                    setTextColor(Color.parseColor(titleCol))
                    gravity = Gravity.CENTER
                })
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = EverydayTropicalTheme.Typography.METADATA_SP
                    typeface = EverydayTropicalTheme.sansRegular(context)
                    tag = "tropical_preserve_color"
                    setTextColor(Color.parseColor(subCol))
                    gravity = Gravity.CENTER
                    setPadding(0, dp(context, 3f), 0, 0)
                })
            }
        }

        val dayBtn = modeOption(
            title = "☀ Summer Day",
            subtitle = "Warm Ivory & Coast",
            selected = isLight,
            mode = EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 6f)
            }
        }
        val monsoonBtn = modeOption(
            title = "🌧 Tropical Monsoon",
            subtitle = "Deep Forest & Gold",
            selected = !isLight,
            mode = EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(context, 6f)
            }
        }

        toggleRow.addView(dayBtn)
        toggleRow.addView(monsoonBtn)
        card.addView(toggleRow)
        return card
    }

    // ── 10. Theme-Aware Confirmation Dialog ──────────────────────────────

    fun confirmationDialog(
        context: Context,
        title: String,
        message: String,
        confirmLabel: String,
        cancelLabel: String = "Cancel",
        isDestructive: Boolean = false,
        onConfirm: () -> Unit
    ) {
        val p = EverydayTropicalTheme.palette(context)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20f), dp(context, 18f), dp(context, 20f), dp(context, 16f))
            background = cardDrawable(context, fillHex = p.modal, strokeHex = if (isDestructive) p.error else p.borderFocus, cornerDp = 20f)
        }
        body.addView(TextView(context).apply {
            text = title
            textSize = EverydayTropicalTheme.Typography.SECTION_HEADING_SP
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
        })
        body.addView(TextView(context).apply {
            text = message
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(context, 3f).toFloat(), 1f)
            setPadding(0, dp(context, 10f), 0, dp(context, 18f))
        })

        var dialog: AlertDialog? = null
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        btnRow.addView(secondaryButton(context, cancelLabel) { dialog?.dismiss() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(context, 10f) }
        })
        val confirmView = if (isDestructive) {
            destructiveButton(context, confirmLabel) {
                dialog?.dismiss()
                onConfirm()
            }
        } else {
            primaryButton(context, confirmLabel, useGold = true) {
                dialog?.dismiss()
                onConfirm()
            }
        }
        btnRow.addView(confirmView)
        body.addView(btnRow)

        val scroll = android.widget.ScrollView(context).apply { addView(body) }
        dialog = AlertDialog.Builder(context)
            .setView(scroll)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        EverydayTropicalTheme.styleThemeDialog(context, dialog)
    }

    fun showConfirmationDialog(
        context: Context,
        title: String,
        message: String,
        confirmLabel: String,
        cancelLabel: String = "Cancel",
        onConfirm: () -> Unit
    ) = confirmationDialog(context, title, message, confirmLabel, cancelLabel, isDestructive = false, onConfirm = onConfirm)
}
