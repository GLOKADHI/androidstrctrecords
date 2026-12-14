@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.OAuthProvider

/**
 * First-install, one-time owner registration.
 *
 * Uses a dedicated isolated FirebaseApp instance (`strictrecords-owner-registration`)
 * so verifying the admin/parent owner email never clobbers the student's cloud-sync
 * Firebase session on this device. Once confirmed by the server, ownership is
 * immutable and all administration moves to http://strictrecords-admin.vercel.app/.
 */
class AdminOwnerRegistrationActivity : Activity() {

    companion object {
        private const val FIREBASE_APP_NAME = "strictrecords-owner-registration"
    }

    private var auth: FirebaseAuth? = null
    private lateinit var emailInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var statusText: TextView
    private lateinit var googleButton: Button
    private lateinit var signInButton: Button
    private lateinit var verifyButton: Button
    private lateinit var resendButton: Button
    private lateinit var portalButton: Button
    private var registrationOpen = false
    private var claimInProgress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(9, 13, 12)
        window.navigationBarColor = Color.rgb(9, 13, 12)
        buildScreen()
        initializeFirebase()
        checkRegistrationStatus()
        checkPendingGoogleAuthResult()
    }

    override fun onResume() {
        super.onResume()
        checkPendingGoogleAuthResult()
    }

    private fun checkPendingGoogleAuthResult() {
        val pending = auth?.pendingAuthResult ?: return
        setBusy(true, "Completing Google Sign-In…")
        pending
            .addOnSuccessListener {
                setBusy(false)
                handleAuthenticatedUser()
            }
            .addOnFailureListener { err ->
                setBusy(false)
                setStatus(err.message ?: "Google Sign-In failed.", true)
            }
    }

    private fun buildScreen() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(9, 13, 12))
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(26), dp(22), dp(30))
        }

        root.addView(label("◆", 34f, Color.rgb(53, 217, 121), true).apply { gravity = Gravity.CENTER }, matchWrap())
        root.addView(label("STRICTRECORDS · ONE-TIME OWNER SETUP", 10f, Color.rgb(154, 174, 162), true).apply {
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(10))
        }, matchWrap())
        root.addView(label("Confirm Permanent App Admin", 24f, Color.rgb(241, 246, 242), true).apply {
            gravity = Gravity.CENTER
        }, matchWrap())
        root.addView(label(
            "Sign in with the verified parent / owner Google or Firebase email account. This registration happens only once and cannot be changed afterwards.",
            13f, Color.rgb(154, 174, 162), false
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(16))
        }, matchWrap())

        val note = TextView(this).apply {
            text = "After confirmation, this verified email becomes the immutable owner of this StrictRecords installation, and admin management opens at ${AdminOwnerBootstrapManager.DEFAULT_PORTAL_URL}."
            textSize = 12f
            setTextColor(Color.rgb(242, 184, 75))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.rgb(42, 34, 18), Color.rgb(120, 96, 44), 12)
        }
        root.addView(note, matchWrap().apply { bottomMargin = dp(16) })

        statusText = label("Checking server owner registration status…", 12.5f, Color.rgb(200, 220, 206), false)
        statusText.setPadding(0, 0, 0, dp(14))
        root.addView(statusText, matchWrap())

        emailInput = EditText(this).apply {
            hint = "Owner / parent email address"
            textSize = 14.5f
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(119, 145, 124))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.rgb(17, 25, 23), Color.rgb(38, 55, 47), 12)
        }
        root.addView(emailInput, matchWrap().apply { bottomMargin = dp(10) })

        passwordInput = EditText(this).apply {
            hint = "Password (email account only)"
            textSize = 14.5f
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(119, 145, 124))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.rgb(17, 25, 23), Color.rgb(38, 55, 47), 12)
        }
        root.addView(passwordInput, matchWrap().apply { bottomMargin = dp(12) })

        googleButton = button("Continue with Google (Admin Claim)", true)
        root.addView(googleButton, matchWrap().apply { bottomMargin = dp(9) })
        googleButton.setOnClickListener { startGoogleOwnerSignIn() }

        signInButton = button("Sign in with Email & Password", false)
        root.addView(signInButton, matchWrap().apply { bottomMargin = dp(9) })
        signInButton.setOnClickListener { signInWithEmail() }

        verifyButton = button("I've verified my email · Confirm Admin", true)
        root.addView(verifyButton, matchWrap().apply { bottomMargin = dp(9) })
        verifyButton.visibility = View.GONE
        verifyButton.setOnClickListener { reloadAndContinue() }

        resendButton = button("Resend verification email", false)
        root.addView(resendButton, matchWrap().apply { bottomMargin = dp(9) })
        resendButton.visibility = View.GONE
        resendButton.setOnClickListener { resendVerification() }

        portalButton = button("Open Admin Web Portal", true)
        root.addView(portalButton, matchWrap().apply { topMargin = dp(10) })
        portalButton.visibility = View.GONE
        portalButton.setOnClickListener { openPortal() }

        val cancel = TextView(this).apply {
            text = "Close"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(154, 174, 162))
            setPadding(0, dp(22), 0, dp(8))
            setOnClickListener { finish() }
        }
        root.addView(cancel, matchWrap())

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun initializeFirebase() {
        val projectId = FirebaseConfig.getProjectId(this).ifBlank { "strict-records-6d0ab" }
        val appId = FirebaseConfig.getApplicationId(this)
        val apiKey = FirebaseConfig.getApiKey(this)
        val senderId = FirebaseConfig.getMessagingSenderId(this).ifBlank { "451667689652" }

        if (apiKey.isBlank() || appId.isBlank() || projectId.isBlank()) {
            setStatus("Firebase configuration missing in this APK build.", true)
            setAuthButtonsEnabled(false)
            return
        }

        try {
            val existing = FirebaseApp.getApps(this).firstOrNull { it.name == FIREBASE_APP_NAME }
            val app = existing ?: FirebaseApp.initializeApp(
                this,
                FirebaseOptions.Builder()
                    .setApiKey(apiKey)
                    .setApplicationId(appId)
                    .setProjectId(projectId)
                    .setGcmSenderId(senderId)
                    .build(),
                FIREBASE_APP_NAME
            )
            auth = FirebaseAuth.getInstance(app)
        } catch (error: Exception) {
            setStatus("Could not initialize owner auth: ${error.message}", true)
            setAuthButtonsEnabled(false)
        }
    }

    private fun checkRegistrationStatus() {
        if (AdminOwnerBootstrapManager.isOwnerRegisteredLocally(this)) {
            showOwnerComplete(AdminOwnerBootstrapManager.ownerEmailLocally(this))
            return
        }
        AdminOwnerBootstrapManager.refreshStatus(this) { status ->
            if (isFinishing || isDestroyed) return@refreshStatus
            if (status.ownerRegistered) {
                AdminOwnerBootstrapManager.markOwnerRegistered(this, status.ownerEmail, "", status.portalUrl)
                showOwnerComplete(status.ownerEmail)
                return@refreshStatus
            }
            registrationOpen = status.registrationOpen
            if (!status.setupConfigured) {
                setStatus(status.message, true)
                setAuthButtonsEnabled(false)
            } else if (status.registrationOpen) {
                setStatus("One-time admin registration is open. Sign in with the configured owner/parent email to lock it permanently.", false)
                setAuthButtonsEnabled(auth != null)
            } else {
                setStatus(status.message, true)
                setAuthButtonsEnabled(false)
            }
        }
    }

    private fun startGoogleOwnerSignIn() {
        val firebaseAuth = auth ?: return
        if (!registrationOpen) {
            Toast.makeText(this, "Owner registration is not open.", Toast.LENGTH_LONG).show()
            return
        }
        setBusy(true, "Opening Google Sign-In…")
        val provider = OAuthProvider.newBuilder("google.com")
            .addCustomParameter("prompt", "select_account")
            .build()
        firebaseAuth.startActivityForSignInWithProvider(this, provider)
            .addOnSuccessListener {
                setBusy(false)
                handleAuthenticatedUser()
            }
            .addOnFailureListener { err ->
                setBusy(false)
                setStatus(err.message ?: "Google Sign-In failed.", true)
            }
    }

    private fun signInWithEmail() {
        val email = emailInput.text.toString().trim()
        val password = passwordInput.text.toString()
        if (email.isBlank() || password.isBlank()) {
            setStatus("Enter email and password.", true)
            return
        }
        val firebaseAuth = auth ?: return
        setBusy(true, "Signing in with email…")
        firebaseAuth.signInWithEmailAndPassword(email, password)
            .addOnSuccessListener {
                setBusy(false)
                handleAuthenticatedUser()
            }
            .addOnFailureListener { err ->
                setBusy(false)
                setStatus(err.message ?: "Email sign-in failed.", true)
            }
    }

    private fun resendVerification() {
        val user = auth?.currentUser ?: return
        setBusy(true, "Sending verification email…")
        user.sendEmailVerification()
            .addOnSuccessListener {
                setBusy(false)
                setStatus("Verification email sent to ${user.email}.", false)
            }
            .addOnFailureListener { err ->
                setBusy(false)
                setStatus(err.message ?: "Could not send email.", true)
            }
    }

    private fun reloadAndContinue() {
        val user = auth?.currentUser ?: return
        setBusy(true, "Checking email verification…")
        user.reload()
            .addOnSuccessListener {
                setBusy(false)
                handleAuthenticatedUser()
            }
            .addOnFailureListener { err ->
                setBusy(false)
                setStatus(err.message ?: "Could not reload account.", true)
            }
    }

    private fun handleAuthenticatedUser() {
        val user = auth?.currentUser ?: return
        if (!user.isEmailVerified) {
            verifyButton.visibility = View.VISIBLE
            resendButton.visibility = View.VISIBLE
            setStatus("Verify your email address first, then tap Confirm Admin.", true)
            return
        }
        attemptOwnerClaim()
    }

    private fun attemptOwnerClaim() {
        val user = auth?.currentUser ?: return
        if (claimInProgress) return
        claimInProgress = true
        setBusy(true, "Confirming immutable app owner with backend…")
        user.getIdToken(true)
            .addOnSuccessListener { tok ->
                val jwt = tok.token.orEmpty()
                if (jwt.isBlank()) {
                    claimInProgress = false
                    setBusy(false)
                    setStatus("Missing ID token.", true)
                    return@addOnSuccessListener
                }
                AdminOwnerBootstrapManager.claimOwner(this, jwt) { res ->
                    claimInProgress = false
                    setBusy(false)
                    if (res.success) {
                        val finalEmail = res.ownerEmail.ifBlank { user.email.orEmpty() }
                        AdminOwnerBootstrapManager.markOwnerRegistered(this, finalEmail, res.ownerUid, res.portalUrl)
                        runCatching { auth?.signOut() }
                        showOwnerComplete(finalEmail)
                        setResult(RESULT_OK)
                    } else {
                        runCatching { auth?.signOut() }
                        setStatus(res.message, true)
                    }
                }
            }
            .addOnFailureListener { err ->
                claimInProgress = false
                setBusy(false)
                setStatus(err.message ?: "Failed to read ID token.", true)
            }
    }

    private fun showOwnerComplete(email: String) {
        val labelEmail = email.ifBlank { "Registered Owner" }
        setStatus(
            "Permanent Admin Confirmed: $labelEmail. This owner cannot be changed from the APK. Open the web portal to manage StrictRecords.",
            false
        )
        emailInput.isEnabled = false
        passwordInput.isEnabled = false
        googleButton.visibility = View.GONE
        signInButton.visibility = View.GONE
        verifyButton.visibility = View.GONE
        resendButton.visibility = View.GONE
        portalButton.visibility = View.VISIBLE
    }

    private fun openPortal() {
        val portal = AdminOwnerBootstrapManager.portalUrlLocally(this)
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(portal))) }
            .onFailure { Toast.makeText(this, "Open portal: $portal", Toast.LENGTH_LONG).show() }
        finish()
    }

    private fun setBusy(busy: Boolean, msg: String = "") {
        if (msg.isNotBlank()) {
            statusText.text = msg
            statusText.setTextColor(Color.rgb(200, 220, 206))
        }
        setAuthButtonsEnabled(!busy)
    }

    private fun setStatus(msg: String, error: Boolean) {
        statusText.text = msg
        statusText.setTextColor(if (error) Color.rgb(243, 106, 112) else Color.rgb(56, 217, 135))
    }

    private fun setAuthButtonsEnabled(enabled: Boolean) {
        googleButton.isEnabled = enabled
        signInButton.isEnabled = enabled
        verifyButton.isEnabled = enabled
        resendButton.isEnabled = enabled
    }

    private fun label(text: String, sp: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        this.text = text
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(text: String, primary: Boolean): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 14f
        setPadding(dp(16), dp(12), dp(16), dp(12))
        if (primary) {
            setTextColor(Color.rgb(7, 20, 13))
            background = rounded(Color.rgb(53, 217, 121), Color.rgb(53, 217, 121), 12)
        } else {
            setTextColor(Color.rgb(241, 246, 242))
            background = rounded(Color.rgb(21, 31, 27), Color.rgb(38, 55, 47), 12)
        }
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
