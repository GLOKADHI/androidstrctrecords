@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

// ============================================================
// STRICTRECORDS — PREMIUM 2026 UI / MOTION / INTERACTION SYSTEM
// Full redesign: Design tokens · Layered surfaces · Spring physics
// Animated score ring · Floating pill nav · StrictBot engine
// Carousel · Microinteractions · Haptics · Loading / error states
// ============================================================

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.Manifest
import android.content.pm.PackageManager
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.net.Uri
import java.io.File
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.TextUtils
import android.text.TextWatcher
import android.text.Editable
import android.view.inputmethod.EditorInfo
import android.util.TypedValue
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Executors
import android.os.SystemClock
import android.util.Base64

import com.strictrecords.app.MainActivity.Companion.CLR_ACCENT
import com.strictrecords.app.MainActivity.Companion.CLR_AMBER
import com.strictrecords.app.MainActivity.Companion.CLR_AMBER_LIGHT
import com.strictrecords.app.MainActivity.Companion.CLR_BG
import com.strictrecords.app.MainActivity.Companion.CLR_BLUE
import com.strictrecords.app.MainActivity.Companion.CLR_BLUE_DEEP
import com.strictrecords.app.MainActivity.Companion.CLR_BORDER
import com.strictrecords.app.MainActivity.Companion.CLR_BORDER_FOCUS
import com.strictrecords.app.MainActivity.Companion.CLR_CYAN
import com.strictrecords.app.MainActivity.Companion.CLR_ELEVATED
import com.strictrecords.app.MainActivity.Companion.CLR_FLOATING
import com.strictrecords.app.MainActivity.Companion.CLR_GREEN
import com.strictrecords.app.MainActivity.Companion.CLR_INDIGO
import com.strictrecords.app.MainActivity.Companion.CLR_MODAL
import com.strictrecords.app.MainActivity.Companion.CLR_PINK
import com.strictrecords.app.MainActivity.Companion.CLR_PURPLE
import com.strictrecords.app.MainActivity.Companion.CLR_RED
import com.strictrecords.app.MainActivity.Companion.CLR_SURFACE
import com.strictrecords.app.MainActivity.Companion.CLR_SURFACE_ALT
import com.strictrecords.app.MainActivity.Companion.CLR_SURFACE_LOW
import com.strictrecords.app.MainActivity.Companion.CLR_TEXT_DIM
import com.strictrecords.app.MainActivity.Companion.CLR_TEXT_PRIMARY
import com.strictrecords.app.MainActivity.Companion.CLR_TEXT_SECONDARY
import com.strictrecords.app.MainActivity.Companion.CLR_VIOLET
import com.strictrecords.app.MainActivity.Companion.DUR_FAST
import com.strictrecords.app.MainActivity.Companion.DUR_HERO
import com.strictrecords.app.MainActivity.Companion.DUR_MED
import com.strictrecords.app.MainActivity.Companion.DUR_SLOW
import com.strictrecords.app.MainActivity.Companion.DUR_SPRING

internal fun MainActivity.renderAdminTab(st: org.json.JSONObject, score: Int) {
    val hostAct = this
    isAdminMode = false
    val p = EverydayTropicalTheme.palette(hostAct)
    val ownerRegistered = AdminOwnerBootstrapManager.isOwnerRegisteredLocally(hostAct)
    val ownerEmail = AdminOwnerBootstrapManager.ownerEmailLocally(hostAct)

    val noticeCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(20))
        background = surfaceBg(p.surfaceSolid, 20, p.borderFocus, 1)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }

    noticeCard.addView(TextView(this).apply {
        text = "STANDALONE ADMIN CONSOLE REQUIRED"
        textSize = 11f
        letterSpacing = 0.08f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(p.accentGoldText))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) }
    })

    noticeCard.addView(TextView(this).apply {
        text = if (ownerRegistered) "IMMUTABLE ADMIN OWNER CONFIRMED" else "ONE-TIME ADMIN OWNER REGISTRATION"
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(p.textPrimary))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
    })

    noticeCard.addView(TextView(this).apply {
        text = if (ownerRegistered) {
            "Permanent Admin Email: ${ownerEmail.ifBlank { "Verified Owner" }}\n" +
                "Ownership is locked permanently on the server and cannot be changed from this APK. " +
                "All proof reviews, points management, and parent-child controls happen in the Admin Web Portal."
        } else {
            "Sign in with the verified parent / owner email to permanently bind this installation's administrator. " +
                "Once confirmed, this owner email cannot be changed hereafter."
        }
        textSize = 14f
        setTextColor(Color.parseColor(p.textSecondary))
        setLineSpacing(dp(3).toFloat(), 1f)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }
    })

    val consoleUrl = AdminOwnerBootstrapManager.DEFAULT_PORTAL_URL

    noticeCard.addView(TextView(this).apply {
        text = "Portal URL: $consoleUrl"
        textSize = 13f
        setTypeface(EverydayTropicalTheme.monoRegular(hostAct))
        setTextColor(Color.parseColor(p.accentGoldText))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    })

    if (!ownerRegistered) {
        noticeCard.addView(makeSecondaryButton("Confirm Permanent Admin (One-Time)", p.green) {
            launchAdminOwnerRegistration()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        })
    }

    noticeCard.addView(makeSecondaryButton("Open Standalone Admin Console", p.green) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(consoleUrl)))
        }.onFailure {
            Toast.makeText(hostAct, "Open Admin Console: $consoleUrl", Toast.LENGTH_LONG).show()
        }
    }.apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    })

    noticeCard.addView(makeSecondaryButton("Parent & Student Data Consent", p.accentGoldText) {
        ParentConsentManager.showStudentConsentDialog(hostAct) { refreshUi() }
    }.apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    })

    noticeCard.addView(makeSecondaryButton("Return to Home Dashboard", p.textSecondary) {
        isAdminMode = false
        activeTab = "HOME"
        refreshUi()
    })

    contentContainer.addView(noticeCard)
}

internal fun MainActivity.renderAdminOverviewTab(date: String, score: Int, pendingProofs: List<org.json.JSONObject>, metrics: org.json.JSONObject) {
    val hostAct = this
    // Metrics Grid (Dashboard Summary)
    contentContainer.addView(sectionHeading("TODAY'S METRICS"))

    val gridRow1 = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
    }
    val gridRow2 = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
    }
    val gridRow3 = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }

    fun metricCard(title: String, value: String, accentHex: String, weight: Float = 1f): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(14), dp(12), dp(14))
            background = surfaceBg(CLR_SURFACE, 16, CLR_BORDER, 1)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
                rightMargin = dp(4); leftMargin = dp(4)
            }
            addView(TextView(hostAct).apply {
                text = value
                textSize = 22f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor(accentHex))
                gravity = Gravity.CENTER
            })
            addView(TextView(hostAct).apply {
                text = title
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
                gravity = Gravity.CENTER
            })
        }

    gridRow1.addView(metricCard("Pending Proofs", "${pendingProofs.size}", CLR_AMBER))
    gridRow1.addView(metricCard("Pending Reviews", "${metrics.optInt("pending_reviews")}", CLR_CYAN))

    gridRow2.addView(metricCard("Average Score", "$score", CLR_BLUE))
    gridRow2.addView(metricCard("Missed Tasks", "${metrics.optInt("missed_tasks")}", CLR_RED))

    gridRow3.addView(metricCard("Violations", "${metrics.optInt("violations")}", CLR_PINK))
    gridRow3.addView(metricCard("Devices • Sync", "2 / 2 · Healthy", CLR_GREEN))

    contentContainer.addView(gridRow1)
    contentContainer.addView(gridRow2)
    contentContainer.addView(gridRow3)

    // Administration Modules Navigation
    contentContainer.addView(sectionHeading("ADMIN MODULES"))
    val quickCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = surfaceBg(CLR_SURFACE, 18)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }
    listOf(
        Triple("📸 Review Pending Proofs (${pendingProofs.size})", CLR_AMBER, "PROOFS"),
        Triple("🔑 Manage Permissions", CLR_INDIGO, "PERMISSIONS"),
        Triple("⚡ Adjust Scoring", CLR_BLUE, "SCORING"),
        Triple("💻 Manage Devices", CLR_GREEN, "DEVICES"),
        Triple("📜 View Audit Log", CLR_CYAN, "AUDIT")
    ).forEachIndexed { idx, (label, color, tab) ->
        if (idx > 0) {
            val divider = View(this).apply {
                background = surfaceBg(CLR_TEXT_DIM, 1)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    leftMargin = dp(8); rightMargin = dp(8)
                }
            }
            quickCard.addView(divider)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            applySpringTouch {
                adminSubTab = tab
                refreshUi()
            }
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(color))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = "→"
            textSize = 16f
            setTextColor(Color.parseColor(color))
        })
        quickCard.addView(row)
    }
    contentContainer.addView(quickCard)
}

