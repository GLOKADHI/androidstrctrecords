@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestaurantMenu
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.core.content.ContextCompat
import com.strictrecords.app.LiveFoodGeminiClient.CaptureAngle
import com.strictrecords.app.LiveFoodGeminiClient.CapturedFrame
import com.strictrecords.app.LiveFoodGeminiClient.FoodMacros
import com.strictrecords.app.LiveFoodGeminiClient.IdentifiedFoodItem
import com.strictrecords.app.LiveFoodGeminiClient.LiveAnalysisResult
import com.strictrecords.app.LiveFoodGeminiClient.NutritionOrigin
import com.strictrecords.app.LiveFoodGeminiClient.SaveMealOutcome
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dedicated Live Food Scan (Gemini AI) Activity launched as Option 3 from
 * StrictRecords Diet & Nutrition Summary -> Add Meal selection dialog.
 *
 * Implements:
 * - Runtime CAMERA permission request & graceful Photo Picker fallback.
 * - Live CameraX preview with torch, front/back flip, and plate alignment reticle.
 * - Guided Top (90°), Side (0–15°), and Top-Side (45°) frame capture.
 * - Authentic Gemini Vision backend analysis via [LiveFoodGeminiClient].
 * - Interactive editing of identified food names, varieties, quantities, units, and macros
 *   (Calories, Protein, Carbohydrates, Fat, Fibre).
 * - Explicit user confirmation required before saving to [DietLocalStore] and backend.
 */
class DietLiveFoodScannerActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(EverydayTropicalTheme.compactDisplayContext(newBase))
    }

    companion object {
        const val EXTRA_DISH_ID = "live_scan_dish_id"
        const val EXTRA_MEAL_SLOT = "live_scan_meal_slot"
        const val EXTRA_DATE = "live_scan_date"
    }

    private enum class ScannerStage {
        CAPTURE,
        REVIEW_CONFIRM
    }

    private data class BotanicalScannerPalette(
        val isLight: Boolean,
        val bg: Color,
        val headerBg: Color,
        val cardBg: Color,
        val surfaceLow: Color,
        val elevated: Color,
        val border: Color,
        val textPrimary: Color,
        val textSecondary: Color,
        val sage: Color,
        val gold: Color,
        val teal: Color,
        val aiAccent: Color,
        val aiBg: Color,
        val aiBorder: Color,
        val error: Color,
        val errorBg: Color,
        val leafFill: Color
    )

    private val LocalScannerPalette = compositionLocalOf {
        BotanicalScannerPalette(
            isLight = false,
            bg = Color(0xFF071B13),
            headerBg = Color(0xFF0C2218),
            cardBg = Color(0xFF102B20),
            surfaceLow = Color(0xFF163526),
            elevated = Color(0xFF1F3E2F),
            border = Color(0xFF2D5240),
            textPrimary = Color(0xFFF1F0E7),
            textSecondary = Color(0xFFC2CDC0),
            sage = Color(0xFFA6D69A),
            gold = Color(0xFFD4B56B),
            teal = Color(0xFF78C2B8),
            aiAccent = Color(0xFF9FB4FF),
            aiBg = Color(0xFF16213B),
            aiBorder = Color(0xFF6B85E0),
            error = Color(0xFFE07A68),
            errorBg = Color(0xFF341C19),
            leafFill = Color(0x2836684C)
        )
    }

    private fun paletteForMode(isLight: Boolean): BotanicalScannerPalette = if (isLight) {
        BotanicalScannerPalette(
            isLight = true,
            bg = Color(0xFFF5EFE3),
            headerBg = Color(0xFFEDE5D4),
            cardBg = Color(0xFFFBF7EE),
            surfaceLow = Color(0xFFE7E1D1),
            elevated = Color(0xFFDCE8D9),
            border = Color(0xFFC9C3B2),
            textPrimary = Color(0xFF0F2B20),
            textSecondary = Color(0xFF475C50),
            sage = Color(0xFF244735),
            gold = Color(0xFFB08A43),
            teal = Color(0xFF1D6E6B),
            aiAccent = Color(0xFF3F59C9),
            aiBg = Color(0xFFEAEFFE),
            aiBorder = Color(0xFF5872DC),
            error = Color(0xFFB84A39),
            errorBg = Color(0xFFFDECE8),
            leafFill = Color(0x1E2E6346)
        )
    } else {
        BotanicalScannerPalette(
            isLight = false,
            bg = Color(0xFF071B13),
            headerBg = Color(0xFF0C2218),
            cardBg = Color(0xFF102B20),
            surfaceLow = Color(0xFF163526),
            elevated = Color(0xFF1F3E2F),
            border = Color(0xFF2D5240),
            textPrimary = Color(0xFFF1F0E7),
            textSecondary = Color(0xFFC2CDC0),
            sage = Color(0xFFA6D69A),
            gold = Color(0xFFD4B56B),
            teal = Color(0xFF78C2B8),
            aiAccent = Color(0xFF9FB4FF),
            aiBg = Color(0xFF16213B),
            aiBorder = Color(0xFF6B85E0),
            error = Color(0xFFE07A68),
            errorBg = Color(0xFF341C19),
            leafFill = Color(0x2836684C)
        )
    }

    private val botanicalDarkScheme = darkColorScheme(
        primary = Color(0xFFA6D69A),
        onPrimary = Color(0xFF071B13),
        secondary = Color(0xFFD4B56B),
        onSecondary = Color(0xFF071B13),
        tertiary = Color(0xFF809CFF),
        background = Color(0xFF071B13),
        onBackground = Color(0xFFF1F0E7),
        surface = Color(0xFF102B20),
        onSurface = Color(0xFFF1F0E7),
        surfaceVariant = Color(0xFF1A3B2C),
        onSurfaceVariant = Color(0xFFC2CDC0),
        outline = Color(0xFF2D5240),
        error = Color(0xFFE07A68)
    )

    private val botanicalLightScheme = lightColorScheme(
        primary = Color(0xFF244735),
        onPrimary = Color(0xFFFBF7EE),
        secondary = Color(0xFFB08A43),
        onSecondary = Color(0xFFFBF7EE),
        tertiary = Color(0xFF3F59C9),
        background = Color(0xFFF5EFE3),
        onBackground = Color(0xFF0F2B20),
        surface = Color(0xFFFBF7EE),
        onSurface = Color(0xFF0F2B20),
        surfaceVariant = Color(0xFFE7E1D1),
        onSurfaceVariant = Color(0xFF475C50),
        outline = Color(0xFFC9C3B2),
        error = Color(0xFFB84A39)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val db = StrictRecordsLocalDb.getInstance(this)
        EverydayTropicalTheme.ensureInitialized(this, db)
        val isLight = EverydayTropicalTheme.isLight(this)
        val scannerPal = paletteForMode(isLight)
        val baseDishId = intent.getStringExtra(EXTRA_DISH_ID)?.takeIf { it.isNotBlank() }
            ?: "dish_${System.currentTimeMillis()}"
        val mealSlot = intent.getStringExtra(EXTRA_MEAL_SLOT)?.takeIf { it.isNotBlank() }
            ?: "BREAKFAST"
        val date = intent.getStringExtra(EXTRA_DATE)?.takeIf { it.isNotBlank() }
            ?: db.nowDate()

        setContent {
            CompositionLocalProvider(LocalScannerPalette provides scannerPal) {
                MaterialTheme(colorScheme = if (isLight) botanicalLightScheme else botanicalDarkScheme) {
                    LiveFoodScannerScreen(
                        db = db,
                        baseDishId = baseDishId,
                        mealSlot = mealSlot,
                        date = date,
                        onExit = { saved ->
                            if (saved) setResult(RESULT_OK)
                            NavigationTransitions.finishWithTransition(this@DietLiveFoodScannerActivity)
                        }
                    )
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun LiveFoodScannerScreen(
        db: StrictRecordsLocalDb,
        baseDishId: String,
        mealSlot: String,
        date: String,
        onExit: (Boolean) -> Unit
    ) {
        val context = LocalContext.current
        val slotLabel = remember(mealSlot) {
            mealSlot.lowercase(Locale.US).replaceFirstChar { it.uppercase() }
        }

        var hasCameraPermission by remember {
            mutableStateOf(
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
            )
        }
        var permissionRequestedOnce by remember { mutableStateOf(false) }

        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            hasCameraPermission = granted
            permissionRequestedOnce = true
        }

        LaunchedEffect(Unit) {
            if (!hasCameraPermission && !permissionRequestedOnce) {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        var stage by remember { mutableStateOf(ScannerStage.CAPTURE) }
        var activeAngle by remember { mutableStateOf(CaptureAngle.TOP_VIEW) }
        val capturedFrames = remember { mutableStateMapOf<CaptureAngle, CapturedFrame>() }

        var isAnalyzing by remember { mutableStateOf(false) }
        var analysisProviderLabel by remember { mutableStateOf<String?>(null) }
        var analysisError by remember { mutableStateOf<LiveAnalysisResult.BackendError?>(null) }
        var identifiedItems by remember { mutableStateOf<List<IdentifiedFoodItem>>(emptyList()) }

        var isSaving by remember { mutableStateOf(false) }
        var saveError by remember { mutableStateOf<String?>(null) }
        var qualityWarning by remember { mutableStateOf<String?>(null) }
        var showCatalogueDialog by remember { mutableStateOf(false) }
        var lensFacing by remember { mutableStateOf(CameraSelector.LENS_FACING_BACK) }
        var flashEnabled by remember { mutableStateOf(false) }
        val pal = LocalScannerPalette.current
        val uiScope = rememberCoroutineScope()

        BackHandler {
            if (stage == ScannerStage.REVIEW_CONFIRM) {
                stage = ScannerStage.CAPTURE
            } else {
                onExit(false)
            }
        }

        val galleryPicker = rememberLauncherForActivityResult(
            ActivityResultContracts.PickVisualMedia()
        ) { uri ->
            if (uri != null) {
                val targetAngle = activeAngle
                uiScope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                ?: return@withContext null
                            val sha256 = sha256Hex(bytes)
                            val outFile = File(
                                context.filesDir,
                                "live_scan_${baseDishId}_${targetAngle.key.lowercase(Locale.US)}.jpg"
                            )
                            FileOutputStream(outFile).use { it.write(bytes) }
                            val qWarn = assessImageQuality(outFile)
                            val frame = CapturedFrame(
                                angle = targetAngle,
                                filePath = outFile.absolutePath,
                                sha256 = sha256,
                                capturedAtMs = System.currentTimeMillis(),
                                byteSize = outFile.length()
                            )
                            frame to qWarn
                        }
                    }.onSuccess { result ->
                        if (result != null) {
                            val (frame, qWarn) = result
                            if (qWarn != null) {
                                runCatching { File(frame.filePath).delete() }
                                qualityWarning = qWarn
                                activeAngle = targetAngle
                            } else {
                                qualityWarning = null
                                capturedFrames[targetAngle] = frame
                                val nextUncaptured = CaptureAngle.values().firstOrNull { !capturedFrames.containsKey(it) }
                                if (nextUncaptured != null) {
                                    activeAngle = nextUncaptured
                                }
                            }
                            analysisError = null
                        }
                    }.onFailure { err ->
                        Toast.makeText(context, "Could not load selected photo: ${err.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        fun runGeminiVisionAnalysis() {
            val orderedFrames = CaptureAngle.values().mapNotNull { capturedFrames[it] }
            if (orderedFrames.isEmpty() || isAnalyzing) return

            isAnalyzing = true
            analysisError = null

            LiveFoodGeminiClient.analyzeCapturedFrames(
                context = context,
                db = db,
                dishId = baseDishId,
                mealSlot = mealSlot,
                date = date,
                frames = orderedFrames,
                hints = ""
            ) { result ->
                runOnUiThread {
                    isAnalyzing = false
                    when (result) {
                        is LiveAnalysisResult.Success -> {
                            analysisProviderLabel = result.providerLabel
                            identifiedItems = result.items
                            analysisError = null
                            stage = ScannerStage.REVIEW_CONFIRM
                        }
                        is LiveAnalysisResult.BackendError -> {
                            analysisError = result
                        }
                    }
                }
            }
        }

        fun confirmAndSave() {
            if (identifiedItems.isEmpty() || isSaving) return
            isSaving = true
            saveError = null
            val orderedFrames = CaptureAngle.values().mapNotNull { capturedFrames[it] }
            LiveFoodGeminiClient.confirmAndSaveMeal(
                context = context,
                db = db,
                mealSlot = mealSlot,
                date = date,
                baseDishId = baseDishId,
                frames = orderedFrames,
                confirmedItems = identifiedItems
            ) { outcome ->
                runOnUiThread {
                    isSaving = false
                    when (outcome) {
                        is SaveMealOutcome.Saved -> {
                            saveError = null
                            Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()
                            onExit(true)
                        }
                        is SaveMealOutcome.Error -> {
                            saveError = outcome.message
                            Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

        Scaffold(
            containerColor = pal.bg,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(pal.headerBg)
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            if (stage == ScannerStage.REVIEW_CONFIRM) {
                                stage = ScannerStage.CAPTURE
                            } else {
                                onExit(false)
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(48.dp, 48.dp)
                            .testTag("live_scan_back_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Navigate back",
                            tint = pal.textPrimary
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (stage == ScannerStage.CAPTURE) {
                                "Live Food Scan ($slotLabel)"
                            } else {
                                "Review Meal & Nutrition"
                            },
                            color = pal.textPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (stage == ScannerStage.CAPTURE) {
                                "Gemini Vision · Top, Side & Top-Side views"
                            } else {
                                "Confirm dishes, portions & macros before saving"
                            },
                            color = pal.aiAccent,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = pal.aiBg,
                        border = BorderStroke(1.dp, pal.aiBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = pal.aiAccent,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Gemini",
                                color = pal.aiAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(pal.bg)
                    .padding(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                BotanicalLeafBackdrop(
                    leafColor = pal.leafFill,
                    modifier = Modifier.fillMaxSize()
                )
                if (stage == ScannerStage.CAPTURE) {
                    CaptureStageContent(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 640.dp),
                        hasCameraPermission = hasCameraPermission,
                        lensFacing = lensFacing,
                        flashEnabled = flashEnabled,
                        activeAngle = activeAngle,
                        capturedFrames = capturedFrames,
                        isAnalyzing = isAnalyzing,
                        analysisError = analysisError,
                        qualityWarning = qualityWarning,
                        onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        onToggleFlash = { flashEnabled = !flashEnabled },
                        onFlipCamera = {
                            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                                CameraSelector.LENS_FACING_FRONT
                            } else {
                                CameraSelector.LENS_FACING_BACK
                            }
                            flashEnabled = false
                        },
                        onSelectAngle = { activeAngle = it },
                        onRetakeAngle = { angle ->
                            capturedFrames.remove(angle)
                            activeAngle = angle
                            analysisError = null
                            qualityWarning = null
                        },
                        onFrameCaptured = { angle, file, sha256 ->
                            uiScope.launch {
                                val (qErr, byteLen) = withContext(Dispatchers.IO) {
                                    assessImageQuality(file) to file.length()
                                }
                                if (qErr != null) {
                                    runCatching { file.delete() }
                                    qualityWarning = qErr
                                    activeAngle = angle
                                } else {
                                    qualityWarning = null
                                    capturedFrames[angle] = CapturedFrame(
                                        angle = angle,
                                        filePath = file.absolutePath,
                                        sha256 = sha256,
                                        capturedAtMs = System.currentTimeMillis(),
                                        byteSize = byteLen
                                    )
                                    val nextUncaptured = CaptureAngle.values().firstOrNull { !capturedFrames.containsKey(it) }
                                    if (nextUncaptured != null) {
                                        activeAngle = nextUncaptured
                                    }
                                }
                                analysisError = null
                            }
                        },
                        onOpenGallery = {
                            galleryPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onAnalyzeClicked = { runGeminiVisionAnalysis() },
                        onOpenCatalogueFallback = { showCatalogueDialog = true },
                        baseDishId = baseDishId
                    )
                } else {
                    ReviewAndConfirmStageContent(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 640.dp),
                        slotLabel = slotLabel,
                        providerLabel = analysisProviderLabel,
                        capturedFrames = CaptureAngle.values().mapNotNull { capturedFrames[it] },
                        items = identifiedItems,
                        isSaving = isSaving,
                        saveError = saveError,
                        onUpdateItem = { updated ->
                            identifiedItems = identifiedItems.map { if (it.id == updated.id) updated else it }
                        },
                        onRemoveItem = { removeId ->
                            identifiedItems = identifiedItems.filterNot { it.id == removeId }
                        },
                        onAddFromCatalogue = { showCatalogueDialog = true },
                        onRetakePhotos = { stage = ScannerStage.CAPTURE },
                        onConfirmAndSave = { confirmAndSave() }
                    )
                }
            }
        }

        if (showCatalogueDialog) {
            FoodCataloguePickerDialog(
                onDismiss = { showCatalogueDialog = false },
                onSelectDish = { category, variety ->
                    val newItem = LiveFoodGeminiClient.catalogBaselineItem(
                        id = "cat_${System.currentTimeMillis()}_${identifiedItems.size}",
                        category = category,
                        variety = variety
                    )
                    identifiedItems = identifiedItems + newItem
                    showCatalogueDialog = false
                    stage = ScannerStage.REVIEW_CONFIRM
                }
            )
        }
    }

    @Composable
    private fun CaptureStageContent(
        modifier: Modifier,
        hasCameraPermission: Boolean,
        lensFacing: Int,
        flashEnabled: Boolean,
        activeAngle: CaptureAngle,
        capturedFrames: Map<CaptureAngle, CapturedFrame>,
        isAnalyzing: Boolean,
        analysisError: LiveAnalysisResult.BackendError?,
        qualityWarning: String?,
        onRequestPermission: () -> Unit,
        onToggleFlash: () -> Unit,
        onFlipCamera: () -> Unit,
        onSelectAngle: (CaptureAngle) -> Unit,
        onRetakeAngle: (CaptureAngle) -> Unit,
        onFrameCaptured: (CaptureAngle, File, String) -> Unit,
        onOpenGallery: () -> Unit,
        onAnalyzeClicked: () -> Unit,
        onOpenCatalogueFallback: () -> Unit,
        baseDishId: String
    ) {
        val context = LocalContext.current
        val pal = LocalScannerPalette.current
        var imageCaptureRef by remember { mutableStateOf<ImageCapture?>(null) }
        var cameraRef by remember { mutableStateOf<Camera?>(null) }
        var hasValidPreviewFrame by remember { mutableStateOf(false) }
        var isCapturingFrame by remember { mutableStateOf(false) }
        var frameRejectMessage by remember { mutableStateOf<String?>(null) }
        var cameraUnavailableError by remember { mutableStateOf<String?>(null) }
        var cameraRetryNonce by remember { mutableStateOf(0) }
        var autoCaptureEnabled by remember { mutableStateOf(true) }
        var autoCapturedNotice by remember { mutableStateOf<String?>(null) }
        var selectedBoxKey by remember { mutableStateOf<Int?>(null) }
        val labelOverrides = remember { mutableStateMapOf<Int, String>() }
        var editingBoxKey by remember { mutableStateOf<Int?>(null) }
        var editingLabelDraft by remember { mutableStateOf("") }
        var previewCapturedFile by remember { mutableStateOf<File?>(null) }
        var previewCapturedSha by remember { mutableStateOf("") }
        var previewCapturedAngle by remember { mutableStateOf<CaptureAngle?>(null) }
        var previewSnapshotBoxes by remember { mutableStateOf<List<LiveFoodObjectDetectorDefaults.FoodBoxOverlay>>(emptyList()) }
        var detectionResult by remember {
            mutableStateOf(LiveFoodObjectDetectorDefaults.FoodDetectionFrameResult.searching())
        }
        val mainExecutor = remember { ContextCompat.getMainExecutor(context) }

        val performCapture: (Boolean) -> Unit = { isAuto ->
            val capture = imageCaptureRef
            if (capture != null && hasValidPreviewFrame && !isCapturingFrame) {
                isCapturingFrame = true
                frameRejectMessage = null
                val targetAngle = activeAngle
                val snapshotBoxes = detectionResult.boxes
                val file = File(
                    context.filesDir,
                    "live_scan_${baseDishId}_${targetAngle.key.lowercase(Locale.US)}.jpg"
                )
                val opts = ImageCapture.OutputFileOptions.Builder(file).build()
                capture.takePicture(
                    opts,
                    mainExecutor,
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                            isCapturingFrame = false
                            val bytes = runCatching { file.readBytes() }.getOrNull()
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            if (file.exists() && file.length() >= 1024L) {
                                BitmapFactory.decodeFile(file.absolutePath, bounds)
                            }
                            if (bytes != null && bytes.size >= 1024 && bounds.outWidth >= 160 && bounds.outHeight >= 160) {
                                val sha = sha256Hex(bytes)
                                previewCapturedFile = file
                                previewCapturedSha = sha
                                previewCapturedAngle = targetAngle
                                previewSnapshotBoxes = snapshotBoxes
                                if (isAuto) {
                                    autoCapturedNotice = "Food detected and captured successfully. Review your image."
                                }
                            } else {
                                runCatching { file.delete() }
                                frameRejectMessage = "Food not detected in this frame"
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            isCapturingFrame = false
                            Toast.makeText(
                                context,
                                "Capture failed: ${exception.message}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            }
        }

        val foodDetector = remember {
            LiveFoodObjectDetector { result ->
                mainExecutor.execute {
                    detectionResult = result
                    if (result.shouldAutoCapture && autoCaptureEnabled && !isCapturingFrame && hasCameraPermission) {
                        performCapture(true)
                    }
                }
            }
        }
        val imageAnalysisUseCase = remember(foodDetector) { foodDetector.createImageAnalysis() }

        DisposableEffect(foodDetector) {
            onDispose { foodDetector.close() }
        }
        LaunchedEffect(autoCaptureEnabled) {
            foodDetector.autoCaptureEnabled = autoCaptureEnabled
        }
        LaunchedEffect(isCapturingFrame) {
            foodDetector.isCaptureInProgress = isCapturingFrame
        }
        LaunchedEffect(lensFacing) {
            foodDetector.isFrontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT
        }
        LaunchedEffect(activeAngle) {
            foodDetector.resetForAngle(activeAngle.key)
            detectionResult = LiveFoodObjectDetectorDefaults.FoodDetectionFrameResult.searching()
        }
        LaunchedEffect(autoCapturedNotice) {
            if (autoCapturedNotice != null) {
                kotlinx.coroutines.delay(3200L)
                autoCapturedNotice = null
            }
        }

        LaunchedEffect(flashEnabled, cameraRef) {
            runCatching { cameraRef?.cameraControl?.enableTorch(flashEnabled) }
        }

        Column(
            modifier = modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Live CameraX Preview OR Camera Unavailable OR Explicit Permission Request Card
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 4.6f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (pal.isLight) Color(0xFF1D3228) else Color(0xFF04100B))
                    .border(1.dp, pal.border, RoundedCornerShape(18.dp))
                    .onSizeChanged { size ->
                        foodDetector.viewWidth = size.width.toFloat()
                        foodDetector.viewHeight = size.height.toFloat()
                    }
            ) {
                if (hasCameraPermission && cameraUnavailableError == null) {
                    LiveCameraXPreview(
                        lensFacing = lensFacing,
                        retryNonce = cameraRetryNonce,
                        imageAnalysis = imageAnalysisUseCase,
                        onReady = { capture, cam ->
                            cameraUnavailableError = null
                            imageCaptureRef = capture
                            cameraRef = cam
                        },
                        onFirstValidFrame = {
                            hasValidPreviewFrame = true
                        },
                        onCameraUnavailable = { msg ->
                            hasValidPreviewFrame = false
                            imageCaptureRef = null
                            cameraRef = null
                            cameraUnavailableError = msg
                        }
                    )

                    // Live bounding-box overlay (separate from captured evidence image)
                    FoodBoundingBoxOverlay(
                        detectionResult = detectionResult,
                        selectedBoxKey = selectedBoxKey,
                        labelOverrides = labelOverrides,
                        onSelectBox = { key -> selectedBoxKey = if (selectedBoxKey == key) null else key },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Top controls inside viewfinder
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = Color(0xCC071B13),
                                border = BorderStroke(1.dp, Color(0xFF4ADE80))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF22C55E))
                                    )
                                    Text(
                                        text = "LIVE AI DETECTION",
                                        color = Color(0xFFF1F0E7),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = Color(0xB3071B13),
                                border = BorderStroke(1.dp, Color(0x33F1F0E7))
                            ) {
                                Text(
                                    text = "${capturedFrames.size}/3 views · ${detectionResult.latencyMs}ms · Conf ≥ 0.75",
                                    color = Color(0xFFD9F9E6),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(
                                onClick = onToggleFlash,
                                modifier = Modifier
                                    .defaultMinSize(48.dp, 48.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xCC071B13))
                            ) {
                                Icon(
                                    imageVector = if (flashEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                                    contentDescription = if (flashEnabled) "Turn flash off" else "Turn flash on",
                                    tint = if (flashEnabled) Color(0xFFD4B56B) else Color(0xFFF1F0E7)
                                )
                            }
                            IconButton(
                                onClick = onFlipCamera,
                                modifier = Modifier
                                    .defaultMinSize(48.dp, 48.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xCC071B13))
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FlipCameraAndroid,
                                    contentDescription = "Switch front or rear camera",
                                    tint = Color(0xFFF1F0E7)
                                )
                            }
                        }
                    }

                    // Restrained botanical alignment reticle
                    PlateAlignmentOverlay(
                        activeAngle = activeAngle,
                        isAnalyzing = isAnalyzing,
                        isCaptureStage = true,
                        modifier = Modifier.align(Alignment.Center)
                    )

                    // Auto Capture status & mode chip bar at bottom of viewfinder
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (autoCapturedNotice != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xE60B4F32),
                                border = BorderStroke(1.dp, Color(0xFF7CE2B2))
                            ) {
                                Text(
                                    text = autoCapturedNotice!!,
                                    color = Color(0xFFF1F0E7),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = Color(0xCC071B13),
                                border = BorderStroke(
                                    1.dp,
                                    when (detectionResult.frameState) {
                                        LiveFoodObjectDetectorDefaults.FoodTrackingState.READY_TO_CAPTURE,
                                        LiveFoodObjectDetectorDefaults.FoodTrackingState.AUTO_CAPTURED -> Color(0xFF4ADE80)
                                        LiveFoodObjectDetectorDefaults.FoodTrackingState.STABILIZING,
                                        LiveFoodObjectDetectorDefaults.FoodTrackingState.DETECTED -> Color(0xFF7CE2B2)
                                        LiveFoodObjectDetectorDefaults.FoodTrackingState.UNCERTAIN -> Color(0xFFD4B56B)
                                        else -> Color(0x4DF1F0E7)
                                    }
                                )
                            ) {
                                Text(
                                    text = detectionResult.summaryMessage,
                                    color = Color(0xFFF1F0E7),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = if (autoCaptureEnabled) Color(0xE6146C43) else Color(0xCC071B13),
                                border = BorderStroke(1.dp, if (autoCaptureEnabled) Color(0xFF7CE2B2) else Color(0x4DF1F0E7)),
                                modifier = Modifier.clickable { autoCaptureEnabled = !autoCaptureEnabled }
                            ) {
                                Text(
                                    text = if (autoCaptureEnabled) "Auto ON" else "Manual",
                                    color = Color(0xFFF1F0E7),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                } else if (hasCameraPermission && cameraUnavailableError != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = pal.gold,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Camera unavailable",
                            color = Color(0xFFF1F0E7),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = cameraUnavailableError ?: "Camera hardware is busy or unavailable.",
                            color = Color(0xFFC2CDC0),
                            fontSize = 12.5.sp
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = {
                                cameraUnavailableError = null
                                cameraRetryNonce++
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFD4B56B),
                                contentColor = Color(0xFF071B13)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Retry Camera", fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onOpenGallery,
                            border = BorderStroke(1.dp, Color(0xFF2D5240)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = Color(0xFFF1F0E7))
                            Spacer(Modifier.width(8.dp))
                            Text("Select Food Photo Instead", color = Color(0xFFF1F0E7))
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_live_food_scan),
                            contentDescription = null,
                            tint = Color(0xFF9FB4FF),
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Camera permission required",
                            color = Color(0xFFF1F0E7),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Grant camera access to stream the live food viewfinder and capture Top, Side, and Top-Side angles for Gemini analysis.",
                            color = Color(0xFFC2CDC0),
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = onRequestPermission,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFA6D69A),
                                contentColor = Color(0xFF071B13)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("grant_camera_permission_btn")
                        ) {
                            Icon(Icons.Default.CameraAlt, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Grant Camera Access", fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onOpenGallery,
                            border = BorderStroke(1.dp, Color(0xFF2D5240)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = Color(0xFFF1F0E7))
                            Spacer(Modifier.width(8.dp))
                            Text("Select Food Photo Instead", color = Color(0xFFF1F0E7))
                        }
                    }
                }
            }

            // Live Recognition Result Panel (items tapped highlight their bounding box)
            val panelColors = listOf(
                Color(0xFF22C55E),
                Color(0xFF3B82F6),
                Color(0xFFF97316),
                Color(0xFFA855F7),
                Color(0xFF14B8A6)
            )
            Card(
                colors = CardDefaults.cardColors(containerColor = pal.surfaceLow),
                border = BorderStroke(1.dp, pal.border),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recognition Result (${detectionResult.boxes.size})",
                            color = pal.textPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = detectionResult.frameState.displayLabel,
                            color = if (detectionResult.frameState == LiveFoodObjectDetectorDefaults.FoodTrackingState.READY_TO_CAPTURE ||
                                detectionResult.frameState == LiveFoodObjectDetectorDefaults.FoodTrackingState.AUTO_CAPTURED
                            ) Color(0xFF22C55E) else pal.gold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (detectionResult.boxes.isEmpty()) {
                        Text(
                            text = "No food items detected yet. Point the camera at your meal or use Manual capture.",
                            color = pal.textSecondary,
                            fontSize = 12.sp
                        )
                    } else {
                        detectionResult.boxes.forEachIndexed { idx, boxInfo ->
                            val key = boxInfo.trackingId ?: idx
                            val isSelected = selectedBoxKey == key
                            val itemColor = if (boxInfo.isValidFood) panelColors[idx % panelColors.size] else Color(0xFFD4B56B)
                            val displayName = labelOverrides[key] ?: if (boxInfo.isValidFood) boxInfo.label else "Unknown"
                            val actualConf = maxOf(boxInfo.detectionConfidence, boxInfo.foodCategoryConfidence)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) itemColor.copy(alpha = 0.16f) else Color.Transparent)
                                    .border(
                                        1.dp,
                                        if (isSelected) itemColor else pal.border.copy(alpha = 0.5f),
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { selectedBoxKey = if (isSelected) null else key }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(itemColor)
                                    )
                                    Column {
                                        Text(
                                            text = displayName,
                                            color = pal.textPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (boxInfo.isValidFood || labelOverrides.containsKey(key)) {
                                                "Confidence: ${String.format(Locale.US, "%.2f", actualConf)}"
                                            } else {
                                                "Uncertain — tap Edit to name"
                                            },
                                            color = pal.textSecondary,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        editingBoxKey = key
                                        editingLabelDraft = displayName
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Edit recognition label",
                                        tint = pal.gold,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Edit Recognition Label Dialog
            if (editingBoxKey != null) {
                val editKey = editingBoxKey!!
                AlertDialog(
                    onDismissRequest = { editingBoxKey = null },
                    title = { Text("Edit Recognition Label") },
                    text = {
                        OutlinedTextField(
                            value = editingLabelDraft,
                            onValueChange = { editingLabelDraft = it },
                            label = { Text("Food name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    },
                    confirmButton = {
                        Button(onClick = {
                            val clean = editingLabelDraft.trim()
                            if (clean.isNotEmpty()) {
                                labelOverrides[editKey] = clean
                            }
                            editingBoxKey = null
                        }) {
                            Text("Save")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { editingBoxKey = null }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            // Post-Capture Full Image Preview (original uncontaminated image + separate label overlay)
            val prevFile = previewCapturedFile
            val prevAngle = previewCapturedAngle
            if (prevFile != null && prevAngle != null) {
                val decodedPreview = remember(prevFile.absolutePath) {
                    runCatching { BitmapFactory.decodeFile(prevFile.absolutePath)?.asImageBitmap() }.getOrNull()
                }
                AlertDialog(
                    onDismissRequest = {},
                    title = {
                        Text(
                            text = "Preview · ${prevAngle.title}",
                            fontWeight = FontWeight.Bold
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(4f / 3f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.Black)
                            ) {
                                if (decodedPreview != null) {
                                    Image(
                                        bitmap = decodedPreview,
                                        contentDescription = "Captured food photo",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                            Text(
                                text = "Original photo preserved without boxes. Recognized items:",
                                fontSize = 11.5.sp,
                                color = pal.textSecondary
                            )
                            if (previewSnapshotBoxes.isEmpty()) {
                                Text(
                                    text = "No confident on-device labels (manual capture). Full analysis runs after continue.",
                                    fontSize = 12.sp
                                )
                            } else {
                                previewSnapshotBoxes.forEachIndexed { idx, b ->
                                    val key = b.trackingId ?: idx
                                    val lbl = labelOverrides[key] ?: if (b.isValidFood) b.label else "Unknown"
                                    val conf = maxOf(b.detectionConfidence, b.foodCategoryConfidence)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (b.isValidFood || labelOverrides.containsKey(key)) {
                                                "$lbl (${String.format(Locale.US, "%.2f", conf)})"
                                            } else {
                                                "Unknown"
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        TextButton(onClick = {
                                            editingBoxKey = key
                                            editingLabelDraft = lbl
                                        }) {
                                            Text("Edit")
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val hasValidFood = previewSnapshotBoxes.any { it.isValidFood } ||
                                    labelOverrides.isNotEmpty()
                                if (!hasValidFood) {
                                    runCatching { prevFile.delete() }
                                    frameRejectMessage = "Food not detected in this frame"
                                    previewCapturedFile = null
                                    previewCapturedAngle = null
                                    previewSnapshotBoxes = emptyList()
                                    foodDetector.resetForAngle(prevAngle.key)
                                    onSelectAngle(prevAngle)
                                } else {
                                    frameRejectMessage = null
                                    onFrameCaptured(prevAngle, prevFile, previewCapturedSha)
                                    previewCapturedFile = null
                                    previewCapturedAngle = null
                                    previewSnapshotBoxes = emptyList()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFD4B56B),
                                contentColor = Color(0xFF071B13)
                            )
                        ) {
                            Text("Use This & Continue", fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            runCatching { prevFile.delete() }
                            previewCapturedFile = null
                            previewCapturedAngle = null
                            previewSnapshotBoxes = emptyList()
                            foodDetector.resetForAngle(prevAngle.key)
                            onRetakeAngle(prevAngle)
                        }) {
                            Text("Retake")
                        }
                    }
                )
            }

            // 3 Guided Angles Strip
            Text(
                text = "Guided Angles (${capturedFrames.size}/3)",
                color = pal.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            val activeWarning = frameRejectMessage ?: qualityWarning
            if (activeWarning != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = pal.surfaceLow),
                    border = BorderStroke(1.dp, pal.gold),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.WarningAmber, contentDescription = null, tint = pal.gold)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = activeWarning,
                            color = pal.textPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CaptureAngle.values().forEach { angle ->
                    val frame = capturedFrames[angle]
                    val isSelected = activeAngle == angle
                    AnglePreviewTile(
                        modifier = Modifier.weight(1f),
                        angle = angle,
                        frame = frame,
                        isSelected = isSelected,
                        onSelect = { onSelectAngle(angle) },
                        onRetake = { onRetakeAngle(angle) }
                    )
                }
            }

            // Shutter & Upload Action Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onOpenGallery,
                    border = BorderStroke(1.dp, pal.border),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = pal.textPrimary)
                    Spacer(Modifier.width(6.dp))
                    Text("Photo", color = pal.textPrimary, maxLines = 1)
                }

                Button(
                    enabled = hasCameraPermission && imageCaptureRef != null && hasValidPreviewFrame && !isCapturingFrame,
                    onClick = { performCapture(false) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFD4B56B),
                        contentColor = Color(0xFF071B13)
                    ),
                    shape = RoundedCornerShape(99.dp),
                    modifier = Modifier
                        .weight(1.35f)
                        .defaultMinSize(minHeight = 52.dp)
                        .testTag("capture_angle_shutter_btn")
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when {
                            isCapturingFrame -> "Saving..."
                            !hasValidPreviewFrame -> "Waiting for camera..."
                            else -> "Capture ${activeAngle.shortLabel}"
                        },
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }

            // Analyse Button
            Button(
                enabled = capturedFrames.isNotEmpty() && !isAnalyzing,
                onClick = onAnalyzeClicked,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF5A78DB),
                    contentColor = Color.White,
                    disabledContainerColor = pal.surfaceLow,
                    disabledContentColor = pal.textSecondary
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 50.dp)
                    .testTag("analyse_gemini_vision_btn")
            ) {
                if (isAnalyzing) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("Gemini Vision analysing frames...", fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (capturedFrames.size < 3) {
                            "Analyse with Gemini (${capturedFrames.size}/3 views captured)"
                        } else {
                            "Analyse Meal with Gemini Vision"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (isAnalyzing) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = pal.cardBg),
                    border = BorderStroke(1.dp, pal.aiBorder),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Gemini Multimodal Vision Pipeline",
                            color = pal.aiAccent,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "Uploading ${capturedFrames.size} captured angle(s) -> Detecting food items & varieties -> Estimating serving portions & nutrition (Calories, Protein, Carbs, Fat, Fibre)...",
                            color = pal.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            if (analysisError != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = pal.errorBg),
                    border = BorderStroke(1.dp, pal.error),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("live_scan_backend_error_card")
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = pal.error
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = analysisError.title,
                                color = pal.error,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = analysisError.message,
                            color = pal.textPrimary,
                            fontSize = 12.5.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onAnalyzeClicked,
                                border = BorderStroke(1.dp, pal.gold),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, tint = pal.gold)
                                Spacer(Modifier.width(4.dp))
                                Text("Retry", color = pal.gold)
                            }
                            Button(
                                onClick = onOpenCatalogueFallback,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = pal.sage,
                                    contentColor = if (pal.isLight) Color(0xFFFBF7EE) else Color(0xFF071B13)
                                ),
                                modifier = Modifier
                                    .weight(1.2f)
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Add from Catalogue", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    @Composable
    private fun AnglePreviewTile(
        modifier: Modifier,
        angle: CaptureAngle,
        frame: CapturedFrame?,
        isSelected: Boolean,
        onSelect: () -> Unit,
        onRetake: () -> Unit
    ) {
        val pal = LocalScannerPalette.current
        val borderColor = when {
            isSelected -> pal.gold
            frame != null -> pal.sage
            else -> pal.border
        }
        val bgColor = if (isSelected) pal.elevated else pal.cardBg

        Surface(
            modifier = modifier
                .defaultMinSize(minHeight = 86.dp)
                .clickable(onClick = onSelect),
            shape = RoundedCornerShape(12.dp),
            color = bgColor,
            border = BorderStroke(1.5.dp, borderColor)
        ) {
            Column(
                modifier = Modifier.padding(8.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = angle.shortLabel,
                        color = pal.textPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    if (frame != null) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "${angle.shortLabel} captured",
                            tint = pal.sage,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                val bmp by produceState<ImageBitmap?>(initialValue = null, key1 = frame?.filePath) {
                    val path = frame?.filePath
                    value = if (path != null) {
                        withContext(Dispatchers.IO) {
                            ImageDecodeOptimizer.decodeDownsampledFileBlocking(File(path), 240, 240)?.asImageBitmap()
                        }
                    } else {
                        null
                    }
                }
                val loadedBmp = bmp
                if (loadedBmp != null) {
                    Image(
                        bitmap = loadedBmp,
                        contentDescription = angle.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                    Text(
                        text = "Retake",
                        color = pal.gold,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .clickable(onClick = onRetake)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(pal.surfaceLow)
                            .border(1.dp, pal.border, RoundedCornerShape(6.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isSelected) "Ready" else "Tap",
                            color = pal.textSecondary,
                            fontSize = 10.5.sp
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun PlateAlignmentOverlay(
        activeAngle: CaptureAngle,
        isAnalyzing: Boolean,
        isCaptureStage: Boolean = true,
        modifier: Modifier = Modifier
    ) {
        val lifecycleOwner = LocalLifecycleOwner.current
        var isResumed by remember(lifecycleOwner) {
            mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, _ ->
                isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        val sweepY: Float = if (isCaptureStage && isResumed) {
            val transition = rememberInfiniteTransition(label = "reticle_sweep")
            val animatedSweep by transition.animateFloat(
                initialValue = 0.15f,
                targetValue = 0.85f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "sweep_progress"
            )
            animatedSweep
        } else {
            0.5f
        }

        Box(
            modifier = modifier
                .fillMaxWidth(0.76f)
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(20.dp))
                .border(
                    width = 2.dp,
                    color = if (isAnalyzing) Color(0xFF809CFF) else Color(0xB3F1F0E7),
                    shape = RoundedCornerShape(20.dp)
                )
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val y = size.height * sweepY
                drawLine(
                    color = Color(0xBBD4B56B),
                    start = Offset(size.width * 0.08f, y),
                    end = Offset(size.width * 0.92f, y),
                    strokeWidth = 3f
                )
            }
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp),
                shape = RoundedCornerShape(99.dp),
                color = Color(0xB3071B13)
            ) {
                Text(
                    text = activeAngle.title,
                    color = Color(0xFFF1F0E7),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }

    @Composable
    private fun FoodBoundingBoxOverlay(
        detectionResult: LiveFoodObjectDetectorDefaults.FoodDetectionFrameResult,
        selectedBoxKey: Int? = null,
        labelOverrides: Map<Int, String> = emptyMap(),
        onSelectBox: (Int) -> Unit = {},
        modifier: Modifier = Modifier
    ) {
        if (detectionResult.boxes.isEmpty()) return
        val paletteColors = listOf(
            Color(0xFF22C55E), // Mint Green
            Color(0xFF3B82F6), // Blue
            Color(0xFFF97316), // Orange
            Color(0xFFA855F7), // Purple
            Color(0xFF14B8A6)  // Teal
        )
        Canvas(modifier = modifier) {
            val w = size.width
            val h = size.height
            detectionResult.boxes.forEachIndexed { idx, boxInfo ->
                val key = boxInfo.trackingId ?: idx
                val left = boxInfo.box.left * w
                val top = boxInfo.box.top * h
                val boxW = (boxInfo.box.right - boxInfo.box.left) * w
                val boxH = (boxInfo.box.bottom - boxInfo.box.top) * h
                if (boxW <= 4f || boxH <= 4f) return@forEachIndexed

                val isSelected = selectedBoxKey == key
                val baseColor = if (boxInfo.isValidFood) paletteColors[idx % paletteColors.size] else Color(0xFFD4B56B)
                val strokeColor = if (selectedBoxKey != null && !isSelected) baseColor.copy(alpha = 0.45f) else baseColor
                val strokeWidth = when {
                    isSelected -> 4.dp.toPx()
                    boxInfo.isStable -> 3.dp.toPx()
                    else -> 2.dp.toPx()
                }

                drawRoundRect(
                    color = strokeColor,
                    topLeft = Offset(left, top),
                    size = Size(boxW, boxH),
                    cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx()),
                    style = Stroke(width = strokeWidth)
                )
            }
        }
        Box(modifier = modifier) {
            detectionResult.boxes.forEachIndexed { idx, boxInfo ->
                val key = boxInfo.trackingId ?: idx
                val displayLabel = labelOverrides[key] ?: if (boxInfo.isValidFood) boxInfo.label else "Unknown"
                val actualConf = maxOf(boxInfo.detectionConfidence, boxInfo.foodCategoryConfidence)
                val labelText = if (boxInfo.isValidFood || labelOverrides.containsKey(key)) {
                    "$displayLabel ${String.format(Locale.US, "%.2f", actualConf)}"
                } else {
                    "Unknown"
                }
                val baseColor = if (boxInfo.isValidFood) paletteColors[idx % paletteColors.size] else Color(0xFF9A6B16)
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = baseColor.copy(alpha = 0.92f),
                    border = if (selectedBoxKey == key) BorderStroke(1.5.dp, Color.White) else null,
                    modifier = Modifier
                        .padding(
                            start = (boxInfo.box.left * 300f).coerceAtLeast(8f).dp,
                            top = (boxInfo.box.top * 320f).coerceAtLeast(56f).dp
                        )
                        .clickable { onSelectBox(key) }
                ) {
                    Text(
                        text = labelText,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }

    @Composable
    private fun LiveCameraXPreview(
        lensFacing: Int,
        retryNonce: Int = 0,
        imageAnalysis: ImageAnalysis? = null,
        onReady: (ImageCapture, Camera) -> Unit,
        onFirstValidFrame: () -> Unit = {},
        onCameraUnavailable: (String) -> Unit
    ) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        var streamStarted by remember(lensFacing, retryNonce) { mutableStateOf(false) }
        val previewView = remember {
            PreviewView(context).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            }
        }

        LaunchedEffect(lensFacing, retryNonce, streamStarted) {
            if (!streamStarted) {
                kotlinx.coroutines.delay(4500L)
                if (!streamStarted) {
                    onCameraUnavailable("Camera preview stalled (black frame). Tap Retry Camera to recover.")
                }
            }
        }

        DisposableEffect(lensFacing, lifecycleOwner, retryNonce, imageAnalysis) {
            val providerFuture = ProcessCameraProvider.getInstance(context)
            val executor = ContextCompat.getMainExecutor(context)
            var boundProvider: ProcessCameraProvider? = null
            val streamObserver = androidx.lifecycle.Observer<PreviewView.StreamState> { state ->
                if (state == PreviewView.StreamState.STREAMING && !streamStarted) {
                    streamStarted = true
                    onFirstValidFrame()
                }
            }
            previewView.previewStreamState.observe(lifecycleOwner, streamObserver)

            providerFuture.addListener({
                runCatching {
                    val provider = providerFuture.get()
                    boundProvider = provider
                    provider.unbindAll()

                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val imageCapture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()
                    val selector = CameraSelector.Builder()
                        .requireLensFacing(lensFacing)
                        .build()

                    val camera = if (imageAnalysis != null) {
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            selector,
                            preview,
                            imageCapture,
                            imageAnalysis
                        )
                    } else {
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            selector,
                            preview,
                            imageCapture
                        )
                    }
                    onReady(imageCapture, camera)
                }.onFailure { err ->
                    onCameraUnavailable(err.message ?: "Camera device could not be opened on this device.")
                }
            }, executor)

            onDispose {
                previewView.previewStreamState.removeObserver(streamObserver)
                runCatching { boundProvider?.unbindAll() }
            }
        }

        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )
    }

    @Composable
    private fun ReviewAndConfirmStageContent(
        modifier: Modifier,
        slotLabel: String,
        providerLabel: String?,
        capturedFrames: List<CapturedFrame>,
        items: List<IdentifiedFoodItem>,
        isSaving: Boolean,
        saveError: String?,
        onUpdateItem: (IdentifiedFoodItem) -> Unit,
        onRemoveItem: (String) -> Unit,
        onAddFromCatalogue: () -> Unit,
        onRetakePhotos: () -> Unit,
        onConfirmAndSave: () -> Unit
    ) {
        val pal = LocalScannerPalette.current
        val totals = remember(items) { LiveFoodGeminiClient.aggregateMacros(items) }
        val needsManualReviewNotice = remember(items) {
            items.any {
                it.confidenceLabel.equals("LOW", ignoreCase = true) ||
                    it.nutritionOrigin == NutritionOrigin.UNSPECIFIED
            }
        }

        Column(modifier = modifier) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { Spacer(Modifier.height(4.dp)) }

                // Nutrition Summary Card (Calories, Protein, Carbohydrates, Fat, Fibre + Macro Ring Chart)
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = pal.cardBg),
                        border = BorderStroke(1.dp, pal.border),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("live_scan_nutrition_summary_card")
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Estimated $slotLabel Nutrition",
                                    color = pal.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.5.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Surface(
                                    shape = RoundedCornerShape(99.dp),
                                    color = pal.aiBg,
                                    border = BorderStroke(1.dp, pal.aiBorder)
                                ) {
                                    Text(
                                        text = providerLabel ?: "Review & Confirm",
                                        color = pal.aiAccent,
                                        fontSize = 10.5.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MacroRingChart(
                                    protein = totals.totalProteinGrams,
                                    carbs = totals.totalCarbsGrams,
                                    fat = totals.totalFatGrams,
                                    fibre = totals.totalFibreGrams,
                                    pal = pal
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${totals.totalCalories} kcal",
                                        color = pal.gold,
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "RGB camera cannot measure exact food weight. Review items, varieties and macros below before saving.",
                                        color = pal.textSecondary,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            Spacer(Modifier.height(12.dp))

                            // Protein, Carbohydrates, Fat, Fibre grid
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                MacroMetricTile("Protein", "${totals.totalProteinGrams} g", pal.sage, Modifier.weight(1f))
                                MacroMetricTile("Carbs", "${totals.totalCarbsGrams} g", pal.gold, Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                MacroMetricTile("Fat", "${totals.totalFatGrams} g", pal.teal, Modifier.weight(1f))
                                MacroMetricTile("Fibre", "${totals.totalFibreGrams} g", pal.aiAccent, Modifier.weight(1f))
                            }

                            if (needsManualReviewNotice) {
                                Spacer(Modifier.height(10.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = pal.surfaceLow,
                                    border = BorderStroke(1.dp, pal.gold),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Low confidence or unverified item detected — confirm food variety and quantity before saving.",
                                        color = pal.textPrimary,
                                        fontSize = 11.5.sp,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Captured Angle Thumbnails Row
                if (capturedFrames.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            capturedFrames.forEach { frame ->
                                val bmp by produceState<ImageBitmap?>(initialValue = null, key1 = frame.filePath) {
                                    value = withContext(Dispatchers.IO) {
                                        ImageDecodeOptimizer.decodeDownsampledFileBlocking(File(frame.filePath), 240, 240)?.asImageBitmap()
                                    }
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    val loadedBmp = bmp
                                    if (loadedBmp != null) {
                                        Image(
                                            bitmap = loadedBmp,
                                            contentDescription = frame.angle.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(54.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .border(1.dp, Color(0xFF2D5240), RoundedCornerShape(10.dp))
                                        )
                                    }
                                    Text(
                                        text = frame.angle.shortLabel,
                                        color = Color(0xFFC2CDC0),
                                        fontSize = 10.5.sp,
                                        modifier = Modifier.padding(top = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Editable Food Items List
                items(items, key = { it.id }) { item ->
                    EditableIdentifiedFoodCard(
                        item = item,
                        onUpdate = onUpdateItem,
                        onRemove = { onRemoveItem(item.id) }
                    )
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRetakePhotos,
                            border = BorderStroke(1.dp, pal.border),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Retake Photos", color = pal.textPrimary)
                        }
                        OutlinedButton(
                            onClick = onAddFromCatalogue,
                            border = BorderStroke(1.dp, pal.sage),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = pal.sage)
                            Spacer(Modifier.width(4.dp))
                            Text("Add Dish", color = pal.sage)
                        }
                    }
                }

                if (saveError != null) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = pal.errorBg),
                            border = BorderStroke(1.dp, pal.error),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.WarningAmber, contentDescription = null, tint = pal.error)
                                Spacer(Modifier.width(8.dp))
                                Text(text = saveError, color = pal.error, fontSize = 12.5.sp)
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(12.dp)) }
            }

            // Explicit User Confirmation Bar (Required before saving)
            Surface(
                color = pal.headerBg,
                border = BorderStroke(1.dp, pal.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Button(
                    enabled = items.isNotEmpty() && !isSaving,
                    onClick = onConfirmAndSave,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = pal.gold,
                        contentColor = if (pal.isLight) Color(0xFFFBF7EE) else Color(0xFF071B13)
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .defaultMinSize(minHeight = 52.dp)
                        .testTag("confirm_save_meal_button")
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            color = if (pal.isLight) Color(0xFFFBF7EE) else Color(0xFF071B13),
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Saving Confirmed Meal...", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Default.CheckCircle, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Confirm & Save to $slotLabel", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }
    }

    @Composable
    private fun MacroMetricTile(
        label: String,
        valueText: String,
        accent: Color,
        modifier: Modifier = Modifier
    ) {
        val pal = LocalScannerPalette.current
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(10.dp),
            color = pal.surfaceLow,
            border = BorderStroke(1.dp, pal.border)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text(text = label, color = pal.textSecondary, fontSize = 11.5.sp)
                Text(
                    text = valueText,
                    color = accent,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    @Composable
    private fun EditableIdentifiedFoodCard(
        item: IdentifiedFoodItem,
        onUpdate: (IdentifiedFoodItem) -> Unit,
        onRemove: () -> Unit
    ) {
        val pal = LocalScannerPalette.current
        var editingMacros by remember { mutableStateOf(false) }
        var showVarietyDropdown by remember { mutableStateOf(false) }
        val category = remember(item.categoryId, item.variety) {
            FoodCatalog.getCategory(item.categoryId) ?: FoodCatalog.findVariety(item.variety)?.first
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = pal.cardBg),
            border = BorderStroke(1.dp, pal.border),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.variety,
                            color = pal.textPrimary,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = if (item.nutritionOrigin == NutritionOrigin.USER_EDITED) pal.elevated else pal.surfaceLow
                            ) {
                                Text(
                                    text = item.nutritionOrigin.badgeLabel,
                                    color = if (item.nutritionOrigin == NutritionOrigin.USER_EDITED) pal.gold else pal.sage,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                            if (!item.confidenceLabel.isNullOrBlank()) {
                                Text(
                                    text = "Confidence: ${item.confidenceLabel}",
                                    color = pal.textSecondary,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = { editingMacros = !editingMacros },
                        modifier = Modifier.defaultMinSize(48.dp, 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Edit nutrition values for ${item.variety}",
                            tint = pal.gold
                        )
                    }

                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.defaultMinSize(48.dp, 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Remove ${item.variety}",
                            tint = pal.error
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = item.variety,
                    onValueChange = { nextName ->
                        onUpdate(
                            item.copy(
                                name = nextName,
                                variety = nextName,
                                nutritionOrigin = NutritionOrigin.USER_EDITED
                            )
                        )
                    },
                    label = { Text("Food Name / Variety") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = pal.gold,
                        unfocusedBorderColor = pal.border,
                        focusedTextColor = pal.textPrimary,
                        unfocusedTextColor = pal.textPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                // Preserved Food Variety dropdown selector
                if (category != null && category.varieties.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Box {
                        OutlinedButton(
                            onClick = { showVarietyDropdown = true },
                            border = BorderStroke(1.dp, pal.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp)
                        ) {
                            Text(
                                text = "Select ${category.displayName} Variety (${item.variety})",
                                color = pal.textPrimary,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        DropdownMenu(
                            expanded = showVarietyDropdown,
                            onDismissRequest = { showVarietyDropdown = false },
                            modifier = Modifier.background(pal.cardBg)
                        ) {
                            category.varieties.forEach { v ->
                                DropdownMenuItem(
                                    text = { Text(v.name, color = pal.textPrimary) },
                                    onClick = {
                                        showVarietyDropdown = false
                                        val nextItem = LiveFoodGeminiClient.catalogBaselineItem(
                                            id = item.id,
                                            category = category,
                                            variety = v,
                                            quantity = item.quantity
                                        ).copy(nutritionOrigin = NutritionOrigin.USER_EDITED)
                                        onUpdate(nextItem)
                                    }
                                )
                            }
                        }
                    }
                }

                // Quick variety chips when food matches a FoodCatalog category
                if (category != null && category.varieties.size > 1) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        category.varieties.take(10).forEach { v ->
                            val selected = v.name.equals(item.variety, ignoreCase = true)
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = if (selected) pal.sage else pal.surfaceLow,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) pal.sage else pal.border
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 40.dp)
                                    .clickable {
                                        val nextItem = LiveFoodGeminiClient.catalogBaselineItem(
                                            id = item.id,
                                            category = category,
                                            variety = v,
                                            quantity = item.quantity
                                        ).copy(nutritionOrigin = NutritionOrigin.USER_EDITED)
                                        onUpdate(nextItem)
                                    }
                            ) {
                                Text(
                                    text = v.name,
                                    color = if (selected) {
                                        if (pal.isLight) Color(0xFFFBF7EE) else Color(0xFF071B13)
                                    } else pal.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }
                }

                // Quantity & Serving Unit controls
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = {
                                if (item.quantity > 1) {
                                    onUpdate(scaleItemQuantity(item, item.quantity - 1))
                                }
                            },
                            border = BorderStroke(1.dp, pal.border),
                            modifier = Modifier.defaultMinSize(48.dp, 48.dp)
                        ) {
                            Text("−", color = pal.textPrimary, fontSize = 18.sp)
                        }
                        Text(
                            text = "${item.quantity} ${item.unit}",
                            color = pal.textPrimary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                        OutlinedButton(
                            onClick = { onUpdate(scaleItemQuantity(item, item.quantity + 1)) },
                            border = BorderStroke(1.dp, pal.border),
                            modifier = Modifier.defaultMinSize(48.dp, 48.dp)
                        ) {
                            Text("+", color = pal.textPrimary, fontSize = 18.sp)
                        }
                    }

                    Text(
                        text = "${item.macros.caloriesKcal ?: 0} kcal",
                        color = pal.gold,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }

                if (editingMacros) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = pal.border)
                    Spacer(Modifier.height(10.dp))
                    MacroEditGrid(item = item, onUpdate = onUpdate)
                }
            }
        }
    }

    @Composable
    private fun MacroEditGrid(
        item: IdentifiedFoodItem,
        onUpdate: (IdentifiedFoodItem) -> Unit
    ) {
        val m = item.macros
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MacroNumberField(
                    label = "Calories (kcal)",
                    value = m.caloriesKcal?.toString().orEmpty(),
                    onValueChange = { txt ->
                        val parsed = txt.toIntOrNull()
                        onUpdate(
                            item.copy(
                                macros = m.copy(caloriesKcal = parsed),
                                nutritionOrigin = NutritionOrigin.USER_EDITED
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
                MacroNumberField(
                    label = "Protein (g)",
                    value = m.proteinGrams?.toString().orEmpty(),
                    onValueChange = { txt ->
                        onUpdate(
                            item.copy(
                                macros = m.copy(proteinGrams = txt.toDoubleOrNull()),
                                nutritionOrigin = NutritionOrigin.USER_EDITED
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MacroNumberField(
                    label = "Carbs (g)",
                    value = m.carbsGrams?.toString().orEmpty(),
                    onValueChange = { txt ->
                        onUpdate(
                            item.copy(
                                macros = m.copy(carbsGrams = txt.toDoubleOrNull()),
                                nutritionOrigin = NutritionOrigin.USER_EDITED
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
                MacroNumberField(
                    label = "Fat (g)",
                    value = m.fatGrams?.toString().orEmpty(),
                    onValueChange = { txt ->
                        onUpdate(
                            item.copy(
                                macros = m.copy(fatGrams = txt.toDoubleOrNull()),
                                nutritionOrigin = NutritionOrigin.USER_EDITED
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
                MacroNumberField(
                    label = "Fibre (g)",
                    value = m.fibreGrams?.toString().orEmpty(),
                    onValueChange = { txt ->
                        onUpdate(
                            item.copy(
                                macros = m.copy(fibreGrams = txt.toDoubleOrNull()),
                                nutritionOrigin = NutritionOrigin.USER_EDITED
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    @Composable
    private fun MacroNumberField(
        label: String,
        value: String,
        onValueChange: (String) -> Unit,
        modifier: Modifier = Modifier
    ) {
        val pal = LocalScannerPalette.current
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label, fontSize = 11.sp, maxLines = 1) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = pal.gold,
                unfocusedBorderColor = pal.border,
                focusedTextColor = pal.textPrimary,
                unfocusedTextColor = pal.textPrimary
            ),
            modifier = modifier
        )
    }

    @Composable
    private fun FoodCataloguePickerDialog(
        onDismiss: () -> Unit,
        onSelectDish: (FoodCatalog.FoodCategory, FoodCatalog.FoodVariety) -> Unit
    ) {
        val pal = LocalScannerPalette.current
        var query by remember { mutableStateOf("") }
        val matches = remember(query) { FoodCatalog.searchDishes(query) }

        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = pal.cardBg,
            titleContentColor = pal.textPrimary,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.RestaurantMenu, contentDescription = null, tint = pal.sage)
                    Spacer(Modifier.width(8.dp))
                    Text("Select Dish from Catalogue", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Search Dosa, Idli, Chapathi, Rice...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(
                            items = matches,
                            key = { (cat, variety) -> "${cat.id}:${variety.name}" }
                        ) { (category, variety) ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = pal.surfaceLow,
                                border = BorderStroke(1.dp, pal.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { onSelectDish(category, variety) }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = variety.name,
                                        color = pal.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = "${category.displayName} · ${variety.defaultPieceCount} ${variety.defaultUnit}",
                                        color = pal.textSecondary,
                                        fontSize = 11.5.sp
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text("Close", color = pal.gold)
                }
            }
        )
    }

    @Composable
    private fun MacroRingChart(
        protein: Double,
        carbs: Double,
        fat: Double,
        fibre: Double,
        pal: BotanicalScannerPalette
    ) {
        val total = protein + carbs + fat + fibre
        val slices = listOf(
            protein.toFloat() to pal.sage,
            carbs.toFloat() to pal.gold,
            fat.toFloat() to pal.teal,
            fibre.toFloat() to pal.aiAccent
        )
        Box(
            modifier = Modifier.size(96.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeW = 10.dp.toPx()
                drawArc(
                    color = pal.border,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = strokeW)
                )
                if (total > 0.0) {
                    var startDeg = -90f
                    slices.forEach { (grams, col) ->
                        if (grams > 0f) {
                            val sweep = (grams / total.toFloat()) * 360f
                            drawArc(
                                color = col,
                                startAngle = startDeg,
                                sweepAngle = sweep,
                                useCenter = false,
                                style = Stroke(width = strokeW, cap = StrokeCap.Butt)
                            )
                            startDeg += sweep
                        }
                    }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (total > 0.0) "${total.roundToInt()}g" else "—",
                    color = pal.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "macros",
                    color = pal.textSecondary,
                    fontSize = 9.5.sp
                )
            }
        }
    }

    @Composable
    private fun BotanicalLeafBackdrop(
        leafColor: Color,
        modifier: Modifier = Modifier
    ) {
        Canvas(modifier = modifier) {
            fun drawFrond(cx: Float, cy: Float, len: Float, angleDeg: Float) {
                rotate(degrees = angleDeg, pivot = Offset(cx, cy)) {
                    val p = Path().apply {
                        moveTo(cx, cy)
                        cubicTo(cx + len * 0.28f, cy - len * 0.24f, cx + len * 0.72f, cy - len * 0.18f, cx + len, cy)
                        cubicTo(cx + len * 0.72f, cy + len * 0.18f, cx + len * 0.28f, cy + len * 0.24f, cx, cy)
                        close()
                    }
                    drawPath(p, color = leafColor)
                }
            }
            drawFrond(size.width * 0.98f, size.height * 0.04f, size.width * 0.42f, 148f)
            drawFrond(size.width * 0.98f, size.height * 0.10f, size.width * 0.34f, 168f)
            drawFrond(size.width * 0.02f, size.height * 0.88f, size.width * 0.40f, -24f)
            drawFrond(size.width * 0.02f, size.height * 0.80f, size.width * 0.30f, -8f)
        }
    }

    private fun assessImageQuality(file: File): String? {
        if (!file.exists() || file.length() < 1024L) {
            return "Poor image quality: photo file is empty or too small. Retake clearly."
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth < 160 || bounds.outHeight < 160) {
            return "Poor image quality (${bounds.outWidth}x${bounds.outHeight}). Capture a clear, closer plate photo."
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = 8
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return "Poor image quality: unreadable JPEG. Retake."
        return try {
            var minLuma = 255
            var maxLuma = 0
            val stepX = (bmp.width / 8).coerceAtLeast(1)
            val stepY = (bmp.height / 8).coerceAtLeast(1)
            var y = 0
            while (y < bmp.height) {
                var x = 0
                while (x < bmp.width) {
                    val px = bmp.getPixel(x, y)
                    val luma = ((android.graphics.Color.red(px) * 30 +
                        android.graphics.Color.green(px) * 59 +
                        android.graphics.Color.blue(px) * 11) / 100)
                    if (luma < minLuma) minLuma = luma
                    if (luma > maxLuma) maxLuma = luma
                    x += stepX
                }
                y += stepY
            }
            when {
                maxLuma < 14 -> "Image appears pitch dark. Turn on flash or improve lighting before scanning."
                (maxLuma - minLuma) < 8 -> "Poor image quality (flat/obscured frame). Ensure food is visible in focus."
                else -> null
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun scaleItemQuantity(item: IdentifiedFoodItem, nextQty: Int): IdentifiedFoodItem {
        val ratio = nextQty.toDouble() / item.quantity.coerceAtLeast(1).toDouble()
        val m = item.macros
        return item.copy(
            quantity = nextQty,
            estimatedGrams = item.estimatedGrams?.let { (it * ratio).roundToInt() },
            macros = FoodMacros(
                caloriesKcal = m.caloriesKcal?.let { (it * ratio).roundToInt() },
                proteinGrams = m.proteinGrams?.let { ((it * ratio * 10.0).roundToInt()) / 10.0 },
                carbsGrams = m.carbsGrams?.let { ((it * ratio * 10.0).roundToInt()) / 10.0 },
                fatGrams = m.fatGrams?.let { ((it * ratio * 10.0).roundToInt()) / 10.0 },
                fibreGrams = m.fibreGrams?.let { ((it * ratio * 10.0).roundToInt()) / 10.0 }
            ),
            nutritionOrigin = if (item.nutritionOrigin == NutritionOrigin.UNSPECIFIED) {
                NutritionOrigin.UNSPECIFIED
            } else {
                NutritionOrigin.USER_EDITED
            }
        )
    }

    private fun decodeSampledThumbnailBitmap(path: String, targetPx: Int = 240): ImageBitmap? {
        return ImageDecodeOptimizer.decodeDownsampledFileBlocking(
            file = File(path),
            reqWidth = targetPx,
            reqHeight = targetPx
        )?.asImageBitmap()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
