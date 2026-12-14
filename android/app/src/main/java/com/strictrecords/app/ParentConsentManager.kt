@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Student Consent & Parent-Child Data Sharing manager for Android APK.
 *
 * Calls the authoritative Vercel `/api/parent-access` endpoint using the signed-in
 * student's Firebase ID token so the student can view incoming requests, approve
 * full-data or selective categories, inspect consent metadata, and revoke access.
 */
object ParentConsentManager {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    data class ScopeItem(val id: String, val label: String, val isManagement: Boolean)

    val DEFAULT_SCOPE_CATALOG: List<ScopeItem> = listOf(
        ScopeItem("profile:read", "Profile & account summary", false),
        ScopeItem("points:read", "Points balance & transaction ledger", false),
        ScopeItem("coins:read", "Coins & reward history", false),
        ScopeItem("diet:read", "Breakfast, lunch, dinner & nutrition", false),
        ScopeItem("hydration:read", "Hydration records & water photos", false),
        ScopeItem("workouts:read", "Gym & workout records", false),
        ScopeItem("sleep:read", "Sleep duration & reports", false),
        ScopeItem("attendance:read", "Hourly check-ins & college attendance", false),
        ScopeItem("exams:read", "Exam attendance & prebookings", false),
        ScopeItem("proofs:read", "Submitted proof images & AI validation", false),
        ScopeItem("bookings:read", "Travel, emergency travel, movie & official events", false),
        ScopeItem("schedules:read", "Wake-up, bath & daily routines", false),
        ScopeItem("focus:read", "Focus time, Strict Session & Family Mode history", false),
        ScopeItem("notes:read", "Study session notes & snapshots", false),
        ScopeItem("locations:read", "Registered places & geofence attendance", false),
        ScopeItem("devices:read", "Connected Android & Windows device status", false),
        ScopeItem("browser-monitoring:read", "Browser extension & monitoring history", false),
        ScopeItem("accessibility:read", "Accessibility ON/OFF & alarm history", false),
        ScopeItem("restrictions:read", "App & website restriction history", false),
        ScopeItem("notifications:read", "Notifications & alert history", false),
        ScopeItem("chat-history:read", "StrictBot conversation history", false),
        ScopeItem("sync-history:read", "Cross-device sync history", false),
        ScopeItem("audit:read", "Account audit events", false),
        ScopeItem("statistics:read", "Statistics dashboard & performance metrics", false),
        ScopeItem("reports:read", "Daily, weekly & monthly reports", false),
        ScopeItem("proofs:review", "Allow parent to approve/reject eligible proofs", true),
        ScopeItem("points:adjust", "Allow parent to adjust points under rules", true),
        ScopeItem("schedules:manage", "Allow parent to edit permitted schedules", true),
        ScopeItem("devices:manage", "Allow parent to manage device restriction policies", true),
        ScopeItem("bookings:manage", "Allow parent to review/manage bookings", true)
    )

    private fun endpoint(): String = "${AdminOwnerBootstrapManager.apiBaseUrl()}/api/parent-access"

