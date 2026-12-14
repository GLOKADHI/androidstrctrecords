@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone

/**
 * StrictRecords — Location Management & Interactive Multi-Marker Map
 * Categories: Home · College · Office · Gym · Travel · Other (CUSTOM)
 * - Default college search suggestion: Sathyabama Institute of Science and Technology, Semmencheri, Chennai (suggested search only; never auto-confirms coordinates).
 * - Full interactive map (Leaflet 1.9.4 + multi-marker OfflinePinPadView fallback):
 *   zoom in/out, pinch-to-zoom, drag/pan, map layer switch (Dark / Street / Satellite),
 *   Current GPS marker + accuracy circle, Registered Place marker(s) + geofence boundary circle(s),
 *   live Haversine distance readout, Recenter to GPS, Search This Area, and Fit All Markers.
 * - Requires explicit user pin confirmation before saving authoritative coordinates.
 * - Versioned place updates (never overwrites frozen coordinates of past GPS evidence submissions).
 */
class VerifiedPlacesActivity : Activity() {

    companion object {
        const val REQUEST_CODE = 522
        const val EXTRA_SUGGEST_COLLEGE = "extra_suggest_college"
        const val EXTRA_SELECTED_PLACE_ID = "extra_selected_place_id"
        const val EXTRA_INITIAL_CATEGORY = "extra_initial_category"
        const val EXTRA_AUTO_FETCH_GPS = "extra_auto_fetch_gps"
        const val EXTRA_RETURN_PLACE_ON_SAVE = "extra_return_place_on_save"
        private const val REQ_LOCATION_PERM = 721
        private const val REQ_VERIFY_EVIDENCE = 728
        private const val REQ_PHOTO_EXIF = 729
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private var editingPlaceId: String = ""
    private var editingPlaceVersion: Int = 1
    private var selectedCategory = VerifiedPlacesManager.PlaceCategory.COLLEGE
    private var selectedLat: Double? = null
    private var selectedLon: Double? = null
    private var selectedExternalPlaceId: String = ""
    private var pinSource: String = ""
    private var photoExifCaptureAtMs: Long = 0L

    private var liveDeviceLat: Double? = null
    private var liveDeviceLon: Double? = null
    private var detectedGpsAccuracy: Double? = null
    private var detectedGpsProvider: String = ""
    private var detectedGpsCapturedAtMs: Long = 0L
    private var detectedGpsCapturedAtUtc: String = ""
    private var detectedGpsMocked: Boolean = false

    private var lastValidationState: VerifiedPlacesManager.PlaceValidationState? = null
    private var resolvedQueryLabel: String = ""
    private var radiusMeters: Double = VerifiedPlacesManager.DEFAULT_GEOFENCE_RADIUS_METERS
    private var currentMapLayer: String = "dark"
    private var leafletShellLoaded = false
    private var leafletReady = false
    private var isFetchingGps = false
    private var isSearchingPlaces = false
    private var isSaving = false
    private var isSyncingEvidence = false

    private lateinit var rootScrollView: ScrollView
    private lateinit var editorTitleText: TextView
    private lateinit var nameInput: EditText
    private lateinit var addressInput: EditText
    private lateinit var notesInput: EditText
    private lateinit var btnResolvePlace: TextView
    private lateinit var placeSearchContainer: LinearLayout
    private lateinit var liveStatusChip: TextView
    private lateinit var validationStageBadge: TextView
    private lateinit var gpsStatusText: TextView
    private lateinit var coordsDisplayText: TextView
    private lateinit var distanceAccuracyHud: TextView
    private lateinit var radiusLabel: TextView
    private lateinit var radiusSeek: SeekBar
    private lateinit var pinConfirmCheckBox: CheckBox
    private lateinit var gpsLoadingBar: ProgressBar
    private lateinit var btnGetGps: TextView
    private lateinit var btnUseGpsAsPin: TextView
    private lateinit var btnSavePlace: TextView
    private lateinit var btnSaveOfflineUnresolved: TextView
    private lateinit var mapWebView: WebView
    private lateinit var offlinePinPad: OfflinePinPadView
    private lateinit var savedPlacesContainer: LinearLayout
    private lateinit var recentEvidenceContainer: LinearLayout
    private lateinit var suggestionBanner: LinearLayout
    private val categoryChips = mutableMapOf<VerifiedPlacesManager.PlaceCategory, TextView>()
    private val mapLayerChips = mutableMapOf<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        radiusMeters = VerifiedPlacesManager.getDefaultGeofenceRadiusMeters(this)
        val initCatRaw = intent.getStringExtra(EXTRA_INITIAL_CATEGORY).orEmpty()
        if (initCatRaw.isNotBlank()) {
            selectedCategory = VerifiedPlacesManager.PlaceCategory.parse(initCatRaw)
        }
        buildUi()
        initInteractiveMapShell()
        if (intent.getBooleanExtra(EXTRA_SUGGEST_COLLEGE, false) &&
            !VerifiedPlacesManager.hasConfirmedCollege(this) &&
            initCatRaw.isBlank()
        ) {
            selectedCategory = VerifiedPlacesManager.PlaceCategory.COLLEGE
            nameInput.setText(VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME)
        }
        updateCategoryChips()
        updateMapLayerChips()
        renderSavedPlaces()
        renderRecentEvidence()
        syncMapStateToViews(fitMode = "fit_all")
        refreshPlacesFromBackendAsync()
        if (intent.getBooleanExtra(EXTRA_AUTO_FETCH_GPS, true)) {
            uiHandler.postDelayed({
                if (VerifiedPlacesManager.hasLocationPermission(this)) {
                    fetchForegroundGps(movePinToGps = false)
                }
            }, 300L)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PHOTO_EXIF && resultCode == Activity.RESULT_OK) {
            data?.data?.let(::inspectPhotoExifLocation)
            return
        }
        if (requestCode == REQ_VERIFY_EVIDENCE) {
            renderSavedPlaces()
            renderRecentEvidence()
            refreshPlacesFromBackendAsync()
        }
    }