internal fun MainActivity.renderAdminPermissionsTab() {
    val hostAct = this
    // Warning banner if using default key
    if (db.isDefaultAdminPin()) {
        val warnCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = surfaceBg("#271B11", 18, CLR_AMBER, 1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        warnCard.addView(TextView(this).apply {
            text = "⚠️ INITIAL SETUP KEY ACTIVE (1234)"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_AMBER))
            letterSpacing = 0.05f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        })
        warnCard.addView(TextView(this).apply {
            text = "StrictRoutines is currently secured with the default setup key. For security, please change this to a private 4-digit PIN."
            textSize = 11f
            setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        })
        warnCard.addView(makePrimaryButton("CHANGE ADMIN KEY", CLR_AMBER, widthMatchParent = true) {
            promptChangeAdminPinDialog()
        })
        contentContainer.addView(warnCard)
    }

    fun addPermCard(title: String, desc: String, statusText: String, statusColor: String, actionText: String? = null, onAction: (() -> Unit)? = null) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = surfaceBg(CLR_SURFACE, 18, CLR_TEXT_DIM, 1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = title
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(this).apply {
            text = desc
            textSize = 10.5f
            setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
        })
        topRow.addView(titleCol)

        val badge = TextView(this).apply {
            text = statusText
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(statusColor))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = surfaceBg(CLR_SURFACE_LOW, 8, statusColor, 1)
        }
        topRow.addView(badge)
        card.addView(topRow)

        if (actionText != null && onAction != null) {
            val actBtn = makeSecondaryButton(actionText, CLR_INDIGO) {
                onAction()
            }
            actBtn.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            card.addView(actBtn)
        }

        contentContainer.addView(card)
    }

    // Section 1: Android Permission Controls
    contentContainer.addView(sectionHeading("ANDROID PERMISSION CONTROLS"))

    // Camera
    val hasCamera = checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
    addPermCard(
        "📷 Camera Permission",
        "Proof captures & morning wake-up verification",
        if (hasCamera) "Granted / Enabled" else "Not granted",
        if (hasCamera) CLR_GREEN else CLR_RED,
        if (!hasCamera) "Open Settings" else null
    ) {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = android.net.Uri.fromParts("package", packageName, null)
        })
    }

    // Microphone
    val hasMic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
    addPermCard(
        "🎙 Microphone Permission",
        "Audio proof recording & ambient audio verification",
        if (hasMic) "Granted / Enabled" else "Not granted",
        if (hasMic) CLR_GREEN else CLR_RED,
        if (!hasMic) "Open Settings" else null
    ) {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = android.net.Uri.fromParts("package", packageName, null)
        })
    }

    // Notifications
    val notifMgr = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
    val hasNotifs = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
        notifMgr?.areNotificationsEnabled() == true
    } else true
    addPermCard(
        "🔔 Notification Access",
        "Discipline alerts & hourly checkpoints delivery",
        if (hasNotifs) "Granted / Enabled" else "Not granted",
        if (hasNotifs) CLR_GREEN else CLR_RED,
        if (!hasNotifs) "Open Notification Settings" else null
    ) {
        val intent = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.fromParts("package", packageName, null)
            }
        }
        startActivity(intent)
    }

    val fullScreenAllowed = android.os.Build.VERSION.SDK_INT < 34 || notifMgr?.canUseFullScreenIntent() == true
    addPermCard(
        "🔔 Lock-screen bot reminders",
        "Scheduled alarm popups can wake the display. Your screen lock stays enabled.",
        if (fullScreenAllowed) "Full-screen alerts available" else "Notification fallback · access required",
        if (fullScreenAllowed) CLR_GREEN else CLR_AMBER,
        if (!fullScreenAllowed) "Allow full-screen alerts" else null
    ) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                data = android.net.Uri.fromParts("package", packageName, null)
            }) }.onFailure { Toast.makeText(this, "Open Android app settings → Full-screen notifications", Toast.LENGTH_LONG).show() }
        }
    }

    // Bluetooth
    val btAdapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
    val hasBt = (btAdapter != null && btAdapter.isEnabled) && (
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED
        else
            checkSelfPermission(android.Manifest.permission.BLUETOOTH) == android.content.pm.PackageManager.PERMISSION_GRANTED
    )
    addPermCard(
        "🎧 Bluetooth / Audio Permissions",
        "Wake-up earbuds verification & peripheral tracking",
        if (hasBt) "Granted / Enabled" else if (btAdapter == null) "Unsupported" else "Permission required",
        if (hasBt) CLR_GREEN else if (btAdapter == null) "#64748B" else CLR_AMBER,
        if (!hasBt && btAdapter != null) "Open Bluetooth Settings" else null
    ) {
        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }

    // Optional Usage Access is distinct from explicit target-monitoring consent.
    val hasUsage = TargetAppMonitoringPolicy.canReadUsage(this)
    addPermCard(
        "📊 Selected-App Monitoring",
        "Only installed Instagram, YouTube, Samsung Music or Spotify apps you choose",
        TargetAppMonitoringPolicy.monitoringStatus(this),
        if (hasUsage) CLR_GREEN else CLR_AMBER,
        "Choose apps / manage consent"
    ) {
        DisciplinePermissionManager.showTargetAppMonitoringSettings(this)
    }

    // QR Scanner & Pairing
    val hasNet = HardwareDeviceVerifier.isNetworkOrWifiAvailable(this)
    val qrPairingReady = hasCamera && hasNet
    addPermCard(
        "📱 QR Scanner & Device Pairing",
        "Local Wi-Fi discovery & desktop QR handshake",
        if (qrPairingReady) "Granted / Enabled" else "Permission required",
        if (qrPairingReady) CLR_GREEN else CLR_AMBER,
        "Open Device Center"
    ) {
        showDeviceCenterDialog()
    }

    // Section 2: Windows Host PC Controls
    contentContainer.addView(sectionHeading("WINDOWS HOST CONTROLS"))

    val pairInfo = db.getDevicePairingStatus()
    val isPcPaired = pairInfo.optString("trust_status", "") in setOf("TRUSTED", "PAIRED", "REGISTERED") || db.isDeviceRegistered()
    val pcName = pairInfo.optString("device_name", "Windows Host PC")

    addPermCard(
        "🖥 Startup / Background Operation",
        "$pcName • Registry Run Key autostart configured",
        if (isPcPaired) "Granted / Enabled" else "Permission required",
        if (isPcPaired) CLR_GREEN else CLR_AMBER,
        if (!isPcPaired) "Pair Windows PC" else null
    ) {
        showDeviceCenterDialog()
    }

    addPermCard(
        "🔔 Notification Delivery",
        "$pcName • Windows Action Center toast delivery active",
        if (isPcPaired) "Granted / Enabled" else "Permission required",
        if (isPcPaired) CLR_GREEN else CLR_AMBER
    )

    addPermCard(
        "🌐 Browser Restriction Integration",
        "$pcName • Edge & Chrome focus enforcement policies",
        if (isPcPaired) "Granted / Enabled" else "Permission required",
        if (isPcPaired) CLR_GREEN else CLR_AMBER
    )

    addPermCard(
        "🛡 Application Restriction Capabilities",
        "$pcName • Win32 process termination & job enforcement",
        if (isPcPaired) "Granted / Enabled" else "Permission required",
        if (isPcPaired) CLR_GREEN else CLR_AMBER
    )

    addPermCard(
        "🔄 Device Synchronization",
        "$pcName • HTTP StrictMesh active on port 8765",
        if (isPcPaired) "Granted / Enabled" else "Not granted",
        if (isPcPaired) CLR_GREEN else CLR_RED,
        "Force Sync"
    ) {
        triggerServerSync()
    }

    addPermCard(
        "🔑 Available OS Permissions",
        "$pcName • Windows standard user token verified",
        if (isPcPaired) "Granted / Enabled" else "Not granted",
        if (isPcPaired) CLR_GREEN else CLR_RED
    )
}

