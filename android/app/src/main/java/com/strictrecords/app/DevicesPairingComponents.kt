@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.util.EnumMap

/**
 * Reusable tropical vector icons, ZXing QR renderer (for real short-lived tokens only),
 * and theme-aware dialogs supporting the redesigned StrictRecords Devices screen.
 */
object DevicesPairingComponents {

    internal fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    internal fun dpF(context: Context, value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        )

    internal fun withAlpha(hex: String, alpha: Int): Int {
        val base = Color.parseColor(hex)
        return Color.argb(alpha.coerceIn(0, 255), Color.red(base), Color.green(base), Color.blue(base))
    }

    internal fun toneColors(
        pal: EverydayTropicalTheme.TropicalPalette,
        tone: DevicesPairingState.StatusTone
    ): Pair<String, String> = when (tone) {
        DevicesPairingState.StatusTone.SUCCESS -> pal.green to pal.greenSoft
        DevicesPairingState.StatusTone.GOLD -> pal.accentGoldText to pal.accentGoldSoft
        DevicesPairingState.StatusTone.WARNING -> pal.amber to pal.amberSoft
        DevicesPairingState.StatusTone.ERROR -> pal.error to pal.errorSoft
        DevicesPairingState.StatusTone.NEUTRAL -> pal.textSecondary to pal.elevated
    }

