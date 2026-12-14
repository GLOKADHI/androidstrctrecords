@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.UUID

/**
 * Authoritative Bottom Sheet Dialog for claiming YouTube Rewards.
 *
 * Implements:
 * - Authoritative score display (Confirmed points vs Required points)
 * - Strict Policy State Machine (POLICY_VERIFIED, POLICY_STALE, POLICY_UNAVAILABLE)
 * - Step-by-step Claim State Machine:
 *     READY TO CLAIM -> CLAIM SUBMITTING -> CLAIM APPROVED -> ENTITLEMENT CREATED ->
 *     BROWSER SYNC PENDING -> REWARD ACTIVE (or CLAIM FAILED with retry)
 * - Safe Idempotent Claim Transaction with unique claim_request_id
 * - Hard gate: Never claims points reward if score < 80 or policy != POLICY_VERIFIED
 */
class YouTubeRewardClaimBottomSheet(
    private val context: Context,
    private val isScheduled: Boolean,
    private val policy: YouTubeRewardManager.AuthoritativeYouTubePolicy?,
    private val policyState: YouTubeRewardManager.PolicySyncState,
    private val onClaimCompleted: (Boolean) -> Unit
) {

    enum class ClaimState {
        READY_TO_CLAIM,
        CLAIM_SUBMITTING,
        CLAIM_APPROVED,
        ENTITLEMENT_CREATED,
        BROWSER_SYNC_PENDING,
        REWARD_ACTIVE,
        CLAIM_FAILED
    }

    private val dialog: Dialog = Dialog(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentState: ClaimState = ClaimState.READY_TO_CLAIM
    private var lastErrorMessage: String = ""
    private var activeClaimRequestId: String = UUID.randomUUID().toString()

    // UI References
    private lateinit var tvStateBadge: TextView
    private lateinit var tvStatusMessage: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnAction: TextView
    private lateinit var btnCancel: TextView

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun surfaceBg(colorHex: String, cornerRadiusDp: Int, strokeColorHex: String? = null, strokeWidthDp: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(cornerRadiusDp).toFloat()
            if (strokeColorHex != null && strokeWidthDp > 0) {
                setStroke(dp(strokeWidthDp), Color.parseColor(strokeColorHex))
            }
        }
    }

    fun show() {
        val pal = EverydayTropicalTheme.palette(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor(pal.bg))
                cornerRadii = floatArrayOf(
                    dp(20).toFloat(), dp(20).toFloat(),
                    dp(20).toFloat(), dp(20).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setStroke(dp(1), Color.parseColor(pal.border))
            }
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }

        // 1. Top Drag Handle
        val handleBar = View(context).apply {
            background = surfaceBg(pal.border, 3)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        }
        root.addView(handleBar)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content)
        root.addView(scroll)

        // 2. Title & Type Header
        val tvTitle = TextView(context).apply {
            text = if (isScheduled) "Claim Scheduled YouTube Reward" else "Claim Points-Based YouTube Reward"
            textSize = EverydayTropicalTheme.Typography.SECTION_HEADING_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
        }
        val tvSubtitle = TextView(context).apply {
            text = if (isScheduled) {
                "Alternate-day 20-minute reward unlocked at 9:30 PM IST"
            } else {
                "Discipline score reward (Threshold: 80 confirmed points)"
            }
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(0, dp(4), 0, dp(16))
        }
        content.addView(tvTitle)
        content.addView(tvSubtitle)

        // 3. Authoritative Policy & Score Status Card
        val currentScore = policy?.pointsAccess?.currentScore ?: 0
        val requiredScore = policy?.pointsAccess?.requiredScore ?: 80
        val remaining = maxOf(0, requiredScore - currentScore)
        val scoreEligible = currentScore >= requiredScore
        val penaltiesActive = policy?.tamperingPenalties?.effectiveLockActive ?: false

        val statsCard = TropicalDesignComponents.standardCard(context, paddingDp = 16f, cornerDp = 14f, bottomMarginDp = 14f)

        // Policy Sync Status Row
        val policyRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val policyLabel = TextView(context).apply {
            text = "Authoritative Policy"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val (badgeLabel, badgeTone) = when (policyState) {
            YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED -> "✓ Verified" to TropicalDesignComponents.BadgeTone.SUCCESS
            YouTubeRewardManager.PolicySyncState.POLICY_STALE -> "Stale" to TropicalDesignComponents.BadgeTone.WARNING
            YouTubeRewardManager.PolicySyncState.POLICY_UNAVAILABLE -> "Unavailable" to TropicalDesignComponents.BadgeTone.ERROR
            else -> "Syncing…" to TropicalDesignComponents.BadgeTone.GOLD
        }
        policyRow.addView(policyLabel)
        policyRow.addView(TropicalDesignComponents.statusIndicator(context, badgeLabel, badgeTone))
        statsCard.addView(policyRow)

        // Confirmed Score Breakdown
        val scoreRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val scoreTitle = TextView(context).apply {
            text = "Confirmed Discipline Score:"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val scoreValue = TextView(context).apply {
            text = "$currentScore / $requiredScore pts"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.monoBold(context)
            setTextColor(Color.parseColor(if (scoreEligible) pal.green else pal.amber))
        }
        scoreRow.addView(scoreTitle)
        scoreRow.addView(scoreValue)
        statsCard.addView(scoreRow)

        if (!isScheduled) {
            val remainingText = TextView(context).apply {
                text = if (scoreEligible) {
                    "✓ Threshold satisfied (≥ 80 points confirmed)"
                } else {
                    "Remaining points needed: $remaining pts"
                }
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(if (scoreEligible) pal.green else pal.error))
                setPadding(0, dp(6), 0, 0)
            }
            statsCard.addView(remainingText)
        } else {
            val schedEligible = policy?.scheduledAccess?.canClaimScheduled ?: false
            val schedText = TextView(context).apply {
                text = if (schedEligible) {
                    "✓ Scheduled reward is currently unlocked and eligible to claim."
                } else {
                    "Scheduled reward unlocks every 2 calendar days at 9:30 PM IST."
                }
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(if (schedEligible) pal.green else pal.textSecondary))
                setPadding(0, dp(6), 0, 0)
            }
            statsCard.addView(schedText)
        }

        if (penaltiesActive) {
            val penaltyWarning = TextView(context).apply {
                text = "Anti-Tampering Penalty Active: ${policy?.tamperingPenalties?.effectiveLockReason ?: "Access locked"}"
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(pal.error))
                setPadding(0, dp(8), 0, 0)
            }
            statsCard.addView(penaltyWarning)
        }

        content.addView(statsCard)

        // 4. Session Allowance & Protection Notice
        val disclosureCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = TropicalDesignComponents.cardDrawable(context, fillHex = pal.surfaceAlt, strokeHex = pal.border, cornerDp = 14f)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }
        disclosureCard.addView(TextView(context).apply {
            text = "Reward Allowance & Scope"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.accentGold))
        })
        disclosureCard.addView(TextView(context).apply {
            text = "• Allowance: Exactly 20 minutes (1200 seconds) from activation.\n• Sync: Synchronized across Windows PC and registered browser extensions.\n• PiP: Picture-in-Picture permitted while reward entitlement is active.\n• Extension: Tampering with browser extensions incurs a 72-hour penalty."
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(6), 0, 0)
        })
        content.addView(disclosureCard)

        // 5. Claim State Machine Status Display
        val stateRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = TropicalDesignComponents.cardDrawable(context, fillHex = pal.surfaceSolid, strokeHex = pal.border, cornerDp = 12f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            }
        }
        progressBar = ProgressBar(context).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                rightMargin = dp(10)
            }
        }
        tvStateBadge = TextView(context).apply {
            text = "READY TO CLAIM"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.teal))
        }
        tvStatusMessage = TextView(context).apply {
            text = "Press 'Activate 20-Min Reward' to begin."
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(pal.textSecondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(10)
            }
        }
        stateRow.addView(progressBar)
        stateRow.addView(tvStateBadge)
        stateRow.addView(tvStatusMessage)
        content.addView(stateRow)

        // 6. Action Button & Cancel Row
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        btnCancel = TextView(context).apply {
            text = "Cancel"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.textPrimary))
            gravity = Gravity.CENTER
            background = TropicalDesignComponents.cardDrawable(context, fillHex = pal.surfaceAlt, strokeHex = pal.border, cornerDp = 12f)
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
            setOnClickListener { dialog.dismiss() }
        }

        btnAction = TextView(context).apply {
            text = "Activate 20-Min Reward"
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(pal.onAccent))
            gravity = Gravity.CENTER
            background = TropicalDesignComponents.cardDrawable(context, fillHex = pal.green, strokeHex = pal.green, cornerDp = 12f, strokeWidthDp = 0f)
            minimumHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f).apply {
                leftMargin = dp(8)
            }
            setOnClickListener {
                handleActionClick()
            }
        }

        btnRow.addView(btnCancel)
        btnRow.addView(btnAction)
        root.addView(btnRow)

        EverydayTropicalTheme.applyThemeTypographyAndContrast(context, root)

        dialog.setContentView(root)
        dialog.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.65f)
        }

        // Hard gate evaluation on launch
        if (!isScheduled && !scoreEligible) {
            transitionToState(ClaimState.CLAIM_FAILED, "Score $currentScore is below 80 points. Normal reward cannot be claimed.")
            btnAction.isEnabled = false
            btnAction.alpha = 0.5f
        } else if (penaltiesActive) {
            transitionToState(ClaimState.CLAIM_FAILED, "Cannot claim reward while anti-tampering penalty is active.")
            btnAction.isEnabled = false
            btnAction.alpha = 0.5f
        } else if (policyState != YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED) {
            transitionToState(ClaimState.CLAIM_FAILED, "Backend policy is not fresh/verified ($policyState).")
            btnAction.text = "Retry Policy Sync"
        }

        dialog.show()
    }

    private fun handleActionClick() {
        when (currentState) {
            ClaimState.READY_TO_CLAIM, ClaimState.CLAIM_FAILED -> {
                if (policyState != YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED) {
                    // Retry Policy Sync
                    btnAction.isEnabled = false
                    tvStatusMessage.text = "Syncing policy from backend..."
                    YouTubeRewardManager.fetchPolicy(context) { res ->
                        btnAction.isEnabled = true
                        res.onSuccess {
                            dialog.dismiss()
                            YouTubeRewardClaimBottomSheet(context, isScheduled, it, YouTubeRewardManager.currentPolicyState, onClaimCompleted).show()
                        }.onFailure {
                            transitionToState(ClaimState.CLAIM_FAILED, "Policy sync failed: ${it.message}")
                        }
                    }
                    return
                }

                // Execute Claim Transaction
                startClaimTransaction()
            }
            ClaimState.REWARD_ACTIVE -> {
                dialog.dismiss()
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/")).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(intent)
                }
            }
            else -> {
                // In progress, ignore
            }
        }
    }

    private fun startClaimTransaction() {
        transitionToState(ClaimState.CLAIM_SUBMITTING, "Submitting claim request to backend...")
        btnAction.isEnabled = false
        btnCancel.isEnabled = false

        val claimId = activeClaimRequestId

        if (isScheduled) {
            YouTubeRewardManager.claimScheduledReward(context, claimRequestId = claimId) { res ->
                res.onSuccess { json ->
                    processClaimSuccess(json)
                }.onFailure { err ->
                    transitionToState(ClaimState.CLAIM_FAILED, err.message ?: "Scheduled claim rejected by server")
                    btnAction.isEnabled = true
                    btnCancel.isEnabled = true
                }
            }
        } else {
            YouTubeRewardManager.claimPointsReward(context, claimRequestId = claimId) { res ->
                res.onSuccess { json ->
                    processClaimSuccess(json)
                }.onFailure { err ->
                    transitionToState(ClaimState.CLAIM_FAILED, err.message ?: "Points claim rejected by server")
                    btnAction.isEnabled = true
                    btnCancel.isEnabled = true
                }
            }
        }
    }

    private fun processClaimSuccess(json: org.json.JSONObject) {
        transitionToState(ClaimState.CLAIM_APPROVED, "Claim approved by server!")

        mainHandler.postDelayed({
            transitionToState(ClaimState.ENTITLEMENT_CREATED, "Entitlement active (1200s). Synchronizing...")

            mainHandler.postDelayed({
                transitionToState(ClaimState.BROWSER_SYNC_PENDING, "Reconciling browser policy...")

                mainHandler.postDelayed({
                    transitionToState(ClaimState.REWARD_ACTIVE, "YouTube Reward Active for 20 minutes!")
                    val pal = EverydayTropicalTheme.palette(context)
                    btnAction.isEnabled = true
                    btnAction.text = "Open YouTube"
                    btnAction.background = surfaceBg(pal.green, 12)
                    btnAction.setTextColor(Color.parseColor(pal.onAccent))
                    btnCancel.isEnabled = true
                    btnCancel.text = "Done"
                    onClaimCompleted(true)
                }, 500)
            }, 500)
        }, 500)
    }

    private fun transitionToState(state: ClaimState, message: String) {
        currentState = state
        lastErrorMessage = message
        val pal = EverydayTropicalTheme.palette(context)

        when (state) {
            ClaimState.READY_TO_CLAIM -> {
                progressBar.visibility = View.GONE
                tvStateBadge.text = "READY TO CLAIM"
                tvStateBadge.setTextColor(Color.parseColor(pal.teal))
                tvStatusMessage.text = message
                btnAction.text = "Activate 20-Min Reward"
            }
            ClaimState.CLAIM_SUBMITTING -> {
                progressBar.visibility = View.VISIBLE
                tvStateBadge.text = "CLAIM SUBMITTING"
                tvStateBadge.setTextColor(Color.parseColor(pal.amber))
                tvStatusMessage.text = message
                btnAction.text = "Submitting…"
            }
            ClaimState.CLAIM_APPROVED -> {
                progressBar.visibility = View.VISIBLE
                tvStateBadge.text = "CLAIM APPROVED"
                tvStateBadge.setTextColor(Color.parseColor(pal.green))
                tvStatusMessage.text = message
            }
            ClaimState.ENTITLEMENT_CREATED -> {
                progressBar.visibility = View.VISIBLE
                tvStateBadge.text = "ENTITLEMENT CREATED"
                tvStateBadge.setTextColor(Color.parseColor(pal.green))
                tvStatusMessage.text = message
            }
            ClaimState.BROWSER_SYNC_PENDING -> {
                progressBar.visibility = View.VISIBLE
                tvStateBadge.text = "BROWSER SYNC"
                tvStateBadge.setTextColor(Color.parseColor(pal.teal))
                tvStatusMessage.text = message
            }
            ClaimState.REWARD_ACTIVE -> {
                progressBar.visibility = View.GONE
                tvStateBadge.text = "REWARD ACTIVE"
                tvStateBadge.setTextColor(Color.parseColor(pal.green))
                tvStatusMessage.text = message
            }
            ClaimState.CLAIM_FAILED -> {
                progressBar.visibility = View.GONE
                tvStateBadge.text = "CLAIM FAILED"
                tvStateBadge.setTextColor(Color.parseColor(pal.error))
                tvStatusMessage.text = message
                btnAction.text = "Retry Claim"
                btnAction.background = surfaceBg(pal.error, 12)
                btnAction.setTextColor(Color.parseColor(pal.onAccent))
            }
        }
    }
}