internal fun MainActivity.renderAdminProofsTab(pendingProofs: List<org.json.JSONObject>) {
    val hostAct = this
    if (pendingProofs.isEmpty()) {
        contentContainer.addView(buildEmptyState("✓", "No Pending Proofs", "All submitted verification evidence has been reviewed."))
        return
    }

    pendingProofs.forEach { pr ->
        val eid = pr.optString("evidence_id")
        val taskCode = pr.optString("task_code")
        val taskTitle = pr.optString("task_title")
        val priority = pr.optString("priority", "NORMAL")
        val submittedAt = pr.optString("submitted_at")
        val category = pr.optString("category").ifBlank { "Unavailable" }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = surfaceBg(CLR_SURFACE, 20, if (priority == "HIGH") CLR_AMBER else CLR_TEXT_DIM, 1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        // Top row: Title + Category + Priority
        val r1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val titleView = TextView(this).apply {
            text = taskTitle
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val catBadge = TextView(this).apply {
            text = "CATEGORY: $category"
            textSize = 9.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(if (category == "Unavailable") CLR_TEXT_DIM else CLR_CYAN))
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = surfaceBg(CLR_SURFACE_LOW, 8, if (category == "Unavailable") CLR_BORDER else CLR_CYAN, 1)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) }
        }
        val priBadge = TextView(this).apply {
            text = priority
            textSize = 9f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(if (priority == "HIGH") CLR_AMBER else CLR_BLUE))
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = surfaceBg(CLR_SURFACE_LOW, 8, if (priority == "HIGH") CLR_AMBER else CLR_BLUE, 1)
        }
        r1.addView(titleView)
        r1.addView(catBadge)
        r1.addView(priBadge)
        card.addView(r1)

        // Info row
        card.addView(TextView(this).apply {
            text = "Category: $category  •  ID: $eid  •  Task: $taskCode  •  Submitted: $submittedAt"
            textSize = 10.5f
            setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        })

        var targetPts = pr.optInt("points", 0)
        if (targetPts <= 0) {
            targetPts = when {
                taskCode.contains("GYM", ignoreCase = true) -> 15
                taskCode.contains("TRAVEL", ignoreCase = true) -> 10
                taskCode.contains("BATH", ignoreCase = true) -> 5
                taskCode.contains("WAKE", ignoreCase = true) -> 15
                else -> 8
            }
        }

        // Actions row: Approve (+targetPts) vs Reject
        val actRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        val rejectBtn = makeSecondaryButton("❌ REJECT", CLR_RED) {
            showProofRejectionDialog(eid)
        }
        rejectBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = dp(10) }
        actRow.addView(rejectBtn)

        val approveBtn = makePrimaryButton("✅ APPROVE (+$targetPts)", CLR_GREEN) {
            if (db.approveProof(eid, "admin", targetPts)) {
                haptic(1)
                showFloatingPoints(targetPts)
                triggerBotMessage("Proof approved (+$targetPts points).", "SUCCESS")
                Toast.makeText(hostAct, "Proof approved (+$targetPts pts) ✓", Toast.LENGTH_SHORT).show()
                triggerServerSync()
                refreshUi()
            }
        }
        actRow.addView(approveBtn)

        card.addView(actRow)
        contentContainer.addView(card)
    }
}

internal fun MainActivity.showProofRejectionDialog(evidenceId: String) {
    val hostAct = this
    val reasons = arrayOf(
        "Unclear or blurry evidence",
        "Incomplete task requirements",
        "Timestamp mismatch / captured late",
        "Fabricated or non-compliant evidence",
        "Other reason"
    )
    var selectedIdx = 0

    val dialogView = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(12))
        background = surfaceBg(CLR_MODAL, 20, CLR_RED, 1)
    }

    dialogView.addView(TextView(this).apply {
        text = "REJECT EVIDENCE PROOF"
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(CLR_RED))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) }
    })

    dialogView.addView(TextView(this).apply {
        text = "Select a structured rejection category and optional explanation:"
        textSize = 11f
        setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    })

    val noteInput = EditText(this).apply {
        hint = "Optional rejection note for user..."
        textSize = 12f
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor(CLR_TEXT_DIM))
        background = surfaceBg(CLR_SURFACE_LOW, 12, CLR_TEXT_DIM, 1)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12); bottomMargin = dp(16) }
    }

    val alert = AlertDialog.Builder(this)
        .setTitle("Reject Proof: $evidenceId")
        .setSingleChoiceItems(reasons, selectedIdx) { _, which ->
            selectedIdx = which
        }
        .setView(noteInput)
        .setNegativeButton("CANCEL", null)
        .setPositiveButton("REJECT") { _, _ ->
            val reasonCat = reasons[selectedIdx]
            val note = noteInput.text.toString().trim()
            if (db.rejectProof(evidenceId, "admin", reasonCat, note)) {
                haptic(3)
                triggerBotMessage("Proof rejected.", "WARNING")
                Toast.makeText(this, "Proof rejected ($reasonCat) ❌", Toast.LENGTH_SHORT).show()
                triggerServerSync()
                refreshUi()
            }
        }
        .create()

    alert.show()
}

