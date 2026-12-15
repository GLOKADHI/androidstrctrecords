@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Dedicated secondary Settings page for Wake-Up & Verification -> Face Registration.
 * Uses the StrictRecords forest-green, mint, and gold design system with a clean back header
 * and no duplicate bottom navigation bar.
 */
class WakeUpFaceSettingsActivity : AppCompatActivity() {

    private lateinit var contentContainer: LinearLayout
    private var privacyExpanded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#07180E"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Secondary page header with Back arrow and title
        root.addView(
            StrictRecordsDesignSystem.srPageHeader(
                context = this,
                title = "Face Registration",
                subtitle = "Wake-Up & Verification",
                onBack = { finish() }
            )
        )

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, dp(12), pad, dp(24))
        }
        scroll.addView(contentContainer)
        root.addView(scroll)
        setContentView(root)
        renderContent()
    }

    override fun onResume() {
        super.onResume()
        renderContent()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FaceRegistrationActivity.REQUEST_CODE) {
            renderContent()
        }
    }

    private fun renderContent() {
        contentContainer.removeAllViews()
        val authState = FaceTemplateStore.resolveAuthoritativeState(this)
        val pub = FaceTemplateStore.getPublicStatus(this)
        val email = FirebaseAuthManager.currentUserEmail(this).ifBlank { "Not signed in" }
        val userId = FaceTemplateStore.currentUserId(this)
        val camPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasFrontCam = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
        val camLabel = when {
            !hasFrontCam -> "Front camera unavailable"
            !camPerm -> "Permission required"
            else -> "Ready (Permission granted)"
        }

        val (statusText, statusTone) = when (authState) {
            FaceTemplateStore.EnrollmentState.ENROLLED -> "Enrolled" to StrictRecordsDesignSystem.StatusTone.SUCCESS
            FaceTemplateStore.EnrollmentState.SYNC_PENDING -> "Sync Pending" to StrictRecordsDesignSystem.StatusTone.WARNING
            FaceTemplateStore.EnrollmentState.ENROLLMENT_PENDING -> "Enrollment Pending" to StrictRecordsDesignSystem.StatusTone.INFO
            FaceTemplateStore.EnrollmentState.REVOKED -> "Revoked" to StrictRecordsDesignSystem.StatusTone.ERROR
            FaceTemplateStore.EnrollmentState.ENROLLMENT_ERROR -> "Status Unavailable" to StrictRecordsDesignSystem.StatusTone.ERROR
            FaceTemplateStore.EnrollmentState.NOT_ENROLLED -> "Not Enrolled" to StrictRecordsDesignSystem.StatusTone.WARNING
        }

        // Main status card
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(16)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#0F291C"))
                setStroke(dp(1), Color.parseColor("#214B2F"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(this).apply {
            text = "Face Profile Status"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = EverydayTropicalTheme.serifBold(this@WakeUpFaceSettingsActivity)
            setTextColor(Color.parseColor("#E4EDE4"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(StrictRecordsDesignSystem.srStatusBadge(this, statusText, statusTone))
        card.addView(headerRow)

        card.addView(TextView(this).apply {
            text = when (authState) {
                FaceTemplateStore.EnrollmentState.ENROLLED ->
                    "Your encrypted face template is active and synchronized for Wake-Up Verification."
                FaceTemplateStore.EnrollmentState.SYNC_PENDING ->
                    "Your encrypted face template is saved locally and ready for Wake-Up Verification. Cloud acknowledgement is pending."
                FaceTemplateStore.EnrollmentState.REVOKED ->
                    "Your previous face profile was revoked. Enroll a new face profile to resume Wake-Up Verification."
                FaceTemplateStore.EnrollmentState.ENROLLMENT_ERROR ->
                    "Unable to confirm backend enrollment status right now. Retry synchronization when online."
                else ->
                    "Register your face profile once so StrictRecords can verify your identity during morning Wake-Up Verification."
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#91A99A"))
            setPadding(0, dp(8), 0, dp(12))
        })

        addInfoRow(card, "Account", "$email ($userId)")
        addInfoRow(card, "Registration Date", if (pub.enrolled && pub.registeredAtIso.isNotBlank()) pub.registeredAtIso.take(19).replace("T", " ") else "Not registered")
        addInfoRow(card, "Last Synchronization", if (pub.backendConfirmed) "Server acknowledged" else if (pub.enrolled) "Pending cloud sync" else "Not synced")
        addInfoRow(card, "Camera Availability", camLabel)
        addInfoRow(
            card,
            "Template Status",
            if (pub.enrolled) "AES-256-GCM Protected (${pub.frameCount} samples · ${pub.templateSha256Prefix.take(8)})" else "No active template"
        )
        contentContainer.addView(card)

        // State-appropriate actions
        when (authState) {
            FaceTemplateStore.EnrollmentState.NOT_ENROLLED,
            FaceTemplateStore.EnrollmentState.REVOKED,
            FaceTemplateStore.EnrollmentState.ENROLLMENT_PENDING -> {
                contentContainer.addView(
                    TropicalDesignComponents.primaryButton(this, "Register Face", useGold = true) {
                        confirmConsentAndLaunchRegistration(replaceExisting = false)
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(10) }
                    }
                )
            }
            FaceTemplateStore.EnrollmentState.ENROLLED,
            FaceTemplateStore.EnrollmentState.SYNC_PENDING -> {
                contentContainer.addView(
                    TropicalDesignComponents.primaryButton(this, "Re-register Face", useGold = true) {
                        AlertDialog.Builder(this)
                            .setTitle("Re-register Face Profile?")
                            .setMessage("This will replace your current encrypted face template with a newly captured profile for your account.")
                            .setPositiveButton("Continue") { _, _ ->
                                confirmConsentAndLaunchRegistration(replaceExisting = true)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(10) }
                    }
                )
                contentContainer.addView(
                    TropicalDesignComponents.destructiveButton(this, "Remove Face Profile") {
                        AlertDialog.Builder(this)
                            .setTitle("Remove Face Profile?")
                            .setMessage("Removing your face profile disables Wake-Up Verification until you enroll again. Audit logs are preserved.")
                            .setPositiveButton("Remove") { _, _ ->
                                Thread {
                                    val (ok, msg) = FaceTemplateStore.deleteOnBackendAndLocal(
                                        this,
                                        adminPin = "",
                                        actor = "student_self_service"
                                    )
                                    runOnUiThread {
                                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                                        if (ok) renderContent()
                                    }
                                }.start()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(14) }
                    }
                )
            }
            FaceTemplateStore.EnrollmentState.ENROLLMENT_ERROR -> {
                contentContainer.addView(
                    TropicalDesignComponents.primaryButton(this, "Retry Status Check", useGold = false) {
                        renderContent()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(14) }
                    }
                )
            }
        }

        // Expandable privacy & technical info
        val privacyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(14)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#0B2016"))
                setStroke(dp(1), Color.parseColor("#1D3E2A"))
            }
        }
        val privacyHeader = TextView(this).apply {
            text = if (privacyExpanded) "Privacy & Technical Details  ▲" else "Privacy & Technical Details  ▼"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = EverydayTropicalTheme.sansBold(this@WakeUpFaceSettingsActivity)
            setTextColor(Color.parseColor("#B5E7A0"))
            setOnClickListener {
                privacyExpanded = !privacyExpanded
                renderContent()
            }
        }
        privacyCard.addView(privacyHeader)
        if (privacyExpanded) {
            privacyCard.addView(TextView(this).apply {
                text = "• Biometric templates are encrypted at rest with AndroidKeyStore AES-256-GCM.\n" +
                    "• Raw face photographs are never uploaded to public storage or exposed to unrelated accounts.\n" +
                    "• Each enrollment is bound to your authenticated student account and logged for audit.\n" +
                    "• Authorized Admin Portal controls and audit visibility remain preserved."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(Color.parseColor("#91A99A"))
                setPadding(0, dp(8), 0, 0)
            })
        }
        contentContainer.addView(privacyCard)
    }

    private fun confirmConsentAndLaunchRegistration(replaceExisting: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("Face Registration Consent")
            .setMessage(
                "StrictRecords uses your front camera to generate an encrypted biometric template solely for Wake-Up Verification on your account. Raw photos are not shared publicly.\n\nDo you consent to proceed?"
            )
            .setPositiveButton("I Consent") { _, _ ->
                startActivityForResult(
                    Intent(this, FaceRegistrationActivity::class.java).apply {
                        if (replaceExisting) {
                            putExtra(FaceRegistrationActivity.EXTRA_ADMIN_REPLACE_AUTHORIZED, true)
                            putExtra(FaceRegistrationActivity.EXTRA_REPLACE_REASON, "Student-confirmed face profile re-registration from Settings")
                        }
                    },
                    FaceRegistrationActivity.REQUEST_CODE
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addInfoRow(parent: LinearLayout, label: String, value: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#6F8877"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.44f)
        })
        row.addView(TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#E4EDE4"))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.56f)
        })
        parent.addView(row)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
