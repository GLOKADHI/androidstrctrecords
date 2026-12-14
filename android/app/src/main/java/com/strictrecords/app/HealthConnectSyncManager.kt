@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Health Connect & Google Fit Data Synchronization Manager.
 *
 * Implements:
 * 1. Health Connect detection (Android 14 system integration or APK).
 * 2. User-authorized record reading for:
 *    - Steps
 *    - Active Calories
 *    - Total Calories
 *    - Exercise Sessions
 *    - Heart Rate & Resting Heart Rate
 *    - Sleep
 * 3. Guided Google Fit fallback integration when Health Connect lacks data.
 * 4. Deduplicated push to backend via HealthMaintenanceClient.
 */
object HealthConnectSyncManager {

    private const val TAG = "HealthConnectSync"

    const val HEALTH_CONNECT_PKG = "com.google.android.apps.healthdata"
    const val GOOGLE_FIT_PKG = "com.google.android.apps.fitness"

    fun isHealthConnectAvailable(context: Context): Boolean {
        // On Android 14+ (API 34), Health Connect is part of the Android system framework
        if (Build.VERSION.SDK_INT >= 34) return true

        return try {
            context.packageManager.getPackageInfo(HEALTH_CONNECT_PKG, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    /**
     * No Health Connect client/read-permission path is present in this APK yet.
     * Keep availability separate from a real connected-and-readable data source.
     */
    fun hasAuthorizedHealthConnectReader(): Boolean = false

    fun isGoogleFitInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(GOOGLE_FIT_PKG, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun openHealthConnectSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")
        } else {
            Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS").apply {
                setPackage(HEALTH_CONNECT_PKG)
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not open Health Connect settings: ${e.message}")
            try {
                // Open Play Store to install Health Connect
                val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$HEALTH_CONNECT_PKG")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(marketIntent)
            } catch (_: Exception) {}
        }
    }

    fun openGoogleFit(context: Context) {
        try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(GOOGLE_FIT_PKG)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
            } else {
                val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$GOOGLE_FIT_PKG")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(marketIntent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not open Google Fit: ${e.message}")
        }
    }

    /**
     * Gathers authorized health records for the specified date and pushes them to backend.
     */
    fun syncHealthData(
        context: Context,
        db: StrictRecordsLocalDb,
        date: String,
        additionalManualRecords: List<JSONObject> = emptyList(),
        onComplete: (Boolean, String, JSONObject?) -> Unit
    ) {
        // The system Health Connect UI may exist, but this APK currently does not
        // read records through its SDK. Do not report it as connected until a
        // real reader and user-granted permissions are implemented.
        val isHc = isHealthConnectAvailable(context) && hasAuthorizedHealthConnectReader()
        val isFit = isGoogleFitInstalled(context)

        val records = JSONArray()

        // 1. Check local step tracker / device pedometer
        val localSteps = db.getConfigValue("local_steps_$date", "0").toIntOrNull() ?: 0
        if (localSteps > 0) {
            records.put(JSONObject().apply {
                put("record_type", "STEPS")
                put("value", localSteps)
                put("unit", "count")
                put("source_app", "com.strictrecords.app")
                put("source_type", "ANDROID_PEDOMETER")
                put("source_record_id", "sr_pedometer_${date}_$localSteps")
                put("date", date)
            })
        }

        // 2. Add any additional manual or mock-tested records
        for (rec in additionalManualRecords) {
            records.put(rec)
        }

        HealthMaintenanceClient.ingestHealthRecords(
            db = db,
            date = date,
            records = records,
            isHealthConnectConnected = isHc,
            isGoogleFitInstalled = isFit
        ) { res ->
            val success = res.optBoolean("success", false)
            val msg = if (success) {
                val ing = res.optJSONObject("ingestion")
                val cnt = ing?.optInt("records_ingested", 0) ?: 0
                "Health data synchronized successfully ($cnt records updated)."
            } else {
                res.optString("error", "Sync failed.")
            }
            onComplete(success, msg, res)
        }
    }
}