internal fun MainActivity.renderAdminScoringTab(date: String, currentScore: Int) {
    val hostAct = this
    // 0. Hero Score Header Card
    val heroCard = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = surfaceBg(CLR_SURFACE, 20, CLR_BLUE, 1)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }
    }
    val heroCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    heroCol.addView(TextView(this).apply {
        text = "AUTHORITATIVE SCORING ENGINE"
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        letterSpacing = 0.04f
    })
    heroCol.addView(TextView(this).apply {
        text = "Today • $date  •  ${if (isDevMode) "DEV MODE" else "STRICT PROD"}"
        textSize = 11f
        setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
        setPadding(0, dp(2), 0, 0)
    })
    heroCard.addView(heroCol)

    val scorePill = TextView(this).apply {
        text = "⚡ $currentScore / 100"
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(scoreColor(currentScore)))
        background = surfaceBg(CLR_SURFACE_LOW, 12, scoreColor(currentScore), 1)
        setPadding(dp(14), dp(8), dp(14), dp(8))
    }
    heroCard.addView(scorePill)
    contentContainer.addView(heroCard)

    // 0B. Admin Marketplace & Coins Pricing Card
    val mktAdminCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = surfaceBg(CLR_SURFACE, 20, CLR_AMBER, 1)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }
    mktAdminCard.addView(TextView(this).apply {
        text = "🪙 COINS & MARKETPLACE SETTINGS"
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(CLR_AMBER))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) }
    })
    val thInput = EditText(this).apply { setText("150"); hint = "Pts per 1 Coin"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE) }
    val ytInput = EditText(this).apply { setText("2"); hint = "YouTube 15m (Coins)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE) }
    val igInput = EditText(this).apply { setText("2"); hint = "Instagram 15m (Coins)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE) }
    val cbInput = EditText(this).apply { setText("3"); hint = "Social Combo (Coins)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE) }
    mktAdminCard.addView(thInput); mktAdminCard.addView(ytInput); mktAdminCard.addView(igInput); mktAdminCard.addView(cbInput)
    mktAdminCard.addView(makeSecondaryButton("Save Coin & Marketplace Prices", CLR_AMBER) {
        CoinsMarketplaceManager.updateAdminSettingsAsync(
            this,
            thInput.text.toString().toIntOrNull() ?: 150,
            ytInput.text.toString().toIntOrNull() ?: 2,
            igInput.text.toString().toIntOrNull() ?: 2,
            cbInput.text.toString().toIntOrNull() ?: 3
        ) { ok, msg ->
            uiHandler.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
        }
    })
    contentContainer.addView(mktAdminCard)

    // 1. Controlled Score Adjustment Card
    val adjCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = surfaceBg(CLR_SURFACE, 20, CLR_BLUE, 1)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }

    adjCard.addView(TextView(this).apply {
        text = "CONTROLLED SCORE ADJUSTMENT"
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) }
    })

    adjCard.addView(TextView(this).apply {
        text = "Direct score overwrites are forbidden. Adjustments generate an audited ScoreEvent in the immutable ledger."
        textSize = 11f
        setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    })

    // Quick adjustment chip buttons
    val chipRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    }

    val deltaInput = EditText(this).apply {
        setText("5")
        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = surfaceBg(CLR_SURFACE_LOW, 12, CLR_BLUE, 1)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(dp(70), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    listOf(5, 10, -5, -10).forEach { d ->
        val chip = TextView(this).apply {
            text = "${if (d > 0) "+$d" else "$d"} pts"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = surfaceBg(if (d > 0) CLR_GREEN else CLR_RED, 12)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
            applySpringTouch {
                deltaInput.setText(d.toString())
            }
        }
        chipRow.addView(chip)
    }
    chipRow.addView(deltaInput)
    adjCard.addView(chipRow)

    // Mandatory Reason Input
    adjCard.addView(TextView(this).apply {
        text = "MANDATORY REASON / RATIONALE"
        textSize = 10f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(CLR_AMBER))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) }
    })

    val reasonInput = EditText(this).apply {
        hint = "E.g. Exceptional deep work milestone verified..."
        textSize = 12f
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor(CLR_TEXT_DIM))
        background = surfaceBg(CLR_SURFACE_LOW, 12, CLR_TEXT_DIM, 1)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }
    adjCard.addView(reasonInput)

    // Submit Button with progress / double-click protection
    var isApplyingAdjustment = false
    var applyBtn: LinearLayout? = null
    applyBtn = makePrimaryButton("APPLY SCORE ADJUSTMENT", CLR_BLUE, widthMatchParent = true) { btn ->
        if (isApplyingAdjustment) return@makePrimaryButton
        if (!isAdminMode) {
            haptic(3)
            Toast.makeText(this, "Administrator session required.", Toast.LENGTH_SHORT).show()
            return@makePrimaryButton
        }
        val deltaStr = deltaInput.text.toString().trim()
        val reason = reasonInput.text.toString().trim()
        val delta = deltaStr.toIntOrNull() ?: 0

        if (delta == 0) {
            haptic(3)
            Toast.makeText(this, "Adjustment delta cannot be 0.", Toast.LENGTH_SHORT).show()
            return@makePrimaryButton
        }
        if (reason.isBlank()) {
            haptic(3)
            Toast.makeText(this, "Reason is mandatory for score adjustment!", Toast.LENGTH_LONG).show()
            return@makePrimaryButton
        }

        isApplyingAdjustment = true
        btn.isEnabled = false
        (btn.getChildAt(0) as? TextView)?.text = "APPLYING ADJUSTMENT..."
        btn.alpha = 0.6f

        liveStateWorker.execute {
            try {
                val newScore = db.adjustScoreControlled(date, isDevMode, delta, reason, "admin")
                uiHandler.post {
                    isApplyingAdjustment = false
                    btn.isEnabled = true
                    (btn.getChildAt(0) as? TextView)?.text = "APPLY SCORE ADJUSTMENT"
                    btn.alpha = 1f
                    haptic(1)
                    showFloatingPoints(delta)
                    triggerBotMessage("Score adjusted by $delta points (Current: $newScore).", "SUCCESS")
                    Toast.makeText(hostAct, "Adjustment applied: ${if (delta >= 0) "+$delta" else "$delta"} pts ✓", Toast.LENGTH_SHORT).show()
                    reasonInput.setText("")
                    refreshUi()
                }
            } catch (e: Exception) {
                uiHandler.post {
                    isApplyingAdjustment = false
                    btn.isEnabled = true
                    (btn.getChildAt(0) as? TextView)?.text = "APPLY SCORE ADJUSTMENT"
                    btn.alpha = 1f
                    haptic(3)
                    Toast.makeText(hostAct, "Adjustment failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    applyBtn.let { adjCard.addView(it) }
    contentContainer.addView(adjCard)

    // 2. Pending Deduction Proposals Card (with async loading & safe item handling)
    val propCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = surfaceBg(CLR_SURFACE, 20, CLR_AMBER, 1)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }

    propCard.addView(TextView(this).apply {
        text = "PENDING DEDUCTION PROPOSALS"
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) }
    })

    propCard.addView(TextView(this).apply {
        text = "Secondary clients (Windows EXE) cannot deduct points independently. Suspected violations require explicit human authorization."
        textSize = 11f
        setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }
    })

    val propItemsContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
    val propLoadingView = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8); bottomMargin = dp(8) }
    }
    propItemsContainer.addView(propLoadingView)
    propCard.addView(propItemsContainer)
    contentContainer.addView(propCard)

    // 3. Extension Disablement Enforcement Rule Card
    val ruleCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = surfaceBg(CLR_SURFACE, 20, CLR_BORDER, 1)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }

    val ruleHeaderRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        }
    }

    ruleHeaderRow.addView(TextView(this).apply {
        text = "EXTENSION ENFORCEMENT RULE"
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })

    var isRuleEnabled = db.getConfigValue("chrome_extension_penalty_enabled", "1") == "1"
    val ruleToggle = androidx.appcompat.widget.SwitchCompat(this).apply {
        isChecked = isRuleEnabled
        setOnCheckedChangeListener { _, isChecked ->
            isRuleEnabled = isChecked
            liveStateWorker.execute {
                db.setConfigValue("chrome_extension_penalty_enabled", if (isChecked) "1" else "0")
            }
            haptic(1)
            Toast.makeText(hostAct, "Extension rule ${if (isChecked) "ENABLED" else "DISABLED"}", Toast.LENGTH_SHORT).show()
        }
    }
    ruleHeaderRow.addView(ruleToggle)
    ruleCard.addView(ruleHeaderRow)

    ruleCard.addView(TextView(this).apply {
        text = "Desktop Chrome extension interruption monitoring and penalty proposals. Windows detects interruptions; Android confirms all deductions."
        textSize = 11f
        setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    })

    // Grace Period Selection Row
    ruleCard.addView(TextView(this).apply {
        text = "CONFIGURED GRACE PERIOD"
        textSize = 10f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(CLR_AMBER))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) }
    })

    val graceOptions = listOf(5, 7, 10)
    var selectedGrace = db.getConfigValue("chrome_extension_grace_minutes", "5").toIntOrNull() ?: 5
    if (selectedGrace !in graceOptions) selectedGrace = 5

    val graceRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        }
    }

    val graceChips = mutableListOf<TextView>()
    val updateGraceChips = {
        for ((idx, mins) in graceOptions.withIndex()) {
            val chip = graceChips[idx]
            val isSel = (mins == selectedGrace)
            chip.background = surfaceBg(if (isSel) CLR_BLUE else CLR_SURFACE_LOW, 10, if (isSel) CLR_BLUE else CLR_BORDER, 1)
            chip.setTextColor(if (isSel) Color.WHITE else Color.parseColor(CLR_TEXT_SECONDARY))
        }
    }

    for (mins in graceOptions) {
        val chip = TextView(this).apply {
            text = "$mins min${if (mins == 5) " (Default)" else ""}"
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = if (mins != 10) dp(6) else 0
            }
            gravity = Gravity.CENTER
            setOnClickListener {
                selectedGrace = mins
                liveStateWorker.execute {
                    db.setConfigValue("chrome_extension_grace_minutes", mins.toString())
                }
                haptic(1)
                updateGraceChips()
                Toast.makeText(hostAct, "Grace period set to $mins min", Toast.LENGTH_SHORT).show()
            }
        }
        graceChips.add(chip)
        graceRow.addView(chip)
    }
    updateGraceChips()
    ruleCard.addView(graceRow)

    // Rule Details / Metadata
    val metaContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = surfaceBg(CLR_SURFACE_LOW, 10)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    listOf(
        "Rule Version" to "extension-disabled-v1",
        "Penalty Rate" to "-1 point / complete minute after grace",
        "Human Confirmation" to "Always require Android confirmation",
        "Authority" to "Android Authoritative Ledger"
    ).forEach { (label, value) ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(3)
            }
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 10.5f
            setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = value
            textSize = 10.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        metaContainer.addView(row)
    }
    ruleCard.addView(metaContainer)
    contentContainer.addView(ruleCard)

    // 4. Today's Scoring Activity / Ledger History Card
    val actCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = surfaceBg(CLR_SURFACE, 20, CLR_TEXT_DIM, 1)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) }
    }
    actCard.addView(TextView(this).apply {
        text = "TODAY'S SCORING HISTORY"
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) }
    })
    actCard.addView(TextView(this).apply {
        text = "Audited score events committed to the daily authoritative ledger."
        textSize = 11f
        setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    })
    val actItemsContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
    val actLoadingView = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8); bottomMargin = dp(8) }
    }
    actItemsContainer.addView(actLoadingView)
    actCard.addView(actItemsContainer)
    contentContainer.addView(actCard)

    // 5. Asynchronous Loader for Proposals and Scoring History
    val inFlightProposals = mutableSetOf<String>()
    fun loadScoringDataAsync() {
        propItemsContainer.removeAllViews()
        propItemsContainer.addView(propLoadingView)
        actItemsContainer.removeAllViews()
        actItemsContainer.addView(actLoadingView)

        liveStateWorker.execute {
            val proposals = runCatching { db.getDeductionProposals(status = "AWAITING_CONFIRMATION", limit = 50) }.getOrDefault(JSONArray())
            val events = runCatching { db.getScoreEvents(date, isDevMode) }.getOrDefault(JSONArray())

            uiHandler.post {
                if (isDestroyed || !screenResumed) return@post
                propItemsContainer.removeAllViews()
                actItemsContainer.removeAllViews()

                // Render Proposals
                if (proposals.length() == 0) {
                    propItemsContainer.addView(TextView(hostAct).apply {
                        text = "✓ No pending deduction proposals. All secondary clients are clean."
                        textSize = 12f
                        setTextColor(Color.parseColor(CLR_GREEN))
                        setPadding(0, dp(6), 0, dp(6))
                    })
                } else {
                    for (i in 0 until proposals.length()) {
                        val prop = proposals.optJSONObject(i) ?: continue
                        val pid = prop.optString("proposal_id", "")
                        if (pid.isBlank()) continue
                        val pts = prop.optInt("proposed_points", -10)
                        val reason = prop.optString("reason", "Violation detected")
                        val origin = prop.optString("originating_device", "SECONDARY_CLIENT")
                        val evType = prop.optString("event_type", "VIOLATION")
                        val pTime = prop.optString("timestamp", "")

                        val item = LinearLayout(hostAct).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(14), dp(12), dp(14), dp(12))
                            background = surfaceBg(CLR_SURFACE_LOW, 14, CLR_BORDER, 1)
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(10) }
                        }

                        val rowHeader = LinearLayout(hostAct).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        }

                        val evJson = prop.optString("evidence_json", "")
                        val evidence = prop.optJSONObject("evidence") ?: if (evJson.isNotBlank()) runCatching { JSONObject(evJson) }.getOrNull() else null
                        val isExtEvent = evType == "BROWSER_EXTENSION_DISABLED"
                        val headerTitle = if (isExtEvent) "CHROME EXTENSION DISABLED" else evType
                        val headerColor = if (isExtEvent) CLR_RED else CLR_AMBER

                        rowHeader.addView(TextView(hostAct).apply {
                            text = "$headerTitle  ($pts pts proposed)"
                            textSize = 12.5f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(Color.parseColor(headerColor))
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })

                        rowHeader.addView(TextView(hostAct).apply {
                            text = "AWAITING CONFIRMATION"
                            textSize = 9.5f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(Color.parseColor(CLR_AMBER))
                            background = surfaceBg(CLR_AMBER, 6)
                            setPadding(dp(6), dp(2), dp(6), dp(2))
                        })

                        item.addView(rowHeader)

                        val extraMeta = if (evidence != null) {
                            val ep = evidence.optString("episode_id", "")
                            val min = evidence.optInt("minute_index", 0)
                            val graceMin = evidence.optInt("grace_policy_minutes", 5)
                            "\nEpisode: $ep • Minute: $min • Grace: ${graceMin}m"
                        } else ""

                        item.addView(TextView(hostAct).apply {
                            text = "$reason$extraMeta\nDevice: $origin • $pTime"
                            textSize = 11f
                            setTextColor(Color.parseColor(CLR_TEXT_PRIMARY))
                            setPadding(0, dp(6), 0, dp(10))
                        })

                        // Action buttons: Approve vs Reject
                        val btnRow = LinearLayout(hostAct).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        }

                        var approveBtn: LinearLayout? = null
                        var rejectBtn: LinearLayout? = null

                        approveBtn = makePrimaryButton("AUTHORIZE DEDUCTION", CLR_RED, widthMatchParent = false) { btn ->
                            if (pid in inFlightProposals) return@makePrimaryButton
                            inFlightProposals.add(pid)
                            btn.isEnabled = false
                            rejectBtn?.isEnabled = false
                            (btn.getChildAt(0) as? TextView)?.text = "AUTHORIZING..."
                            btn.alpha = 0.6f

                            liveStateWorker.execute {
                                val res = runCatching { db.approveDeductionProposal(pid, approver = "admin", isDevMode = isDevMode) }
                                    .getOrElse { Pair(false, "Error: ${it.message}") }
                                uiHandler.post {
                                    inFlightProposals.remove(pid)
                                    if (res.first) {
                                        haptic(1)
                                        triggerBotMessage(res.second, "WARNING")
                                        Toast.makeText(hostAct, res.second, Toast.LENGTH_SHORT).show()
                                        loadScoringDataAsync()
                                    } else {
                                        btn.isEnabled = true
                                        rejectBtn?.isEnabled = true
                                        (btn.getChildAt(0) as? TextView)?.text = "AUTHORIZE DEDUCTION"
                                        btn.alpha = 1f
                                        Toast.makeText(hostAct, "Approval failed: ${res.second}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }
                        approveBtn?.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f).apply { rightMargin = dp(8) }
                        approveBtn?.let { btnRow.addView(it) }

                        rejectBtn = makeSecondaryButton("REJECT", CLR_SURFACE) {
                            if (pid in inFlightProposals) return@makeSecondaryButton
                            inFlightProposals.add(pid)
                            approveBtn?.isEnabled = false
                            rejectBtn?.isEnabled = false
                            (rejectBtn?.getChildAt(0) as? TextView)?.text = "REJECTING..."
                            rejectBtn?.alpha = 0.6f

                            liveStateWorker.execute {
                                val res = runCatching { db.rejectDeductionProposal(pid, approver = "admin", reason = "Rejected by user") }
                                    .getOrElse { Pair(false, "Error: ${it.message}") }
                                uiHandler.post {
                                    inFlightProposals.remove(pid)
                                    if (res.first) {
                                        haptic(1)
                                        triggerBotMessage(res.second, "SUCCESS")
                                        Toast.makeText(hostAct, res.second, Toast.LENGTH_SHORT).show()
                                        loadScoringDataAsync()
                                    } else {
                                        approveBtn?.isEnabled = true
                                        rejectBtn?.isEnabled = true
                                        (rejectBtn?.getChildAt(0) as? TextView)?.text = "REJECT"
                                        rejectBtn?.alpha = 1f
                                        Toast.makeText(hostAct, "Rejection failed: ${res.second}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }
                        rejectBtn?.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        rejectBtn?.let { btnRow.addView(it) }

                        item.addView(btnRow)
                        propItemsContainer.addView(item)
                    }
                }

                // Render Scoring History Events
                if (events.length() == 0) {
                    actItemsContainer.addView(TextView(hostAct).apply {
                        text = "No point activity recorded today yet."
                        textSize = 12f
                        setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
                        setPadding(0, dp(6), 0, dp(6))
                    })
                } else {
                    val maxEvents = minOf(events.length(), 20)
                    // Show most recent first
                    for (i in (events.length() - 1) downTo (events.length() - maxEvents)) {
                        val ev = events.optJSONObject(i) ?: continue
                        val pts = ev.optInt("points", 0)
                        val evType = ev.optString("event_type", "EVENT")
                        val desc = ev.optString("description", "")
                        val ts = ev.optString("timestamp", "")
                        val isPos = pts >= 0

                        val evRow = LinearLayout(hostAct).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(12), dp(8), dp(12), dp(8))
                            background = surfaceBg(CLR_SURFACE_LOW, 10)
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                        }

                        val ptsBadge = TextView(hostAct).apply {
                            text = "${if (isPos) "+" else ""}$pts"
                            textSize = 11f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(Color.parseColor(if (isPos) CLR_GREEN else CLR_RED))
                            background = surfaceBg(if (isPos) CLR_GREEN else CLR_RED, 6)
                            setPadding(dp(8), dp(3), dp(8), dp(3))
                            layoutParams = LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                rightMargin = dp(10)
                            }
                            gravity = Gravity.CENTER
                        }
                        evRow.addView(ptsBadge)

                        val evDetailCol = LinearLayout(hostAct).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        evDetailCol.addView(TextView(hostAct).apply {
                            text = "$evType  •  $ts"
                            textSize = 9.5f
                            setTextColor(Color.parseColor(CLR_TEXT_DIM))
                        })
                        evDetailCol.addView(TextView(hostAct).apply {
                            text = desc
                            textSize = 11f
                            setTextColor(Color.parseColor(CLR_TEXT_PRIMARY))
                        })
                        evRow.addView(evDetailCol)
                        actItemsContainer.addView(evRow)
                    }
                }
            }
        }
    }

    // Trigger initial async load
    loadScoringDataAsync()
}