    private fun refreshPlacesFromBackendAsync() {
        Thread {
            VerifiedPlacesManager.syncPlacesFromBackend(this)
            VerifiedPlacesManager.syncPendingLocationEvidence(this)
            uiHandler.post {
                renderSavedPlaces()
                renderRecentEvidence()
                syncMapStateToViews(fitMode = "none")
            }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION_PERM) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                fetchForegroundGps(movePinToGps = selectedLat == null)
            } else {
                isFetchingGps = false
                gpsLoadingBar.visibility = View.GONE
                setStatusChip("OFFLINE", isError = true)
                gpsStatusText.text = "Foreground location permission denied. Grant Location permission to acquire device GPS."
                gpsStatusText.setTextColor(Color.parseColor(EverydayTropicalTheme.palette(this).error))
            }
        }
    }

    private fun categoryShortLabel(cat: VerifiedPlacesManager.PlaceCategory): String = when (cat) {
        VerifiedPlacesManager.PlaceCategory.HOME -> "Home"
        VerifiedPlacesManager.PlaceCategory.COLLEGE -> "College"
        VerifiedPlacesManager.PlaceCategory.OFFICE -> "Office"
        VerifiedPlacesManager.PlaceCategory.GYM -> "Gym"
        VerifiedPlacesManager.PlaceCategory.TRAVEL -> "Travel"
        VerifiedPlacesManager.PlaceCategory.CUSTOM -> "Other"
    }

    private fun setStatusChip(label: String, isOk: Boolean = false, isError: Boolean = false) {
        val p = EverydayTropicalTheme.palette(this)
        liveStatusChip.text = label
        val fg = when {
            isOk -> p.green
            isError -> p.error
            else -> p.amber
        }
        liveStatusChip.setTextColor(Color.parseColor(fg))
        liveStatusChip.background = TropicalDesignComponents.cardDrawable(this, p.surfaceForest, fg, 99f)
    }

    private fun fetchForegroundGps(movePinToGps: Boolean) {
        if (!VerifiedPlacesManager.hasLocationPermission(this)) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                REQ_LOCATION_PERM
            )
            return
        }
        val p = EverydayTropicalTheme.palette(this)
        isFetchingGps = true
        gpsLoadingBar.visibility = View.VISIBLE
        setStatusChip("GPS SEARCHING")
        gpsStatusText.text = "Requesting fresh foreground GPS coordinates, horizontal accuracy & provider…"
        gpsStatusText.setTextColor(Color.parseColor(p.amber))
        validationStageBadge.text = "STAGE: GPS SEARCHING"
        validationStageBadge.setTextColor(Color.parseColor(p.amber))

        VerifiedPlacesManager.requestForegroundFixDetailed(this) { fixRes ->
            uiHandler.post {
                isFetchingGps = false
                gpsLoadingBar.visibility = View.GONE
                lastValidationState = fixRes.validationState
                detectedGpsMocked = fixRes.isMockLocation
                if (fixRes.permissionDenied) {
                    setStatusChip("OFFLINE", isError = true)
                    gpsStatusText.text = "GPS_UNAVAILABLE — Location permission denied."
                    gpsStatusText.setTextColor(Color.parseColor(p.error))
                    validationStageBadge.text = "STAGE: ${fixRes.validationState.name}"
                    btnSaveOfflineUnresolved.visibility = View.VISIBLE
                } else if (fixRes.isMockLocation) {
                    setStatusChip("LOCATION MISMATCH", isError = true)
                    gpsStatusText.text = "MOCK_LOCATION_REJECTED — Simulated/mocked GPS provider detected. Disable mock locations and retry."
                    gpsStatusText.setTextColor(Color.parseColor(p.error))
                    validationStageBadge.text = "STAGE: MOCK_LOCATION_REJECTED"
                } else if (fixRes.latitude == null || fixRes.longitude == null) {
                    setStatusChip(if (HardwareDeviceVerifier.isNetworkOrWifiAvailable(this)) "ACCURACY INSUFFICIENT" else "OFFLINE", isError = true)
                    gpsStatusText.text = fixRes.statusMessage
                    gpsStatusText.setTextColor(Color.parseColor(p.error))
                    validationStageBadge.text = "STAGE: ${fixRes.validationState.name}"
                    btnSaveOfflineUnresolved.visibility = View.VISIBLE
                } else {
                    liveDeviceLat = fixRes.latitude
                    liveDeviceLon = fixRes.longitude
                    detectedGpsAccuracy = fixRes.accuracyMeters
                    detectedGpsProvider = fixRes.provider
                    detectedGpsCapturedAtMs = fixRes.capturedAtMs
                    detectedGpsCapturedAtUtc = fixRes.capturedAtUtc

                    if (movePinToGps || selectedLat == null || selectedLon == null) {
                        selectedLat = fixRes.latitude
                        selectedLon = fixRes.longitude
                        pinSource = "device_gps"
                        pinConfirmCheckBox.isChecked = false
                    }

                    val accStr = fixRes.accuracyMeters?.let { String.format(Locale.US, "±%.0fm", it) } ?: "missing accuracy"
                    val maxAccuracy = VerifiedPlacesManager.configuredMaxGpsAccuracyMeters(this@VerifiedPlacesActivity)
                    val isAccurate = fixRes.accuracyMeters != null && fixRes.accuracyMeters in 0.0..maxAccuracy
                    val tsIst = VerifiedPlacesManager.formatIstDisplay(fixRes.capturedAtUtc)
                    if (isAccurate) {
                        setStatusChip("GPS ACQUIRED", isOk = true)
                        gpsStatusText.text = "GPS ACQUIRED (${fixRes.provider}, $accStr at $tsIst). Verify pin on map and check confirmation below."
                        gpsStatusText.setTextColor(Color.parseColor(p.green))
                        validationStageBadge.text = "STAGE: ${fixRes.validationState.name}"
                        validationStageBadge.setTextColor(Color.parseColor(p.green))
                        btnSaveOfflineUnresolved.visibility = View.GONE
                    } else {
                        setStatusChip("ACCURACY INSUFFICIENT")
                        gpsStatusText.text = "LOCATION ACCURACY INSUFFICIENT ($accStr > ${maxAccuracy.toInt()}m via ${fixRes.provider} at $tsIst). Step outdoors and tap Recenter GPS."
                        gpsStatusText.setTextColor(Color.parseColor(p.amber))
                        validationStageBadge.text = "STAGE: GPS_ACCURACY_INSUFFICIENT"
                        validationStageBadge.setTextColor(Color.parseColor(p.amber))
                        btnSaveOfflineUnresolved.visibility = View.VISIBLE
                    }
                    updateTelemetryAndDistanceLabels()
                    syncMapStateToViews(fitMode = if (movePinToGps) "focus_active" else "recenter_gps")
                }
            }
        }
    }

    private fun resolvePlaceQuery(queryOverride: String? = null, latBias: Double? = null, lonBias: Double? = null) {
        if (isSearchingPlaces) return
        val p = EverydayTropicalTheme.palette(this)
        val rawInput = (queryOverride ?: nameInput.text?.toString()).orEmpty().trim()
        val q = if (rawInput.length >= 2) rawInput else if (latBias != null && lonBias != null) categoryShortLabel(selectedCategory) else ""
        if (q.length < 2) {
            Toast.makeText(this, "Enter a place or campus name (e.g. Sathyabama) to search.", Toast.LENGTH_SHORT).show()
            return
        }
        isSearchingPlaces = true
        resolvedQueryLabel = q
        btnResolvePlace.text = "Searching map & geocoding registry…"
        placeSearchContainer.removeAllViews()
        placeSearchContainer.visibility = View.VISIBLE
        placeSearchContainer.addView(TextView(this).apply {
            text = if (latBias != null && lonBias != null) {
                "Searching '$q' near map area (${String.format(Locale.US, "%.4f, %.4f", latBias, lonBias)})…"
            } else {
                "Searching geocoding providers & cached places for '$q'…"
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(4), dp(4), dp(4), dp(4))
        })
        Thread {
            val candidates = VerifiedPlacesManager.searchPlaceCandidates(this, q, latBias, lonBias)
            uiHandler.post {
                isSearchingPlaces = false
                btnResolvePlace.text = "🔍 Search Place / Address"
                renderPlaceCandidates(q, candidates)
            }
        }.start()
    }

    private fun renderPlaceCandidates(query: String, candidates: List<VerifiedPlacesManager.PlaceSearchCandidate>) {
        val p = EverydayTropicalTheme.palette(this)
        placeSearchContainer.removeAllViews()
        if (candidates.isEmpty()) {
            placeSearchContainer.visibility = View.VISIBLE
            val offlineNow = !HardwareDeviceVerifier.isNetworkOrWifiAvailable(this)
            if (offlineNow) setStatusChip("OFFLINE")
            placeSearchContainer.addView(TextView(this).apply {
                text = if (offlineNow) {
                    "OFFLINE — Cloud map search unavailable for '$query'. Acquire device GPS directly or save offline for later resolution."
                } else {
                    "No geocoding matches found for '$query'. Try adding area/city (e.g. Semmencheri, Chennai) or place pin using Current GPS."
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(Color.parseColor(p.amber))
                setPadding(dp(6), dp(6), dp(6), dp(6))
            })
            btnSaveOfflineUnresolved.visibility = View.VISIBLE
            return
        }
        placeSearchContainer.visibility = View.VISIBLE
        placeSearchContainer.addView(TextView(this).apply {
            text = "MATCHING LOCATIONS (Tap a result to preview on map, then confirm pin):"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.amber))
            setPadding(0, 0, 0, dp(4))
        })
        candidates.forEach { c ->
            val card = TropicalDesignComponents.cardDrawable(this, p.surfaceForest, p.border, 10f)
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = card
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
                addView(TextView(this@VerifiedPlacesActivity).apply {
                    text = "${c.placeName}  ·  ${c.source.uppercase(Locale.US)}"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                    setTextColor(Color.parseColor(p.green))
                })
                if (c.address.isNotBlank()) {
                    addView(TextView(this@VerifiedPlacesActivity).apply {
                        text = c.address
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTextColor(Color.parseColor(p.textSecondary))
                        setPadding(0, dp(2), 0, dp(2))
                    })
                }
                val hasCoords = !(c.latitude == 0.0 && c.longitude == 0.0)
                if (hasCoords) {
                    addView(TextView(this@VerifiedPlacesActivity).apply {
                        val extStr = if (c.externalPlaceId.isNotBlank()) " · ID ${c.externalPlaceId}" else ""
                        text = String.format(Locale.US, "Pin: %.5f, %.5f%s", c.latitude, c.longitude, extStr)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                        setTextColor(Color.parseColor(p.amber))
                    })
                }
                setOnClickListener {
                    nameInput.setText(c.placeName)
                    if (c.address.isNotBlank()) addressInput.setText(c.address)
                    selectedExternalPlaceId = c.externalPlaceId.ifBlank { c.placeId }
                    lastValidationState = VerifiedPlacesManager.PlaceValidationState.PLACE_NAME_RESOLVED
                    pinConfirmCheckBox.isChecked = false
                    placeSearchContainer.visibility = View.GONE
                    if (hasCoords) {
                        selectedLat = c.latitude
                        selectedLon = c.longitude
                        pinSource = "geocoded_${c.source}"
                        validationStageBadge.text = "STAGE: PLACE_NAME_RESOLVED — Review pin on map & check confirmation box"
                        validationStageBadge.setTextColor(Color.parseColor(p.green))
                        updateTelemetryAndDistanceLabels()
                        syncMapStateToViews(fitMode = "focus_active")
                        if (liveDeviceLat == null && VerifiedPlacesManager.hasLocationPermission(this@VerifiedPlacesActivity)) {
                            fetchForegroundGps(movePinToGps = false)
                        }
                    } else {
                        selectedLat = null
                        selectedLon = null
                        validationStageBadge.text = "STAGE: PLACE_NAME_RESOLVED — Tap 'Pin = My GPS' to set coordinates"
                        validationStageBadge.setTextColor(Color.parseColor(p.amber))
                        fetchForegroundGps(movePinToGps = true)
                    }
                }
            }
            placeSearchContainer.addView(item)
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

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "Location Management"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = EverydayTropicalTheme.serifBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.textPrimary))
        })
        titleCol.addView(TextView(this).apply {
            text = "Home · College · Office · Gym · Travel · Other"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(p.textSecondary))
        })
        topBar.addView(titleCol)

        topBar.addView(TextView(this).apply {
            text = "⚙ Radius"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.amber))
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.amber, 99f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
            setOnClickListener { showDefaultRadiusConfigDialog() }
        })

        topBar.addView(TextView(this).apply {
            text = "Done"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceAlt, p.border, 99f)
            setOnClickListener {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_SELECTED_PLACE_ID, VerifiedPlacesManager.getSelectedPlaceId(this@VerifiedPlacesActivity)))
                finish()
            }
        })
        root.addView(topBar)

        // Default College Suggestion Banner (suggested search only)
        suggestionBanner = TropicalDesignComponents.standardCard(this, accentGoldBorder = true).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        suggestionBanner.addView(TextView(this).apply {
            text = "SUGGESTED COLLEGE SEARCH"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.amber))
        })
        suggestionBanner.addView(TextView(this).apply {
            text = "${VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME}\n${VerifiedPlacesManager.SUGGESTED_COLLEGE_ADDRESS}\n(Suggested search result only — select the campus and confirm the map pin.)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, dp(4), 0, dp(8))
        })
        suggestionBanner.addView(TextView(this).apply {
            text = "Search Sathyabama Campus on Map"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.green))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.green, 10f)
            setOnClickListener {
                editingPlaceId = ""
                editingPlaceVersion = 1
                selectedCategory = VerifiedPlacesManager.PlaceCategory.COLLEGE
                nameInput.setText(VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME)
                updateCategoryChips()
                resolvePlaceQuery(VerifiedPlacesManager.SUGGESTED_COLLEGE_NAME)
            }
        })
        root.addView(suggestionBanner)

        // Registration & Interactive Map Card
        val editorCard = TropicalDesignComponents.standardCard(this, accentGoldBorder = false).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }

        val editorHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        editorTitleText = TextView(this).apply {
            text = "Register or Edit Place"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.green))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        editorHeaderRow.addView(editorTitleText)

        liveStatusChip = TextView(this).apply {
            text = "GPS SEARCHING"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        editorHeaderRow.addView(liveStatusChip)
        editorCard.addView(editorHeaderRow)
        setStatusChip(if (HardwareDeviceVerifier.isNetworkOrWifiAvailable(this)) "GPS SEARCHING" else "OFFLINE")

        // 6 Category chips in requested order: Home, College, Office, Gym, Travel, Other
        val orderedCats = listOf(
            VerifiedPlacesManager.PlaceCategory.HOME,
            VerifiedPlacesManager.PlaceCategory.COLLEGE,
            VerifiedPlacesManager.PlaceCategory.OFFICE,
            VerifiedPlacesManager.PlaceCategory.GYM,
            VerifiedPlacesManager.PlaceCategory.TRAVEL,
            VerifiedPlacesManager.PlaceCategory.CUSTOM
        )
        orderedCats.chunked(3).forEach { chunk ->
            val catRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
            }
            chunk.forEachIndexed { idx, cat ->
                val chip = TextView(this).apply {
                    text = categoryShortLabel(cat)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx < chunk.lastIndex) rightMargin = dp(6)
                    }
                    setOnClickListener {
                        selectedCategory = cat
                        updateCategoryChips()
                        syncMapStateToViews(fitMode = "none")
                    }
                }
                categoryChips[cat] = chip
                catRow.addView(chip)
            }
            editorCard.addView(catRow)
        }

        // Searchable Place Name Row
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        nameInput = EditText(this).apply {
            hint = "Search place or campus (e.g. Sathyabama, Semmencheri)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor(p.textPrimary))
            setHintTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceSolid, p.border, 10f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        searchRow.addView(nameInput)

        btnResolvePlace = TextView(this).apply {
            text = "🔍 Search"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.amber))
            gravity = Gravity.CENTER
            minimumHeight = dp(42)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.amber, 10f)
            setOnClickListener { resolvePlaceQuery() }
        }
        searchRow.addView(btnResolvePlace)
        editorCard.addView(searchRow)

        placeSearchContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        editorCard.addView(placeSearchContainer)

        addressInput = EditText(this).apply {
            hint = "Full formatted address (auto-filled from search or editable)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(p.textPrimary))
            setHintTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceSolid, p.border, 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        editorCard.addView(addressInput)

        notesInput = EditText(this).apply {
            hint = "Notes (optional — building, gate, landmark)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(p.textPrimary))
            setHintTextColor(Color.parseColor(p.textSecondary))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceSolid, p.border, 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        editorCard.addView(notesInput)

        // Map Type & Quick Map Controls Bar
        val mapTopToolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        listOf("dark" to "Dark", "street" to "Street", "satellite" to "Satellite").forEach { (key, title) ->
            val chip = TextView(this).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                gravity = Gravity.CENTER
                setPadding(dp(9), dp(6), dp(9), dp(6))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = dp(5)
                }
                setOnClickListener {
                    currentMapLayer = key
                    updateMapLayerChips()
                    if (leafletReady) {
                        mapWebView.evaluateJavascript("window.SRMap && window.SRMap.setLayer('$key');", null)
                    }
                }
            }
            mapLayerChips[key] = chip
            mapTopToolbar.addView(chip)
        }
        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        mapTopToolbar.addView(spacer)

        mapTopToolbar.addView(TextView(this).apply {
            text = "🔎 Search Area"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.amber))
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.amber, 8f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(5)
            }
            setOnClickListener {
                if (leafletReady) {
                    mapWebView.evaluateJavascript("window.SRMap && window.SRMap.searchThisArea();", null)
                } else {
                    val cLat = selectedLat ?: liveDeviceLat
                    val cLon = selectedLon ?: liveDeviceLon
                    resolvePlaceQuery(latBias = cLat, lonBias = cLon)
                }
            }
        })

        mapTopToolbar.addView(TextView(this).apply {
            text = "🗺 Fit All"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.green))
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.green, 8f)
            setOnClickListener {
                syncMapStateToViews(fitMode = "fit_all")
            }
        })
        editorCard.addView(mapTopToolbar)

        // Interactive Map Container (300dp height, disallow ScrollView intercept so pinch/pan/drag works smoothly)
        val mapHolder = object : FrameLayout(this) {
            override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean {
                if (ev?.actionMasked == MotionEvent.ACTION_DOWN || ev?.actionMasked == MotionEvent.ACTION_MOVE) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return super.onInterceptTouchEvent(ev)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)).apply {
                bottomMargin = dp(8)
            }
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceSolid, p.green, 14f)
            clipToOutline = true
        }

        offlinePinPad = OfflinePinPadView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            onPinAdjusted = { dLat, dLon ->
                val baseLat = selectedLat ?: liveDeviceLat ?: 12.8729
                val baseLon = selectedLon ?: liveDeviceLon ?: 80.2221
                selectedLat = (baseLat + dLat).coerceIn(-89.9, 89.9)
                selectedLon = (baseLon + dLon).coerceIn(-179.9, 179.9)
                pinSource = "manual_pin"
                pinConfirmCheckBox.isChecked = false
                updateTelemetryAndDistanceLabels()
                syncMapStateToViews(fitMode = "none")
            }
        }

        mapWebView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            visibility = View.GONE
            setOnTouchListener { v, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            addJavascriptInterface(object {
                @JavascriptInterface
                fun onLeafletReady() {
                    uiHandler.post {
                        leafletReady = true
                        visibility = View.VISIBLE
                        syncMapStateToViews(fitMode = "fit_all")
                    }
                }

                @JavascriptInterface
                fun onMapPinMoved(lat: Double, lon: Double) {
                    uiHandler.post {
                        selectedLat = lat
                        selectedLon = lon
                        pinSource = "map_pin"
                        pinConfirmCheckBox.isChecked = false
                        updateTelemetryAndDistanceLabels()
                        offlinePinPad.setActivePin(lat, lon, radiusMeters)
                    }
                }

                @JavascriptInterface
                fun onSearchThisArea(lat: Double, lon: Double) {
                    uiHandler.post {
                        resolvePlaceQuery(latBias = lat, lonBias = lon)
                    }
                }

                @JavascriptInterface
                fun onSelectSavedPlace(placeId: String) {
                    uiHandler.post {
                        val pl = VerifiedPlacesManager.getSavedPlaces(this@VerifiedPlacesActivity).firstOrNull { it.placeId == placeId }
                        if (pl != null) {
                            loadPlaceIntoEditor(pl, focusMap = false)
                        }
                    }
                }
            }, "AndroidMapBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.evaluateJavascript("typeof L !== 'undefined'") { res ->
                        if (res == "true") {
                            leafletReady = true
                            visibility = View.VISIBLE
                            syncMapStateToViews(fitMode = "fit_all")
                        } else {
                            leafletReady = false
                            visibility = View.GONE
                        }
                    }
                }
            }
        }
        mapHolder.addView(offlinePinPad)
        mapHolder.addView(mapWebView)
        editorCard.addView(mapHolder)

        // GPS Action Buttons Row: Recenter Current GPS | Set Pin = My Current GPS
        val gpsBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        btnGetGps = TextView(this).apply {
            text = "📍 Recenter My GPS"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.onForest))
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.green, 10f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener { fetchForegroundGps(movePinToGps = false) }
        }
        gpsBtnRow.addView(btnGetGps)

        btnUseGpsAsPin = TextView(this).apply {
            text = "📌 Pin = Current GPS"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.amber))
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceSolid, p.amber, 10f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { fetchForegroundGps(movePinToGps = true) }
        }
        gpsBtnRow.addView(btnUseGpsAsPin)
        editorCard.addView(gpsBtnRow)

        editorCard.addView(TextView(this).apply {
            text = "🖼 Inspect photo GPS (EXIF)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.green))
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.green, 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
            setOnClickListener {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(picker, REQ_PHOTO_EXIF)
            }
        })

        gpsLoadingBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { bottomMargin = dp(6) }
        }
        editorCard.addView(gpsLoadingBar)

        distanceAccuracyHud = TextView(this).apply {
            text = "Distance: -- · GPS Accuracy: -- · Tap Recenter My GPS to compare position"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.green))
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.border, 9f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        editorCard.addView(distanceAccuracyHud)

        coordsDisplayText = TextView(this).apply {
            text = "Registered Pin: Not set yet · Search a place or tap 'Pin = Current GPS'."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(4))
        }
        editorCard.addView(coordsDisplayText)

        gpsStatusText = TextView(this).apply {
            text = "Search a place or acquire foreground GPS to begin."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, 0, 0, dp(6))
        }
        editorCard.addView(gpsStatusText)

        validationStageBadge = TextView(this).apply {
            text = "STAGE: READY"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.textSecondary))
            setPadding(0, 0, 0, dp(6))
        }
        editorCard.addView(validationStageBadge)

        // Geofence radius selector (50m .. 2000m, default 150m)
        radiusLabel = TextView(this).apply {
            text = "Geofence radius: ${radiusMeters.toInt()} m (Default ${VerifiedPlacesManager.getDefaultGeofenceRadiusMeters(this@VerifiedPlacesActivity).toInt()} m)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(p.textSecondary))
        }
        editorCard.addView(radiusLabel)
        radiusSeek = SeekBar(this).apply {
            max = 1950 // 50m to 2000m
            progress = (radiusMeters - 50.0).toInt().coerceIn(0, 1950)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, prog: Int, fromUser: Boolean) {
                    radiusMeters = (50 + prog).toDouble()
                    radiusLabel.text = "Geofence radius: ${radiusMeters.toInt()} m"
                    updateTelemetryAndDistanceLabels()
                    syncMapStateToViews(fitMode = "none")
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    syncMapStateToViews(fitMode = "none")
                }
            })
        }
        editorCard.addView(radiusSeek)

        // Explicit Pin Confirmation Checkbox (Required before saving!)
        pinConfirmCheckBox = CheckBox(this).apply {
            text = "I confirm that this pin on the map represents the exact physical location"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(dp(6), dp(8), dp(6), dp(8))
        }
        editorCard.addView(pinConfirmCheckBox)

        btnSavePlace = TextView(this).apply {
            text = "Confirm Pin & Save Registered Location"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor("#030907"))
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, "#10B981", "#10B981", 12f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
            setOnClickListener { saveConfirmedPlace() }
        }
        editorCard.addView(btnSavePlace)

        btnSaveOfflineUnresolved = TextView(this).apply {
            text = "Save Place Name Offline (Queued · Confirm GPS Later)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.amber))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceSolid, p.amber, 10f)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
            setOnClickListener { saveOfflineUnresolvedPlace() }
        }
        editorCard.addView(btnSaveOfflineUnresolved)
        root.addView(editorCard)

        // Saved Verified Places Section
        val savedHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        savedHeaderRow.addView(TextView(this).apply {
            text = "Registered Places"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = EverydayTropicalTheme.serifBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        savedHeaderRow.addView(TextView(this).apply {
            text = "+ New Place"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.green))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.green, 8f)
            setOnClickListener { resetEditorForNewPlace() }
        })
        root.addView(savedHeaderRow)

        savedPlacesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(savedPlacesContainer)

        // Recent Location Evidence & Offline Sync Queue Section
        val evHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
                bottomMargin = dp(8)
            }
        }
        evHeaderRow.addView(TextView(this).apply {
            text = "Recent GPS + Camera Verifications"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = EverydayTropicalTheme.serifBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        evHeaderRow.addView(TextView(this).apply {
            text = "🔄 Sync Queue"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
            setTextColor(Color.parseColor(p.amber))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.amber, 8f)
            setOnClickListener { syncPendingQueueNow() }
        })
        root.addView(evHeaderRow)

        recentEvidenceContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(recentEvidenceContainer)

        rootScrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(rootScrollView)
    }

    private fun showDefaultRadiusConfigDialog() {
        val currentDefault = VerifiedPlacesManager.getDefaultGeofenceRadiusMeters(this).toInt()
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentDefault.toString())
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Default Geofence Radius (Admin)")
            .setMessage("Configure default geofence radius in metres (50m – 2000m). Default recommended: 150m.")
            .setView(input)
            .setPositiveButton("Save Default") { _, _ ->
                val parsed = input.text?.toString()?.toDoubleOrNull()
                if (parsed == null || parsed !in 50.0..2000.0) {
                    Toast.makeText(this, "Enter a radius between 50 and 2000 metres.", Toast.LENGTH_SHORT).show()
                } else {
                    Thread {
                        val saved = VerifiedPlacesManager.setDefaultGeofenceRadiusMeters(this, parsed)
                        uiHandler.post {
                            if (editingPlaceId.isBlank()) {
                                radiusMeters = saved
                                radiusSeek.progress = (radiusMeters - 50.0).toInt().coerceIn(0, 1950)
                            }
                            radiusLabel.text = "Geofence radius: ${radiusMeters.toInt()} m (Default ${saved.toInt()} m)"
                            syncMapStateToViews(fitMode = "none")
                            Toast.makeText(this, "Default geofence radius updated to ${saved.toInt()} m.", Toast.LENGTH_SHORT).show()
                        }
                    }.start()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun resetEditorForNewPlace() {
        editingPlaceId = ""
        editingPlaceVersion = 1
        editorTitleText.text = "Register New Place"
        nameInput.setText("")
        addressInput.setText("")
        notesInput.setText("")
        selectedLat = null
        selectedLon = null
        selectedExternalPlaceId = ""
        pinConfirmCheckBox.isChecked = false
        radiusMeters = VerifiedPlacesManager.getDefaultGeofenceRadiusMeters(this)
        radiusSeek.progress = (radiusMeters - 50.0).toInt().coerceIn(0, 1950)
        radiusLabel.text = "Geofence radius: ${radiusMeters.toInt()} m"
        updateTelemetryAndDistanceLabels()
        syncMapStateToViews(fitMode = "fit_all")
    }

    private fun loadPlaceIntoEditor(place: VerifiedPlacesManager.VerifiedPlace, focusMap: Boolean) {
        editingPlaceId = place.placeId
        editingPlaceVersion = place.version.coerceAtLeast(1)
        editorTitleText.text = "Edit ${place.placeName} (v${editingPlaceVersion})"
        selectedCategory = place.category
        nameInput.setText(place.placeName)
        addressInput.setText(place.address)
        notesInput.setText(place.notes)
        selectedExternalPlaceId = place.externalPlaceId
        selectedLat = if (place.hasValidCoordinates()) place.latitude else null
        selectedLon = if (place.hasValidCoordinates()) place.longitude else null
        radiusMeters = place.geofenceRadiusMeters
        radiusSeek.progress = (radiusMeters - 50.0).toInt().coerceIn(0, 1950)
        radiusLabel.text = "Geofence radius: ${radiusMeters.toInt()} m (Editing v${editingPlaceVersion} → v${editingPlaceVersion + 1})"
        pinConfirmCheckBox.isChecked = place.hasValidCoordinates()
        updateCategoryChips()
        updateTelemetryAndDistanceLabels()
        syncMapStateToViews(fitMode = if (focusMap) "focus_active" else "none")
        rootScrollView.smoothScrollTo(0, 0)
    }

    private fun updateCategoryChips() {
        val p = EverydayTropicalTheme.palette(this)
        categoryChips.forEach { (cat, tv) ->
            val sel = cat == selectedCategory
            tv.setTextColor(Color.parseColor(if (sel) "#030907" else p.textSecondary))
            tv.background = TropicalDesignComponents.cardDrawable(
                this,
                if (sel) p.green else p.surfaceSolid,
                if (sel) p.green else p.border,
                8f
            )
        }
    }

    private fun updateMapLayerChips() {
        val p = EverydayTropicalTheme.palette(this)
        mapLayerChips.forEach { (key, tv) ->
            val sel = key == currentMapLayer
            tv.setTextColor(Color.parseColor(if (sel) "#030907" else p.textSecondary))
            tv.background = TropicalDesignComponents.cardDrawable(
                this,
                if (sel) p.green else p.surfaceSolid,
                if (sel) p.green else p.border,
                8f
            )
        }
    }

    private fun updateTelemetryAndDistanceLabels() {
        val p = EverydayTropicalTheme.palette(this)
        val pLat = selectedLat
        val pLon = selectedLon
        val gLat = liveDeviceLat
        val gLon = liveDeviceLon

        if (pLat != null && pLon != null) {
            val extSuffix = if (selectedExternalPlaceId.isNotBlank()) " · ID $selectedExternalPlaceId" else ""
            coordsDisplayText.text = String.format(
                Locale.US,
                "Registered Pin: %.6f, %.6f · Radius %dm%s",
                pLat,
                pLon,
                radiusMeters.toInt(),
                extSuffix
            )
        } else {
            coordsDisplayText.text = "Registered Pin: Not set yet · Search a place or tap 'Pin = Current GPS'."
        }

        val accStr = detectedGpsAccuracy?.let { String.format(Locale.US, "±%.0fm", it) } ?: "--"
        if (gLat != null && gLon != null && pLat != null && pLon != null) {
            val dist = VerifiedPlacesManager.haversineMeters(gLat, gLon, pLat, pLon)
            val inside = dist <= radiusMeters
            val maxAccuracy = VerifiedPlacesManager.configuredMaxGpsAccuracyMeters(this@VerifiedPlacesActivity)
            val accurate = detectedGpsAccuracy != null && detectedGpsAccuracy!! in 0.0..maxAccuracy
            val statusWord = when {
                !accurate -> "ACCURACY INSUFFICIENT"
                inside -> "LOCATION MATCHED"
                else -> "LOCATION MISMATCH"
            }
            setStatusChip(statusWord, isOk = inside && accurate, isError = !inside && accurate)
            distanceAccuracyHud.text = String.format(
                Locale.US,
                "Distance: %.0f m (%s vs %dm geofence) · GPS Acc: %s",
                dist,
                if (inside) "INSIDE" else "OUTSIDE",
                radiusMeters.toInt(),
                accStr
            )
            distanceAccuracyHud.setTextColor(Color.parseColor(if (inside && accurate) p.green else p.amber))
        } else if (gLat != null && gLon != null) {
            distanceAccuracyHud.text = String.format(
                Locale.US,
                "Current GPS: %.5f, %.5f · Accuracy %s (${detectedGpsProvider.ifBlank { "GPS" }})",
                gLat,
                gLon,
                accStr
            )
            distanceAccuracyHud.setTextColor(Color.parseColor(p.green))
        } else {
            distanceAccuracyHud.text = "Distance: -- · GPS Accuracy: -- · Tap Recenter My GPS to measure live distance"
            distanceAccuracyHud.setTextColor(Color.parseColor(p.textSecondary))
        }
    }

    private fun initInteractiveMapShell() {
        if (leafletShellLoaded) return
        leafletShellLoaded = true
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8"/>
              <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no"/>
              <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
              <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
              <style>
                html,body,#map{margin:0;padding:0;height:100%;width:100%;background:#06150F;font-family:system-ui,-apple-system,sans-serif;}
                .sr-label{background:rgba(4,18,12,0.92);color:#D1FAE5;border:1px solid #10B981;border-radius:6px;padding:2px 6px;font-size:11px;font-weight:600;box-shadow:0 2px 6px rgba(0,0,0,0.45);white-space:nowrap;}
                .sr-label-active{background:rgba(28,20,4,0.95);color:#FDE68A;border:1px solid #F59E0B;}
                .sr-gps-dot{width:14px;height:14px;border-radius:50%;background:#38BDF8;border:2.5px solid #FFFFFF;box-shadow:0 0 0 6px rgba(56,189,248,0.28);}
                .sr-pin-dot{width:18px;height:18px;border-radius:50%;background:#F59E0B;border:2.5px solid #FFFBEB;box-shadow:0 2px 8px rgba(0,0,0,0.6);}
                .sr-saved-dot{width:13px;height:13px;border-radius:50%;background:#10B981;border:2px solid #ECFDF5;box-shadow:0 1px 5px rgba(0,0,0,0.5);}
              </style>
            </head>
            <body>
              <div id="map"></div>
              <script>
                (function(){
                  if (typeof L === 'undefined') return;
                  var map = L.map('map', { zoomControl: true, attributionControl: false, tap: true }).setView([12.8729, 80.2221], 14);
                  var layers = {
                    dark: L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png', { maxZoom: 19, subdomains: 'abcd' }),
                    street: L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19 }),
                    satellite: L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', { maxZoom: 19 })
                  };
                  var currentLayer = layers.dark.addTo(map);
                  var savedGroup = L.layerGroup().addTo(map);
                  var activeMarker = null;
                  var activeCircle = null;
                  var gpsMarker = null;
                  var gpsAccCircle = null;
                  var distLine = null;

                  var dirs = ['top', 'right', 'bottom', 'left'];
                  var offsets = [[0,-10], [10,0], [0,10], [-10,0]];

                  map.on('click', function(e){
                    if (window.AndroidMapBridge) {
                      window.AndroidMapBridge.onMapPinMoved(e.latlng.lat, e.latlng.lng);
                    }
                  });

                  window.SRMap = {
                    setLayer: function(name){
                      var next = layers[name] || layers.dark;
                      if (currentLayer !== next) {
                        map.removeLayer(currentLayer);
                        currentLayer = next.addTo(map);
                      }
                    },
                    searchThisArea: function(){
                      var c = map.getCenter();
                      if (window.AndroidMapBridge) {
                        window.AndroidMapBridge.onSearchThisArea(c.lat, c.lng);
                      }
                    },
                    syncState: function(state){
                      savedGroup.clearLayers();
                      var boundsPts = [];
                      var places = state.places || [];
                      for (var i = 0; i < places.length; i++) {
                        var pl = places[i];
                        if (!pl.valid) continue;
                        if (state.editingId && pl.id === state.editingId) continue;
                        var ll = [pl.lat, pl.lon];
                        boundsPts.push(ll);
                        L.circle(ll, { radius: pl.radius || 150, color: '#14B8A6', weight: 1.5, fillOpacity: 0.08 }).addTo(savedGroup);
                        var icon = L.divIcon({ className: '', html: '<div class="sr-saved-dot"></div>', iconSize: [13,13], iconAnchor: [6,6] });
                        var mk = L.marker(ll, { icon: icon }).addTo(savedGroup);
                        var dirIdx = i % 4;
                        var tip = L.tooltip({ permanent: places.length <= 8, direction: dirs[dirIdx], offset: offsets[dirIdx], className: 'sr-label' });
                        tip.setContent(pl.label);
                        mk.bindTooltip(tip);
                        (function(pid){
                          mk.on('click', function(ev){
                            L.DomEvent.stopPropagation(ev);
                            if (window.AndroidMapBridge) window.AndroidMapBridge.onSelectSavedPlace(pid);
                          });
                        })(pl.id);
                      }

                      if (state.activePin) {
                        var pLL = [state.activePin.lat, state.activePin.lon];
                        boundsPts.push(pLL);
                        if (!activeCircle) {
                          activeCircle = L.circle(pLL, { radius: state.activePin.radius || 150, color: '#F59E0B', weight: 2, fillColor: '#10B981', fillOpacity: 0.16 }).addTo(map);
                        } else {
                          activeCircle.setLatLng(pLL);
                          activeCircle.setRadius(state.activePin.radius || 150);
                        }
                        if (!activeMarker) {
                          var pIcon = L.divIcon({ className: '', html: '<div class="sr-pin-dot"></div>', iconSize: [18,18], iconAnchor: [9,9] });
                          activeMarker = L.marker(pLL, { draggable: true, icon: pIcon }).addTo(map);
                          activeMarker.on('dragend', function(){
                            var pos = activeMarker.getLatLng();
                            if (activeCircle) activeCircle.setLatLng(pos);
                            if (window.AndroidMapBridge) window.AndroidMapBridge.onMapPinMoved(pos.lat, pos.lng);
                          });
                        } else {
                          activeMarker.setLatLng(pLL);
                        }
                        activeMarker.unbindTooltip();
                        var aTip = L.tooltip({ permanent: true, direction: 'top', offset: [0,-12], className: 'sr-label sr-label-active' });
                        aTip.setContent(state.activePin.label || 'Selected Pin');
                        activeMarker.bindTooltip(aTip);
                      } else {
                        if (activeMarker) { map.removeLayer(activeMarker); activeMarker = null; }
                        if (activeCircle) { map.removeLayer(activeCircle); activeCircle = null; }
                      }

                      if (state.gps) {
                        var gLL = [state.gps.lat, state.gps.lon];
                        boundsPts.push(gLL);
                        if (!gpsAccCircle) {
                          gpsAccCircle = L.circle(gLL, { radius: Math.max(state.gps.acc || 15, 8), color: '#38BDF8', weight: 1, fillOpacity: 0.12 }).addTo(map);
                        } else {
                          gpsAccCircle.setLatLng(gLL);
                          gpsAccCircle.setRadius(Math.max(state.gps.acc || 15, 8));
                        }
                        if (!gpsMarker) {
                          var gIcon = L.divIcon({ className: '', html: '<div class="sr-gps-dot"></div>', iconSize: [14,14], iconAnchor: [7,7] });
                          gpsMarker = L.marker(gLL, { icon: gIcon }).addTo(map);
                          gpsMarker.bindTooltip('Current GPS', { direction: 'bottom', offset: [0,8], className: 'sr-label' });
                        } else {
                          gpsMarker.setLatLng(gLL);
                        }
                      }

                      if (state.gps && state.activePin) {
                        var linePts = [[state.gps.lat, state.gps.lon], [state.activePin.lat, state.activePin.lon]];
                        if (!distLine) {
                          distLine = L.polyline(linePts, { color: '#38BDF8', weight: 2, dashArray: '5,6' }).addTo(map);
                        } else {
                          distLine.setLatLngs(linePts);
                        }
                      } else if (distLine) {
                        map.removeLayer(distLine);
                        distLine = null;
                      }

                      if (state.fitMode === 'focus_active' && state.activePin) {
                        var rad = state.activePin.radius || 150;
                        var z = rad <= 200 ? 17 : (rad <= 600 ? 15 : 14);
                        map.setView([state.activePin.lat, state.activePin.lon], z, { animate: true });
                      } else if (state.fitMode === 'recenter_gps' && state.gps) {
                        map.setView([state.gps.lat, state.gps.lon], 17, { animate: true });
                      } else if (state.fitMode === 'fit_all' && boundsPts.length > 0) {
                        if (boundsPts.length === 1) {
                          map.setView(boundsPts[0], 16, { animate: true });
                        } else {
                          map.fitBounds(L.latLngBounds(boundsPts), { padding: [36, 36], maxZoom: 16, animate: true });
                        }
                      }
                    }
                  };
                  if (window.AndroidMapBridge) window.AndroidMapBridge.onLeafletReady();
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
        mapWebView.loadDataWithBaseURL("https://localhost/", html, "text/html", "UTF-8", null)
    }

    private fun syncMapStateToViews(fitMode: String) {
        val places = VerifiedPlacesManager.getSavedPlaces(this)
        offlinePinPad.setMapState(
            savedPlaces = places,
            activeLat = selectedLat,
            activeLon = selectedLon,
            activeRadiusM = radiusMeters,
            gpsLat = liveDeviceLat,
            gpsLon = liveDeviceLon,
            gpsAccM = detectedGpsAccuracy
        )
        if (!leafletReady) return

        val stateJson = JSONObject().apply {
            put("editingId", editingPlaceId)
            put("fitMode", fitMode)
            val arr = JSONArray()
            places.forEach { pl ->
                arr.put(JSONObject().apply {
                    put("id", pl.placeId)
                    put("lat", pl.latitude)
                    put("lon", pl.longitude)
                    put("radius", pl.geofenceRadiusMeters)
                    put("valid", pl.hasValidCoordinates())
                    put("label", "${pl.placeName} (${categoryShortLabel(pl.category)})")
                })
            }
            put("places", arr)
            val pLat = selectedLat
            val pLon = selectedLon
            if (pLat != null && pLon != null) {
                val nm = nameInput.text?.toString()?.trim().orEmpty().ifBlank { "Selected Pin" }
                put("activePin", JSONObject().apply {
                    put("lat", pLat)
                    put("lon", pLon)
                    put("radius", radiusMeters)
                    put("label", "$nm (${radiusMeters.toInt()}m)")
                })
            }
            val gLat = liveDeviceLat
            val gLon = liveDeviceLon
            if (gLat != null && gLon != null) {
                put("gps", JSONObject().apply {
                    put("lat", gLat)
                    put("lon", gLon)
                    put("acc", detectedGpsAccuracy ?: 15.0)
                })
            }
        }
        mapWebView.evaluateJavascript("window.SRMap && window.SRMap.syncState($stateJson);", null)
    }

    private fun inspectPhotoExifLocation(uri: Uri) {
        val exif = runCatching {
            contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
        }.getOrNull()
        if (exif == null) {
            Toast.makeText(this, "Could not read photo metadata.", Toast.LENGTH_LONG).show()
            return
        }
        val coordinates = FloatArray(2)
        val hasCoordinates = runCatching { exif.getLatLong(coordinates) }.getOrDefault(false)
        val lat = coordinates.getOrNull(0)?.toDouble()
        val lon = coordinates.getOrNull(1)?.toDouble()
        if (!hasCoordinates || lat == null || lon == null || !lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            photoExifCaptureAtMs = 0L
            gpsStatusText.text = "Photo EXIF: no valid GPS coordinates found. Device GPS status is separate."
            gpsStatusText.setTextColor(Color.parseColor(EverydayTropicalTheme.palette(this).amber))
            validationStageBadge.text = "STAGE: PHOTO EXIF LOCATION UNAVAILABLE"
            Toast.makeText(this, "This photo has no valid GPS tags.", Toast.LENGTH_LONG).show()
            return
        }

        selectedLat = lat
        selectedLon = lon
        selectedExternalPlaceId = ""
        resolvedQueryLabel = "Photo EXIF coordinates"
        pinSource = "photo_exif"
        photoExifCaptureAtMs = parseExifCaptureTime(exif)
        pinConfirmCheckBox.isChecked = false
        coordsDisplayText.text = String.format(Locale.US, "Selected pin from photo EXIF: %.6f, %.6f · Not a live GPS fix", lat, lon)
        gpsStatusText.text = "Photo location available — extracted from image metadata. This does not verify your current location."
        gpsStatusText.setTextColor(Color.parseColor(EverydayTropicalTheme.palette(this).green))
        validationStageBadge.text = "STAGE: PHOTO EXIF FOUND · LIVE GPS CHECK PENDING"
        updateTelemetryAndDistanceLabels()
        syncMapStateToViews(fitMode = "none")
        Toast.makeText(this, "Photo GPS extracted. Confirm the map pin; a fresh device GPS check remains separate.", Toast.LENGTH_LONG).show()
    }

    private fun parseExifCaptureTime(exif: ExifInterface): Long {
        val dateTime = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return 0L
        val offset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME)
        return runCatching {
            val fmt = if (!offset.isNullOrBlank()) {
                SimpleDateFormat("yyyy:MM:dd HH:mm:ssXXX", Locale.US).apply { isLenient = false }
                    .parse("$dateTime$offset")
            } else {
                SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getDefault()
                }.parse(dateTime)
            }
            fmt?.time ?: 0L
        }.getOrDefault(0L)
    }

    private fun saveConfirmedPlace() {
        if (isSaving) return
        val name = nameInput.text?.toString()?.trim().orEmpty()
        if (name.length < 2) {
            Toast.makeText(this, "Enter or search a place name first.", Toast.LENGTH_SHORT).show()
            return
        }
        val lat = selectedLat
        val lon = selectedLon
        if (lat == null || lon == null || (lat == 0.0 && lon == 0.0)) {
            Toast.makeText(this, "Select a search location on the map or tap 'Pin = Current GPS' first.", Toast.LENGTH_LONG).show()
            return
        }
        if (detectedGpsMocked) {
            Toast.makeText(this, "MOCK_LOCATION_REJECTED — Disable mock location apps before registering.", Toast.LENGTH_LONG).show()
            return
        }
        val maxAccuracy = VerifiedPlacesManager.configuredMaxGpsAccuracyMeters(this)
        if (pinSource == "device_gps" && (detectedGpsAccuracy == null || detectedGpsAccuracy!! > maxAccuracy)) {
            Toast.makeText(this, "LOCATION ACCURACY INSUFFICIENT (> ${maxAccuracy.toInt()}m). Step outdoors and re-acquire GPS.", Toast.LENGTH_LONG).show()
            return
        }
        if (!pinConfirmCheckBox.isChecked) {
            Toast.makeText(this, "Check the pin confirmation box to confirm the map pin marks the correct physical location.", Toast.LENGTH_LONG).show()
            return
        }

        val db = StrictRecordsLocalDb.getInstance(this)
        val isEdit = editingPlaceId.isNotBlank()
        val pid = editingPlaceId.ifBlank { VerifiedPlacesManager.newPlaceId(selectedCategory) }
        val priorPlace = VerifiedPlacesManager.getSavedPlaces(this).firstOrNull { it.placeId == pid }
        val nextVer = if (isEdit) (editingPlaceVersion + 1) else 1
        val utcNow = VerifiedPlacesManager.formatUtcNowIso()
        val locationSource = when (pinSource.lowercase(Locale.ROOT)) {
            "device_gps" -> "LIVE_DEVICE_GPS"
            "photo_exif" -> "PHOTO_EXIF"
            else -> "MANUALLY_REGISTERED"
        }
        val place = VerifiedPlacesManager.VerifiedPlace(
            placeId = pid,
            accountId = "user_lok",
            placeName = name,
            category = selectedCategory,
            latitude = lat,
            longitude = lon,
            geofenceRadiusMeters = radiusMeters,
            gpsAccuracyMeters = detectedGpsAccuracy.takeIf { pinSource == "device_gps" },
            confirmedAt = db.nowIso(),
            lastVerifiedAt = priorPlace?.lastVerifiedAt.orEmpty(),
            userId = "user_lok",
            deviceId = db.getDeviceId(),
            address = addressInput.text?.toString()?.trim().orEmpty(),
            notes = notesInput.text?.toString()?.trim().orEmpty(),
            confirmationStatus = "CONFIRMED",
            confirmedAtUtc = utcNow,
            lastVerifiedAtUtc = priorPlace?.lastVerifiedAtUtc.orEmpty(),
            validationState = "PLACE_REGISTERED",
            gpsProvider = when (locationSource) {
                "LIVE_DEVICE_GPS" -> detectedGpsProvider
                "PHOTO_EXIF" -> "PHOTO_EXIF"
                else -> pinSource.ifBlank { "map_pin" }
            },
            locationSource = locationSource,
            capturedAtMs = when (locationSource) {
                "LIVE_DEVICE_GPS" -> detectedGpsCapturedAtMs
                "PHOTO_EXIF" -> photoExifCaptureAtMs
                else -> 0L
            },
            resolvedFromQuery = resolvedQueryLabel.ifBlank { name },
            version = nextVer,
            externalPlaceId = selectedExternalPlaceId
        )
        isSaving = true
        btnSavePlace.text = "Saving confirmed location…"
        Thread {
            val (ok, msg) = VerifiedPlacesManager.saveOrUpdatePlaceWithBackend(this, place)
            uiHandler.post {
                isSaving = false
                btnSavePlace.text = "Confirm Pin & Save Registered Location"
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                if (ok) {
                    VerifiedPlacesManager.setSelectedPlaceId(this, place.placeId)
                    editingPlaceId = ""
                    editingPlaceVersion = 1
                    editorTitleText.text = "Register or Edit Place"
                    btnSaveOfflineUnresolved.visibility = View.GONE
                    val isOfflineSave = msg.contains("SAVED_OFFLINE")
                    setStatusChip(if (isOfflineSave) "PENDING SYNC" else "REGISTERED", isOk = !isOfflineSave)
                    validationStageBadge.text = if (isOfflineSave) "STAGE: SAVED_OFFLINE" else "STAGE: PLACE_REGISTERED · GPS CHECK PENDING"
                    renderSavedPlaces()
                    syncMapStateToViews(fitMode = "fit_all")
                    if (intent.getBooleanExtra(EXTRA_RETURN_PLACE_ON_SAVE, false)) {
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_SELECTED_PLACE_ID, place.placeId))
                        finish()
                    }
                }
            }
        }.start()
    }

    private fun saveOfflineUnresolvedPlace() {
        if (isSaving) return
        val name = nameInput.text?.toString()?.trim().orEmpty()
        if (name.length < 2) {
            Toast.makeText(this, "Enter a place name first.", Toast.LENGTH_SHORT).show()
            return
        }
        val db = StrictRecordsLocalDb.getInstance(this)
        val pid = editingPlaceId.ifBlank { VerifiedPlacesManager.newPlaceId(selectedCategory) }
        val utcNow = VerifiedPlacesManager.formatUtcNowIso()
        val hasGps = liveDeviceLat != null && liveDeviceLon != null && !detectedGpsMocked
        val place = VerifiedPlacesManager.VerifiedPlace(
            placeId = pid,
            accountId = "user_lok",
            placeName = name,
            category = selectedCategory,
            latitude = if (hasGps) liveDeviceLat!! else 0.0,
            longitude = if (hasGps) liveDeviceLon!! else 0.0,
            geofenceRadiusMeters = radiusMeters,
            gpsAccuracyMeters = detectedGpsAccuracy,
            confirmedAt = db.nowIso(),
            lastVerifiedAt = "",
            userId = "user_lok",
            deviceId = db.getDeviceId(),
            address = addressInput.text?.toString()?.trim().orEmpty(),
            notes = notesInput.text?.toString()?.trim().orEmpty(),
            confirmationStatus = if (hasGps) "SAVED_OFFLINE" else "UNRESOLVED_OFFLINE",
            confirmedAtUtc = utcNow,
            lastVerifiedAtUtc = "",
            validationState = VerifiedPlacesManager.PlaceValidationState.SAVED_OFFLINE.name,
            gpsProvider = if (hasGps) detectedGpsProvider else "none",
            capturedAtMs = if (hasGps) detectedGpsCapturedAtMs else 0L,
            resolvedFromQuery = resolvedQueryLabel.ifBlank { name },
            version = editingPlaceVersion.coerceAtLeast(1),
            externalPlaceId = selectedExternalPlaceId
        )
        isSaving = true
        Thread {
            val (_, msg) = VerifiedPlacesManager.saveOrUpdatePlaceWithBackend(this, place)
            uiHandler.post {
                isSaving = false
                setStatusChip("OFFLINE")
                validationStageBadge.text = "STAGE: SAVED_OFFLINE"
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                renderSavedPlaces()
                syncMapStateToViews(fitMode = "fit_all")
            }
        }.start()
    }

    private fun syncPendingQueueNow() {
        if (isSyncingEvidence) return
        isSyncingEvidence = true
        Toast.makeText(this, "Synchronizing offline places & location evidence…", Toast.LENGTH_SHORT).show()
        Thread {
            VerifiedPlacesManager.syncPlacesFromBackend(this)
            val evSynced = VerifiedPlacesManager.syncPendingLocationEvidence(this)
            uiHandler.post {
                isSyncingEvidence = false
                renderSavedPlaces()
                renderRecentEvidence()
                syncMapStateToViews(fitMode = "none")
                Toast.makeText(
                    this,
                    if (evSynced > 0) "Synchronized $evSynced queued location verification(s)." else "Place & evidence registry up to date.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }.start()
    }

    private fun renderSavedPlaces() {
        val p = EverydayTropicalTheme.palette(this)
        val places = VerifiedPlacesManager.getSavedPlaces(this)
        val pendingSync = VerifiedPlacesManager.pendingSyncCount(this)
        suggestionBanner.visibility = if (places.any { it.category == VerifiedPlacesManager.PlaceCategory.COLLEGE && it.isConfirmed() }) View.GONE else View.VISIBLE
        savedPlacesContainer.removeAllViews()

        if (pendingSync > 0) {
            savedPlacesContainer.addView(TextView(this).apply {
                text = "⏳ PENDING SYNC — $pendingSync offline place update${if (pendingSync == 1) "" else "s"} queued"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                setTextColor(Color.parseColor(p.amber))
                setPadding(dp(4), 0, dp(4), dp(8))
            })
        }

        if (places.isEmpty()) {
            savedPlacesContainer.addView(TextView(this).apply {
                text = "No registered places yet. Search Sathyabama Institute of Science and Technology or register your Home, College, Office, Gym, Travel, or Other location above."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(dp(4), dp(8), dp(4), dp(8))
            })
            return
        }

        places.forEach { place ->
            val card = TropicalDesignComponents.standardCard(this, accentGoldBorder = false).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                }
            }
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            headerRow.addView(TextView(this).apply {
                text = "${place.placeName} · ${categoryShortLabel(place.category)} (v${place.version})"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                setTextColor(Color.parseColor(p.green))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            headerRow.addView(TextView(this).apply {
                text = if (place.isConfirmed()) "CONFIRMED" else place.confirmationStatus
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                setTextColor(Color.parseColor(if (place.isConfirmed()) p.green else p.amber))
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.border, 8f)
            })
            card.addView(headerRow)

            if (place.address.isNotBlank()) {
                card.addView(TextView(this).apply {
                    text = place.address
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTextColor(Color.parseColor(p.textPrimary))
                    setPadding(0, dp(3), 0, dp(2))
                })
            }

            val accTxt = place.gpsAccuracyMeters?.let { String.format(Locale.US, "±%.0fm", it) } ?: "accuracy unavailable"
            val sourceLabel = when (place.locationSource.uppercase(Locale.ROOT)) {
                "PHOTO_EXIF" -> "Photo EXIF"
                "LIVE_DEVICE_GPS" -> "device GPS at registration"
                "MANUALLY_REGISTERED" -> "manual/map registration"
                else -> "source unavailable"
            }
            val verifiedLabel = place.lastVerifiedAtUtc.takeIf { it.isNotBlank() }
                ?.let { "Last live GPS verification: ${VerifiedPlacesManager.formatIstDisplay(it)}" }
                ?: "Not yet live-GPS verified · Registered via $sourceLabel"
            val distNowStr = if (liveDeviceLat != null && liveDeviceLon != null && place.hasValidCoordinates()) {
                val d = VerifiedPlacesManager.haversineMeters(liveDeviceLat!!, liveDeviceLon!!, place.latitude, place.longitude)
                String.format(Locale.US, " · Current distance: %.0fm (%s)", d, if (d <= place.geofenceRadiusMeters) "INSIDE" else "OUTSIDE")
            } else ""

            card.addView(TextView(this).apply {
                text = String.format(
                    Locale.US,
                    "Coords: %.5f, %.5f · Geofence: %dm · Acc: %s%s\n$verifiedLabel · ID: %s",
                    place.latitude,
                    place.longitude,
                    place.geofenceRadiusMeters.toInt(),
                    accTxt,
                    distNowStr,
                    place.placeId
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(3), 0, dp(8))
            })

            // Action Buttons: Verify | Map | Edit | Delete
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

            row.addView(TextView(this).apply {
                text = "📸 Verify"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                setTextColor(Color.parseColor("#030907"))
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, "#10B981", "#10B981", 8f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply { rightMargin = dp(6) }
                setOnClickListener {
                    if (!place.isConfirmed()) {
                        Toast.makeText(this@VerifiedPlacesActivity, "Confirm coordinates on the map before verifying this place.", Toast.LENGTH_SHORT).show()
                        loadPlaceIntoEditor(place, focusMap = true)
                    } else {
                        val verifyIntent = Intent(this@VerifiedPlacesActivity, LocationEvidenceCaptureActivity::class.java).apply {
                            putExtra(LocationEvidenceCaptureActivity.EXTRA_PLACE_ID, place.placeId)
                            putExtra(LocationEvidenceCaptureActivity.EXTRA_ACTIVITY_TYPE, place.category.name)
                        }
                        startActivityForResult(verifyIntent, REQ_VERIFY_EVIDENCE)
                    }
                }
            })

            row.addView(TextView(this).apply {
                text = "🗺 Map"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                setTextColor(Color.parseColor(p.amber))
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.amber, 8f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { rightMargin = dp(6) }
                setOnClickListener {
                    selectedLat = place.latitude
                    selectedLon = place.longitude
                    radiusMeters = place.geofenceRadiusMeters
                    updateTelemetryAndDistanceLabels()
                    syncMapStateToViews(fitMode = "focus_active")
                    rootScrollView.smoothScrollTo(0, 0)
                }
            })

            row.addView(TextView(this).apply {
                text = "Edit"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                setTextColor(Color.parseColor(p.green))
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceForest, p.green, 8f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f).apply { rightMargin = dp(6) }
                setOnClickListener {
                    loadPlaceIntoEditor(place, focusMap = true)
                }
            })

            row.addView(TextView(this).apply {
                text = "Delete"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                setTextColor(Color.parseColor(p.error))
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = TropicalDesignComponents.cardDrawable(this@VerifiedPlacesActivity, p.surfaceSolid, p.error, 8f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f)
                setOnClickListener {
                    AlertDialog.Builder(this@VerifiedPlacesActivity)
                        .setTitle("Delete Registered Place")
                        .setMessage("Delete ${place.placeName} (${categoryShortLabel(place.category)})? Past submitted GPS evidence will remain preserved in audit history.")
                        .setPositiveButton("Delete") { _, _ ->
                            Thread {
                                VerifiedPlacesManager.deletePlaceWithBackend(this@VerifiedPlacesActivity, place.placeId)
                                uiHandler.post {
                                    renderSavedPlaces()
                                    syncMapStateToViews(fitMode = "fit_all")
                                }
                            }.start()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            })

            card.addView(row)
            savedPlacesContainer.addView(card)
        }
    }

    private fun renderRecentEvidence() {
        val p = EverydayTropicalTheme.palette(this)
        recentEvidenceContainer.removeAllViews()
        val items = VerifiedPlacesManager.listLocalLocationEvidence(this)
        if (items.isEmpty()) {
            recentEvidenceContainer.addView(TextView(this).apply {
                text = "No GPS + Camera verifications recorded on this device yet. Tap '📸 Verify' on any registered place above to run live GPS, CameraX snapshot & Gemma validation."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(dp(4), dp(4), dp(4), dp(8))
            })
            return
        }
        items.take(8).forEach { ev ->
            val card = TropicalDesignComponents.standardCard(this, accentGoldBorder = false).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            val synced = ev.optBoolean("synced_online", false)
            val finalStatus = ev.optString("final_status", "PENDING_MODEL")
            val uiBadge = if (!synced) "PENDING SYNC" else ev.optString("ui_status", finalStatus)
            val dist = if (ev.has("distance_meters")) String.format(Locale.US, "%.0fm", ev.optDouble("distance_meters")) else "--"
            val acc = if (ev.has("accuracy_meters")) String.format(Locale.US, "±%.0fm", ev.optDouble("accuracy_meters")) else "--"
            val pVer = ev.optInt("place_version", 1)
            val sha = ev.optString("image_sha256", "").take(12)

            card.addView(TextView(this).apply {
                text = "${ev.optString("activity_type")} · ${ev.optString("place_name")} (v$pVer)  [$uiBadge]"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = EverydayTropicalTheme.sansBold(this@VerifiedPlacesActivity)
                setTextColor(Color.parseColor(if (finalStatus == "APPROVED") p.green else p.amber))
            })
            card.addView(TextView(this).apply {
                text = "Dist: $dist · Acc: $acc · Gemma: ${ev.optString("gemma_verdict")} · SHA256: $sha…\n${ev.optString("captured_at_ist").ifBlank { ev.optString("captured_at_utc") }}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(Color.parseColor(p.textSecondary))
                setPadding(0, dp(3), 0, 0)
            })
            recentEvidenceContainer.addView(card)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /**
     * Multi-marker interactive offline Canvas map when Leaflet CDN tiles are unreachable.
     * Displays all saved places, current GPS marker + accuracy ring, active pin + geofence boundary, and supports pan/tap adjustment.
     */
    private class OfflinePinPadView(context: android.content.Context) : View(context) {
        private var saved: List<VerifiedPlacesManager.VerifiedPlace> = emptyList()
        private var activeLat: Double? = null
        private var activeLon: Double? = null
        private var activeRadiusM: Double = 150.0
        private var gpsLat: Double? = null
        private var gpsLon: Double? = null
        private var gpsAccM: Double? = null
        var onPinAdjusted: ((Double, Double) -> Unit)? = null

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#143325")
            strokeWidth = 2f
        }
        private val activeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(48, 16, 185, 129)
            style = Paint.Style.FILL
        }
        private val activeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F59E0B")
            strokeWidth = 4f
            style = Paint.Style.STROKE
        }
        private val savedDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#14B8A6")
            style = Paint.Style.FILL
        }
        private val gpsDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38BDF8")
            style = Paint.Style.FILL
        }
        private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38BDF8")
            strokeWidth = 3f
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D1FAE5")
            textSize = 26f
            textAlign = Paint.Align.CENTER
        }

        fun setMapState(
            savedPlaces: List<VerifiedPlacesManager.VerifiedPlace>,
            activeLat: Double?,
            activeLon: Double?,
            activeRadiusM: Double,
            gpsLat: Double?,
            gpsLon: Double?,
            gpsAccM: Double?
        ) {
            this.saved = savedPlaces.filter { it.hasValidCoordinates() }
            this.activeLat = activeLat
            this.activeLon = activeLon
            this.activeRadiusM = activeRadiusM
            this.gpsLat = gpsLat
            this.gpsLon = gpsLon
            this.gpsAccM = gpsAccM
            invalidate()
        }

        fun setActivePin(lat: Double, lon: Double, radiusM: Double) {
            this.activeLat = lat
            this.activeLon = lon
            this.activeRadiusM = radiusM
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            if (event.action == MotionEvent.ACTION_UP && width > 0 && height > 0) {
                val dx = (event.x - width / 2f) / width
                val dy = (height / 2f - event.y) / height
                onPinAdjusted?.invoke(dy * 0.0020, dx * 0.0020)
                return true
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawColor(Color.parseColor("#06150F"))
            for (i in 1..6) {
                canvas.drawLine(w * i / 7f, 0f, w * i / 7f, h, gridPaint)
                canvas.drawLine(0f, h * i / 7f, w, h * i / 7f, gridPaint)
            }
            val centerLat = activeLat ?: gpsLat ?: saved.firstOrNull()?.latitude
            val centerLon = activeLon ?: gpsLon ?: saved.firstOrNull()?.longitude
            val cx = w / 2f
            val cy = h / 2f

            if (centerLat == null || centerLon == null) {
                canvas.drawText("Offline Map Ready · Search or tap Pin = Current GPS", cx, cy, textPaint)
                return
            }

            fun project(lat: Double, lon: Double): Pair<Float, Float> {
                val scale = minOf(w, h) / 0.008f
                val px = (cx + ((lon - centerLon) * scale).toFloat()).coerceIn(28f, w - 28f)
                val py = (cy - ((lat - centerLat) * scale).toFloat()).coerceIn(28f, h - 42f)
                return px to py
            }

            saved.forEachIndexed { idx, pl ->
                val (sx, sy) = project(pl.latitude, pl.longitude)
                canvas.drawCircle(sx, sy, 9f, savedDotPaint)
                val labelY = if (idx % 2 == 0) sy - 14f else sy + 24f
                canvas.drawText(pl.placeName.take(18), sx, labelY, textPaint)
            }

            val gLat = gpsLat
            val gLon = gpsLon
            var gx = cx
            var gy = cy
            if (gLat != null && gLon != null) {
                val proj = project(gLat, gLon)
                gx = proj.first
                gy = proj.second
                canvas.drawCircle(gx, gy, 11f, gpsDotPaint)
            }

            val pLat = activeLat
            val pLon = activeLon
            if (pLat != null && pLon != null) {
                val (px, py) = project(pLat, pLon)
                if (gLat != null && gLon != null) {
                    canvas.drawLine(gx, gy, px, py, dashPaint)
                }
                val radPx = ((activeRadiusM / 800.0) * (minOf(w, h) * 0.36f)).toFloat().coerceIn(22f, minOf(w, h) * 0.42f)
                canvas.drawCircle(px, py, radPx, activeFillPaint)
                canvas.drawCircle(px, py, radPx, activeRingPaint)
                canvas.drawCircle(px, py, 11f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F59E0B") })
                canvas.drawText(
                    String.format(Locale.US, "Offline Map · Pin %.5f, %.5f (%dm) · Tap to nudge", pLat, pLon, activeRadiusM.toInt()),
                    cx,
                    h - 16f,
                    textPaint
                )
            } else {
                canvas.drawText(
                    String.format(Locale.US, "Offline Map · GPS %.5f, %.5f (${saved.size} saved)", centerLat, centerLon),
                    cx,
                    h - 16f,
                    textPaint
                )
            }
        }
    }
}