    internal fun statusBadge(
        context: Context,
        label: String,
        tone: DevicesPairingState.StatusTone
    ): TextView {
        val pal = EverydayTropicalTheme.palette(context)
        val (fg, bg) = toneColors(pal, tone)
        return TextView(context).apply {
            text = label
            textSize = 10.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(fg))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(context, 9f), dp(context, 4f), dp(context, 9f), dp(context, 4f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(context, 99f)
                setColor(Color.parseColor(bg))
                setStroke(dp(context, 1f), withAlpha(fg, if (pal.isLight) 65 else 95))
            }
        }
    }

    internal fun hairlineDivider(context: Context, topDp: Float = 14f, bottomDp: Float = 14f): View {
        val pal = EverydayTropicalTheme.palette(context)
        return View(context).apply {
            setBackgroundColor(withAlpha(pal.border, if (pal.isLight) 160 else 135))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                maxOf(1, dp(context, 1f))
            ).apply {
                topMargin = dp(context, topDp)
                bottomMargin = dp(context, bottomDp)
            }
        }
    }

    internal fun actionButton(
        context: Context,
        label: String,
        primary: Boolean,
        enabled: Boolean = true,
        accentHex: String? = null,
        onClick: () -> Unit
    ): TextView {
        val pal = EverydayTropicalTheme.palette(context)
        val fillColor = when {
            !enabled -> withAlpha(pal.elevated, 180)
            primary -> Color.parseColor(accentHex ?: pal.accentGold)
            else -> Color.parseColor(pal.surfaceAlt)
        }
        val outlineAccent = when {
            accentHex == pal.accentGold -> pal.accentGoldText
            accentHex != null -> accentHex
            else -> null
        }
        val textColor = when {
            !enabled -> Color.parseColor(pal.textDim)
            primary -> Color.parseColor(pal.onAccent)
            else -> Color.parseColor(outlineAccent ?: pal.textPrimary)
        }
        val strokeColor = when {
            !enabled -> withAlpha(pal.border, 120)
            primary -> Color.TRANSPARENT
            else -> withAlpha(outlineAccent ?: pal.borderInput, if (pal.isLight) 170 else 185)
        }
        return TextView(context).apply {
            text = label
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            tag = "tropical_preserve_color"
            setTextColor(textColor)
            gravity = Gravity.CENTER
            isEnabled = enabled
            isClickable = true
            minHeight = dp(context, 44f)
            setPadding(dp(context, 14f), dp(context, 10f), dp(context, 14f), dp(context, 10f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(context, 12f)
                setColor(fillColor)
                if (!primary) setStroke(dp(context, 1f), strokeColor)
            }
            setOnClickListener { onClick() }
        }
    }

    /**
     * Generates a scannable high-contrast QR code bitmap strictly from a real backend-issued
     * short-lived pairing token or URL. Returns null for empty or credential-bearing payloads.
     */
    fun renderRealQrBitmap(session: DevicesPairingState.QrPairingSession, sizePx: Int): Bitmap? {
        if (!session.isValidToken()) return null
        val dim = sizePx.coerceIn(160, 720)
        return try {
            val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
                put(EncodeHintType.MARGIN, 1)
                put(EncodeHintType.CHARACTER_SET, "UTF-8")
            }
            val matrix = QRCodeWriter().encode(session.qrPayload.trim(), BarcodeFormat.QR_CODE, dim, dim, hints)
            val pixels = IntArray(dim * dim)
            val fg = Color.parseColor("#10201A")
            val bg = Color.parseColor("#FCF9F2")
            for (y in 0 until dim) {
                val offset = y * dim
                for (x in 0 until dim) {
                    pixels[offset + x] = if (matrix.get(x, y)) fg else bg
                }
            }
            Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, dim, 0, 0, dim, dim)
            }
        } catch (_: Exception) {
            null
        }
    }

    // ── Custom Vector Icons ──────────────────────────────────────────────

    /** Minimal back arrow drawn cleanly on Canvas. */
    class BackArrowIconView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pal = EverydayTropicalTheme.palette(context)
            paint.color = Color.parseColor(pal.textPrimary)
            paint.strokeWidth = dpF(context, 2f)
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) * 0.28f
            path.reset()
            path.moveTo(cx + r, cy)
            path.lineTo(cx - r, cy)
            path.moveTo(cx - r * 0.15f, cy - r * 0.85f)
            path.lineTo(cx - r, cy)
            path.lineTo(cx - r * 0.15f, cy + r * 0.85f)
            canvas.drawPath(path, paint)
        }
    }

    /** Clean desktop-computer vector icon inside a soft rounded container. */
    class DesktopComputerIconView(
        context: Context,
        private val tone: DevicesPairingState.StatusTone
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pal = EverydayTropicalTheme.palette(context)
            val (fgHex, softHex) = toneColors(pal, tone)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return

            rect.set(dpF(context, 1f), dpF(context, 1f), w - dpF(context, 1f), h - dpF(context, 1f))
            bgPaint.color = Color.parseColor(softHex)
            canvas.drawRoundRect(rect, dpF(context, 12f), dpF(context, 12f), bgPaint)

            strokePaint.color = withAlpha(fgHex, 95)
            strokePaint.strokeWidth = dpF(context, 1f)
            canvas.drawRoundRect(rect, dpF(context, 12f), dpF(context, 12f), strokePaint)

            val cx = w / 2f
            val cy = h / 2f
            val mw = w * 0.50f
            val mh = h * 0.34f
            strokePaint.color = Color.parseColor(fgHex)
            strokePaint.strokeWidth = dpF(context, 1.8f)

            rect.set(cx - mw / 2f, cy - mh * 0.72f, cx + mw / 2f, cy + mh * 0.28f)
            canvas.drawRoundRect(rect, dpF(context, 3f), dpF(context, 3f), strokePaint)
            canvas.drawLine(cx, rect.bottom, cx, rect.bottom + mh * 0.36f, strokePaint)
            canvas.drawLine(cx - mw * 0.28f, rect.bottom + mh * 0.36f, cx + mw * 0.28f, rect.bottom + mh * 0.36f, strokePaint)
        }
    }

    /** Crisp QR-finder icon for Option 1 (QR Code Pairing). */
    class QrCodeIconView(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pal = EverydayTropicalTheme.palette(context)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return

            rect.set(dpF(context, 1f), dpF(context, 1f), w - dpF(context, 1f), h - dpF(context, 1f))
            bgPaint.color = Color.parseColor(pal.accentGoldSoft)
            canvas.drawRoundRect(rect, dpF(context, 12f), dpF(context, 12f), bgPaint)

            strokePaint.color = withAlpha(pal.accentGold, 110)
            strokePaint.strokeWidth = dpF(context, 1f)
            canvas.drawRoundRect(rect, dpF(context, 12f), dpF(context, 12f), strokePaint)

            val pad = w * 0.24f
            val box = (w - pad * 2f) * 0.38f
            strokePaint.color = Color.parseColor(pal.accentGold)
            strokePaint.strokeWidth = dpF(context, 1.8f)
            fillPaint.color = Color.parseColor(pal.accentGold)

            // Top-left, top-right, bottom-left finder squares
            rect.set(pad, pad, pad + box, pad + box)
            canvas.drawRoundRect(rect, dpF(context, 2f), dpF(context, 2f), strokePaint)
            rect.set(w - pad - box, pad, w - pad, pad + box)
            canvas.drawRoundRect(rect, dpF(context, 2f), dpF(context, 2f), strokePaint)
            rect.set(pad, h - pad - box, pad + box, h - pad)
            canvas.drawRoundRect(rect, dpF(context, 2f), dpF(context, 2f), strokePaint)

            // Bottom-right quiet dots
            val brX = w - pad - box
            val brY = h - pad - box
            val dot = box * 0.34f
            canvas.drawRect(brX, brY, brX + dot, brY + dot, fillPaint)
            canvas.drawRect(brX + box - dot, brY + box - dot, brX + box, brY + box, fillPaint)
        }
    }

    /** Compact platform icon for Connected Devices rows (Android handset or Windows monitor). */
    class DevicePlatformIconView(
        context: Context,
        private val platform: DevicesPairingState.DevicePlatform
    ) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pal = EverydayTropicalTheme.palette(context)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return

            val accent = if (platform == DevicesPairingState.DevicePlatform.ANDROID) pal.green else pal.accentGold
            val soft = if (platform == DevicesPairingState.DevicePlatform.ANDROID) pal.greenSoft else pal.accentGoldSoft

            rect.set(dpF(context, 1f), dpF(context, 1f), w - dpF(context, 1f), h - dpF(context, 1f))
            bgPaint.color = Color.parseColor(soft)
            canvas.drawRoundRect(rect, dpF(context, 10f), dpF(context, 10f), bgPaint)

            strokePaint.color = Color.parseColor(accent)
            strokePaint.strokeWidth = dpF(context, 1.6f)
            val cx = w / 2f
            val cy = h / 2f

            if (platform == DevicesPairingState.DevicePlatform.ANDROID) {
                val pw = w * 0.32f
                val ph = h * 0.50f
                rect.set(cx - pw / 2f, cy - ph / 2f, cx + pw / 2f, cy + ph / 2f)
                canvas.drawRoundRect(rect, dpF(context, 3f), dpF(context, 3f), strokePaint)
                canvas.drawLine(cx - pw * 0.2f, rect.bottom - dpF(context, 3f), cx + pw * 0.2f, rect.bottom - dpF(context, 3f), strokePaint)
            } else {
                val mw = w * 0.48f
                val mh = h * 0.34f
                rect.set(cx - mw / 2f, cy - mh * 0.68f, cx + mw / 2f, cy + mh * 0.32f)
                canvas.drawRoundRect(rect, dpF(context, 2.5f), dpF(context, 2.5f), strokePaint)
                canvas.drawLine(cx - mw * 0.25f, rect.bottom + mh * 0.34f, cx + mw * 0.25f, rect.bottom + mh * 0.34f, strokePaint)
            }
        }
    }

    // ── Theme-Aware Modals ───────────────────────────────────────────────

    fun showPairingHelpModal(context: Context) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 18f), dp(context, 20f), dp(context, 14f))
        }
        root.addView(TextView(context).apply {
            text = "How Windows Pairing Works"
            textSize = 19f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(TextView(context).apply {
            text = "1. Open StrictRecords on your Windows PC and go to Device Center.\n\n" +
                "2. Connect both devices to the same Wi-Fi network.\n\n" +
                "3. Tap Scan QR Code on this screen to scan the short-lived QR shown on Windows, or enter the 6-digit PIN / SR-XXXX-XXXX code manually.\n\n" +
                "4. Once authenticated, StrictRecords registers this device and synchronizes your points, schedules, and active sessions automatically."
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setLineSpacing(dpF(context, 2f), 1f)
            setPadding(0, dp(context, 10f), 0, dp(context, 6f))
        })

        AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Got it", null)
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }

    fun showTroubleshootingModal(context: Context, onUpdateAddress: () -> Unit) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 18f), dp(context, 20f), dp(context, 14f))
        }
        root.addView(TextView(context).apply {
            text = "Pairing Troubleshooting"
            textSize = 19f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(TextView(context).apply {
            text = "• Ensure StrictRecords is currently running on your Windows PC.\n\n" +
                "• Connect both your Android phone and Windows PC to the same local Wi-Fi network.\n\n" +
                "• Pairing codes expire quickly for security. Generate a fresh QR or code in Windows Device Center if yours expired.\n\n" +
                "• If automatic local discovery is blocked by your router, update the PC address manually in Device Details."
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setLineSpacing(dpF(context, 2f), 1f)
            setPadding(0, dp(context, 10f), 0, dp(context, 6f))
        })

        AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Close", null)
            .setNeutralButton("Update PC Address") { _, _ -> onUpdateAddress() }
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }

    fun showDeviceDetailsModal(
        context: Context,
        device: DevicesPairingState.ConnectedDeviceRow,
        overview: DevicesPairingState.WindowsOverviewState,
        serverHostDisplay: String,
        onSyncNow: () -> Unit,
        onEditAddress: () -> Unit,
        onUnpair: () -> Unit
    ) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 18f), dp(context, 20f), dp(context, 14f))
        }
        root.addView(TextView(context).apply {
            text = device.name
            textSize = 19f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(TextView(context).apply {
            text = "${device.platformLabel} · ${device.statusLabel}"
            textSize = 12.5f
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(toneColors(pal, device.statusTone).first))
            setPadding(0, dp(context, 3f), 0, dp(context, 12f))
        })

        val rows = buildList {
            add("Device ID" to device.shortenedId)
            add("Registration" to if (device.isCurrentDevice || overview.isPaired) "Registered" else "Not paired")
            add("Last seen" to device.lastSeenLabel)
            add("Last sync" to overview.lastSyncLabel)
            if (!device.isCurrentDevice && serverHostDisplay.isNotBlank()) {
                add("PC host" to serverHostDisplay)
            }
        }
        rows.forEachIndexed { idx, (k, v) ->
            if (idx > 0) root.addView(hairlineDivider(context, 6f, 6f))
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            r.addView(TextView(context).apply {
                text = k
                textSize = 12f
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(pal.textSecondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            r.addView(TextView(context).apply {
                text = v
                textSize = 12f
                typeface = EverydayTropicalTheme.monoBold(context)
                setTextColor(Color.parseColor(pal.textPrimary))
            })
            root.addView(r)
        }

        val builder = AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Done", null)

        if (!device.isCurrentDevice && overview.isPaired) {
            builder.setNeutralButton("Sync Now") { _, _ -> onSyncNow() }
            builder.setNegativeButton("Unpair") { _, _ -> onUnpair() }
            root.addView(hairlineDivider(context, 12f, 8f))
            root.addView(actionButton(context, "Update PC Address", primary = false) {
                onEditAddress()
            })
        }
        val dialog = builder.create()
        dialog.show()
        EverydayTropicalTheme.styleThemeDialog(context, dialog)
    }

    fun showEditPcAddressModal(
        context: Context,
        currentEndpoint: String,
        onSave: (String) -> Unit
    ) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 18f), dp(context, 20f), dp(context, 14f))
        }
        root.addView(TextView(context).apply {
            text = "Update PC Server Address"
            textSize = 18f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(TextView(context).apply {
            text = "Enter the local address shown in Windows Device Center (for example, http://192.168.1.5:8765)."
            textSize = 12f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(0, dp(context, 6f), 0, dp(context, 12f))
        })
        val input = EditText(context).apply {
            setText(currentEndpoint)
            hint = "http://192.168.x.x:8765"
            textSize = 13.5f
            typeface = EverydayTropicalTheme.monoBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
            setHintTextColor(Color.parseColor(pal.textDim))
            setPadding(dp(context, 14f), dp(context, 12f), dp(context, 14f), dp(context, 12f))
            background = TropicalDesignComponents.cardDrawable(context, pal.surfaceAlt, pal.borderInput, 12f)
        }
        root.addView(input)

        AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Save & Test") { _, _ ->
                onSave(input.text.toString().trim())
            }
            .setNegativeButton("Cancel", null)
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }

    fun showUnpairConfirmationModal(
        context: Context,
        pcName: String,
        onConfirmUnpair: () -> Unit
    ) {
        val pal = EverydayTropicalTheme.palette(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(pal.modal))
            setPadding(dp(context, 20f), dp(context, 18f), dp(context, 20f), dp(context, 14f))
        }
        root.addView(TextView(context).apply {
            text = "Unpair $pcName?"
            textSize = 18f
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        root.addView(TextView(context).apply {
            text = "This removes the pairing link between this phone and $pcName using StrictRecords' revocation flow. " +
                "Your historical sessions, points, and evidence records remain safely preserved."
            textSize = 13f
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setLineSpacing(dpF(context, 2f), 1f)
            setPadding(0, dp(context, 8f), 0, dp(context, 6f))
        })
        AlertDialog.Builder(context)
            .setView(root)
            .setPositiveButton("Unpair Device") { _, _ -> onConfirmUnpair() }
            .setNegativeButton("Cancel", null)
            .create()
            .also {
                it.show()
                EverydayTropicalTheme.styleThemeDialog(context, it)
            }
    }
}