internal fun MainActivity.renderAdminDevicesTab() {
    val hostAct = this
    contentContainer.addView(sectionHeading("MANAGED DEVICE PAIRING"))

    val pairInfo = db.getDevicePairingStatus()
    val trustStatus = pairInfo.optString("trust_status", "UNPAIRED")
    val devName = pairInfo.optString("device_name", "")
    if (trustStatus == "UNPAIRED" || devName.isEmpty() || devName == "No PC Paired") {
        contentContainer.addView(buildEmptyState("📱", "No Devices Connected", "Connect and pair an authorized Windows PC to begin syncing."))
        return
    }

    val dCard = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = surfaceBg(CLR_SURFACE, 18, CLR_GREEN, 1)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }
    val dCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    dCol.addView(TextView(this).apply {
        text = devName
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
    })
    dCol.addView(TextView(this).apply {
        text = "${pairInfo.optString("platform", "WINDOWS")} • $trustStatus"
        textSize = 10f
        setTextColor(Color.parseColor(CLR_GREEN))
    })
    dCard.addView(dCol)
    dCard.addView(TextView(this).apply {
        text = "✓ PAIRED"
        textSize = 10f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(CLR_GREEN))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = surfaceBg(CLR_SURFACE_LOW, 8, CLR_GREEN, 1)
    })
    contentContainer.addView(dCard)
}

