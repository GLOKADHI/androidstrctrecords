@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Authoritative YouTube Reward Card for the Android APK.
 * Implements Part B:
 * - Real-time points status vs 80 pts requirement
 * - Alternate-day scheduled eligibility (9:30 PM Asia/Kolkata)
 * - 72h / 168h / 720h anti-tampering penalty display
 * - Extension integrity verification state
 * - Authoritative claim workflow with synchronized browser & Windows EXE authorization
 * - Picture-in-Picture (PiP) status and countdown
 */
class YouTubeRewardCard(context: Context, private val db: StrictRecordsLocalDb) : LinearLayout(context) {

    private val handler = Handler(Looper.getMainLooper())

    private val p = EverydayTropicalTheme.palette(context)

    // Views
    private val tvHeaderBadge = label(EverydayTropicalTheme.Typography.METADATA_SP, Color.parseColor(p.green), true)
    private val tvStatus = label(EverydayTropicalTheme.Typography.CARD_TITLE_SP, Color.parseColor(p.textPrimary), true)
    private val tvPointsDetail = label(EverydayTropicalTheme.Typography.SECONDARY_SP, Color.parseColor(p.textSecondary))
    private val tvScheduledDetail = label(EverydayTropicalTheme.Typography.SECONDARY_SP, Color.parseColor(p.textSecondary))
    private val penaltiesContainer = LinearLayout(context)
    private val tvExtensionStatus = label(EverydayTropicalTheme.Typography.METADATA_SP, Color.parseColor(p.textSecondary))

    // Active reward views
    private val activeContainer = LinearLayout(context)
    private val tvActiveTitle = label(EverydayTropicalTheme.Typography.CARD_TITLE_SP, Color.parseColor(p.green), true)
    private val tvActiveCountdown = label(EverydayTropicalTheme.Typography.KEY_NUMBER_SP, Color.parseColor(p.textPrimary), true)
    private val tvActiveDetail = label(EverydayTropicalTheme.Typography.SECONDARY_SP, Color.parseColor(p.textSecondary))
    private val tvPipBadge = label(EverydayTropicalTheme.Typography.METADATA_SP, Color.parseColor(p.green), true)

    // Buttons
    private val btnClaimScheduled = Button(context)
    private val btnClaimPoints = Button(context)
    private val btnOpenYouTube = Button(context)
    private val btnRefresh = Button(context)

