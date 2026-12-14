@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.util.Log

/**
 * Public API helper for Global Microphone Privacy detection and user guidance during Family Mode.
 *
 * Rules:
 * - Detects whether system-wide microphone toggle is supported and enabled.
 * - Supports SensorPrivacyManager on Android 12+ (API 31) via safe reflection.
 * - Checks AudioManager.isMicrophoneMute as supported fallback.
 * - Does NOT use hidden APIs, root, or deceptive accessibility bypasses.
 * - Does NOT claim all applications are blocked if only StrictRecords permission is disabled.
 */
object FamilyMicrophonePrivacyHelper {

    private const val TAG = "FamilyMicPrivacy"

    fun checkPrivacyState(context: Context): String {
        try {
            // 1. Android 12+ (API 31+) SensorPrivacyManager via reflection to support older compile SDK
            if (Build.VERSION.SDK_INT >= 31) {
                val spm = context.getSystemService("sensor_privacy")
                if (spm != null) {
                    try {
                        val supportsMethod = spm.javaClass.getMethod("supportsSensorToggle", Int::class.javaPrimitiveType)
                        val isEnabledMethod = spm.javaClass.getMethod("isSensorPrivacyEnabled", Int::class.javaPrimitiveType)
                        // SensorPrivacyManager.Sensors.MICROPHONE = 1
                        val supportsMic = supportsMethod.invoke(spm, 1) as? Boolean ?: false
                        if (supportsMic) {
                            val isEnabled = isEnabledMethod.invoke(spm, 1) as? Boolean ?: false
                            return if (isEnabled) FamilyModeRules.MIC_ENABLED else FamilyModeRules.MIC_DISABLED
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "SensorPrivacyManager reflection query: ${e.message}")
                    }
                }
            }

            // 2. AudioManager microphone mute check
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                if (am.isMicrophoneMute) {
                    return FamilyModeRules.MIC_ENABLED
                }
            }

            // 3. If device doesn't support global toggle or API is unavailable
            if (Build.VERSION.SDK_INT < 31) {
                return FamilyModeRules.MIC_UNSUPPORTED
            }

            return FamilyModeRules.MIC_DISABLED
        } catch (e: Exception) {
            Log.w(TAG, "Error checking microphone privacy: ${e.message}")
            return FamilyModeRules.MIC_UNVERIFIED
        }
    }

    /**
     * Creates an Intent to guide user to system Privacy settings or Quick Settings.
     */
    fun createPrivacySettingsIntent(): Intent {
        val intent = Intent(Settings.ACTION_PRIVACY_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    fun getDisplayBadgeText(status: String): String {
        return when (status) {
            FamilyModeRules.MIC_ENABLED -> "GLOBAL MICROPHONE PRIVACY: ON"
            FamilyModeRules.MIC_DISABLED -> "GLOBAL MICROPHONE PRIVACY: OFF"
            FamilyModeRules.MIC_UNSUPPORTED -> "MICROPHONE TOGGLE: NOT SUPPORTED"
            else -> "MICROPHONE PRIVACY: UNVERIFIED"
        }
    }
}