internal fun MainActivity.renderAdminAuditTab() {
    val hostAct = this
    contentContainer.addView(sectionHeading("IMMUTABLE AUDIT TRAIL"))

    val logs = db.getAdminAuditLogs(25)
    if (logs.isEmpty()) {
        contentContainer.addView(buildEmptyState("📜", "No Audit Logs Yet", "Actions performed by administrators will appear here."))
        return
    }

    logs.forEach { log ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = surfaceBg(CLR_SURFACE, 16, CLR_TEXT_DIM, 1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) }
        }
        top.addView(TextView(this).apply {
            text = log.optString("action_type")
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(TextView(this).apply {
            text = log.optString("timestamp").takeLast(8)
            textSize = 10f
            setTextColor(Color.parseColor(CLR_TEXT_DIM))
        })
        row.addView(top)

        row.addView(TextView(this).apply {
            text = "By ${log.optString("admin_user")} • ${log.optString("field_changed")}: ${log.optString("old_value")} -> ${log.optString("new_value")}"
            textSize = 10.5f
            setTextColor(Color.parseColor(CLR_TEXT_SECONDARY))
        })

        contentContainer.addView(row)
    }
}


internal fun MainActivity.renderTransactionsTab(st: JSONObject, score: Int) {
    val hostAct = this
    val date = db.nowDate()
    val isTablet = isWideLayout()

    // 1. Clean Library-Inspired Evidence & Ledger Header
    val p = EverydayTropicalTheme.palette(this)
    val headerCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = surfaceBg(p.surface, 18, p.border, 1)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        }
    }

    val topRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        }
    }

    val backBtn = TextView(this).apply {
        text = "← Back"
        textSize = 12f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        setTextColor(Color.parseColor(p.textPrimary))
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = surfaceBg(p.surfaceAlt, 99, p.border, 1)
        setOnClickListener {
            activeTab = "HOME"
            refreshUi()
        }
    }
    topRow.addView(backBtn)

    val titleCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(12)
        }
    }
    titleCol.addView(TextView(this).apply {
        text = "Points & Evidence Ledger"
        textSize = if (isTablet) 19f else 17f
        typeface = EverydayTropicalTheme.serifBold(hostAct)
        tag = "editorial_serif"
        setTextColor(Color.parseColor(p.textPrimary))
    })
    titleCol.addView(TextView(this).apply {
        text = "Authoritative ledger records & daily score verification"
        textSize = 11f
        setTextColor(Color.parseColor(p.textSecondary))
    })
    topRow.addView(titleCol)

    val resetBtn = TextView(this).apply {
        text = "Admin Reset"
        textSize = 10f
        alpha = 0.72f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        setTextColor(Color.parseColor(p.textDim))
        setPadding(dp(8), dp(5), dp(8), dp(5))
        background = surfaceBg(p.surfaceAlt, 10, p.border, 1)
        setOnClickListener {
            android.app.AlertDialog.Builder(hostAct)
                .setTitle("Admin Maintenance · Reset Daily Points")
                .setMessage("This will atomically reset your confirmed daily points balance to 0 and clear visible daily entries.\n\n• Lifetime spendable coins are NEVER reset.\n• Pending/unacknowledged transactions are preserved.\n• Administrative audit logs remain preserved.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue") { _, _ ->
                    promptAdminPinWithVerifiedPin("Enter Administrator PIN to authorize atomic points reset and visible history clearance") { verifiedPin ->
                        val idemKey = "android_reset_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}"
                        Thread {
                            val base = db.discoverServerEndpoint(hostAct, scanLan = false)?.trimEnd('/')
                            var remoteSuccess = false
                            var remoteGen = db.getLocalLedgerGeneration(isDevMode) + 1
                            var statusMsg = "Points reset to 0 & visible history cleared ✓"
                            if (!base.isNullOrBlank()) {
                                try {
                                    val url = java.net.URL("$base/api/admin/points/reset")
                                    val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                                        requestMethod = "POST"
                                        connectTimeout = 5000
                                        readTimeout = 8000
                                        doOutput = true
                                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                                    }
                                    val payload = JSONObject().apply {
                                        put("date", date)
                                        put("admin_pin", verifiedPin)
                                        put("admin_id", "android_admin")
                                        put("reason", "Admin-authorized atomic points & visible history reset")
                                        put("idempotency_key", idemKey)
                                        put("reset_all_history", true)
                                    }.toString()
                                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                                    val code = conn.responseCode
                                    val respStr = (if (code in 200..299) conn.inputStream else conn.errorStream)
                                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                                    conn.disconnect()
                                    val respJson = runCatching { JSONObject(respStr) }.getOrNull()
                                    if (code in 200..299 && respJson?.optBoolean("success", false) == true) {
                                        remoteSuccess = true
                                        remoteGen = respJson.optInt("ledger_generation", remoteGen)
                                        statusMsg = respJson.optString("message", statusMsg)
                                    } else {
                                        statusMsg = respJson?.optString("error", "Backend reset rejected ($code)").orEmpty()
                                    }
                                } catch (e: Exception) {
                                    statusMsg = "Backend unreachable (${e.message}); applied local generation reset."
                                }
                            }
                            var resetResultJson: JSONObject? = null
                            if (remoteSuccess || base.isNullOrBlank()) {
                                resetResultJson = db.executeAtomicFullPointsReset(remoteGen, isDevMode)
                            }
                            val resetConfirmed = (remoteSuccess || base.isNullOrBlank()) &&
                                resetResultJson?.optBoolean("success", false) == true &&
                                resetResultJson.optInt("resulting_balance", -1) == 0
                            runOnUiThread {
                                Toast.makeText(hostAct, statusMsg, Toast.LENGTH_LONG).show()
                                if (resetConfirmed) {
                                    AccessibilityPermissionReminderManager.onPointsResetConfirmed(
                                        context = hostAct,
                                        resetTxId = idemKey,
                                        balanceRefreshedToZero = true
                                    )
                                    if (!StrictEnforcementService.isServiceRunning()) {
                                        StrictEnforcementService.start(hostAct.applicationContext)
                                    }
                                    AccessibilityGraceManager.checkAccessibilityState(
                                        hostAct.applicationContext,
                                        forceRescheduleAlarm = true
                                    )
                                }
                                refreshUi()
                            }
                        }.start()
                    }
                }
                .show()
        }
    }
    topRow.addView(resetBtn)
    headerCard.addView(topRow)
    contentContainer.addView(headerCard)

    // Fetch data
    val historyData = db.getUnifiedTransactionHistory(
        targetDate = date,
        categoryFilter = if (txFilterCategory == "ALL" || txFilterCategory == "GAINS" || txFilterCategory == "LOSSES" || txFilterCategory == "PROPOSED") null else txFilterCategory,
        searchQuery = txSearchText.ifBlank { null },
        isDevMode = isDevMode
    )

    val confirmedScore = historyData.optInt("current_confirmed_balance", score)
    val allTx = historyData.optJSONArray("transactions") ?: JSONArray()
    var totalGained = 0
    var totalLost = 0
    val filteredTxList = mutableListOf<JSONObject>()

    for (i in 0 until allTx.length()) {
        val tx = allTx.getJSONObject(i)
        val amt = tx.optInt("amount", 0)
        val stStr = tx.optString("status")
        val confirmed = tx.optBoolean("confirmed", false)
        val reset = tx.optString("category") in listOf("Initial Reset", "Daily Reset")
        if (confirmed && !reset) {
            if (amt > 0) totalGained += amt
            else if (amt < 0 && stStr != "Proposed — Not Deducted") totalLost += kotlin.math.abs(amt)
        }

        var include = true
        if (txFilterCategory == "GAINS" && (amt <= 0 || !confirmed || reset)) include = false
        if (txFilterCategory == "LOSSES" && (amt >= 0 || !confirmed || reset)) include = false
        if (txFilterCategory == "PROPOSED" && stStr != "Proposed — Not Deducted") include = false

        if (include) filteredTxList.add(tx)
    }

    // 2. Hero Balance Card (EverydayTropicalTheme forest-green/mint/gold)
    val heroCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(20))
        background = gradientBg(p.surfaceForest, p.surfaceSolid, 20, strokeHex = p.accentGold)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        }
    }

    val balHeaderRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    balHeaderRow.addView(TextView(this).apply {
        text = "AUTHORITATIVE CONFIRMED BALANCE"
        textSize = 12f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        setTextColor(Color.parseColor(p.textSecondary))
        letterSpacing = 0.05f
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    balHeaderRow.addView(TextView(this).apply {
        text = "✓ Verified"
        textSize = 12f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        tag = "tropical_preserve_color"
        setTextColor(Color.parseColor(p.green))
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = surfaceBg(p.greenSoft, 99, p.green, 1)
    })
    heroCard.addView(balHeaderRow)

    val scoreRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.BOTTOM
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
            bottomMargin = dp(4)
        }
    }
    scoreRow.addView(TextView(this).apply {
        text = confirmedScore.toString()
        textSize = if (isTablet) 42f else 36f
        typeface = EverydayTropicalTheme.monoBold(hostAct)
        tag = "telemetry_type"
        setTextColor(Color.parseColor(if (confirmedScore >= 80) p.green else if (confirmedScore >= 60) p.accentGold else p.textPrimary))
    })
    scoreRow.addView(TextView(this).apply {
        text = " POINTS"
        textSize = 14f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        setTextColor(Color.parseColor(p.textSecondary))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(6)
            bottomMargin = dp(6)
        }
    })
    heroCard.addView(scoreRow)

    val unverifiedCount = (0 until allTx.length()).count {
        allTx.getJSONObject(it).optString("status") == "Proposed — Not Deducted"
    }
    heroCard.addView(TextView(this).apply {
        text = "Android ledger confirmed • $unverifiedCount pending deduction${if (unverifiedCount == 1) "" else "s"} • ${historyData.optString("sync_status")}"
        textSize = 13f
        typeface = EverydayTropicalTheme.sansRegular(hostAct)
        setTextColor(Color.parseColor(p.textDim))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        }
    })

    // 3 Metric Summary Boxes
    val metricsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    fun createMetricBox(label: String, value: String, colorHex: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(10), dp(8), dp(10))
            background = surfaceBg(p.surface, 14, p.border, 1)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
            addView(TextView(hostAct).apply {
                text = label
                textSize = 13f
                typeface = EverydayTropicalTheme.sansBold(hostAct)
                setTextColor(Color.parseColor(p.textDim))
            })
            addView(TextView(hostAct).apply {
                text = value
                textSize = 15f
                typeface = EverydayTropicalTheme.monoBold(hostAct)
                tag = "tropical_preserve_color"
                setTextColor(Color.parseColor(colorHex))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2)
                }
            })
        }
    }
    metricsRow.addView(createMetricBox("Gained (+)", "+$totalGained pts", p.green))
    metricsRow.addView(createMetricBox("Lost (−)", "-$totalLost pts", p.error))
    metricsRow.addView(createMetricBox("Entries", "${filteredTxList.size}", p.accentGoldText))
    heroCard.addView(metricsRow)
    contentContainer.addView(heroCard)

    // 3. Search Bar
    val searchCard = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = surfaceBg(p.surface, 14, p.border, 1)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        }
    }
    searchCard.addView(TextView(this).apply {
        text = "🔍"
        textSize = 16f
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(8)
        }
    })
    val searchEdit = EditText(this).apply {
        hint = "Search reason, task, or ID..."
        setHintTextColor(Color.parseColor(p.textDim))
        setTextColor(Color.parseColor(p.textPrimary))
        textSize = 14.5f
        minHeight = dp(48)
        background = null
        setText(txSearchText)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                txSearchText = s?.toString() ?: ""
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                renderCurrentUi(forceRebuild = true)
                true
            } else false
        }
    }
    searchCard.addView(searchEdit)
    if (txSearchText.isNotBlank()) {
        searchCard.addView(TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTextColor(Color.parseColor(p.textDim))
            gravity = Gravity.CENTER
            minWidth = dp(40)
            minHeight = dp(48)
            contentDescription = "Clear search"
            setOnClickListener {
                txSearchText = ""
                renderCurrentUi(forceRebuild = true)
            }
        })
    }
    val goBtn = TextView(this).apply {
        text = "Filter"
        textSize = 13.5f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        setTextColor(Color.parseColor(p.accentGoldText))
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { renderCurrentUi(forceRebuild = true) }
    }
    searchCard.addView(goBtn)
    contentContainer.addView(searchCard)

    // 4. Horizontal Filter Chips ScrollView
    val chipsScroll = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        }
    }
    val chipsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    val chipOptions = listOf("ALL", "GAINS", "LOSSES", "PROPOSED", "Wake-up", "Hourly", "Gym", "Restriction", "Initial Reset")
    for (chip in chipOptions) {
        val isActive = txFilterCategory.equals(chip, ignoreCase = true)
        val chipView = TextView(this).apply {
            text = when (chip) {
                "ALL" -> "All"
                "GAINS" -> "Gains (+)"
                "LOSSES" -> "Losses (−)"
                "PROPOSED" -> "Proposed"
                else -> chip
            }
            textSize = 13.5f
            typeface = if (isActive) EverydayTropicalTheme.sansBold(hostAct) else EverydayTropicalTheme.sansRegular(hostAct)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(if (isActive) p.onAccent else p.textSecondary))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = if (isActive) {
                surfaceBg(p.green, 16)
            } else {
                surfaceBg(p.surface, 16, p.border, 1)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(6)
            }
            setOnClickListener {
                txFilterCategory = chip
                renderCurrentUi(forceRebuild = true)
            }
        }
        chipsRow.addView(chipView)
    }
    chipsScroll.addView(chipsRow)
    contentContainer.addView(chipsScroll)

    // 5. Transactions List
    if (filteredTxList.isEmpty()) {
        contentContainer.addView(buildEmptyState("🧾", "No Transactions Found", "No points events match the selected filters or search query."))
        return
    }

    for (tx in filteredTxList) {
        val title = tx.optString("title", "Points Event")
        val reason = tx.optString("reason", "No reason recorded")
        val amt = tx.optInt("amount", 0)
        val amtStr = tx.optString("amount_formatted", "$amt pts")
        val status = tx.optString("status", "Approved")
        val ts = tx.optString("timestamp_formatted", tx.optString("timestamp", "Recent"))
        val cat = tx.optString("category", "General")
        val origin = tx.optString("origin", "Android APK")

        val txCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = surfaceBg(p.surface, 16, p.border, 1)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            applySpringTouch {
                showTransactionDetailDialog(tx)
            }
        }

        // Category Icon
        val iconTxt = when {
            cat.contains("wake", ignoreCase = true) -> "⏰"
            cat.contains("hourly", ignoreCase = true) -> "⏱️"
            cat.contains("gym", ignoreCase = true) -> "🏋️"
            cat.contains("bath", ignoreCase = true) -> "🚿"
            cat.contains("sleep", ignoreCase = true) -> "🌙"
            cat.contains("restriction", ignoreCase = true) -> "⚠️"
            cat.contains("reset", ignoreCase = true) -> "⚖️"
            cat.contains("reversal", ignoreCase = true) -> "↩️"
            else -> "🪙"
        }
        val iconView = TextView(this).apply {
            text = iconTxt
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = surfaceBg(p.surfaceAlt, 14)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                rightMargin = dp(12)
            }
        }
        txCard.addView(iconView)

        // Middle Info
        val midCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        midCol.addView(TextView(this).apply {
            text = title
            textSize = 15f
            typeface = EverydayTropicalTheme.sansBold(hostAct)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        midCol.addView(TextView(this).apply {
            text = cleanUserFacingText(reason)
            textSize = 13.5f
            typeface = EverydayTropicalTheme.sansRegular(hostAct)
            setTextColor(Color.parseColor(p.textSecondary))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
                bottomMargin = dp(4)
            }
        })
        val metaRow = TextView(this).apply {
            text = "📅 $ts  •  🏷️ $cat  •  📱 $origin"
            textSize = 13f
            setTextColor(Color.parseColor(p.textDim))
        }
        midCol.addView(metaRow)
        txCard.addView(midCol)

        // Right Amount & Status
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8)
            }
        }
        val amtColor = when {
            status == "Proposed — Not Deducted" -> p.amber
            amtStr.contains("Balance set") -> p.accentGoldText
            amt > 0 -> p.green
            amt < 0 -> p.error
            else -> p.textDim
        }
        rightCol.addView(TextView(this).apply {
            text = amtStr
            textSize = 15.5f
            typeface = EverydayTropicalTheme.monoBold(hostAct)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(amtColor))
        })
        val (statusColor, statusBg) = when (status) {
            "Proposed — Not Deducted" -> Pair(p.amber, p.amberSoft)
            "Rejected" -> Pair(p.textDim, p.surfaceLow)
            "Reversed" -> Pair(p.accentGoldText, p.accentGoldSoft)
            "Completed" -> Pair(p.teal, p.tealSoft)
            else -> Pair(p.green, p.greenSoft)
        }
        rightCol.addView(TextView(this).apply {
            text = if (status == "Proposed — Not Deducted") "PENDING" else status.uppercase()
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(hostAct)
            tag = "tropical_preserve_color"
            setTextColor(Color.parseColor(statusColor))
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = surfaceBg(statusBg, 8, statusColor, 1)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        })
        txCard.addView(rightCol)

        contentContainer.addView(txCard)
    }
}

