@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * StrictRecords — Live GPS + CameraX Fresh Snapshot + Gemma Location Verification
 * - Auto-selects the registered place for College, Office, Gym, Travel, Home, or Other.
 * - Guides user to VerifiedPlacesActivity if the required category place is not yet registered.
 * - Acquires fresh foreground GPS fix (rejecting stale, inaccurate, or mocked fixes).
 * - Displays interactive map with registered pin, geofence boundary, current GPS dot & Haversine distance.
 * - Captures fresh CameraX photograph(s) ONLY during active verification (no gallery image picker).
 * - Associates photo SHA-256 + GPS metadata and validates via Gemma (online or offline queued).
 */
class LocationEvidenceCaptureActivity : Activity(), LifecycleOwner {

    companion object {
        const val REQUEST_CODE = 529
        const val EXTRA_PLACE_ID = "extra_loc_ev_place_id"
        const val EXTRA_ACTIVITY_TYPE = "extra_loc_ev_activity_type"
        const val EXTRA_ACTIVITY_ID = "extra_loc_ev_activity_id"
        const val EXTRA_REQUIRED_PHOTOS = "extra_loc_ev_required_photos"
        const val EXTRA_EVIDENCE_CONTEXT = "extra_loc_ev_evidence_context"

        const val EXTRA_RESULT_EVIDENCE_ID = "result_loc_ev_id"
        const val EXTRA_RESULT_FINAL_VERDICT = "result_loc_ev_final_verdict"
        const val EXTRA_RESULT_GEMMA_VERDICT = "result_loc_ev_gemma_verdict"
        const val EXTRA_RESULT_GPS_VERIFIED = "result_loc_ev_gps_verified"
        const val EXTRA_RESULT_PHOTO_PATHS = "result_loc_ev_photo_paths"
        const val EXTRA_RESULT_PHOTO_METADATA = "result_loc_ev_photo_metadata"
        const val EXTRA_RESULT_CONTEXT = "result_loc_ev_evidence_context"
        const val EXTRA_RESULT_FIX_JSON = "result_loc_ev_fix_json"
        const val EXTRA_RESULT_PLACE_ID = "result_loc_ev_place_id"

        private const val REQ_PERMISSIONS = 812
        private const val REQ_REGISTER_PLACE = 813
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    private val uiHandler = Handler(Looper.getMainLooper())

    private var activityType: String = "COLLEGE"
    private var activityId: String = ""
    private var evidenceContext: String = ""
    private var requiredPhotos: Int = 1
    private var targetCategory: VerifiedPlacesManager.PlaceCategory = VerifiedPlacesManager.PlaceCategory.COLLEGE
    private var targetPlace: VerifiedPlacesManager.VerifiedPlace? = null
    private var latestFix: VerifiedPlacesManager.ActivityLocationFix? = null
    private var lastSubmissionResult: VerifiedPlacesManager.LocationEvidenceSubmissionResult? = null

    private val capturedFiles = mutableListOf<File>()
    private val capturedSha256s = mutableListOf<String>()
    private val capturedAtEpochMs = mutableListOf<Long>()
    private val capturedFixJson = mutableListOf<String>()

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashEnabled = false
    private var isCapturingPhoto = false
    private var isSubmittingGemma = false
    private var mapLoaded = false

    private lateinit var statusChip: TextView
    private lateinit var missingPlaceCard: LinearLayout
    private lateinit var missingPlaceMessage: TextView
    private lateinit var placeSummaryText: TextView
    private lateinit var gpsDetailsText: TextView
    private lateinit var distanceBadgeText: TextView
    private lateinit var miniMapWebView: WebView
    private lateinit var offlineMiniMap: OfflineMiniMapView
    private lateinit var cameraSectionCard: LinearLayout
    private lateinit var previewView: PreviewView
    private lateinit var capturedThumbRow: LinearLayout
    private lateinit var captureProgressLabel: TextView
    private lateinit var btnCaptureSnapshot: TextView
    private lateinit var btnRetakeSnapshot: TextView
    private lateinit var btnFlashToggle: TextView
    private lateinit var noteInput: EditText
    private lateinit var btnSubmitVerification: TextView
    private lateinit var progressSpinner: ProgressBar
    private lateinit var verdictCard: LinearLayout
    private lateinit var verdictTitleText: TextView
    private lateinit var verdictBodyText: TextView
    private lateinit var btnDoneReturn: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        activityType = intent.getStringExtra(EXTRA_ACTIVITY_TYPE).orEmpty().ifBlank { "COLLEGE" }.uppercase(Locale.US)
        activityId = intent.getStringExtra(EXTRA_ACTIVITY_ID).orEmpty()
        evidenceContext = intent.getStringExtra(EXTRA_EVIDENCE_CONTEXT).orEmpty().uppercase(Locale.US)
        requiredPhotos = intent.getIntExtra(EXTRA_REQUIRED_PHOTOS, 1).coerceIn(1, 2)
        targetCategory = mapActivityToCategory(activityType)

        buildUi()
        resolveTargetPlace()
        ensurePermissionsAndStart()
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onPause() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onPause()
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        cameraProvider?.unbindAll()
        super.onDestroy()
    }

