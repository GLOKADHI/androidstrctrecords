@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ProgressBar
import kotlin.math.PI
import kotlin.math.sin

/**
 * Natural, calm, Reduce-Motion-aware transition helpers across Diet & Health,
 * Hydration, Activity, Evidence History, Meals, and Gym workflows.
 */
object NavigationTransitions {

    private val TAB_ORDER = mapOf(
        "HOME" to 0,
        "CHALLENGES" to 1,
        "TIMELINE" to 1,
        "HEALTH" to 2,
        "DIET" to 2,
        "REWARDS" to 3,
        "DEVICES" to 4,
        "TRANSACTIONS" to 5,
        "HISTORY" to 5,
        "PROFILE" to 6,
        "ADMIN" to 7
    )

    fun tabOrderIndex(tab: String): Int = TAB_ORDER[tab] ?: 0

    /**
     * Smooth height + alpha transition for expandable sections (Meal cards, Hourly timeline,
     * Mi Fitness / Sweatcoin checklists, Gym section, and History filters).
     */
    fun animateContainerChange(container: ViewGroup, baseDurationMs: Long = 230L) {
        val dur = LivingEnvironmentAnimator.effectiveDuration(container.context, baseDurationMs)
        if (dur <= 0L) return
        try {
            val transition = AutoTransition().apply {
                duration = dur
                interpolator = DecelerateInterpolator(1.35f)
            }
            TransitionManager.beginDelayedTransition(container, transition)
        } catch (_: Throwable) {
        }
    }

    /**
     * Smooth directional transition between primary app tabs (~220ms).
     */
    fun animateTabSwap(
        container: View,
        previousTab: String?,
        nextTab: String,
        density: Float
    ) {
        val dur = LivingEnvironmentAnimator.effectiveDuration(container.context, 220L)
        container.animate().cancel()
        if (dur <= 0L) {
            container.alpha = 1f
            container.translationX = 0f
            container.translationY = 0f
            return
        }

        val prevIdx = TAB_ORDER[previousTab] ?: 0
        val nextIdx = TAB_ORDER[nextTab] ?: 0
        val dx = when {
            nextIdx > prevIdx -> 14f * density
            nextIdx < prevIdx -> -14f * density
            else -> 0f
        }
        container.alpha = 0f
        container.translationX = dx
        container.translationY = if (dx == 0f) 8f * density else 4f * density
        container.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(dur)
            .setInterpolator(DecelerateInterpolator(1.4f))
            .start()
    }

    /**
     * Subtle fade-in + vertical rise reveal for expanded meal details, thumbnails, or filter items.
     */
    fun animateDetailReveal(view: View, staggerIndex: Int = 0, baseDurationMs: Long = 220L) {
        val dur = LivingEnvironmentAnimator.effectiveDuration(view.context, baseDurationMs)
        if (dur <= 0L) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        val density = view.resources.displayMetrics.density
        view.alpha = 0f
        view.translationY = 6f * density
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay((staggerIndex.coerceAtMost(5) * 24L))
            .setDuration(dur)
            .setInterpolator(DecelerateInterpolator(1.35f))
            .start()
    }

    /**
     * Brief subtle green confirmation breath on card approval (meal confirmed / capture verified).
     */
    fun animateApprovalConfirmation(view: View) {
        val dur = LivingEnvironmentAnimator.effectiveDuration(view.context, 320L)
        if (dur <= 0L) return
        val sx = ObjectAnimator.ofFloat(view, View.SCALE_X, 1f, 1.015f, 1f)
        val sy = ObjectAnimator.ofFloat(view, View.SCALE_Y, 1f, 1.015f, 1f)
        AnimatorSet().apply {
            playTogether(sx, sy)
            duration = dur
            interpolator = DecelerateInterpolator(1.4f)
            start()
        }
    }

    /**
     * Restrained horizontal warning nudge on sync/capture error (never mimics success).
     */
    fun animateWarningFeedback(view: View) {
        val dur = LivingEnvironmentAnimator.effectiveDuration(view.context, 280L)
        if (dur <= 0L) return
        val density = view.resources.displayMetrics.density
        ObjectAnimator.ofFloat(
            view,
            View.TRANSLATION_X,
            0f,
            -4f * density,
            4f * density,
            -2f * density,
            0f
        ).apply {
            duration = dur
            start()
        }
    }