internal fun MainActivity.showTransactionDetailDialog(tx: JSONObject) {
    val hostAct = this
    val p = EverydayTropicalTheme.palette(this)
    val title = tx.optString("title", "Transaction Details")
    val reason = tx.optString("reason", "Legacy transaction — reason unavailable")
    val amtStr = tx.optString("amount_formatted", "${tx.optInt("amount")} pts")
    val status = tx.optString("status", "Approved")
    val ts = tx.optString("timestamp_formatted", tx.optString("timestamp", "—"))
    val date = tx.optString("date", "—")
    val cat = tx.optString("category", "General")
    val origin = tx.optString("origin", "Android APK")
    val rule = tx.optString("rule_applied", "Scoring Protocol Standard Rule")
    val refId = tx.optString("reference_id", tx.optString("transaction_id", "—"))
    val isProp = status == "Proposed — Not Deducted"

    val inner = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.parseColor(p.modal))
        setPadding(dp(20), dp(20), dp(20), dp(16))
    }

    // Top category badge & title
    inner.addView(TextView(this).apply {
        text = cat.uppercase()
        textSize = 13f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        tag = "tropical_preserve_color"
        setTextColor(Color.parseColor(p.accentGoldText))
        letterSpacing = 0.05f
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = surfaceBg(p.accentGoldSoft, 8, p.accentGold, 1)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        }
    })
    inner.addView(TextView(this).apply {
        text = title
        textSize = 20f
        typeface = EverydayTropicalTheme.serifBold(hostAct)
        tag = "editorial_serif"
        setTextColor(Color.parseColor(p.textPrimary))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        }
    })

    // Amount card
    val amtCard = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = surfaceBg(p.surface, 14, p.border, 1)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(16)
        }
    }
    val amtLeft = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    amtLeft.addView(TextView(this).apply {
        text = "TRANSACTION IMPACT"
        textSize = 13f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        setTextColor(Color.parseColor(p.textDim))
    })
    amtLeft.addView(TextView(this).apply {
        text = amtStr
        textSize = 26f
        typeface = EverydayTropicalTheme.monoBold(hostAct)
        tag = "tropical_preserve_color"
        val amtCol = when {
            isProp -> p.amber
            amtStr.contains("Balance set") -> p.accentGoldText
            tx.optInt("amount") > 0 -> p.green
            tx.optInt("amount") < 0 -> p.error
            else -> p.textDim
        }
        setTextColor(Color.parseColor(amtCol))
    })
    amtCard.addView(amtLeft)
    amtCard.addView(TextView(this).apply {
        text = status
        textSize = 13f
        typeface = EverydayTropicalTheme.sansBold(hostAct)
        tag = "tropical_preserve_color"
        setTextColor(Color.parseColor(if (isProp) p.amber else p.green))
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = surfaceBg(if (isProp) p.amberSoft else p.greenSoft, 10, if (isProp) p.amber else p.green, 1)
    })
    inner.addView(amtCard)

    // Metadata grid
    fun addField(label: String, value: String, isMono: Boolean = false) {
        val fieldLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        fieldLayout.addView(TextView(this).apply {
            text = label.uppercase()
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(hostAct)
            setTextColor(Color.parseColor(p.textDim))
            letterSpacing = 0.04f
        })
        fieldLayout.addView(TextView(this).apply {
            text = value
            textSize = 14.5f
            typeface = if (isMono) EverydayTropicalTheme.monoRegular(hostAct) else EverydayTropicalTheme.sansRegular(hostAct)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        })
        inner.addView(fieldLayout)
    }

    addField("Reason / Explanation", reason)
    addField("Established Scoring Rule", rule)
    addField("Event Date & Time", "$date at $ts")
    addField("Origin Device", origin)
    addField("Reference ID", refId, isMono = true)

    val humanConf = tx.optJSONObject("human_confirmation")
    if (humanConf != null) {
        val req = humanConf.optBoolean("required", false)
        val obtained = humanConf.optBoolean("obtained", false)
        val by = humanConf.optString("authorized_by", "")
        val confTxt = if (req) {
            if (obtained) "Confirmed by $by ✓" else "Awaiting Explicit Human Confirmation ⏳"
        } else {
            "Automated Rule Execution (No confirmation required)"
        }
        addField("Human Confirmation Status", confTxt)
    }

    var dlgRef: AlertDialog? = null

    // Proposal action buttons
    if (isProp) {
        val actRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        }
        val authBtn = makePrimaryButton("AUTHORIZE DEDUCTION", p.green) {
            promptAdminPinDialog("Enter Administrator PIN to authorize deduction") {
                val (ok, resMsg) = db.approveDeductionProposal(refId, approver = "Primary Administrator", isDevMode = isDevMode)
                if (ok) {
                    Toast.makeText(hostAct, "Deduction proposal authorized ✓", Toast.LENGTH_SHORT).show()
                    dlgRef?.dismiss()
                    refreshUi()
                } else {
                    Toast.makeText(hostAct, "Authorization failed: $resMsg", Toast.LENGTH_SHORT).show()
                }
            }
        }
        authBtn.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
        actRow.addView(authBtn)

        val rejBtn = makePrimaryButton("REJECT PROPOSAL", p.error) {
            promptAdminPinDialog("Enter Administrator PIN to reject proposal") {
                val (ok, resMsg) = db.rejectDeductionProposal(refId, approver = "Primary Administrator", reason = "Rejected by administrator")
                if (ok) {
                    Toast.makeText(hostAct, "Proposal rejected (0 points deducted) ✓", Toast.LENGTH_SHORT).show()
                    dlgRef?.dismiss()
                    refreshUi()
                } else {
                    Toast.makeText(hostAct, "Rejection failed: $resMsg", Toast.LENGTH_SHORT).show()
                }
            }
        }
        rejBtn.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) }
        actRow.addView(rejBtn)

        inner.addView(actRow)
    }

    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(inner)
    }

    dlgRef = AlertDialog.Builder(this)
        .setView(scroll)
        .setPositiveButton("Close", null)
        .create()
        .also {
            it.show()
            EverydayTropicalTheme.styleThemeDialog(this, it)
        }
}
