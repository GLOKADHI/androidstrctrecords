@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Botanical Cloud Sync Status Card & Easy Login Modal for Firebase Cloud Firestore.
 * Never prompts Android users for API keys, Project IDs, or App IDs: client configuration
 * is resolved automatically from `google-services.json`, BuildConfig, or the paired PC backend.
 */
object FirebaseCloudSettingsUi {

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun inputField(
        context: Context,
        pal: EverydayTropicalTheme.TropicalPalette,
        hintText: String,
        initialValue: String,
        isPassword: Boolean = false
    ): EditText {
        return EditText(context).apply {
            hint = hintText
            setText(initialValue)
            textSize = 13.5f
            setTextColor(Color.parseColor(pal.textPrimary))
            setHintTextColor(Color.parseColor(pal.textDim))
            inputType = if (isPassword) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            setPadding(dp(context, 12f), dp(context, 10f), dp(context, 12f), dp(context, 10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 12f).toFloat()
                setColor(Color.parseColor(pal.elevated))
                setStroke(dp(context, 1f), Color.parseColor(pal.border))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 10f) }
        }
    }

    fun buildStatusSummaryCard(
        context: Context,
        onConfiguredOrSynced: () -> Unit
    ): LinearLayout {
        val pal = EverydayTropicalTheme.palette(context)
        val db = StrictRecordsLocalDb.getInstance(context)
        val configured = FirebaseConfig.isConfigured(context)
        val enabled = FirebaseConfig.isCloudSyncEnabled(context)
        val signedIn = FirebaseAuthManager.isSignedIn(context)
        val userEmail = FirebaseAuthManager.currentUserEmail(context)
        val lastSync = db.getConfigValue("firebase_last_sync_at", "Never")
        val pendingCount = runCatching { SupabaseOutboxStore.getPendingCount(db) }.getOrDefault(0)

        val isHealthy = configured && enabled && signedIn

        val card = TropicalDesignComponents.standardCard(
            context = context,
            accentGoldBorder = !isHealthy
        ).apply {
            tag = "firebase_cloud_sync_card"
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8f) }
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(context, 8f)
            }
        }
        titleCol.addView(TextView(context).apply {
            text = "Firebase Cloud Sync"
            textSize = 15f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        titleCol.addView(TextView(context).apply {
            text = when {
                isHealthy && userEmail.isNotBlank() -> "Signed in as $userEmail"
                isHealthy -> "Quick Cloud Sync active"
                else -> "Sign in to sync points, schedules & sessions across devices"
            }
            textSize = 12f
            setTextColor(Color.parseColor(pal.textSecondary))
        })
        headerRow.addView(titleCol)

        val (badgeLabel, tone) = when {
            isHealthy -> GoogleSignInCoordinator.FirebaseLoginState.FIREBASE_SESSION_ESTABLISHED.label to TropicalDesignComponents.BadgeTone.SUCCESS
            signedIn -> GoogleSignInCoordinator.FirebaseLoginState.OFFLINE.label to TropicalDesignComponents.BadgeTone.WARNING
            else -> GoogleSignInCoordinator.getCurrentState().label to TropicalDesignComponents.BadgeTone.GOLD
        }
        headerRow.addView(TropicalDesignComponents.statusIndicator(context, badgeLabel, tone))
        card.addView(headerRow)

        card.addView(TextView(context).apply {
            text = "Last cloud sync: $lastSync · Cloud outbox queue: $pendingCount"
            textSize = 11.5f
            setTextColor(Color.parseColor(pal.textDim))
            setPadding(0, 0, 0, dp(context, 10f))
        })

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        btnRow.addView(
            TropicalDesignComponents.primaryButton(
                context = context,
                label = if (isHealthy) "Account" else "Sign In",
                useGold = !isHealthy
            ) {
                showConfigDialog(context, onConfiguredOrSynced)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (isHealthy) rightMargin = dp(context, 8f)
                }
            }
        )
        if (isHealthy) {
            btnRow.addView(
                TropicalDesignComponents.secondaryButton(
                    context = context,
                    label = "Sync Now",
                    accentGold = true
                ) {
                    Toast.makeText(context, "Syncing with Cloud Firestore…", Toast.LENGTH_SHORT).show()
                    Thread({
                        val ok = FirebaseFirestoreSyncEngine.syncNowBlocking(context, "manual_ui")
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(
                                context,
                                if (ok) "Cloud data synced ✓" else "Sync queued for next connection",
                                Toast.LENGTH_LONG
                            ).show()
                            onConfiguredOrSynced()
                        }
                    }, "Firebase-ManualSync").start()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
        }
        card.addView(btnRow)
        return card
    }

    fun showConfigDialog(context: Context, onSaved: () -> Unit = {}) {
        val pal = EverydayTropicalTheme.palette(context)
        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
        }

        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18f), dp(context, 18f), dp(context, 18f), dp(context, 18f))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 20f).toFloat()
                setColor(Color.parseColor(pal.surfaceSolid))
                setStroke(dp(context, 1.25f), Color.parseColor(pal.borderFocus))
            }
        }

        val signedIn = FirebaseAuthManager.isSignedIn(context)
        val currentEmail = FirebaseAuthManager.currentUserEmail(context)

        outer.addView(TextView(context).apply {
            text = if (signedIn) "Cloud Sync Account" else "Easy Cloud Sign In"
            textSize = 17.5f
            typeface = EverydayTropicalTheme.serifBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
        })
        outer.addView(TextView(context).apply {
            text = if (signedIn) {
                if (currentEmail.isNotBlank()) "Signed in as $currentEmail" else "Connected via 1-tap Quick Sync"
            } else {
                "Sign in once with your email and password, or continue with 1-Tap Quick Sync. No manual API keys needed."
            }
            textSize = 12.5f
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(0, dp(context, 4f), 0, dp(context, 14f))
        })

        val statusTv = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor(pal.amber))
            visibility = View.GONE
            setPadding(0, 0, 0, dp(context, 10f))
        }

        if (!signedIn) {
            val emailInput = inputField(context, pal, "Email address", currentEmail)
            val passInput = inputField(context, pal, "Password", "", isPassword = true)
            outer.addView(emailInput)
            outer.addView(passInput)
            outer.addView(statusTv)

            fun performLogin(useGuest: Boolean) {
                val email = emailInput.text.toString().trim()
                val pass = passInput.text.toString()
                if (!useGuest && (email.isBlank() || pass.length < 6)) {
                    statusTv.visibility = View.VISIBLE
                    statusTv.setTextColor(Color.parseColor(pal.error))
                    statusTv.text = "Enter your email and a password of at least 6 characters, or tap Quick Sync."
                    return
                }

                statusTv.visibility = View.VISIBLE
                statusTv.setTextColor(Color.parseColor(pal.amber))
                statusTv.text = "Signing in & connecting…"

                Thread({
                    // Automatically resolve project setup from bundled google-services.json or paired PC backend
                    val ready = FirebaseConfig.isConfigured(context) ||
                        FirebaseConfig.getOrInitFirebaseApp(context) != null ||
                        FirebaseConfig.tryAutoConfigureFromBackend(context)
                    if (!ready) {
                        Handler(Looper.getMainLooper()).post {
                            statusTv.setTextColor(Color.parseColor(pal.error))
                            statusTv.text = "Cloud configuration could not be initialized. Check internet or paired PC connection and try again."
                        }
                        return@Thread
                    }

                    val authRes = if (useGuest) {
                        FirebaseAuthManager.signInAnonymously(context)
                    } else {
                        val signIn = FirebaseAuthManager.signInWithPassword(context, email, pass)
                        if (signIn.success) {
                            signIn
                        } else {
                            val signInErrLower = signIn.error.lowercase()
                            val maybeMissingUser = signInErrLower.contains("no user record") ||
                                signInErrLower.contains("invalid_login_credentials") ||
                                signInErrLower.contains("supplied auth credential") ||
                                signInErrLower.contains("user-not-found")
                            if (maybeMissingUser) {
                                val signUpRes = FirebaseAuthManager.signUp(context, email, pass)
                                if (!signUpRes.success && signUpRes.error.lowercase().contains("already in use")) {
                                    FirebaseAuthManager.AuthResult(
                                        false,
                                        error = "Incorrect password for $email. Check password or tap Forgot Password."
                                    )
                                } else {
                                    signUpRes
                                }
                            } else {
                                signIn
                            }
                        }
                    }

                    if (authRes.success) {
                        FirebaseRealtimeSyncClient.reconcileConnectionState(context)
                        FirebaseRecoverySyncWorker.schedulePeriodicRecovery(context)
                        FirebaseFirestoreSyncEngine.seedInitialLocalSyncBackfill(context)
                        FirebaseFirestoreSyncEngine.syncNowBlocking(context, "easy_login")
                    }

                    Handler(Looper.getMainLooper()).post {
                        if (authRes.success) {
                            Toast.makeText(context, "Cloud sync signed in ✓", Toast.LENGTH_LONG).show()
                            runCatching { dialog.dismiss() }
                            onSaved()
                        } else {
                            statusTv.setTextColor(Color.parseColor(pal.error))
                            statusTv.text = authRes.error.ifBlank { "Sign-in could not complete" }
                        }
                    }
                }, "Firebase-EasyLogin").start()
            }

            outer.addView(
                TropicalDesignComponents.primaryButton(context, "Continue with Google (Firebase)", useGold = false) {
                    val hostActivity = context as? Activity
                    if (hostActivity == null) {
                        statusTv.visibility = View.VISIBLE
                        statusTv.setTextColor(Color.parseColor(pal.error))
                        statusTv.text = "Google Sign-In requires an active screen context."
                        return@primaryButton
                    }
                    statusTv.visibility = View.VISIBLE
                    statusTv.setTextColor(Color.parseColor(pal.amber))
                    statusTv.text = GoogleSignInCoordinator.FirebaseLoginState.CONNECTING_TO_GOOGLE.label + "…"
                    GoogleSignInCoordinator.startGoogleSignIn(hostActivity) { authRes ->
                        if (authRes.success) {
                            Thread({
                                FirebaseRealtimeSyncClient.reconcileConnectionState(context)
                                FirebaseRecoverySyncWorker.schedulePeriodicRecovery(context)
                                FirebaseFirestoreSyncEngine.seedInitialLocalSyncBackfill(context)
                                FirebaseFirestoreSyncEngine.syncNowBlocking(context, "google_login")
                            }, "Firebase-GoogleSync").start()
                            Toast.makeText(
                                context,
                                "${GoogleSignInCoordinator.FirebaseLoginState.FIREBASE_SESSION_ESTABLISHED.label} ✓",
                                Toast.LENGTH_LONG
                            ).show()
                            runCatching { dialog.dismiss() }
                            onSaved()
                        } else {
                            statusTv.setTextColor(Color.parseColor(pal.error))
                            statusTv.text = "${GoogleSignInCoordinator.getCurrentState().label}: ${authRes.error}"
                        }
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(context, 8f) }
                }
            )
            outer.addView(
                TropicalDesignComponents.primaryButton(context, "Sign In / Create Account", useGold = true) {
                    performLogin(useGuest = false)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(context, 8f) }
                }
            )
            outer.addView(
                TropicalDesignComponents.secondaryButton(context, "Quick Guest Sync (1-Tap)", accentGold = false) {
                    performLogin(useGuest = true)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(context, 6f) }
                }
            )
            outer.addView(
                TextView(context).apply {
                    text = "Forgot password? Send reset link"
                    textSize = 12f
                    setTextColor(Color.parseColor(pal.amber))
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 10f))
                    setOnClickListener {
                        val email = emailInput.text.toString().trim()
                        statusTv.visibility = View.VISIBLE
                        statusTv.setTextColor(Color.parseColor(pal.amber))
                        statusTv.text = "Sending password reset email…"
                        Thread({
                            FirebaseConfig.getOrInitFirebaseApp(context)
                            val resetRes = FirebaseAuthManager.sendPasswordReset(context, email)
                            Handler(Looper.getMainLooper()).post {
                                if (resetRes.success) {
                                    statusTv.setTextColor(Color.parseColor(pal.green))
                                    statusTv.text = "Password reset link sent to $email."
                                } else {
                                    statusTv.setTextColor(Color.parseColor(pal.error))
                                    statusTv.text = resetRes.error.ifBlank { "Could not send reset email." }
                                }
                            }
                        }, "Firebase-PwReset").start()
                    }
                }
            )
        }

        // Cross-network 6-Char Cloud Pair Code Join Section
        val pairHeader = TextView(context).apply {
            text = "LINK TO PC VIA 6-CHAR CLOUD CODE"
            textSize = 11f
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(0, dp(context, 10f), 0, dp(context, 6f))
        }
        val pairInput = inputField(context, pal, "Enter 6-char PC Cloud Code (e.g. A7K2MP)", "").apply {
            filters = arrayOf(android.text.InputFilter.AllCaps(), android.text.InputFilter.LengthFilter(12))
        }
        outer.addView(pairHeader)
        outer.addView(pairInput)
        outer.addView(
            TropicalDesignComponents.secondaryButton(context, "Join PC Cloud Workspace", accentGold = true) {
                val entered = pairInput.text.toString().trim()
                statusTv.visibility = View.VISIBLE
                statusTv.setTextColor(Color.parseColor(pal.amber))
                statusTv.text = "Joining PC Cloud Workspace…"
                Thread({
                    val res = FirebaseFirestoreSyncEngine.joinWorkspaceByCloudCode(context, entered)
                    Handler(Looper.getMainLooper()).post {
                        if (res.success) {
                            Toast.makeText(context, "Linked to PC Cloud Workspace ✓", Toast.LENGTH_LONG).show()
                            runCatching { dialog.dismiss() }
                            onSaved()
                        } else {
                            statusTv.setTextColor(Color.parseColor(pal.error))
                            statusTv.text = res.error.ifBlank { "Invalid Cloud Pair Code" }
                        }
                    }
                }, "Firebase-PairJoin").start()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(context, 8f) }
            }
        )

        if (signedIn) {
            outer.addView(statusTv)
            outer.addView(
                TropicalDesignComponents.primaryButton(context, "Sync Now", useGold = true) {
                    statusTv.visibility = View.VISIBLE
                    statusTv.setTextColor(Color.parseColor(pal.amber))
                    statusTv.text = "Syncing with Cloud Firestore…"
                    Thread({
                        FirebaseConfig.tryAutoConfigureFromBackend(context)
                        val ok = FirebaseFirestoreSyncEngine.syncNowBlocking(context, "account_dialog_sync")
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(
                                context,
                                if (ok) "Cloud data synced ✓" else "Sync queued for connection",
                                Toast.LENGTH_SHORT
                            ).show()
                            runCatching { dialog.dismiss() }
                            onSaved()
                        }
                    }, "Firebase-SyncDialog").start()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(context, 8f) }
                }
            )
            outer.addView(
                TropicalDesignComponents.secondaryButton(context, "Sign Out", accentGold = false) {
                    FirebaseAuthManager.signOut(context)
                    FirebaseRealtimeSyncClient.disconnect("sign_out")
                    Toast.makeText(context, "Signed out of Cloud Sync", Toast.LENGTH_SHORT).show()
                    runCatching { dialog.dismiss() }
                    onSaved()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
            )
        }

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(outer)
        }
        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val maxW = (context.resources.displayMetrics.widthPixels * 0.90f).toInt()
            setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        runCatching { dialog.show() }
    }
}