    private fun mapActivityToCategory(type: String): VerifiedPlacesManager.PlaceCategory {
        val up = type.uppercase(Locale.US)
        return when {
            up.contains("GYM") -> VerifiedPlacesManager.PlaceCategory.GYM
            up.contains("OFFICE") -> VerifiedPlacesManager.PlaceCategory.OFFICE
            up.contains("TRAVEL") || up.contains("CAR") -> VerifiedPlacesManager.PlaceCategory.TRAVEL
            up.contains("HOME") -> VerifiedPlacesManager.PlaceCategory.HOME
            up.contains("COLLEGE") || up.contains("ATTENDANCE") -> VerifiedPlacesManager.PlaceCategory.COLLEGE
            else -> VerifiedPlacesManager.PlaceCategory.parse(up)
        }
    }

    private fun resolveTargetPlace() {
        val explicitId = intent.getStringExtra(EXTRA_PLACE_ID).orEmpty()
        val allConfirmed = VerifiedPlacesManager.getSavedPlaces(this).filter { it.isConfirmed() }
        targetPlace = when {
            explicitId.isNotBlank() -> allConfirmed.firstOrNull { it.placeId == explicitId }
            else -> null
        } ?: allConfirmed.firstOrNull { it.category == targetCategory }

        if (targetPlace == null) {
            missingPlaceCard.visibility = View.VISIBLE
            cameraSectionCard.visibility = View.GONE
            missingPlaceMessage.text = "No confirmed ${targetCategory.displayLabel} location is registered yet.\nRegister & confirm your ${targetCategory.displayLabel} map pin before capturing physical-presence evidence."
            placeSummaryText.text = "Registered Place: None for ${targetCategory.displayLabel}"
            setStatus("OFFLINE", tone = "amber")
        } else {
            missingPlaceCard.visibility = View.GONE
            cameraSectionCard.visibility = View.VISIBLE
            val pl = targetPlace!!
            val addr = if (pl.address.isNotBlank()) "\n${pl.address}" else ""
            placeSummaryText.text = String.format(
                Locale.US,
                "Registered Place: %s (v%d)%s\nTarget Pin: %.5f, %.5f · Geofence Radius: %dm",
                pl.placeName,
                pl.version,
                addr,
                pl.latitude,
                pl.longitude,
                pl.geofenceRadiusMeters.toInt()
            )
            updateMiniMap()
        }
    }