    fun fetchAccessState(context: Context, callback: (JSONObject) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val out = try {
                val token = FirebaseAuthManager.ensureValidIdToken(app, forceRefresh = false)
                    ?: runCatching {
                        val fbApp = FirebaseConfig.getOrInitFirebaseApp(app)
                            ?: com.google.firebase.FirebaseApp.getInstance()
                        com.google.firebase.auth.FirebaseAuth.getInstance(fbApp).currentUser
                            ?.let { u -> com.google.android.gms.tasks.Tasks.await(u.getIdToken(false)).token }
                    }.getOrNull()
                    ?: FirebaseConfig.prefs(app).getString("firebase_id_token", "").orEmpty().ifBlank { null }
                if (token.isNullOrBlank()) {
                    JSONObject().put("success", false).put("error", "Sign in to Firebase with your student account first.")
                } else {
                    val conn = (URL(endpoint()).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("Accept", "application/json")
                    }
                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    conn.disconnect()
                    val json = runCatching { JSONObject(body.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                    json.put("success", code in 200..299).put("httpStatus", code)
                }
            } catch (e: Exception) {
                JSONObject().put("success", false).put("error", e.message ?: "Network error")
            }
            main.post { callback(out) }
        }
    }

    fun submitDecision(
        context: Context,
        payload: JSONObject,
        callback: (JSONObject) -> Unit
    ) {
        val app = context.applicationContext
        io.execute {
            val out = try {
                val token = FirebaseAuthManager.ensureValidIdToken(app, forceRefresh = true)
                    ?: runCatching {
                        FirebaseConfig.getOrInitFirebaseApp(app)
                            ?.let { com.google.firebase.auth.FirebaseAuth.getInstance(it).currentUser }
                            ?.let { u -> com.google.android.gms.tasks.Tasks.await(u.getIdToken(true)).token }
                    }.getOrNull()
                if (token.isNullOrBlank()) {
                    JSONObject().put("success", false).put("error", "Firebase authentication required.")
                } else {
                    val conn = (URL(endpoint()).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        doOutput = true
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        setRequestProperty("Accept", "application/json")
                    }
                    conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    conn.disconnect()
                    val json = runCatching { JSONObject(body.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                    json.put("success", code in 200..299).put("httpStatus", code)
                }
            } catch (e: Exception) {
                JSONObject().put("success", false).put("error", e.message ?: "Request failed")
            }
            main.post { callback(out) }
        }
    }

    fun showStudentConsentDialog(activity: Activity, onUpdated: () -> Unit = {}) {
        val loading = AlertDialog.Builder(activity)
            .setTitle("Parent & Student Data Consent")
            .setMessage("Checking pending parent requests and active links…")
            .setCancelable(true)
            .create()
        loading.show()

        fetchAccessState(activity) { state ->
            if (activity.isFinishing || activity.isDestroyed) return@fetchAccessState
            loading.dismiss()
            if (!state.optBoolean("success", false)) {
                val err = state.optString("message").ifBlank { state.optString("error", "Could not load parent access.") }
                AlertDialog.Builder(activity)
                    .setTitle("Parent & Student Data Consent")
                    .setMessage(err)
                    .setPositiveButton("Close", null)
                    .show()
                return@fetchAccessState
            }
            renderConsentDialog(activity, state, onUpdated)
        }
    }

    private fun renderConsentDialog(activity: Activity, state: JSONObject, onUpdated: () -> Unit) {
        val p = EverydayTropicalTheme.palette(activity)
        val studentEmail = state.optString("email", FirebaseAuthManager.currentUserEmail(activity))
        val incoming = state.optJSONArray("incoming") ?: JSONArray()
        val activeLinks = state.optJSONArray("activeLinks") ?: JSONArray()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 18)
        }
        root.addView(TextView(activity).apply {
            text = "Signed in Student: $studentEmail"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(p.green))
        })

        if (incoming.length() > 0) {
            val req = incoming.getJSONObject(0)
            val requestId = req.optString("id")
            val parentEmail = req.optString("parentEmail")
            val reqScopesArr = req.optJSONArray("requestedScopes") ?: JSONArray()
            val reqSet = (0 until reqScopesArr.length()).map { reqScopesArr.optString(it) }.toSet()

            root.addView(TextView(activity).apply {
                text = "Your parent account wants access to your complete StrictRecords account."
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 14, 0, 6)
            })
            root.addView(TextView(activity).apply {
                text = "Parent: $parentEmail\nStudent: $studentEmail\nRequest ID: $requestId"
                textSize = 12.5f
                setPadding(0, 0, 0, 10)
            })

            val checkBoxes = linkedMapOf<String, CheckBox>()
            val shareAllBox = CheckBox(activity).apply {
                text = "Share all my StrictRecords data with this parent account."
                isChecked = false
            }
            root.addView(shareAllBox)

            val visibleItems = DEFAULT_SCOPE_CATALOG.filter { reqSet.isEmpty() || it.id in reqSet }
            shareAllBox.setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    visibleItems.filter { !it.isManagement }.forEach { checkBoxes[it.id]?.isChecked = true }
                }
            }

            visibleItems.forEach { item ->
                val cb = CheckBox(activity).apply {
                    text = if (item.isManagement) "[Manage] ${item.label}" else item.label
                    isChecked = false
                }
                checkBoxes[item.id] = cb
                root.addView(cb)
            }

            val scroll = ScrollView(activity).apply { addView(root) }
            val dlg = AlertDialog.Builder(activity)
                .setTitle("Approve Parent Data Sharing")
                .setView(scroll)
                .setPositiveButton("Accept & Share", null)
                .setNegativeButton("Decline") { _, _ ->
                    submitDecision(activity, JSONObject().put("action", "decline").put("requestId", requestId)) { res ->
                        Toast.makeText(activity, res.optString("message", "Request declined."), Toast.LENGTH_LONG).show()
                        onUpdated()
                    }
                }
                .setNeutralButton("Close", null)
                .create()
            dlg.show()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val chosen = checkBoxes.filterValues { it.isChecked }.keys.toList()
                if (chosen.isEmpty()) {
                    Toast.makeText(activity, "Select at least one category or check Share All first.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val body = JSONObject()
                    .put("action", "accept")
                    .put("requestId", requestId)
                    .put("shareAllSelected", shareAllBox.isChecked)
                    .put("approvedScopes", JSONArray(chosen))
                submitDecision(activity, body) { res ->
                    dlg.dismiss()
                    if (res.optBoolean("success", false)) {
                        FirebaseFirestoreSyncEngine.triggerDebouncedSync(activity, "parent_consent_accepted", 300L)
                    }
                    Toast.makeText(activity, res.optString("message", "Updated."), Toast.LENGTH_LONG).show()
                    onUpdated()
                }
            }
            return
        }

        if (activeLinks.length() > 0) {
            val link = activeLinks.getJSONObject(0)
            val linkId = link.optString("id")
            val parentEmail = link.optString("parentEmail")
            val scopes = link.optJSONArray("approvedScopes") ?: JSONArray()
            val scopeNames = (0 until scopes.length()).joinToString(", ") { scopes.optString(it) }
            root.addView(TextView(activity).apply {
                text = "Active Link:\nParent: $parentEmail\nStudent: $studentEmail\nRequest ID: ${link.optString("requestId")}\nScope Version: ${link.optInt("scopeVersion", 2)}\nAccepted: ${link.optString("acceptedAt")}\n\nShared Scopes: $scopeNames"
                textSize = 12.5f
                setPadding(0, 12, 0, 8)
            })
            val scroll = ScrollView(activity).apply { addView(root) }
            AlertDialog.Builder(activity)
                .setTitle("Active Parent Access")
                .setView(scroll)
                .setPositiveButton("Revoke Access") { _, _ ->
                    submitDecision(activity, JSONObject().put("action", "revoke").put("linkId", linkId)) { res ->
                        Toast.makeText(activity, res.optString("message", "Revoked."), Toast.LENGTH_LONG).show()
                        onUpdated()
                    }
                }
                .setNegativeButton("Close", null)
                .show()
            return
        }

        root.addView(TextView(activity).apply {
            text = "No pending parent requests or active parent-child links for $studentEmail."
            textSize = 13f
            setPadding(0, 12, 0, 8)
        })
        AlertDialog.Builder(activity)
            .setTitle("Parent & Student Data Consent")
            .setView(root)
            .setPositiveButton("OK", null)
            .show()
    }
}
