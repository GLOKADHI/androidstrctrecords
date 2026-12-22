@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Dedicated Smart AI Food Registration & 3-View Capture Activity.
 *
 * Implements:
 * 1. Image-First AI registration using Gemma Vision.
 * 2. 3 mandatory reference-view slots:
 *    - TOP VIEW (~90°)
 *    - SIDE VIEW (0–15°)
 *    - TOP-SIDE VIEW (~45°)
 * 3. Dual photo input: Real CameraX camera capture + Gallery photo upload.
 * 4. Retake, preview, and remove photo operations.
 * 5. Quantity & unit entry (Pieces, Slices, Servings, Portions) for countable foods;
 *    visual portion estimation for volume-based foods (Rice, Oats, Kanji).
 * 6. Gemma Vision provider capability check (rejects text-only models).
 * 7. Gemma identification card: Dish Name, Variety, Quantity, Calories, Macros, Confidence.
 * 8. Gemma identification correction and recalculation workflow.
 * 9. Low-confidence manual fallback preserving original 3 photographs.
 * 10. Unified dish record persistence in DietLocalStore and database.
 */
class DietDishDetailCaptureActivity : Activity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(EverydayTropicalTheme.compactDisplayContext(newBase))
    }

    companion object {
        const val EXTRA_DISH_ID = "extra_dish_id"
        const val EXTRA_MEAL_SLOT = "extra_meal_slot"
        const val EXTRA_DISH_NAME = "extra_dish_name"
        const val EXTRA_CATEGORY = "extra_category"
        const val EXTRA_VARIETY = "extra_variety"
        const val EXTRA_INGREDIENTS = "extra_ingredients"
        const val EXTRA_COOKING_METHOD = "extra_cooking_method"
        const val EXTRA_IS_COUNTABLE = "extra_is_countable"
        const val EXTRA_PIECE_COUNT = "extra_piece_count"
        const val EXTRA_QUANTITY_UNIT = "extra_quantity_unit"
        const val EXTRA_REGISTRATION_MODE = "extra_registration_mode"

        private const val REQ_CAMERA_TOP = 101
        private const val REQ_CAMERA_SIDE = 102
        private const val REQ_CAMERA_TOP_SIDE = 103

        private const val REQ_GALLERY_TOP = 201
        private const val REQ_GALLERY_SIDE = 202
        private const val REQ_GALLERY_TOP_SIDE = 203

        private val CLR_BG get() = EverydayTropicalTheme.palette().bg
        private val CLR_SURFACE get() = EverydayTropicalTheme.palette().surfaceSolid
        private val CLR_SURFACE_LOW get() = EverydayTropicalTheme.palette().surfaceAlt
        private val CLR_EDGE get() = EverydayTropicalTheme.palette().border
        private val CLR_CYAN get() = EverydayTropicalTheme.palette().teal
        private val CLR_GREEN get() = EverydayTropicalTheme.palette().green
        private val CLR_WARNING get() = EverydayTropicalTheme.palette().amber
        private val CLR_ERROR get() = EverydayTropicalTheme.palette().error
        private val CLR_TEXT get() = EverydayTropicalTheme.palette().textPrimary
        private val CLR_MUTED get() = EverydayTropicalTheme.palette().textSecondary
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private lateinit var db: StrictRecordsLocalDb

    private var dishId: String = ""
    private var mealSlot: String = "BREAKFAST"
    private var dishName: String = ""
    private var category: String = ""
    private var variety: String = ""
    private var ingredients: String = ""
    private var cookingMethod: String = ""
    private var isCountable: Boolean = true
    private var pieceCount: Int = 1
    private var quantityUnit: String = "Pieces"
    private var registrationMode: String = DietLocalStore.REG_METHOD_IMAGE_AI

    private lateinit var contentLayout: LinearLayout
    private lateinit var progressCounterText: TextView
    private lateinit var syncStatusBadge: TextView
    private lateinit var submitButton: TextView
    private lateinit var analysisCard: LinearLayout

    // Upload Progress UI references
    private lateinit var uploadProgressCard: LinearLayout
    private lateinit var progressSubmissionIdText: TextView
    private lateinit var photo1StatusText: TextView
    private lateinit var photo2StatusText: TextView
    private lateinit var photo3StatusText: TextView
    private lateinit var overallProgressText: TextView
    private lateinit var overallProgressBar: ProgressBar
    private lateinit var backendReceiptBadge: TextView
    private lateinit var aiValidationStatusText: TextView

    private var isPipelineRunning = false

    // View slot references
    private lateinit var topViewCard: View
    private lateinit var sideViewCard: View
    private lateinit var topSideViewCard: View

    // Quantity UI references
    private lateinit var pieceCountText: TextView
    private lateinit var unitSpinner: Spinner
    private lateinit var etIngredients: EditText
    private lateinit var etCookingMethod: EditText

    private var currentDishJson: JSONObject? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = StrictRecordsLocalDb.getInstance(this)

        dishId = intent.getStringExtra(EXTRA_DISH_ID).orEmpty()
        mealSlot = DietLocalStore.normalizeMealSlot(intent.getStringExtra(EXTRA_MEAL_SLOT))
        dishName = intent.getStringExtra(EXTRA_DISH_NAME).orEmpty()
        category = intent.getStringExtra(EXTRA_CATEGORY).orEmpty()
        variety = intent.getStringExtra(EXTRA_VARIETY).orEmpty()
        ingredients = intent.getStringExtra(EXTRA_INGREDIENTS).orEmpty()
        cookingMethod = intent.getStringExtra(EXTRA_COOKING_METHOD).orEmpty()
        isCountable = intent.getBooleanExtra(EXTRA_IS_COUNTABLE, true)
        pieceCount = intent.getIntExtra(EXTRA_PIECE_COUNT, 1)
        quantityUnit = intent.getStringExtra(EXTRA_QUANTITY_UNIT) ?: "Pieces"
        registrationMode = intent.getStringExtra(EXTRA_REGISTRATION_MODE) ?: DietLocalStore.REG_METHOD_IMAGE_AI

        if (dishId.isBlank()) {
            dishId = "dish_${System.currentTimeMillis()}"
        }

        val initialTitle = if (dishName.isNotBlank()) dishName else "Detecting with Gemma..."

        // Ensure dish is recorded in local store
        currentDishJson = DietLocalStore.saveDishDraft(
            context = this,
            dishId = dishId,
            mealSlot = mealSlot,
            dishName = initialTitle,
            category = category,
            variety = variety,
            ingredients = ingredients,
            cookingMethod = cookingMethod,
            foodCategory = if (isCountable) "COUNTABLE" else "VOLUME_BASED",
            pieceCount = pieceCount,
            date = db.nowDate(),
            registrationMethod = registrationMode,
            quantityUnit = quantityUnit
        )

        // Pre-provision dish record on backend database so photo uploads never fail DISH_NOT_FOUND
        HealthMaintenanceClient.createDish(
            db = db,
            mealSlot = mealSlot,
            dishName = initialTitle,
            ingredients = ingredients,
            cookingMethod = cookingMethod,
            date = db.nowDate(),
            dishId = dishId
        ) { _ -> }

        buildUi()
        refreshDishState()
    }

    override fun onResume() {
        super.onResume()
        refreshDishState()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun surfaceBg(fill: String = CLR_SURFACE, stroke: String = CLR_EDGE, radiusDp: Int = 14): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fill))
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), Color.parseColor(stroke))
        }
    }

    private fun buildUi() {
        window.statusBarColor = Color.parseColor(CLR_BG)
        window.navigationBarColor = Color.parseColor(CLR_BG)

        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor(CLR_BG))
            isFillViewport = true
        }

        contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        rootScroll.addView(contentLayout)
        setContentView(rootScroll)

        // 1. Top Header Bar
        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }

        val btnBack = TextView(this).apply {
            text = "← Back"
            textSize = 15f
            setTextColor(Color.parseColor(CLR_CYAN))
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            contentDescription = "Navigate back"
            setPadding(0, dp(4), dp(14), dp(4))
            setOnClickListener { finish() }
        }
        headerBar.addView(btnBack)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = if (registrationMode == DietLocalStore.REG_METHOD_IMAGE_AI) "🤖 Gemma AI Food Registration" else "🍲 Food Registration"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_TEXT))
        })
        titleCol.addView(TextView(this).apply {
            text = "${DietLocalStore.displayMealSlotLabel(mealSlot)} • 3 Mandatory Camera Angles"
            textSize = 13f
            setTextColor(Color.parseColor(CLR_MUTED))
        })
        headerBar.addView(titleCol)
        contentLayout.addView(headerBar)

        // 2. Dish & Quantity Entry Card (Editable upfront)
        val infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = surfaceBg(CLR_SURFACE_LOW, CLR_EDGE, 14)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dishTitleText = TextView(this).apply {
            text = if (dishName.isNotBlank()) "🍲 $dishName" else "📷 AI Food Identification"
            textSize = 16.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_TEXT))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(dishTitleText)

        val modeBadge = TextView(this).apply {
            text = if (registrationMode == DietLocalStore.REG_METHOD_IMAGE_AI) "PHOTO ID" else "MANUAL"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            background = surfaceBg(CLR_SURFACE, CLR_CYAN, 6)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        titleRow.addView(modeBadge)
        infoCard.addView(titleRow)

        infoCard.addView(TextView(this).apply {
            text = "Specify your portion before AI analysis for precise calorie calculation:"
            textSize = 13.5f
            setTextColor(Color.parseColor(CLR_MUTED))
            setPadding(0, dp(6), 0, dp(8))
        })

        // Quantity Selector Row
        val qtyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }

        val btnMinus = TextView(this).apply {
            text = "－"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            contentDescription = "Decrease quantity"
            background = surfaceBg(CLR_SURFACE, CLR_CYAN, 8)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener {
                if (pieceCount > 1) {
                    pieceCount--
                    updateQuantityUi()
                }
            }
        }
        qtyRow.addView(btnMinus)

        pieceCountText = TextView(this).apply {
            text = "$pieceCount"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_TEXT))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        qtyRow.addView(pieceCountText)

        val btnPlus = TextView(this).apply {
            text = "＋"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            contentDescription = "Increase quantity"
            background = surfaceBg(CLR_SURFACE, CLR_CYAN, 8)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener {
                pieceCount++
                updateQuantityUi()
            }
        }
        qtyRow.addView(btnPlus)

        unitSpinner = Spinner(this).apply {
            val units = arrayOf("Pieces", "Slices", "Servings", "Portions")
            adapter = ArrayAdapter(this@DietDishDetailCaptureActivity, android.R.layout.simple_spinner_dropdown_item, units)
            val selIdx = units.indexOf(quantityUnit).takeIf { it >= 0 } ?: 0
            setSelection(selIdx)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(10) }
            background = surfaceBg(CLR_SURFACE, CLR_EDGE, 8)
        }
        qtyRow.addView(unitSpinner)
        infoCard.addView(qtyRow)

        // Ingredients & Cooking Method
        etIngredients = EditText(this).apply {
            hint = "Key ingredients (optional, e.g. Ghee, Potato masala, Butter)"
            setText(ingredients)
            textSize = 14f
            setTextColor(Color.parseColor(CLR_TEXT))
            setHintTextColor(Color.parseColor(CLR_MUTED))
            background = surfaceBg(CLR_SURFACE, CLR_EDGE, 8)
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        infoCard.addView(etIngredients)

        etCookingMethod = EditText(this).apply {
            hint = "Cooking method (optional, e.g. Tawa roasted, Steamed, Deep fried)"
            setText(cookingMethod)
            textSize = 14f
            setTextColor(Color.parseColor(CLR_TEXT))
            setHintTextColor(Color.parseColor(CLR_MUTED))
            background = surfaceBg(CLR_SURFACE, CLR_EDGE, 8)
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        infoCard.addView(etCookingMethod)

        contentLayout.addView(infoCard)

        // 3. Progress Status & Connectivity Row
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = surfaceBg(CLR_SURFACE, CLR_EDGE, 12)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        }

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        progressCounterText = TextView(this).apply {
            text = "0 / 3 PHOTOGRAPHS READY"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_WARNING))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusRow.addView(progressCounterText)

        syncStatusBadge = TextView(this).apply {
            text = "Saved locally"
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 6)
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        statusRow.addView(syncStatusBadge)
        statusCard.addView(statusRow)

        statusCard.addView(TextView(this).apply {
            text = "Capture or upload Top, Side, and Top-Side views so Gemma can estimate volume and identify ingredients."
            textSize = 11f
            setTextColor(Color.parseColor(CLR_MUTED))
            setPadding(0, dp(4), 0, 0)
        })
        contentLayout.addView(statusCard)

        // 4. Three Reference View Cards
        topViewCard = buildAngleCard(
            angleKey = "TOP_VIEW",
            title = "1. TOP VIEW (90°)",
            subtitle = "Directly overhead looking straight down at dish arrangement",
            reqCameraCode = REQ_CAMERA_TOP,
            reqGalleryCode = REQ_GALLERY_TOP
        )
        contentLayout.addView(topViewCard)

        sideViewCard = buildAngleCard(
            angleKey = "SIDE_VIEW",
            title = "2. SIDE VIEW (0–15°)",
            subtitle = "Horizontal view showing portion height, stacking and thickness",
            reqCameraCode = REQ_CAMERA_SIDE,
            reqGalleryCode = REQ_GALLERY_SIDE
        )
        contentLayout.addView(sideViewCard)

        topSideViewCard = buildAngleCard(
            angleKey = "TOP_SIDE_VIEW",
            title = "3. TOP-SIDE VIEW (45°)",
            subtitle = "Natural angled dining perspective capturing geometry and volume",
            reqCameraCode = REQ_CAMERA_TOP_SIDE,
            reqGalleryCode = REQ_GALLERY_TOP_SIDE
        )
        contentLayout.addView(topSideViewCard)

        // 4b. Dedicated Real Upload Progress & AI Verification Card
        uploadProgressCard = buildUploadProgressCard()
        contentLayout.addView(uploadProgressCard)

        // 5. Submit to Gemma Button
        submitButton = TextView(this).apply {
            text = "🤖 Analyze with Gemma Vision (3 Photos Ready)"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_MUTED))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = surfaceBg(CLR_SURFACE_LOW, CLR_EDGE, 12)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
                bottomMargin = dp(16)
            }
            isEnabled = false
            setOnClickListener {
                submitToGemma()
            }
        }
        contentLayout.addView(submitButton)

        // 6. Gemma AI Analysis & Result Card (Phase 4 & Phase 8)
        analysisCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = surfaceBg(CLR_SURFACE_LOW, CLR_GREEN, 14)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(20)
            }
        }
        contentLayout.addView(analysisCard)
        EverydayTropicalTheme.applyThemeTypographyAndContrast(this, contentLayout)
    }

    private fun buildUploadProgressCard(): LinearLayout {
        uploadProgressCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = surfaceBg(CLR_SURFACE, CLR_EDGE, 12)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            }
        }

        // Header with Submission ID
        val hRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        hRow.addView(TextView(this).apply {
            text = "⚡ AUTOMATIC EVIDENCE PIPELINE"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        progressSubmissionIdText = TextView(this).apply {
            text = "ID: $dishId"
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_MUTED))
        }
        hRow.addView(progressSubmissionIdText)
        uploadProgressCard.addView(hRow)

        // Photo 1 Row (Top View)
        photo1StatusText = TextView(this).apply {
            text = "• Photograph 1 (Top View 90°): Pending"
            textSize = 11.5f
            setTextColor(Color.parseColor(CLR_MUTED))
            setPadding(0, dp(2), 0, dp(2))
        }
        uploadProgressCard.addView(photo1StatusText)

        // Photo 2 Row (Side View)
        photo2StatusText = TextView(this).apply {
            text = "• Photograph 2 (Side View 0–15°): Pending"
            textSize = 11.5f
            setTextColor(Color.parseColor(CLR_MUTED))
            setPadding(0, dp(2), 0, dp(2))
        }
        uploadProgressCard.addView(photo2StatusText)

        // Photo 3 Row (Top-Side View)
        photo3StatusText = TextView(this).apply {
            text = "• Photograph 3 (Top-Side View 45°): Pending"
            textSize = 11.5f
            setTextColor(Color.parseColor(CLR_MUTED))
            setPadding(0, dp(2), 0, dp(2))
        }
        uploadProgressCard.addView(photo3StatusText)

        // Progress bar + percentage
        overallProgressText = TextView(this).apply {
            text = "Total Upload: 0.0 MB / 0.0 MB (0%)"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(6), 0, dp(4))
        }
        uploadProgressCard.addView(overallProgressText)

        overallProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply {
                bottomMargin = dp(8)
            }
        }
        uploadProgressCard.addView(overallProgressBar)

        // Backend receipt & AI status row
        val bRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        backendReceiptBadge = TextView(this).apply {
            text = "Backend Receipt: Pending"
            textSize = 10.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_WARNING))
            background = surfaceBg(CLR_SURFACE_LOW, CLR_WARNING, 6)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
        }
        bRow.addView(backendReceiptBadge)

        aiValidationStatusText = TextView(this).apply {
            text = "AI: Idle"
            textSize = 10.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_MUTED))
            background = surfaceBg(CLR_SURFACE_LOW, CLR_EDGE, 6)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        bRow.addView(aiValidationStatusText)
        uploadProgressCard.addView(bRow)

        return uploadProgressCard
    }

    private fun updateQuantityUi() {
        pieceCountText.text = "$pieceCount"
        quantityUnit = unitSpinner.selectedItem?.toString() ?: "Pieces"
        // Update local draft
        DietLocalStore.saveDishDraft(
            context = this,
            dishId = dishId,
            mealSlot = mealSlot,
            dishName = dishName.ifBlank { "Detecting with Gemma..." },
            category = category,
            variety = variety,
            ingredients = etIngredients.text.toString().trim(),
            cookingMethod = etCookingMethod.text.toString().trim(),
            foodCategory = if (isCountable) "COUNTABLE" else "VOLUME_BASED",
            pieceCount = pieceCount,
            date = db.nowDate(),
            registrationMethod = registrationMode,
            quantityUnit = quantityUnit
        )
    }

    private fun buildAngleCard(
        angleKey: String,
        title: String,
        subtitle: String,
        reqCameraCode: Int,
        reqGalleryCode: Int
    ): View {
        val card = LinearLayout(this).apply {
            tag = angleKey
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = surfaceBg(CLR_SURFACE, CLR_EDGE, 12)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // Thumbnail / placeholder frame
        val thumbFrame = FrameLayout(this).apply {
            tag = "${angleKey}_thumb_frame"
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { rightMargin = dp(12) }
            background = surfaceBg(CLR_SURFACE_LOW, CLR_EDGE, 8)
            setOnClickListener {
                showPhotoPreviewDialog(angleKey)
            }
        }
        val thumbImg = ImageView(this).apply {
            tag = "${angleKey}_thumb_img"
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        thumbFrame.addView(thumbImg)
        row.addView(thumbFrame)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 10.5f
            setTextColor(Color.parseColor(CLR_MUTED))
            setPadding(0, dp(2), 0, 0)
        })

        val badge = TextView(this).apply {
            tag = "${angleKey}_badge"
            text = "⏳ PENDING"
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_WARNING))
            setPadding(0, dp(4), 0, 0)
        }
        textCol.addView(badge)
        row.addView(textCol)
        card.addView(row)

        // Action Buttons Row (Camera + Gallery / Retake + Remove)
        val actionsRow = LinearLayout(this).apply {
            tag = "${angleKey}_actions_row"
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }

        val btnCamera = TextView(this).apply {
            tag = "${angleKey}_btn_camera"
            text = "📷 CAMERA"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 8)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            }
            setOnClickListener {
                launchCamera(angleKey, reqCameraCode)
            }
        }
        actionsRow.addView(btnCamera)

        val btnGallery = TextView(this).apply {
            tag = "${angleKey}_btn_gallery"
            text = "🖼️ GALLERY"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 8)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(6)
            }
            setOnClickListener {
                launchGallery(reqGalleryCode)
            }
        }
        actionsRow.addView(btnGallery)

        val btnRemove = TextView(this).apply {
            tag = "${angleKey}_btn_remove"
            text = "❌"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_ERROR))
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            contentDescription = "Remove captured $title photo"
            background = surfaceBg(CLR_SURFACE_LOW, CLR_ERROR, 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8)
            }
            setOnClickListener {
                DietLocalStore.removePhotoFromDish(this@DietDishDetailCaptureActivity, dishId, angleKey)
                Toast.makeText(this@DietDishDetailCaptureActivity, "Removed photo for $angleKey", Toast.LENGTH_SHORT).show()
                refreshDishState()
            }
        }
        actionsRow.addView(btnRemove)

        card.addView(actionsRow)
        return card
    }

    private fun launchCamera(angleKey: String, reqCode: Int) {
        val intent = Intent(this, DietDishCameraActivity::class.java).apply {
            putExtra(DietDishCameraActivity.EXTRA_DISH_ID, dishId)
            putExtra(DietDishCameraActivity.EXTRA_VIEW_ANGLE, angleKey)
        }
        startActivityForResult(intent, reqCode)
    }

    private fun launchGallery(reqCode: Int) {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        startActivityForResult(Intent.createChooser(intent, "Select Food Photograph"), reqCode)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return

        when (requestCode) {
            REQ_CAMERA_TOP, REQ_CAMERA_SIDE, REQ_CAMERA_TOP_SIDE -> {
                val photoPath = data.getStringExtra(DietDishCameraActivity.EXTRA_PHOTO_PATH).orEmpty()
                val sha256 = data.getStringExtra(DietDishCameraActivity.EXTRA_PHOTO_SHA256).orEmpty()
                val capturedAt = data.getLongExtra(DietDishCameraActivity.EXTRA_CAPTURED_AT, System.currentTimeMillis())
                val viewAngle = data.getStringExtra(DietDishCameraActivity.EXTRA_RESULT_VIEW_ANGLE).orEmpty()

                if (photoPath.isNotBlank() && viewAngle.isNotBlank()) {
                    handleAcceptedPhoto(viewAngle, photoPath, sha256, capturedAt)
                }
            }
            REQ_GALLERY_TOP, REQ_GALLERY_SIDE, REQ_GALLERY_TOP_SIDE -> {
                val uri = data.data ?: return
                val viewAngle = when (requestCode) {
                    REQ_GALLERY_TOP -> "TOP_VIEW"
                    REQ_GALLERY_SIDE -> "SIDE_VIEW"
                    else -> "TOP_SIDE_VIEW"
                }
                copyGalleryPhotoToInternal(viewAngle, uri)
            }
        }
        refreshDishState()
    }

    private fun copyGalleryPhotoToInternal(viewAngle: String, uri: Uri) {
        try {
            val inputStream = contentResolver.openInputStream(uri) ?: return
            val bytes = inputStream.readBytes()
            inputStream.close()

            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }

            val fileName = "gallery_${dishId}_${viewAngle.lowercase(Locale.US)}.jpg"
            val targetFile = File(filesDir, fileName)
            FileOutputStream(targetFile).use { it.write(bytes) }

            handleAcceptedPhoto(viewAngle, targetFile.absolutePath, sha256, System.currentTimeMillis())
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to load photo: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleAcceptedPhoto(viewAngle: String, photoPath: String, sha256: String, capturedAt: Long) {
        currentDishJson = DietLocalStore.savePhotoToDish(
            context = this,
            dishId = dishId,
            viewAngle = viewAngle,
            filePath = photoPath,
            sha256 = sha256,
            capturedAtMs = capturedAt
        )
        Toast.makeText(this, "${viewAngle.replace('_', ' ')} captured ✓", Toast.LENGTH_SHORT).show()
        refreshDishState()

        val dish = currentDishJson ?: return
        val photos = dish.optJSONArray("photos") ?: JSONArray()
        var hasTop = false
        var hasSide = false
        var hasTopSide = false
        for (i in 0 until photos.length()) {
            val a = photos.optJSONObject(i)?.optString("view_angle")
            if (a == "TOP_VIEW") hasTop = true
            if (a == "SIDE_VIEW") hasSide = true
            if (a == "TOP_SIDE_VIEW" || a == "INTERMEDIATE_VIEW") hasTopSide = true
        }

        if (hasTop && hasSide && hasTopSide) {
            // Automatically launch persistent background upload, Gemma analysis, and DB persistence
            startAutomaticSubmissionPipeline()
        }
    }

    private fun showPhotoPreviewDialog(angleKey: String) {
        val dish = DietLocalStore.getDish(this, dishId) ?: currentDishJson ?: return
        val photos = dish.optJSONArray("photos") ?: JSONArray()
        var filePath: String? = null
        for (i in 0 until photos.length()) {
            val p = photos.optJSONObject(i) ?: continue
            val a = p.optString("view_angle")
            if (a == angleKey || (angleKey == "TOP_SIDE_VIEW" && a == "INTERMEDIATE_VIEW")) {
                filePath = p.optString("file_path")
                break
            }
        }
        val nonNullPath = filePath?.takeIf { it.isNotBlank() } ?: return
        val previewFile = File(nonNullPath)
        if (!previewFile.isFile || previewFile.length() <= 0L) return

        val iv = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        ImageDecodeOptimizer.loadFileIntoImageViewAsync(previewFile, iv, 960, 960)

        AlertDialog.Builder(this)
            .setTitle(angleKey.replace('_', ' '))
            .setView(iv)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun updateStatusBadge(status: String, errorReason: String? = null) {
        when (status) {
            DietLocalStore.STATUS_SAVED_LOCALLY -> {
                syncStatusBadge.text = "SAVED_LOCALLY"
                syncStatusBadge.setTextColor(Color.parseColor(CLR_CYAN))
                syncStatusBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 6)
            }
            DietLocalStore.STATUS_UPLOADING -> {
                syncStatusBadge.text = "UPLOADING"
                syncStatusBadge.setTextColor(Color.parseColor(CLR_WARNING))
                syncStatusBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_WARNING, 6)
            }
            DietLocalStore.STATUS_UPLOADED -> {
                syncStatusBadge.text = "UPLOADED"
                syncStatusBadge.setTextColor(Color.parseColor(CLR_CYAN))
                syncStatusBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 6)
            }
            DietLocalStore.STATUS_ANALYZING -> {
                syncStatusBadge.text = "ANALYZING"
                syncStatusBadge.setTextColor(Color.parseColor(CLR_CYAN))
                syncStatusBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 6)
            }
            DietLocalStore.STATUS_ANALYZED -> {
                syncStatusBadge.text = "ANALYZED"
                syncStatusBadge.setTextColor(Color.parseColor(CLR_GREEN))
                syncStatusBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_GREEN, 6)
            }
            DietLocalStore.STATUS_SAVING -> {
                syncStatusBadge.text = "SAVING"
                syncStatusBadge.setTextColor(Color.parseColor(CLR_WARNING))
                syncStatusBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_WARNING, 6)
            }
            DietLocalStore.STATUS_SAVED, DietLocalStore.STATUS_SYNCED -> {
                syncStatusBadge.text = "SAVED"
                syncStatusBadge.setTextColor(Color.parseColor(CLR_GREEN))
                syncStatusBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_GREEN, 6)
            }
            else -> {
                syncStatusBadge.text = status
                syncStatusBadge.setTextColor(Color.parseColor(CLR_ERROR))
                syncStatusBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_ERROR, 6)
            }
        }
    }

    private fun refreshDishState() {
        val dish = DietLocalStore.getDish(this, dishId) ?: currentDishJson
        if (dish == null) return
        currentDishJson = dish

        val photos = dish.optJSONArray("photos") ?: JSONArray()
        var hasTop = false
        var hasSide = false
        var hasTopSide = false

        resetCardPending(topViewCard, "TOP_VIEW")
        resetCardPending(sideViewCard, "SIDE_VIEW")
        resetCardPending(topSideViewCard, "TOP_SIDE_VIEW")

        for (i in 0 until photos.length()) {
            val p = photos.optJSONObject(i) ?: continue
            val angle = p.optString("view_angle")
            val path = p.optString("file_path")
            when (angle) {
                "TOP_VIEW" -> {
                    hasTop = true
                    updateCardState(topViewCard, "TOP_VIEW", path)
                }
                "SIDE_VIEW" -> {
                    hasSide = true
                    updateCardState(sideViewCard, "SIDE_VIEW", path)
                }
                "TOP_SIDE_VIEW", "INTERMEDIATE_VIEW" -> {
                    hasTopSide = true
                    updateCardState(topSideViewCard, "TOP_SIDE_VIEW", path)
                }
            }
        }

        val capturedCount = (if (hasTop) 1 else 0) + (if (hasSide) 1 else 0) + (if (hasTopSide) 1 else 0)
        progressCounterText.text = if (capturedCount == 3) "✓ 3 / 3 PHOTOGRAPHS READY" else "$capturedCount / 3 PHOTOGRAPHS READY"
        progressCounterText.setTextColor(Color.parseColor(if (capturedCount == 3) CLR_GREEN else CLR_WARNING))

        val syncStatus = dish.optString("sync_status", DietLocalStore.STATUS_SAVED_LOCALLY)
        updateStatusBadge(syncStatus, dish.optString("last_error", ""))

        if (capturedCount == 3) {
            submitButton.isEnabled = !isPipelineRunning
            if (!isPipelineRunning) {
                if (syncStatus == DietLocalStore.STATUS_SAVED || syncStatus == DietLocalStore.STATUS_SYNCED) {
                    submitButton.text = "✓ SAVED TO JOURNAL (${dish.optString("dish_name")})"
                    submitButton.setTextColor(Color.WHITE)
                    submitButton.background = surfaceBg("#1B4D3E", CLR_GREEN, 12)
                } else if (syncStatus.contains("FAILED") || syncStatus.contains("UNAVAILABLE")) {
                    submitButton.text = "🔄 Retry Analysis ($syncStatus)"
                    submitButton.setTextColor(Color.parseColor(CLR_WARNING))
                    submitButton.background = surfaceBg("#4D2B1B", CLR_WARNING, 12)
                } else {
                    submitButton.text = "🤖 Analyze with Gemma Vision (3 Photos Ready)"
                    submitButton.setTextColor(Color.WHITE)
                    submitButton.background = surfaceBg("#1B4D3E", CLR_GREEN, 12)
                }
            }
        } else {
            submitButton.isEnabled = false
            submitButton.text = "🤖 Submit 3 Photographs to Gemma AI ($capturedCount/3)"
            submitButton.setTextColor(Color.parseColor("#66FFFFFF"))
            submitButton.background = surfaceBg(CLR_SURFACE_LOW, CLR_EDGE, 12)
        }

        // Render Gemma analysis if present
        val analysis = dish.optJSONObject("gemini_analysis")
        if (analysis != null && analysis.length() > 0) {
            renderAnalysisUi(analysis)
        }
    }

    private fun resetCardPending(card: View, angleKey: String) {
        val badge = card.findViewWithTag<TextView>("${angleKey}_badge")
        val btnCamera = card.findViewWithTag<TextView>("${angleKey}_btn_camera")
        val btnRemove = card.findViewWithTag<TextView>("${angleKey}_btn_remove")
        val thumb = card.findViewWithTag<ImageView>("${angleKey}_thumb_img")

        badge?.text = "⏳ PENDING"
        badge?.setTextColor(Color.parseColor(CLR_WARNING))
        btnCamera?.text = "📷 CAMERA"
        btnRemove?.visibility = View.GONE
        thumb?.setImageDrawable(null)
    }

    private fun updateCardState(card: View, angleKey: String, filePath: String) {
        val badge = card.findViewWithTag<TextView>("${angleKey}_badge")
        val btnCamera = card.findViewWithTag<TextView>("${angleKey}_btn_camera")
        val btnRemove = card.findViewWithTag<TextView>("${angleKey}_btn_remove")
        val thumb = card.findViewWithTag<ImageView>("${angleKey}_thumb_img")

        badge?.text = "✓ ${angleKey.replace('_', ' ')} — CAPTURED"
        badge?.setTextColor(Color.parseColor(CLR_GREEN))

        btnCamera?.text = "🔄 RETAKE"
        btnRemove?.visibility = View.VISIBLE

        if (filePath.isNotBlank()) {
            val file = File(filePath)
            if (file.isFile && file.length() > 0L && thumb != null) {
                ImageDecodeOptimizer.loadFileIntoImageViewAsync(file, thumb, 200, 200)
            }
        }
    }

    private fun updatePhotoProgress(index: Int, status: String, colorHex: String) {
        val label = when (index) {
            0 -> "Top View 90°"
            1 -> "Side View 0–15°"
            else -> "Top-Side View 45°"
        }
        val target = when (index) {
            0 -> photo1StatusText
            1 -> photo2StatusText
            else -> photo3StatusText
        }
        target.text = "• Photograph ${index + 1} ($label): $status"
        target.setTextColor(Color.parseColor(colorHex))
    }

    private fun startAutomaticSubmissionPipeline() {
        if (isPipelineRunning) return
        isPipelineRunning = true

        val dish = DietLocalStore.getDish(this, dishId) ?: currentDishJson
        if (dish == null) {
            isPipelineRunning = false
            return
        }

        // 1. Validate that all three image files exist on disk
        val photos = dish.optJSONArray("photos") ?: JSONArray()
        var topFile: File? = null
        var sideFile: File? = null
        var topSideFile: File? = null

        for (i in 0 until photos.length()) {
            val p = photos.optJSONObject(i) ?: continue
            val a = p.optString("view_angle")
            val f = File(p.optString("file_path"))
            if (f.exists() && f.length() > 0) {
                when (a) {
                    "TOP_VIEW" -> topFile = f
                    "SIDE_VIEW" -> sideFile = f
                    "TOP_SIDE_VIEW", "INTERMEDIATE_VIEW" -> topSideFile = f
                }
            }
        }

        if (topFile == null || sideFile == null || topSideFile == null) {
            isPipelineRunning = false
            Toast.makeText(this, "All 3 photographs must be captured before submission.", Toast.LENGTH_SHORT).show()
            return
        }

        val fileList = listOf(
            Triple("TOP_VIEW", topFile, 90f),
            Triple("SIDE_VIEW", sideFile, 10f),
            Triple("TOP_SIDE_VIEW", topSideFile, 45f)
        )

        val totalBytesAll = fileList.sumOf { it.second.length() }
        var uploadedBytesTotal = 0L

        // Show progress UI & set state
        uploadProgressCard.visibility = View.VISIBLE
        progressSubmissionIdText.text = "Submission ID: $dishId"
        DietLocalStore.updateDishStatus(this, dishId, DietLocalStore.STATUS_UPLOADING)
        updateStatusBadge(DietLocalStore.STATUS_UPLOADING)

        submitButton.isEnabled = false
        submitButton.text = "⏳ Uploading 3 Views to Server (0%)..."
        submitButton.setTextColor(Color.WHITE)
        submitButton.background = surfaceBg("#1B3B4D", CLR_CYAN, 12)

        overallProgressBar.progress = 0
        overallProgressText.text = "Total Upload: 0.0 MB / ${"%.1f".format(totalBytesAll / (1024f * 1024f))} MB (0%)"
        backendReceiptBadge.text = "Backend Receipt: Connecting..."
        backendReceiptBadge.setTextColor(Color.parseColor(CLR_WARNING))
        backendReceiptBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_WARNING, 6)
        aiValidationStatusText.text = "AI: Queued"
        aiValidationStatusText.setTextColor(Color.parseColor(CLR_MUTED))

        // Sequential upload of the 3 photos with real byte counts
        fun uploadNext(index: Int) {
            if (index >= fileList.size) {
                // All 3 uploaded!
                onAllPhotosUploaded()
                return
            }

            val (angle, file, pitch) = fileList[index]
            val fileSize = file.length()
            val fileMb = fileSize / (1024f * 1024f)

            updatePhotoProgress(index, "Uploading (0.0 / ${"%.1f".format(fileMb)} MB)...", CLR_CYAN)

            val bytes = file.readBytes()
            HealthMaintenanceClient.uploadDishPhoto(
                db = db,
                dishId = dishId,
                viewAngle = angle,
                photoBytes = bytes,
                anglePitchDeg = pitch,
                retake = true,
                mealSlot = mealSlot,
                dishName = dishName.ifBlank { "Registered Dish" },
                date = db.nowDate(),
                onProgress = { bytesSent, _ ->
                    uiHandler.post {
                        val currentFraction = (bytesSent.toFloat() / fileSize.coerceAtLeast(1L)).coerceIn(0f, 1f)
                        val photoUploadedMb = (currentFraction * fileSize) / (1024f * 1024f)
                        updatePhotoProgress(index, "Uploading (${"%.1f".format(photoUploadedMb)} / ${"%.1f".format(fileMb)} MB)...", CLR_CYAN)

                        val currentTotalUploaded = uploadedBytesTotal + (currentFraction * fileSize).toLong()
                        val totalPct = ((currentTotalUploaded.toDouble() / totalBytesAll.coerceAtLeast(1L)) * 100).toInt().coerceIn(0, 100)
                        overallProgressBar.progress = totalPct
                        overallProgressText.text = "Total Upload: ${"%.1f".format(currentTotalUploaded / (1024f * 1024f))} MB / ${"%.1f".format(totalBytesAll / (1024f * 1024f))} MB ($totalPct%)"
                        submitButton.text = "⏳ Uploading 3 Views to Server ($totalPct%)..."
                    }
                }
            ) { res ->
                uiHandler.post {
                    if (res.optBoolean("success", false)) {
                        uploadedBytesTotal += fileSize
                        updatePhotoProgress(index, "✓ Uploaded (${"%.1f".format(fileMb)} MB)", CLR_GREEN)
                        val totalPct = ((uploadedBytesTotal.toDouble() / totalBytesAll.coerceAtLeast(1L)) * 100).toInt().coerceIn(0, 100)
                        overallProgressBar.progress = totalPct
                        overallProgressText.text = "Total Upload: ${"%.1f".format(uploadedBytesTotal / (1024f * 1024f))} MB / ${"%.1f".format(totalBytesAll / (1024f * 1024f))} MB ($totalPct%)"
                        uploadNext(index + 1)
                    } else {
                        val err = res.optString("error", "Network connection failed")
                        handleFailure("UPLOAD FAILED", err)
                    }
                }
            }
        }

        uploadNext(0)
    }

    private fun onAllPhotosUploaded() {
        DietLocalStore.updateDishStatus(this, dishId, DietLocalStore.STATUS_UPLOADED)
        updateStatusBadge(DietLocalStore.STATUS_UPLOADED)
        backendReceiptBadge.text = "Backend Receipt: Confirmed ✓"
        backendReceiptBadge.setTextColor(Color.parseColor(CLR_GREEN))
        backendReceiptBadge.background = surfaceBg(CLR_SURFACE_LOW, CLR_GREEN, 6)

        // Check model capability before calling Gemma Vision
        val configuredModel = getSharedPreferences("strictrecords_health_settings", MODE_PRIVATE)
            .getString("health_gemma_model", "gemma-3-27b-it") ?: "gemma-3-27b-it"
        if (configuredModel.contains("text-only", ignoreCase = true) || configuredModel.contains("bert", ignoreCase = true)) {
            handleFailure("GEMMA UNAVAILABLE", "Configured Gemma model does not support images ($configuredModel). Please configure an image-capable Gemma 3 or Gemma 4 vision model.")
            return
        }

        // Automatically initiate Gemma vision analysis
        DietLocalStore.updateDishStatus(this, dishId, DietLocalStore.STATUS_ANALYZING)
        updateStatusBadge(DietLocalStore.STATUS_ANALYZING)
        aiValidationStatusText.text = "AI: Analyzing..."
        aiValidationStatusText.setTextColor(Color.parseColor(CLR_CYAN))
        aiValidationStatusText.background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 6)

        submitButton.isEnabled = false
        submitButton.text = "⏳ Gemma Vision Analyzing 3 Views..."
        submitButton.setTextColor(Color.WHITE)
        submitButton.background = surfaceBg("#1B3B4D", CLR_CYAN, 12)

        HealthMaintenanceClient.submitDishForAnalysis(
            db = db,
            dishId = dishId,
            mealSlot = mealSlot,
            dishName = dishName.ifBlank { "Registered Dish" },
            date = db.nowDate()
        ) { res ->
            uiHandler.post {
                if (res.optBoolean("success", false)) {
                    val analysis = res.optJSONObject("analysis") ?: res.optJSONObject("gemini_analysis")
                    if (analysis != null) {
                        onGemmaAnalysisComplete(analysis)
                    } else {
                        handleFailure("ANALYSIS FAILED", "Server returned empty analysis payload.")
                    }
                } else {
                    val err = res.optString("error", "Vision analysis failed")
                    val lmStudioUnavailable = err.contains("LM Studio", ignoreCase = true) ||
                        err.contains("not loaded", ignoreCase = true)
                    if (res.optBoolean("offline", false) || res.optString("code") == "PROVIDER_UNAVAILABLE" || lmStudioUnavailable) {
                        val localAnalysis = DietLocalStore.estimateNutritionLocally(
                            dishName = dishName.ifBlank { "Identified Food" },
                            variety = variety,
                            quantity = pieceCount,
                            quantityUnit = quantityUnit,
                            ingredients = etIngredients.text.toString().trim()
                        )
                        Toast.makeText(this, "PC LM Studio not loaded — analyzed locally on phone ✓", Toast.LENGTH_SHORT).show()
                        onGemmaAnalysisComplete(localAnalysis)
                    } else {
                        handleFailure("ANALYSIS FAILED", err)
                    }
                }
            }
        }
    }

    private fun onGemmaAnalysisComplete(analysis: JSONObject) {
        DietLocalStore.saveGemmaAnalysis(this, dishId, analysis)
        DietLocalStore.updateDishStatus(this, dishId, DietLocalStore.STATUS_ANALYZED)
        updateStatusBadge(DietLocalStore.STATUS_ANALYZED)
        aiValidationStatusText.text = "AI: Complete ✓"
        aiValidationStatusText.setTextColor(Color.parseColor(CLR_GREEN))
        aiValidationStatusText.background = surfaceBg(CLR_SURFACE_LOW, CLR_GREEN, 6)

        renderAnalysisUi(analysis)

        // Automatically persist structured nutrition to authoritative backend database
        val identifiedName = analysis.optString("dish_name", dishName.ifBlank { "Identified Dish" })
        DietLocalStore.updateDishStatus(this, dishId, DietLocalStore.STATUS_SAVING)
        updateStatusBadge(DietLocalStore.STATUS_SAVING)
        submitButton.text = "⏳ Saving to Authoritative Database..."

        HealthMaintenanceClient.confirmOrCorrectDish(
            db = db,
            dishId = dishId,
            confirmedName = identifiedName,
            weightLow = null,
            weightHigh = null,
            calLow = null,
            calHigh = null
        ) { saveRes ->
            uiHandler.post {
                isPipelineRunning = false
                if (saveRes.optBoolean("success", false)) {
                    DietLocalStore.confirmDish(this, dishId, identifiedName)
                    DietLocalStore.updateDishStatus(this, dishId, DietLocalStore.STATUS_SAVED)
                    updateStatusBadge(DietLocalStore.STATUS_SAVED)

                    submitButton.isEnabled = true
                    submitButton.text = "✓ SAVED TO JOURNAL ($identifiedName)"
                    submitButton.setTextColor(Color.WHITE)
                    submitButton.background = surfaceBg("#1B4D3E", CLR_GREEN, 12)

                    Toast.makeText(this, "Food record saved & synced with database ✓", Toast.LENGTH_LONG).show()

                    // Sync journal with backend
                    HealthMaintenanceClient.getJournal(db, db.nowDate()) { _ -> }
                } else {
                    val err = saveRes.optString("error", "Could not commit dish to authoritative database")
                    handleFailure("RESULT NOT SAVED", err)
                }
            }
        }
    }

    private fun handleFailure(stage: String, errorReason: String) {
        isPipelineRunning = false
        DietLocalStore.updateDishStatus(this, dishId, stage, errorReason)
        updateStatusBadge(stage, errorReason)

        submitButton.isEnabled = true
        submitButton.text = "🔄 Retry Analysis ($stage)"
        submitButton.setTextColor(Color.parseColor(CLR_WARNING))
        submitButton.background = surfaceBg("#4D2B1B", CLR_WARNING, 12)

        Toast.makeText(this, "$stage: $errorReason", Toast.LENGTH_LONG).show()
    }

    private fun submitToGemma() {
        updateQuantityUi()
        startAutomaticSubmissionPipeline()
    }

    private fun renderAnalysisUi(analysis: JSONObject) {
        analysisCard.visibility = View.VISIBLE
        analysisCard.removeAllViews()

        val identifiedName = analysis.optString("dish_name", dishName.ifBlank { "Identified Dish" })
        val confidence = analysis.optString("confidence", "HIGH")
        val isLowConfidence = confidence.equals("LOW", ignoreCase = true) || identifiedName.contains("unidentified", ignoreCase = true)

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        headerRow.addView(TextView(this).apply {
            text = if (isLowConfidence) "⚠️ UNABLE TO IDENTIFY FOOD" else "✨ GEMMA IDENTIFIED: ${identifiedName.uppercase(Locale.US)}"
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(if (isLowConfidence) CLR_WARNING else CLR_GREEN))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        val confBadge = TextView(this).apply {
            text = "CONFIDENCE: ${confidence.uppercase(Locale.US)}"
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            val cColor = if (isLowConfidence) CLR_WARNING else CLR_GREEN
            setTextColor(Color.parseColor(cColor))
            background = surfaceBg(CLR_SURFACE, cColor, 6)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        headerRow.addView(confBadge)
        analysisCard.addView(headerRow)

        val nut = analysis.optJSONObject("nutrition") ?: JSONObject()
        val calObj = nut.optJSONObject("calories_kcal")
        val calMin = calObj?.optInt("minimum") ?: calObj?.optInt("low") ?: 0
        val calMax = calObj?.optInt("maximum") ?: calObj?.optInt("high") ?: 0

        val protObj = nut.optJSONObject("protein_g")
        val prot = protObj?.optDouble("low") ?: 0.0

        val carbObj = nut.optJSONObject("carbohydrates_g")
        val carbs = carbObj?.optDouble("low") ?: 0.0

        val fatObj = nut.optJSONObject("fat_g")
        val fat = fatObj?.optDouble("low") ?: 0.0

        val qe = analysis.optJSONObject("quantity_estimation")
        val pieceCountEst = qe?.optInt("estimated_count", pieceCount) ?: pieceCount

        analysisCard.addView(TextView(this).apply {
            text = "Quantity: $pieceCountEst $quantityUnit • Calories: ${calMin}–${calMax} kcal\nProtein: ${"%.1f".format(prot)}g | Carbs: ${"%.1f".format(carbs)}g | Fat: ${"%.1f".format(fat)}g"
            textSize = 12.5f
            setTextColor(Color.parseColor(CLR_CYAN))
            setPadding(0, dp(2), 0, dp(8))
        })

        // Phase 4: Correction & Manual Fallback Section
        val corrBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = surfaceBg(CLR_SURFACE, CLR_EDGE, 10)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(10)
            }
        }

        corrBox.addView(TextView(this).apply {
            text = if (isLowConfidence) "Select dish from catalogue or enter true name:" else "If Gemma misidentified this dish, enter the correct name to recalculate:"
            textSize = 11f
            setTextColor(Color.parseColor(CLR_MUTED))
            setPadding(0, 0, 0, dp(6))
        })

        val etCorrection = AutoCompleteTextView(this).apply {
            hint = "Search or enter dish name (e.g. Mushroom Dosa, Paneer Sandwich)"
            setText(identifiedName)
            textSize = 14.5f
            setTextColor(Color.parseColor(CLR_TEXT))
            setHintTextColor(Color.parseColor(CLR_MUTED))
            threshold = 1
            val baseSuggestions = FoodCatalog.CATEGORIES.flatMap { it.varieties.map { v -> v.name } }
            val filteredAdapter = object : ArrayAdapter<String>(
                this@DietDishDetailCaptureActivity,
                android.R.layout.simple_dropdown_item_1line,
                ArrayList(baseSuggestions)
            ) {
                private val items = ArrayList(baseSuggestions)
                override fun getCount(): Int = items.size
                override fun getItem(position: Int): String? = items.getOrNull(position)
                override fun getFilter(): android.widget.Filter = object : android.widget.Filter() {
                    override fun performFiltering(constraint: CharSequence?): FilterResults {
                        val query = constraint?.toString().orEmpty()
                        val matches = DietLocalStore.searchCatalogue(query).map { it.second.name }
                        return FilterResults().apply {
                            values = matches
                            count = matches.size
                        }
                    }

                    @Suppress("UNCHECKED_CAST")
                    override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                        items.clear()
                        val list = results?.values as? List<String>
                        if (list != null) items.addAll(list)
                        notifyDataSetChanged()
                    }
                }
            }
            setAdapter(filteredAdapter)
            background = surfaceBg(CLR_SURFACE_LOW, CLR_EDGE, 8)
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        corrBox.addView(etCorrection)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }

        val btnRecalculate = TextView(this).apply {
            text = "🔄 Recalculate"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_CYAN))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 8)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(4)
            }
            setOnClickListener {
                val corrected = etCorrection.text.toString().trim()
                if (corrected.isNotBlank()) {
                    recalculateGemma(corrected)
                }
            }
        }
        btnRow.addView(btnRecalculate)

        val btnChooseFromCatalog = TextView(this).apply {
            text = "📖 Catalogue"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(CLR_MUTED))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = surfaceBg(CLR_SURFACE_LOW, CLR_EDGE, 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(4)
            }
            setOnClickListener {
                showQuickCataloguePicker { chosen ->
                    etCorrection.setText(chosen)
                    recalculateGemma(chosen)
                }
            }
        }
        btnRow.addView(btnChooseFromCatalog)
        corrBox.addView(btnRow)
        analysisCard.addView(corrBox)

        // Confirm Button
        val btnConfirm = TextView(this).apply {
            text = "✓ Confirm Dish & Save to Journal"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            val p = EverydayTropicalTheme.palette(this@DietDishDetailCaptureActivity)
            setTextColor(Color.parseColor(p.onAccent))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = surfaceBg(p.green, p.green, 10)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener {
                val finalName = etCorrection.text.toString().trim().ifBlank { identifiedName }
                DietLocalStore.confirmDish(this@DietDishDetailCaptureActivity, dishId, finalName)
                DietLocalStore.updateDishStatus(this@DietDishDetailCaptureActivity, dishId, DietLocalStore.STATUS_SAVED)
                HealthMaintenanceClient.confirmOrCorrectDish(
                    db = db,
                    dishId = dishId,
                    confirmedName = finalName,
                    weightLow = null,
                    weightHigh = null,
                    calLow = null,
                    calHigh = null
                ) { _ -> }
                HealthMaintenanceClient.getJournal(db, db.nowDate()) { _ -> }
                Toast.makeText(this@DietDishDetailCaptureActivity, "Dish saved to ${DietLocalStore.displayMealSlotLabel(mealSlot)} ✓", Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                NavigationTransitions.finishWithTransition(this@DietDishDetailCaptureActivity)
            }
        }
        analysisCard.addView(btnConfirm)
        EverydayTropicalTheme.applyThemeTypographyAndContrast(this, analysisCard)
    }

    private fun showQuickCataloguePicker(onSelect: (String) -> Unit) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        val etSearch = EditText(this).apply {
            hint = "Search dishes (e.g. Dosa, Paneer, Oats)..."
            textSize = 14f
            setTextColor(Color.parseColor(CLR_TEXT))
            setHintTextColor(Color.parseColor(CLR_MUTED))
            background = surfaceBg(CLR_SURFACE_LOW, CLR_EDGE, 8)
            minHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        container.addView(etSearch)

        val statusText = TextView(this).apply {
            text = "Browse by category or type to search:"
            textSize = 12f
            setTextColor(Color.parseColor(CLR_MUTED))
            setPadding(0, dp(8), 0, dp(4))
        }
        container.addView(statusText)

        val resultsScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(260)
            )
        }
        val resultsList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        resultsScroll.addView(resultsList)
        container.addView(resultsScroll)

        var dialogRef: AlertDialog? = null

        fun renderPickerItems(query: String) {
            resultsList.removeAllViews()
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                statusText.text = "Browse by category (${DietLocalStore.displayMealSlotLabel(mealSlot)}):"
                FoodCatalog.CATEGORIES.forEach { cat ->
                    val row = TextView(this).apply {
                        text = "${cat.icon} ${cat.displayName} (${cat.varieties.size})"
                        textSize = 14f
                        setTextColor(Color.parseColor(CLR_TEXT))
                        setPadding(dp(10), dp(12), dp(10), dp(12))
                        setOnClickListener {
                            dialogRef?.dismiss()
                            val varieties = cat.varieties.map { it.name }.toTypedArray()
                            AlertDialog.Builder(this@DietDishDetailCaptureActivity)
                                .setTitle("Select ${cat.displayName}")
                                .setItems(varieties) { _, vIdx ->
                                    onSelect(cat.varieties[vIdx].name)
                                }
                                .show()
                        }
                    }
                    resultsList.addView(row)
                }
                return
            }

            val matches = DietLocalStore.searchCatalogue(trimmed)
            if (matches.isEmpty()) {
                statusText.text = "No results found"
                resultsList.addView(TextView(this).apply {
                    text = "No dishes match \"$trimmed\"."
                    textSize = 13.5f
                    setTextColor(Color.parseColor(CLR_MUTED))
                    setPadding(dp(10), dp(16), dp(10), dp(12))
                })
                resultsList.addView(TextView(this).apply {
                    text = "＋ Add custom food: \"$trimmed\""
                    textSize = 14f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor(CLR_CYAN))
                    background = surfaceBg(CLR_SURFACE_LOW, CLR_CYAN, 8)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    setOnClickListener {
                        dialogRef?.dismiss()
                        onSelect(trimmed)
                    }
                })
            } else {
                statusText.text = "${matches.size} match(es) for \"$trimmed\""
                matches.forEach { (cat, v) ->
                    val row = TextView(this).apply {
                        text = "${cat.icon} ${v.name}"
                        textSize = 14f
                        setTextColor(Color.parseColor(CLR_TEXT))
                        setPadding(dp(10), dp(12), dp(10), dp(12))
                        setOnClickListener {
                            dialogRef?.dismiss()
                            onSelect(v.name)
                        }
                    }
                    resultsList.addView(row)
                }
            }
        }

        renderPickerItems("")
        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderPickerItems(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        dialogRef = AlertDialog.Builder(this)
            .setTitle("Food Catalogue")
            .setView(container)
            .setNegativeButton("Close", null)
            .show()
    }

    private fun recalculateGemma(correctedName: String) {
        Toast.makeText(this, "Recalculating nutrition for $correctedName…", Toast.LENGTH_SHORT).show()

        HealthMaintenanceClient.recalculateDish(
            db = db,
            dishId = dishId,
            correctedDishName = correctedName,
            pieceCount = pieceCount,
            ingredientsText = etIngredients.text.toString().trim(),
            cookingMethod = etCookingMethod.text.toString().trim()
        ) { res ->
            uiHandler.post {
                if (res.optBoolean("success", false)) {
                    val analysis = res.optJSONObject("analysis") ?: res.optJSONObject("gemini_analysis")
                    if (analysis != null) {
                        DietLocalStore.saveCorrectedGemmaAnalysis(this, dishId, correctedName, analysis)
                        Toast.makeText(this, "Recalculated successfully ✓", Toast.LENGTH_SHORT).show()
                        renderAnalysisUi(analysis)
                    }
                } else {
                    // Offline fallback recalculation
                    val localAnalysis = DietLocalStore.estimateNutritionLocally(
                        dishName = correctedName,
                        variety = correctedName,
                        quantity = pieceCount,
                        quantityUnit = quantityUnit,
                        ingredients = etIngredients.text.toString().trim()
                    )
                    DietLocalStore.saveCorrectedGemmaAnalysis(this, dishId, correctedName, localAnalysis)
                    Toast.makeText(this, "Recalculated locally (offline) ✓", Toast.LENGTH_SHORT).show()
                    renderAnalysisUi(localAnalysis)
                }
            }
        }
    }
}
