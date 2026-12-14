@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Dedicated forest-green collection screen opened after Android unlock when the user taps
 * a lock-screen Accessibility, Fitness, Sleep, or Sweatcoin collection notification.
 * Uses launchMode="singleTop" to prevent duplicate screens for the same task.
 */
class CollectionPromptActivity : Activity() {

    private var currentType: StrictCollectionManager.CollectionType =
        StrictCollectionManager.CollectionType.DAILY_HEALTH_SYNC
    private var currentTaskId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resolveIntent(intent)
        renderUi()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            resolveIntent(intent)
            renderUi()
        }
    }

    override fun onResume() {
        super.onResume()
        // Automatically recheck Accessibility state when returning from Android Settings
        if (currentType == StrictCollectionManager.CollectionType.ACCESSIBILITY_CHECK) {
            val health = StrictCollectionManager.evaluateAccessibilityHealth(this)
            if (health == StrictCollectionManager.AccessibilityHealthState.CONNECTED) {
                StrictCollectionManager.triggerCollectionCheck(this, currentType, "Verified after return")
                Toast.makeText(this, "Accessibility Service verified active.", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
        }
        renderUi()
    }

    private fun resolveIntent(intent: Intent) {
        val typeName = intent.getStringExtra(StrictCollectionManager.EXTRA_COLLECTION_TYPE)
        currentType = runCatching {
            StrictCollectionManager.CollectionType.valueOf(typeName.orEmpty())
        }.getOrDefault(StrictCollectionManager.CollectionType.DAILY_HEALTH_SYNC)
        currentTaskId = intent.getStringExtra(StrictCollectionManager.EXTRA_TASK_ID)
            ?.takeIf { it.isNotBlank() }
            ?: StrictCollectionManager.taskIdFor(currentType)
    }

    private fun renderUi() {
        val p = EverydayTropicalTheme.palette(this)
        val task = StrictCollectionManager.getTask(this, currentTaskId)
        val checklist = StrictCollectionManager.getDailyChecklist(this)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor(StrictRecordsDesignSystem.Tokens.FOREST_BG))
            isFillViewport = true
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad * 2, pad, pad * 2)
        }

        val card = TropicalDesignComponents.standardCard(
            context = this,
            paddingDp = 18f,
            cornerDp = 18f,
            accentGoldBorder = false,
            bottomMarginDp = 14f
        )

        card.addView(
            StrictRecordsDesignSystem.srStatusBadge(
                context = this,
                label = "STRICTRECORDS · ${currentType.displayTitle.uppercase(Locale.US)}",
                tone = StrictRecordsDesignSystem.StatusTone.INFO
            )
        )

        card.addView(TextView(this).apply {
            text = when (currentType) {
                StrictCollectionManager.CollectionType.ACCESSIBILITY_CHECK -> "Accessibility Service Check"
                StrictCollectionManager.CollectionType.FITNESS_DATA_COLLECTION -> "Fitness Data Collection"
                StrictCollectionManager.CollectionType.SLEEP_DATA_COLLECTION -> "Sleep Data Collection"
                StrictCollectionManager.CollectionType.SWEATCOIN_COLLECTION -> "Sweatcoin Activity Collection"
                StrictCollectionManager.CollectionType.DAILY_HEALTH_SYNC -> "Daily Health Synchronization"
            }
            textSize = 20f
            typeface = EverydayTropicalTheme.serifBold(this@CollectionPromptActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            val top = (10 * resources.displayMetrics.density).toInt()
            setPadding(0, top, 0, top / 2)
        })

        val timeFmt = SimpleDateFormat("hh:mm a 'IST'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        }
        val schedLabel = task?.scheduledTimeMs?.takeIf { it > 0L }?.let { timeFmt.format(Date(it)) } ?: "Now"
        card.addView(TextView(this).apply {
            text = "Scheduled: $schedLabel · Status: ${task?.state?.name ?: "DUE"}"
            textSize = 12f
            typeface = EverydayTropicalTheme.monoRegular(this@CollectionPromptActivity)
            setTextColor(Color.parseColor(p.textSecondary))
        })

        card.addView(TextView(this).apply {
            text = task?.detailMessage?.takeIf { it.isNotBlank() }
                ?: "Explicit user-authorized check required to keep your StrictRecords daily checklist accurate."
            textSize = 13.5f
            typeface = EverydayTropicalTheme.sansRegular(this@CollectionPromptActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            val padY = (12 * resources.displayMetrics.density).toInt()
            setPadding(0, padY, 0, padY)
        })

        val checklistSummary = buildString {
            appendLine("Daily Collection Checklist (${checklist.dateIso})")
            appendLine("• Accessibility: ${checklist.accessibilityStatus}")
            appendLine("• Sleep: ${checklist.sleepStatus}")
            appendLine("• Steps: ${checklist.stepsStatus} · Heart Rate: ${checklist.heartRateStatus}")
            append("• Sweatcoin: ${checklist.sweatcoinStatus}")
        }
        card.addView(TextView(this).apply {
            text = checklistSummary
            textSize = 12f
            typeface = EverydayTropicalTheme.monoRegular(this@CollectionPromptActivity)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, 0, 0, (14 * resources.displayMetrics.density).toInt())
        })

        val primaryLabel = when (currentType) {
            StrictCollectionManager.CollectionType.ACCESSIBILITY_CHECK -> "Re-enable Service"
            StrictCollectionManager.CollectionType.SWEATCOIN_COLLECTION -> "Open Sweatcoin / Capture"
            else -> "Collect Now"
        }

        card.addView(
            StrictRecordsDesignSystem.srButton(
                context = this,
                label = primaryLabel,
                variant = StrictRecordsDesignSystem.ButtonVariant.PRIMARY
            ) {
                handlePrimaryAction()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * resources.displayMetrics.density).toInt() }
            }
        )

        card.addView(
            StrictRecordsDesignSystem.srButton(
                context = this,
                label = "Remind Me Later (15 min)",
                variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY
            ) {
                StrictCollectionManager.scheduleRemindMeLater(this, currentType, 15L)
                Toast.makeText(this, "Reminder snoozed for 15 minutes.", Toast.LENGTH_SHORT).show()
                finish()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        )

        container.addView(card)
        root.addView(container)
        setContentView(root)
    }

    private fun handlePrimaryAction() {
        when (currentType) {
            StrictCollectionManager.CollectionType.ACCESSIBILITY_CHECK -> {
                runCatching {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }.onFailure {
                    Toast.makeText(this, "Open Android Settings → Accessibility → StrictRecords.", Toast.LENGTH_LONG).show()
                }
            }
            StrictCollectionManager.CollectionType.SWEATCOIN_COLLECTION -> {
                val launch = packageManager.getLaunchIntentForPackage("in.sweatco.app")
                if (launch != null) {
                    startActivity(launch)
                } else {
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    })
                    Toast.makeText(this, "Open Diet & Health to upload Sweatcoin activity evidence.", Toast.LENGTH_LONG).show()
                }
                finish()
            }
            else -> {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                })
                finish()
            }
        }
    }
}