    /**
     * Smoothly animates a ProgressBar from [fromProgress] to [toProgress].
     */
    fun animateProgressBar(
        bar: ProgressBar,
        fromProgress: Int,
        toProgress: Int,
        baseDurationMs: Long = 520L
    ) {
        val target = toProgress.coerceIn(0, bar.max)
        val start = fromProgress.coerceIn(0, bar.max)
        val dur = LivingEnvironmentAnimator.effectiveDuration(bar.context, baseDurationMs)
        if (dur <= 0L || start == target) {
            bar.progress = target
            return
        }
        bar.progress = start
        ObjectAnimator.ofInt(bar, "progress", start, target).apply {
            duration = dur
            interpolator = DecelerateInterpolator(1.5f)
            start()
        }
    }

    /**
     * Restrained modal reveal animation for Evidence History & Nutrition modals.
     */
    fun applyDialogReveal(dialog: AlertDialog?, rootView: View) {
        val dur = LivingEnvironmentAnimator.effectiveDuration(rootView.context, 210L)
        if (dur <= 0L) return
        val density = rootView.resources.displayMetrics.density
        rootView.alpha = 0f
        rootView.translationY = 10f * density
        dialog?.setOnShowListener {
            rootView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(dur)
                .setInterpolator(DecelerateInterpolator(1.4f))
                .start()
        }
    }

    /**
     * Launches child capture/health Activities with restrained cross-fade transition.
     */
    fun startActivityWithTransition(
        activity: Activity,
        intent: Intent,
        requestCode: Int? = null
    ) {
        if (requestCode != null) {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, requestCode)
        } else {
            activity.startActivity(intent)
        }
        val dur = LivingEnvironmentAnimator.effectiveDuration(activity, 220L)
        if (dur > 0L) {
            applyOpenOverride(activity)
        }
    }

    fun finishWithTransition(activity: Activity) {
        activity.finish()
        val dur = LivingEnvironmentAnimator.effectiveDuration(activity, 200L)
        if (dur > 0L) {
            applyCloseOverride(activity)
        }
    }

    private fun applyOpenOverride(activity: Activity) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                activity.overrideActivityTransition(
                    Activity.OVERRIDE_TRANSITION_OPEN,
                    android.R.anim.fade_in,
                    android.R.anim.fade_out
                )
            } else {
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            }
        } catch (_: Throwable) {
        }
    }

    private fun applyCloseOverride(activity: Activity) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                activity.overrideActivityTransition(
                    Activity.OVERRIDE_TRANSITION_CLOSE,
                    android.R.anim.fade_in,
                    android.R.anim.fade_out
                )
            } else {
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            }
        } catch (_: Throwable) {
        }
    }

    fun smoothWaveFactor(progress: Float): Float = sin(progress.coerceIn(0f, 1f) * PI.toFloat())

    /**
     * Cancels pending property animations on [view] when navigating away so detached views
     * never hold animator callbacks or cause frame jank on subsequent tabs.
     */
    fun cancelPendingViewAnimations(view: View?) {
        if (view == null) return
        runCatching {
            view.animate().cancel()
            view.clearAnimation()
            view.alpha = 1f
            view.translationX = 0f
            view.translationY = 0f
        }
        if (view is ViewGroup) {
            runCatching { TransitionManager.endTransitions(view) }
        }
    }

    /**
     * Disposes UI callbacks/timers bound to [outgoingDestination] and cancels animations on
     * [containerView] without interrupting any background uploads, AI checks, or sync workers.
     */
    fun disposeOnNavigateAway(outgoingDestination: String?, containerView: View? = null) {
        cancelPendingViewAnimations(containerView)
        if (!outgoingDestination.isNullOrBlank()) {
            ScreenStateCacheManager.shared.disposeUiCallbacksForDestination(outgoingDestination)
            NavigationLoadBudgetController.shared.onNavigateAway(outgoingDestination)
        }
    }
}