    private var lastFetch = -20_000L
    private var fetching = false
    private var policy: YouTubeRewardManager.AuthoritativeYouTubePolicy? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            drawState()
            if (SystemClock.elapsedRealtime() - lastFetch >= 30_000L) {
                refresh()
            }
            handler.postDelayed(this, 1000L)
        }
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).toInt()

    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        typeface = if (bold) EverydayTropicalTheme.sansBold(context) else EverydayTropicalTheme.sansRegular(context)
        setLineSpacing(dp(2).toFloat(), 1f)
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(18), dp(20), dp(18), dp(18))
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(16)
        }
        background = TropicalDesignComponents.cardDrawable(
            context = context,
            fillHex = p.surfaceSolid,
            strokeHex = p.border,
            cornerDp = 16f
        )

        // Header
        tvHeaderBadge.text = "YouTube Reward Dashboard · 20 Minutes"
        addView(tvHeaderBadge)
        tvStatus.text = "Checking YouTube reward policy…"
        addView(tvStatus)

        // ── Active Tampering Penalty Box ──
        penaltiesContainer.orientation = VERTICAL
        penaltiesContainer.setPadding(dp(14), dp(12), dp(14), dp(12))
        penaltiesContainer.background = TropicalDesignComponents.cardDrawable(context, fillHex = p.errorSoft, strokeHex = p.error, cornerDp = 12f)
        penaltiesContainer.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        }
        penaltiesContainer.visibility = GONE
        addView(penaltiesContainer)

        // Points & Schedule info
        addView(tvPointsDetail)
        addView(tvScheduledDetail)
        addView(tvExtensionStatus)

        // ── Active Reward Card (Visible during active 20-min lease) ──
        activeContainer.orientation = VERTICAL
        activeContainer.setPadding(dp(16), dp(16), dp(16), dp(16))
        activeContainer.background = TropicalDesignComponents.cardDrawable(context, fillHex = p.greenSoft, strokeHex = p.green, cornerDp = 14f)
        activeContainer.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        }
        activeContainer.visibility = GONE

        tvActiveTitle.text = "YouTube Reward Activated"
        tvActiveCountdown.text = "20:00 REMAINING"
        tvActiveCountdown.typeface = EverydayTropicalTheme.monoBold(context)
        tvActiveCountdown.gravity = Gravity.CENTER_HORIZONTAL
        tvActiveDetail.text = "Authorized across your registered PC and browsers."

        tvPipBadge.text = "✓ Picture-in-Picture Authorized"
        tvPipBadge.background = TropicalDesignComponents.cardDrawable(context, fillHex = p.surfaceSolid, strokeHex = p.green, cornerDp = 8f)
        tvPipBadge.setPadding(dp(10), dp(6), dp(10), dp(6))

        activeContainer.addView(tvActiveTitle)
        activeContainer.addView(tvActiveCountdown)
        activeContainer.addView(tvActiveDetail)
        activeContainer.addView(tvPipBadge)
        addView(activeContainer)

        // ── Buttons ──
        btnClaimScheduled.text = "Claim Scheduled Reward (9:30 PM Alternate-Day)"
        btnClaimScheduled.isAllCaps = false
        btnClaimScheduled.textSize = EverydayTropicalTheme.Typography.BODY_SP
        btnClaimScheduled.typeface = EverydayTropicalTheme.sansBold(context)
        btnClaimScheduled.setTextColor(Color.parseColor(p.textPrimary))
        btnClaimScheduled.background = TropicalDesignComponents.cardDrawable(context, fillHex = p.surfaceAlt, strokeHex = p.border, cornerDp = 12f)
        btnClaimScheduled.minimumHeight = dp(48)
        btnClaimScheduled.setPadding(dp(16), dp(12), dp(16), dp(12))
        btnClaimScheduled.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        }
        addView(btnClaimScheduled)

        btnClaimPoints.text = "Claim Points Reward (Score ≥ 80)"
        btnClaimPoints.isAllCaps = false
        btnClaimPoints.textSize = EverydayTropicalTheme.Typography.BODY_SP
        btnClaimPoints.typeface = EverydayTropicalTheme.sansBold(context)
        btnClaimPoints.setTextColor(Color.parseColor(p.onAccent))
        btnClaimPoints.background = TropicalDesignComponents.cardDrawable(context, fillHex = p.green, strokeHex = p.green, cornerDp = 12f, strokeWidthDp = 0f)
        btnClaimPoints.minimumHeight = dp(48)
        btnClaimPoints.setPadding(dp(16), dp(12), dp(16), dp(12))
        btnClaimPoints.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        }
        btnClaimPoints.setOnClickListener {
            val pol = policy ?: YouTubeRewardManager.cachedPolicy
            val state = YouTubeRewardManager.currentPolicyState
            if (state == YouTubeRewardManager.PolicySyncState.POLICY_UNAVAILABLE) {
                Toast.makeText(context, "Backend YouTube policy unreachable. Tap Retry Sync.", Toast.LENGTH_SHORT).show()
                refresh()
                return@setOnClickListener
            }
            if (state != YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED || pol == null) {
                Toast.makeText(context, "Synchronizing policy with backend…", Toast.LENGTH_SHORT).show()
                refresh()
                return@setOnClickListener
            }
            val pts = pol.pointsAccess
            if (pts.currentScore < pts.requiredScore) {
                val needed = maxOf(0, pts.requiredScore - pts.currentScore)
                Toast.makeText(
                    context,
                    "Insufficient confirmed points (${pts.currentScore}/${pts.requiredScore}). You need $needed more points to unlock YouTube.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            if (pol.tamperingPenalties.effectiveLockActive) {
                Toast.makeText(context, "Cannot claim: Anti-tampering penalty active.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            openClaimBottomSheet(isScheduled = false)
        }
        addView(btnClaimPoints)

        btnClaimScheduled.setOnClickListener {
            val pol = policy ?: YouTubeRewardManager.cachedPolicy
            val state = YouTubeRewardManager.currentPolicyState
            if (state == YouTubeRewardManager.PolicySyncState.POLICY_UNAVAILABLE) {
                Toast.makeText(context, "Backend YouTube policy unreachable. Tap Retry Sync.", Toast.LENGTH_SHORT).show()
                refresh()
                return@setOnClickListener
            }
            if (state != YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED || pol == null) {
                Toast.makeText(context, "Synchronizing policy with backend…", Toast.LENGTH_SHORT).show()
                refresh()
                return@setOnClickListener
            }
            val sched = pol.scheduledAccess
            if (!sched.canClaimScheduled) {
                val msg = when {
                    sched.claimedToday -> "Scheduled reward already claimed for today."
                    !sched.isScheduledDay -> "Today is not a scheduled reward date. Next: ${sched.nextEligibleDate} at 9:30 PM IST."
                    !sched.isUnlockedNow -> "Scheduled reward unlocks at 9:30 PM IST (${sched.secondsUntilNextUnlock / 60}m remaining)."
                    else -> "Scheduled reward not available right now."
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (pol.tamperingPenalties.effectiveLockActive) {
                Toast.makeText(context, "Cannot claim: Anti-tampering penalty active.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            openClaimBottomSheet(isScheduled = true)
        }

        // Retry Sync Button
        btnRefresh.text = "Retry Policy Sync"
        btnRefresh.isAllCaps = false
        btnRefresh.textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
        btnRefresh.typeface = EverydayTropicalTheme.sansBold(context)
        btnRefresh.setTextColor(Color.parseColor(p.teal))
        btnRefresh.background = TropicalDesignComponents.cardDrawable(context, fillHex = p.tealSoft, strokeHex = p.teal, cornerDp = 12f)
        btnRefresh.minimumHeight = dp(48)
        btnRefresh.setPadding(dp(16), dp(12), dp(16), dp(12))
        btnRefresh.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        }
        btnRefresh.visibility = GONE
        btnRefresh.setOnClickListener {
            refresh()
        }
        addView(btnRefresh)

        btnOpenYouTube.text = "Open YouTube"
        btnOpenYouTube.isAllCaps = false
        btnOpenYouTube.textSize = EverydayTropicalTheme.Typography.BODY_SP
        btnOpenYouTube.typeface = EverydayTropicalTheme.sansBold(context)
        btnOpenYouTube.setTextColor(Color.parseColor(p.onAccent))
        btnOpenYouTube.background = TropicalDesignComponents.cardDrawable(context, fillHex = p.green, strokeHex = p.green, cornerDp = 12f, strokeWidthDp = 0f)
        btnOpenYouTube.minimumHeight = dp(48)
        btnOpenYouTube.setPadding(dp(16), dp(12), dp(16), dp(12))
        btnOpenYouTube.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        }
        btnOpenYouTube.visibility = GONE
        btnOpenYouTube.setOnClickListener {
            if (YouTubeRewardManager.isYouTubeActive(context)) {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/")).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(intent)
                }
            } else {
                Toast.makeText(context, "YouTube Reward is not active", Toast.LENGTH_SHORT).show()
            }
        }
        addView(btnOpenYouTube)

        // Disclosure footer
        addView(TextView(context).apply {
            text = YouTubeRewardManager.ANDROID_PLATFORM_DISCLOSURE
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textDim))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(8), 0, 0)
        })

        refresh()
    }

    private fun openClaimBottomSheet(isScheduled: Boolean) {
        val p = policy ?: YouTubeRewardManager.cachedPolicy ?: return
        val state = YouTubeRewardManager.currentPolicyState
        YouTubeRewardClaimBottomSheet(context, isScheduled, p, state) { success ->
            if (success) {
                refresh()
            }
        }.show()
    }

    private fun refresh() {
        if (fetching) return
        fetching = true
        lastFetch = SystemClock.elapsedRealtime()

        YouTubeRewardManager.fetchPolicy(context) { res ->
            fetching = false
            res.onSuccess { p ->
                policy = p
                drawState()
            }.onFailure {
                drawState()
            }
        }
    }

    private fun drawState() {
        val p = policy ?: YouTubeRewardManager.cachedPolicy
        val state = YouTubeRewardManager.currentPolicyState
        val isActive = YouTubeRewardManager.isYouTubeActive(context)
        val remSec = YouTubeRewardManager.remainingSeconds(context)

        if (isActive && remSec > 0) {
            activeContainer.visibility = VISIBLE
            btnOpenYouTube.visibility = VISIBLE
            btnClaimScheduled.visibility = GONE
            btnClaimPoints.visibility = GONE
            btnRefresh.visibility = GONE

            tvActiveCountdown.text = String.format(Locale.US, "%02d:%02d REMAINING", remSec / 60, remSec % 60)
            val expIso = p?.activeEntitlement?.expiryTimestamp
            val expDisplay = YouTubeRewardManager.expiryDisplay(expIso)
            tvActiveDetail.text = "Expires at $expDisplay · BROWSER_AUTHORIZED · Synchronized across PC & Extensions"
            tvStatus.text = "🎬 Reward Session Active"
            return
        } else {
            activeContainer.visibility = GONE
            btnOpenYouTube.visibility = GONE
            btnClaimScheduled.visibility = VISIBLE
            btnClaimPoints.visibility = VISIBLE
        }

        // Handle Policy State Machine
        when (state) {
            YouTubeRewardManager.PolicySyncState.POLICY_UNAVAILABLE -> {
                tvStatus.text = "POLICY UNAVAILABLE · Backend unreachable"
                tvPointsDetail.text = "• Points Access: Policy unavailable · Claims disabled"
                tvScheduledDetail.text = "• Alternate-Day Schedule: Policy unavailable · Claims disabled"
                tvExtensionStatus.text = "• Browser Extension: Status unknown"
                btnClaimScheduled.isEnabled = false
                btnClaimPoints.isEnabled = false
                btnRefresh.visibility = VISIBLE
                penaltiesContainer.visibility = GONE
                return
            }
            YouTubeRewardManager.PolicySyncState.POLICY_SYNCING -> {
                if (p == null) {
                    tvStatus.text = "POLICY SYNCING · Contacting backend…"
                    btnClaimScheduled.isEnabled = false
                    btnClaimPoints.isEnabled = false
                    btnRefresh.visibility = GONE
                    return
                }
            }
            YouTubeRewardManager.PolicySyncState.POLICY_STALE -> {
                btnRefresh.visibility = VISIBLE
            }
            YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED -> {
                btnRefresh.visibility = GONE
            }
            else -> {}
        }

        if (p == null) {
            tvStatus.text = "Checking YouTube reward policy…"
            btnClaimScheduled.isEnabled = false
            btnClaimPoints.isEnabled = false
            return
        }

        // 1. Check Tampering Penalties
        val penalties = p.tamperingPenalties
        if (penalties.effectiveLockActive) {
            penaltiesContainer.removeAllViews()
            penaltiesContainer.visibility = VISIBLE

            val lockTitle = TextView(context).apply {
                text = "Anti-Tampering Penalty Active"
                textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(this@YouTubeRewardCard.p.error))
            }
            val lockReason = TextView(context).apply {
                val remH = penalties.effectiveLockRemainingSeconds / 3600
                val remM = (penalties.effectiveLockRemainingSeconds % 3600) / 60
                text = "${penalties.effectiveLockReason} (${remH}h ${remM}m remaining)\nAll YouTube rewards locked until expiration or Sunday recovery."
                textSize = EverydayTropicalTheme.Typography.METADATA_SP
                typeface = EverydayTropicalTheme.sansRegular(context)
                setTextColor(Color.parseColor(this@YouTubeRewardCard.p.textPrimary))
                setPadding(0, dp(6), 0, 0)
            }
            penaltiesContainer.addView(lockTitle)
            penaltiesContainer.addView(lockReason)

            tvStatus.text = "Locked by Anti-Tampering Penalty"
            btnClaimScheduled.isEnabled = false
            btnClaimPoints.isEnabled = false
        } else {
            penaltiesContainer.visibility = GONE
        }

        // 2. Points Access (Authoritative Score Calculation)
        val pts = p.pointsAccess
        val currentScore = pts.currentScore
        val requiredScore = pts.requiredScore
        val remainingNeeded = maxOf(0, requiredScore - currentScore)
        val scoreEligible = currentScore >= requiredScore
        val staleLabel = if (state == YouTubeRewardManager.PolicySyncState.POLICY_STALE) " [STALE]" else ""

        tvPointsDetail.text = String.format(
            Locale.US,
            "• Points Access: Confirmed %d / %d pts (%s)%s",
            currentScore,
            requiredScore,
            if (scoreEligible) "Eligible for unlock" else "$remainingNeeded pts needed",
            staleLabel
        )
        // Only allow claiming if verified and eligible and no penalties
        val canClaimPoints = scoreEligible && !penalties.effectiveLockActive && (state == YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED) && !fetching
        btnClaimPoints.isEnabled = canClaimPoints

        // 3. Scheduled Alternate-Day Access
        val sched = p.scheduledAccess
        val schedEligible = sched.canClaimScheduled
        val schedStatusStr = when {
            sched.claimedToday -> "Already claimed today"
            sched.isUnlockedNow -> "Unlocked now (≥ 9:30 PM IST)"
            sched.isScheduledDay -> "Unlocks today at 9:30 PM IST (${sched.secondsUntilNextUnlock / 60}m remaining)"
            else -> "Next eligible date: ${sched.nextEligibleDate} at 9:30 PM IST"
        }
        tvScheduledDetail.text = "• Alternate-Day Schedule: $schedStatusStr$staleLabel"
        val canClaimScheduled = schedEligible && !penalties.effectiveLockActive && (state == YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED) && !fetching
        btnClaimScheduled.isEnabled = canClaimScheduled

        // 4. Extension Integrity
        val ext = p.extensionIntegrity
        tvExtensionStatus.text = "• Browser Extension: ${ext.status} (${ext.browser})"

        if (!penalties.effectiveLockActive) {
            tvStatus.text = when {
                state == YouTubeRewardManager.PolicySyncState.POLICY_STALE -> "STALE POLICY · Tap Retry Sync"
                canClaimScheduled -> "Scheduled Reward Ready to Claim!"
                canClaimPoints -> "Points-Based Reward Ready to Claim!"
                else -> "No Active Reward · Ineligible at Present"
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.post(ticker)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }
}