    private fun ensurePermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (!VerifiedPlacesManager.hasLocationPermission(this)) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQ_PERMISSIONS)
            return
        }
        startCameraPreview()
        if (targetPlace != null) {
            acquireFreshGpsFix()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            val hasLoc = VerifiedPlacesManager.hasLocationPermission(this)
            if (hasCam) startCameraPreview()
            if (hasLoc && targetPlace != null) {
                acquireFreshGpsFix()
            } else if (!hasLoc) {
                setStatus("ACCURACY INSUFFICIENT", tone = "error")
                gpsDetailsText.text = "Foreground Location permission denied — grant Location permission to validate physical presence."
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_REGISTER_PLACE) {
            val savedId = data?.getStringExtra(VerifiedPlacesActivity.EXTRA_SELECTED_PLACE_ID).orEmpty()
            if (savedId.isNotBlank()) {
                intent.putExtra(EXTRA_PLACE_ID, savedId)
            }
            resolveTargetPlace()
            if (targetPlace != null) {
                startCameraPreview()
                acquireFreshGpsFix()
            }
        }
    }

    private fun setStatus(label: String, tone: String = "amber") {
        val p = EverydayTropicalTheme.palette(this)
        statusChip.text = label
        val col = when (tone) {
            "green" -> p.green
            "error" -> p.error
            else -> p.amber
        }
        statusChip.setTextColor(Color.parseColor(col))
        statusChip.background = TropicalDesignComponents.cardDrawable(this, p.surfaceForest, col, 99f)
    }

    private fun acquireFreshGpsFix() {
        val place = targetPlace ?: return
        if (!VerifiedPlacesManager.hasLocationPermission(this)) {
            ensurePermissionsAndStart()
            return
        }
        val p = EverydayTropicalTheme.palette(this)
        setStatus("GPS SEARCHING", tone = "amber")
        gpsDetailsText.text = "Acquiring fresh device GPS coordinates, horizontal accuracy & provider…"
        distanceBadgeText.text = "Waiting for fresh GPS fix…"
        distanceBadgeText.setTextColor(Color.parseColor(p.amber))

        VerifiedPlacesManager.captureActivityLocationFix(
            context = this,
            selectedPlace = place,
            categories = setOf(place.category),
            requirePlaceConfirmed = true
        ) { fix ->
            uiHandler.post {
                latestFix = fix
                val hasCoords = fix.latitude != null && fix.longitude != null
                val accStr = fix.accuracyMeters?.let { String.format(Locale.US, "±%.0f m", it) } ?: "Unavailable"
                val distStr = fix.distanceMeters?.let { String.format(Locale.US, "%.0f m", it) } ?: "--"
                val tsLabel = fix.capturedAtIst.ifBlank { VerifiedPlacesManager.formatIstDisplay(fix.capturedAtUtc) }

                when {
                    fix.isMockLocation -> {
                        setStatus("LOCATION MISMATCH", tone = "error")
                        distanceBadgeText.text = "MOCK LOCATION REJECTED · Disable mock GPS providers"
                        distanceBadgeText.setTextColor(Color.parseColor(p.error))
                    }
                    !hasCoords -> {
                        setStatus(if (HardwareDeviceVerifier.isNetworkOrWifiAvailable(this)) "ACCURACY INSUFFICIENT" else "OFFLINE", tone = "error")
                        distanceBadgeText.text = "GPS Signal Unavailable · Step outdoors & tap Refresh GPS"
                        distanceBadgeText.setTextColor(Color.parseColor(p.error))
                    }
                    fix.validationState == VerifiedPlacesManager.PlaceValidationState.GPS_ACCURACY_INSUFFICIENT -> {
                        setStatus("ACCURACY INSUFFICIENT", tone = "amber")
                        distanceBadgeText.text = "LOCATION ACCURACY INSUFFICIENT ($accStr > ${VerifiedPlacesManager.configuredMaxGpsAccuracyMeters(this).toInt()}m) · Request another fix"
                        distanceBadgeText.setTextColor(Color.parseColor(p.amber))
                    }
                    fix.isVerified -> {
                        setStatus("LOCATION MATCHED", tone = "green")
                        distanceBadgeText.text = "INSIDE GEOFENCE · Distance $distStr (≤ ${place.geofenceRadiusMeters.toInt()}m) · Acc $accStr"
                        distanceBadgeText.setTextColor(Color.parseColor(p.green))
                    }
                    else -> {
                        setStatus("LOCATION MISMATCH", tone = "error")
                        distanceBadgeText.text = "OUTSIDE GEOFENCE · Distance $distStr (> ${place.geofenceRadiusMeters.toInt()}m) · Acc $accStr"
                        distanceBadgeText.setTextColor(Color.parseColor(p.error))
                    }
                }

                val coordLine = if (hasCoords) {
                    String.format(Locale.US, "Detected GPS: %.6f, %.6f (%s)", fix.latitude, fix.longitude, fix.provider.ifBlank { "GPS" })
                } else {
                    "Detected GPS: No valid fix received"
                }
                gpsDetailsText.text = "$coordLine\nAccuracy: $accStr · Updated: $tsLabel"
                updateMiniMap()
                refreshSubmitButtonState()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun buildUi() {
        val p = EverydayTropicalTheme.palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
            setPadding(dp(16), dp(14), dp(16), dp(28))
        }

        // Header
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Location & Evidence Verification"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = EverydayTropicalTheme.serifBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        titleCol.addView(TextView(this).apply {
            text = "Activity: $activityType · Fresh GPS + Live CameraX + Gemma"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor(p.textSecondary))
        })
        topBar.addView(titleCol)

        statusChip = TextView(this).apply {
            text = "GPS SEARCHING"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        topBar.addView(statusChip)
        root.addView(topBar)
        setStatus("GPS SEARCHING")

        // Missing Place Guidance Card
        missingPlaceCard = TropicalDesignComponents.standardCard(this, accentGoldBorder = true).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        missingPlaceCard.addView(TextView(this).apply {
            text = "REGISTRATION REQUIRED"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.amber))
        })
        missingPlaceMessage = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, dp(4), 0, dp(10))
        }
        missingPlaceCard.addView(missingPlaceMessage)
        missingPlaceCard.addView(TextView(this).apply {
            text = "📍 Open Location Management & Register Place"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor("#030907"))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, "#10B981", "#10B981", 10f)
            setOnClickListener {
                val regIntent = Intent(this@LocationEvidenceCaptureActivity, VerifiedPlacesActivity::class.java).apply {
                    putExtra(VerifiedPlacesActivity.EXTRA_INITIAL_CATEGORY, targetCategory.name)
                    putExtra(VerifiedPlacesActivity.EXTRA_SUGGEST_COLLEGE, targetCategory == VerifiedPlacesManager.PlaceCategory.COLLEGE)
                    putExtra(VerifiedPlacesActivity.EXTRA_RETURN_PLACE_ON_SAVE, true)
                }
                startActivityForResult(regIntent, REQ_REGISTER_PLACE)
            }
        })
        root.addView(missingPlaceCard)

        // GPS + Interactive Map Card
        val gpsCard = TropicalDesignComponents.standardCard(this, accentGoldBorder = false).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        placeSummaryText = TextView(this).apply {
            text = "Loading registered place…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.green))
            setPadding(0, 0, 0, dp(6))
        }
        gpsCard.addView(placeSummaryText)

        distanceBadgeText = TextView(this).apply {
            text = "Acquiring GPS fix…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.amber))
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, p.surfaceForest, p.border, 8f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        gpsCard.addView(distanceBadgeText)

        gpsDetailsText = TextView(this).apply {
            text = "Detected GPS: Searching…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, 0, 0, dp(8))
        }
        gpsCard.addView(gpsDetailsText)

        val mapHolder = object : FrameLayout(this) {
            override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean {
                if (ev?.actionMasked == MotionEvent.ACTION_DOWN || ev?.actionMasked == MotionEvent.ACTION_MOVE) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return super.onInterceptTouchEvent(ev)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(175)).apply {
                bottomMargin = dp(8)
            }
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, p.surfaceSolid, p.border, 12f)
            clipToOutline = true
        }
        offlineMiniMap = OfflineMiniMapView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        miniMapWebView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            visibility = View.GONE
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.evaluateJavascript("typeof L !== 'undefined'") { res ->
                        if (res == "true") {
                            mapLoaded = true
                            visibility = View.VISIBLE
                            pushMiniMapCoords()
                        } else {
                            visibility = View.GONE
                        }
                    }
                }
            }
        }
        mapHolder.addView(offlineMiniMap)
        mapHolder.addView(miniMapWebView)
        gpsCard.addView(mapHolder)

        val gpsActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        gpsActionRow.addView(TextView(this).apply {
            text = "🔄 Refresh Fresh GPS"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.green))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, p.surfaceForest, p.green, 8f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener { acquireFreshGpsFix() }
        })
        gpsActionRow.addView(TextView(this).apply {
            text = "📍 Manage Place"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.amber))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, p.surfaceSolid, p.amber, 8f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val regIntent = Intent(this@LocationEvidenceCaptureActivity, VerifiedPlacesActivity::class.java).apply {
                    putExtra(VerifiedPlacesActivity.EXTRA_INITIAL_CATEGORY, targetCategory.name)
                    putExtra(VerifiedPlacesActivity.EXTRA_RETURN_PLACE_ON_SAVE, true)
                }
                startActivityForResult(regIntent, REQ_REGISTER_PLACE)
            }
        })
        gpsCard.addView(gpsActionRow)
        root.addView(gpsCard)

        // Live CameraX Snapshot Section (NO gallery upload allowed)
        cameraSectionCard = TropicalDesignComponents.standardCard(this, accentGoldBorder = false).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        cameraSectionCard.addView(TextView(this).apply {
            text = "Live CameraX Evidence Snapshot (Gallery Photos Disabled)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.green))
            setPadding(0, 0, 0, dp(6))
        })

        val camHolder = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250)).apply {
                bottomMargin = dp(8)
            }
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, "#000000", p.green, 12f)
            clipToOutline = true
        }
        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        camHolder.addView(previewView)
        cameraSectionCard.addView(camHolder)

        val camToolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        camToolsRow.addView(TextView(this).apply {
            text = "🔄 Flip Camera"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, p.surfaceSolid, p.border, 8f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
            setOnClickListener {
                lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                    CameraSelector.LENS_FACING_FRONT
                } else {
                    CameraSelector.LENS_FACING_BACK
                }
                startCameraPreview()
            }
        })
        btnFlashToggle = TextView(this).apply {
            text = "⚡ Flash: OFF"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, p.surfaceSolid, p.border, 8f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                flashEnabled = !flashEnabled
                camera?.cameraControl?.enableTorch(flashEnabled)
                text = if (flashEnabled) "⚡ Flash: ON" else "⚡ Flash: OFF"
            }
        }
        camToolsRow.addView(btnFlashToggle)
        cameraSectionCard.addView(camToolsRow)

        captureProgressLabel = TextView(this).apply {
            text = "0 / $requiredPhotos FRESH PHOTO(S) CAPTURED"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.amber))
            setPadding(0, 0, 0, dp(6))
        }
        cameraSectionCard.addView(captureProgressLabel)

        btnCaptureSnapshot = TextView(this).apply {
            text = if (requiredPhotos > 1) "📸 CAPTURE FRESH SNAPSHOT (1 / $requiredPhotos)" else "📸 CAPTURE FRESH SNAPSHOT"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor("#030907"))
            gravity = Gravity.CENTER
            minimumHeight = dp(46)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, "#F59E0B", "#F59E0B", 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            setOnClickListener { captureFreshPhoto() }
        }
        cameraSectionCard.addView(btnCaptureSnapshot)

        capturedThumbRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        cameraSectionCard.addView(capturedThumbRow)

        btnRetakeSnapshot = TextView(this).apply {
            text = "🗑 Clear & Retake Fresh Photo(s)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.amber))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, p.surfaceSolid, p.amber, 8f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            setOnClickListener {
                capturedFiles.clear()
                capturedSha256s.clear()
                capturedAtEpochMs.clear()
                capturedFixJson.clear()
                renderCapturedThumbnails()
                refreshSubmitButtonState()
            }
        }
        cameraSectionCard.addView(btnRetakeSnapshot)

        noteInput = EditText(this).apply {
            hint = "Optional context note (e.g. Lab block B, Gym floor, Bus stop)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(p.textPrimary))
            setHintTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, p.surfaceSolid, p.border, 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        cameraSectionCard.addView(noteInput)

        btnSubmitVerification = TextView(this).apply {
            text = "🚀 VALIDATE GPS + PHOTO WITH GEMMA"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor("#030907"))
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            alpha = 0.45f
            isEnabled = false
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, "#10B981", "#10B981", 12f)
            setOnClickListener { submitToGemmaAndBackend() }
        }
        cameraSectionCard.addView(btnSubmitVerification)

        progressSpinner = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply {
                topMargin = dp(8)
            }
        }
        cameraSectionCard.addView(progressSpinner)
        root.addView(cameraSectionCard)

        // Verdict Result Card
        verdictCard = TropicalDesignComponents.standardCard(this, accentGoldBorder = true).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        verdictTitleText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor(p.green))
        }
        verdictCard.addView(verdictTitleText)

        verdictBodyText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, dp(6), 0, dp(10))
        }
        verdictCard.addView(verdictBodyText)

        btnDoneReturn = TextView(this).apply {
            text = "✓ Use Verified Evidence & Return"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = EverydayTropicalTheme.sansBold(this@LocationEvidenceCaptureActivity)
            setTextColor(Color.parseColor("#030907"))
            gravity = Gravity.CENTER
            minimumHeight = dp(46)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = TropicalDesignComponents.cardDrawable(this@LocationEvidenceCaptureActivity, "#10B981", "#10B981", 10f)
            setOnClickListener { finishWithResult() }
        }
        verdictCard.addView(btnDoneReturn)
        root.addView(verdictCard)

        initMiniMapHtml()
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        })
    }

    private fun initMiniMapHtml() {
        val html = """
            <!doctype html><html><head><meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no"/>
            <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
            <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
            <style>html,body,#m{margin:0;padding:0;width:100%;height:100%;background:#06150F;}</style>
            </head><body><div id="m"></div><script>
            (function(){
              if(typeof L==='undefined') return;
              var map=L.map('m',{zoomControl:true,attributionControl:false}).setView([12.8729,80.2221],16);
              L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png',{maxZoom:19,subdomains:'abcd'}).addTo(map);
              var grp=L.layerGroup().addTo(map);
              window.updateMini=function(pLat,pLon,rad,gLat,gLon,acc){
                grp.clearLayers();
                var pts=[];
                if(pLat!==null && pLon!==null){
                  pts.push([pLat,pLon]);
                  L.circle([pLat,pLon],{radius:rad||150,color:'#10B981',fillOpacity:0.16}).addTo(grp);
                  L.circleMarker([pLat,pLon],{radius:7,color:'#FFFBEB',fillColor:'#F59E0B',fillOpacity:1}).addTo(grp);
                }
                if(gLat!==null && gLon!==null){
                  pts.push([gLat,gLon]);
                  L.circle([gLat,gLon],{radius:Math.max(acc||15,6),color:'#38BDF8',weight:1,fillOpacity:0.12}).addTo(grp);
                  L.circleMarker([gLat,gLon],{radius:6,color:'#FFFFFF',fillColor:'#38BDF8',fillOpacity:1}).addTo(grp);
                }
                if(pts.length===2){
                  L.polyline(pts,{color:'#38BDF8',weight:2,dashArray:'5,5'}).addTo(grp);
                  map.fitBounds(L.latLngBounds(pts),{padding:[24,24],maxZoom:17});
                } else if(pts.length===1){
                  map.setView(pts[0],16);
                }
              };
            })();
            </script></body></html>
        """.trimIndent()
        miniMapWebView.loadDataWithBaseURL("https://localhost/", html, "text/html", "UTF-8", null)
    }

    private fun updateMiniMap() {
        val pl = targetPlace
        val fix = latestFix
        offlineMiniMap.updateCoords(
            pLat = pl?.latitude,
            pLon = pl?.longitude,
            radM = pl?.geofenceRadiusMeters ?: 150.0,
            gLat = fix?.latitude,
            gLon = fix?.longitude
        )
        if (mapLoaded) pushMiniMapCoords()
    }

    private fun pushMiniMapCoords() {
        val pl = targetPlace
        val fix = latestFix
        val pLatStr = pl?.latitude?.toString() ?: "null"
        val pLonStr = pl?.longitude?.toString() ?: "null"
        val radStr = (pl?.geofenceRadiusMeters ?: 150.0).toString()
        val gLatStr = fix?.latitude?.toString() ?: "null"
        val gLonStr = fix?.longitude?.toString() ?: "null"
        val accStr = (fix?.accuracyMeters ?: 15.0).toString()
        miniMapWebView.evaluateJavascript("window.updateMini && window.updateMini($pLatStr,$pLonStr,$radStr,$gLatStr,$gLonStr,$accStr);", null)
    }

    private fun startCameraPreview() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            runCatching {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                imageCapture = capture
                val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
                camera = provider.bindToLifecycle(this, selector, preview, capture)
                camera?.cameraControl?.enableTorch(flashEnabled)
            }.onFailure { e ->
                Toast.makeText(this, "CameraX unavailable: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun captureFreshPhoto() {
        if (isCapturingPhoto || isSubmittingGemma) return
        if (capturedFiles.size >= requiredPhotos) {
            Toast.makeText(this, "All $requiredPhotos required snapshot(s) captured. Tap Validate with Gemma or Clear to retake.", Toast.LENGTH_SHORT).show()
            return
        }
        val place = targetPlace
        if (place == null) {
            Toast.makeText(this, "Select a confirmed place before capturing evidence.", Toast.LENGTH_LONG).show()
            return
        }
        if (imageCapture == null) {
            Toast.makeText(this, "Camera preview initializing — wait a second and tap again.", Toast.LENGTH_SHORT).show()
            startCameraPreview()
            return
        }
        isCapturingPhoto = true
        btnCaptureSnapshot.text = "Checking fresh GPS before capture…"
        VerifiedPlacesManager.captureActivityLocationFix(
            context = this,
            selectedPlace = place,
            categories = setOf(place.category),
            requirePlaceConfirmed = true
        ) { fix ->
            uiHandler.post {
                if (!fix.isVerified) {
                    isCapturingPhoto = false
                    Toast.makeText(this, "Photo not captured: ${fix.explanation}", Toast.LENGTH_LONG).show()
                    refreshSubmitButtonState()
                    return@post
                }
                latestFix = fix
                capturePhotoWithFix(fix)
            }
        }
    }

    private fun capturePhotoWithFix(fix: VerifiedPlacesManager.ActivityLocationFix) {
        val capture = imageCapture
        if (capture == null) {
            isCapturingPhoto = false
            Toast.makeText(this, "Camera preview initializing — wait a second and tap again.", Toast.LENGTH_SHORT).show()
            startCameraPreview()
            refreshSubmitButtonState()
            return
        }
        val dir = File(filesDir, "location_evidence").apply { mkdirs() }
        val outFile = File(dir, "loc_snap_${System.currentTimeMillis()}_${capturedFiles.size + 1}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
        isCapturingPhoto = true
        btnCaptureSnapshot.text = "Capturing fresh frame…"

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    isCapturingPhoto = false
                    val bytes = runCatching { outFile.readBytes() }.getOrDefault(ByteArray(0))
                    if (bytes.size < 128) {
                        Toast.makeText(this@LocationEvidenceCaptureActivity, "Captured frame was empty — please retry.", Toast.LENGTH_SHORT).show()
                        refreshSubmitButtonState()
                        return
                    }
                    val sha = DisciplineScoringRules.computeSha256Hex(bytes)
                    val capturedAt = System.currentTimeMillis()
                    capturedFiles.add(outFile)
                    capturedSha256s.add(sha)
                    capturedAtEpochMs.add(capturedAt)
                    capturedFixJson.add(fix.toJson().toString())
                    setStatus("PHOTO CAPTURED", tone = "green")
                    renderCapturedThumbnails()
                    refreshSubmitButtonState()
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturingPhoto = false
                    Toast.makeText(this@LocationEvidenceCaptureActivity, "Camera capture error: ${exception.message}", Toast.LENGTH_LONG).show()
                    refreshSubmitButtonState()
                }
            }
        )
    }

    private fun renderCapturedThumbnails() {
        val p = EverydayTropicalTheme.palette(this)
        capturedThumbRow.removeAllViews()
        if (capturedFiles.isEmpty()) {
            capturedThumbRow.visibility = View.GONE
            btnRetakeSnapshot.visibility = View.GONE
            captureProgressLabel.text = "0 / $requiredPhotos FRESH PHOTO(S) CAPTURED"
            btnCaptureSnapshot.text = if (requiredPhotos > 1) "📸 CAPTURE FRESH SNAPSHOT (1 / $requiredPhotos)" else "📸 CAPTURE FRESH SNAPSHOT"
            return
        }
        capturedThumbRow.visibility = View.VISIBLE
        btnRetakeSnapshot.visibility = View.VISIBLE
        captureProgressLabel.text = "${capturedFiles.size} / $requiredPhotos FRESH PHOTO(S) CAPTURED · SHA-256 ${capturedSha256s.last().take(12)}…"
        btnCaptureSnapshot.text = if (capturedFiles.size < requiredPhotos) {
            "📸 CAPTURE FRESH SNAPSHOT (${capturedFiles.size + 1} / $requiredPhotos)"
        } else {
            "✓ ALL $requiredPhotos SNAPSHOT(S) CAPTURED"
        }

        capturedFiles.forEachIndexed { idx, file ->
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < capturedFiles.lastIndex) rightMargin = dp(8)
                }
            }
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(88))
                scaleType = ImageView.ScaleType.CENTER_CROP
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                setImageBitmap(BitmapFactory.decodeFile(file.absolutePath, opts))
            }
            col.addView(iv)
            col.addView(TextView(this).apply {
                text = "Photo ${idx + 1} · ${file.length() / 1024} KB · ${capturedSha256s[idx].take(8)}…"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(2), 0, 0)
            })
            capturedThumbRow.addView(col)
        }
    }

    private fun refreshSubmitButtonState() {
        val fix = latestFix
        val hasValidFix = fix != null &&
            fix.latitude != null &&
            fix.longitude != null &&
            !fix.isMockLocation &&
            fix.validationState != VerifiedPlacesManager.PlaceValidationState.GPS_ACCURACY_INSUFFICIENT
        val ready = targetPlace != null && capturedFiles.size >= requiredPhotos && hasValidFix && !isSubmittingGemma
        btnSubmitVerification.isEnabled = ready
        btnSubmitVerification.alpha = if (ready) 1.0f else 0.45f
    }

    private fun submitToGemmaAndBackend() {
        val place = targetPlace ?: return
        val fix = latestFix ?: return
        val primaryPhoto = capturedFiles.firstOrNull() ?: return
        if (isSubmittingGemma) return

        isSubmittingGemma = true
        refreshSubmitButtonState()
        progressSpinner.visibility = View.VISIBLE
        verdictCard.visibility = View.GONE
        setStatus("GEMMA ANALYZING", tone = "amber")
        btnSubmitVerification.text = "GEMMA ANALYZING PHOTO + GPS…"
        val note = noteInput.text?.toString()?.trim().orEmpty()

        Thread {
            val res = VerifiedPlacesManager.submitLocationEvidenceBlocking(
                context = this,
                place = place,
                activityType = activityType,
                activityId = activityId,
                fix = fix,
                photoFile = primaryPhoto,
                userNote = note
            )
            uiHandler.post {
                isSubmittingGemma = false
                progressSpinner.visibility = View.GONE
                lastSubmissionResult = res
                btnSubmitVerification.text = "🚀 RE-VALIDATE GPS + PHOTO WITH GEMMA"
                refreshSubmitButtonState()

                val p = EverydayTropicalTheme.palette(this)
                val badge = when {
                    !res.syncedOnline -> "OFFLINE"
                    res.finalVerdict == "APPROVED" -> "APPROVED"
                    !res.gpsVerified -> "LOCATION MISMATCH"
                    else -> res.uiStatusBadge
                }
                val tone = when {
                    res.finalVerdict == "APPROVED" && res.gpsVerified -> "green"
                    !res.gpsVerified || res.finalVerdict == "REJECTED" -> "error"
                    else -> "amber"
                }
                setStatus(badge, tone = tone)

                verdictCard.visibility = View.VISIBLE
                verdictTitleText.text = if (!res.syncedOnline) {
                    "OFFLINE — LOCATION CHECK SAVED LOCALLY"
                } else {
                    "VERDICT: ${res.finalVerdict} (GPS: ${if (res.gpsVerified) "LOCATION MATCHED" else "LOCATION MISMATCH"} · Gemma: ${res.gemmaVerdict})"
                }
                verdictTitleText.setTextColor(Color.parseColor(if (res.finalVerdict == "APPROVED" && res.gpsVerified) p.green else p.amber))
                verdictBodyText.text = buildString {
                    append("Evidence ID: ${res.evidenceId}\n")
                    append("Place: ${place.placeName} (v${place.version})\n")
                    append("Sync State: ${if (res.syncedOnline) "Acknowledged by Backend" else "PENDING SYNC (Queued Locally)"}\n")
                    append("Summary: ${res.summaryMessage}")
                }
            }
        }.start()
    }

    private fun finishWithResult() {
        val res = lastSubmissionResult
        val fix = latestFix
        val out = Intent().apply {
            putExtra(EXTRA_RESULT_CONTEXT, evidenceContext)
            putExtra(EXTRA_RESULT_EVIDENCE_ID, res?.evidenceId.orEmpty())
            putExtra(EXTRA_RESULT_FINAL_VERDICT, res?.finalVerdict.orEmpty())
            putExtra(EXTRA_RESULT_GEMMA_VERDICT, res?.gemmaVerdict.orEmpty())
            putExtra(EXTRA_RESULT_GPS_VERIFIED, res?.gpsVerified ?: (fix?.isVerified == true))
            putStringArrayListExtra(EXTRA_RESULT_PHOTO_PATHS, ArrayList(capturedFiles.map { it.absolutePath }))
            putExtra(EXTRA_RESULT_PHOTO_METADATA, org.json.JSONArray().apply {
                capturedFiles.indices.forEach { index ->
                    put(org.json.JSONObject().apply {
                        put("captured_at_ms", capturedAtEpochMs.getOrElse(index) { 0L })
                        put("sha256", capturedSha256s.getOrElse(index) { "" })
                        put("fix", runCatching { org.json.JSONObject(capturedFixJson.getOrElse(index) { "{}" }) }.getOrDefault(org.json.JSONObject()))
                    })
                }
            }.toString())
            putExtra(EXTRA_RESULT_FIX_JSON, fix?.toJson()?.toString().orEmpty())
            putExtra(EXTRA_RESULT_PLACE_ID, targetPlace?.placeId.orEmpty())
        }
        setResult(RESULT_OK, out)
        finish()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class OfflineMiniMapView(context: android.content.Context) : View(context) {
        private var pLat: Double? = null
        private var pLon: Double? = null
        private var radM: Double = 150.0
        private var gLat: Double? = null
        private var gLon: Double? = null

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#143325")
            strokeWidth = 2f
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#10B981")
            strokeWidth = 3.5f
            style = Paint.Style.STROKE
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(44, 16, 185, 129)
            style = Paint.Style.FILL
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38BDF8")
            strokeWidth = 3f
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D1FAE5")
            textSize = 24f
            textAlign = Paint.Align.CENTER
        }

        fun updateCoords(pLat: Double?, pLon: Double?, radM: Double, gLat: Double?, gLon: Double?) {
            this.pLat = pLat
            this.pLon = pLon
            this.radM = radM
            this.gLat = gLat
            this.gLon = gLon
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawColor(Color.parseColor("#06150F"))
            for (i in 1..5) {
                canvas.drawLine(w * i / 6f, 0f, w * i / 6f, h, gridPaint)
                canvas.drawLine(0f, h * i / 6f, w, h * i / 6f, gridPaint)
            }
            val cx = w / 2f
            val cy = h / 2f
            val plLat = pLat ?: return
            val plLon = pLon ?: return
            val radPx = (minOf(w, h) * 0.28f).coerceAtLeast(24f)
            canvas.drawCircle(cx, cy, radPx, fillPaint)
            canvas.drawCircle(cx, cy, radPx, ringPaint)
            canvas.drawCircle(cx, cy, 9f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F59E0B") })

            val curLat = gLat
            val curLon = gLon
            if (curLat != null && curLon != null) {
                val scale = radPx / (radM.coerceAtLeast(50.0) / 111_000.0)
                val gx = (cx + ((curLon - plLon) * scale).toFloat()).coerceIn(22f, w - 22f)
                val gy = (cy - ((curLat - plLat) * scale).toFloat()).coerceIn(22f, h - 34f)
                canvas.drawLine(cx, cy, gx, gy, linePaint)
                canvas.drawCircle(gx, gy, 9f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#38BDF8") })
            }
            canvas.drawText(String.format(Locale.US, "Target %.5f, %.5f (%dm)", plLat, plLon, radM.toInt()), cx, h - 12f, labelPaint)
        }
    }
}
