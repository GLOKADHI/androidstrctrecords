@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import java.util.Locale

/**
 * EverydayIsUseful-inspired tropical visual design system for StrictRecords.
 *
 * Provides two complete, cohesive themes:
 * - [ThemeMode.LIGHT_SUMMER_DAY]: Bright tropical summer coast (warm ivory, pale sand, warm white,
 *   muted forest green, antique gold, deep forest text, muted olive secondary text).
 * - [ThemeMode.DARK_TROPICAL_MONSOON]: Cinematic tropical monsoon (deep navy & forest green,
 *   dark forest-green cards, warm ivory text, muted sage secondary text, antique gold accent).
 */
object EverydayTropicalTheme {

    enum class ThemeMode(val storageKey: String, val displayLabel: String) {
        LIGHT_SUMMER_DAY("LIGHT", "Summer Day"),
        DARK_TROPICAL_MONSOON("DARK", "Tropical Monsoon")
    }

    enum class TropicalScene {
        HOME_DASHBOARD,
        TASKS_SCHEDULE,
        DEVICES,
        STRICT_SESSION,
        ROUTINE_SETUP,
        MARKETPLACE,
        DIET_HEALTH,
        GYM_ACTIVITY,
        FAMILY_MODE,
        EVIDENCE_HISTORY,
        SETTINGS
    }

    data class TropicalPalette(
        val isLight: Boolean,
        val bg: String,
        val surfaceLow: String,
        val surface: String,
        val surfaceSolid: String,
        val surfaceAlt: String,
        val surfaceForest: String,
        val elevated: String,
        val floating: String,
        val modal: String,
        val border: String,
        val borderFocus: String,
        val accentGold: String,
        val accentGoldSoft: String,
        val green: String,
        val greenSoft: String,
        val teal: String,
        val tealSoft: String,
        val amber: String,
        val amberSoft: String,
        val error: String,
        val errorSoft: String,
        val textPrimary: String,
        val textSecondary: String,
        val textDim: String,
        val onAccent: String,
        val onForest: String,
        val navBg: String,
        val navBorder: String,
        val navActive: String,
        val navInactive: String,
        val headerBg: String,
        val headerBorder: String,
        val accentGoldText: String = accentGold,
        val borderInput: String = border
    )

    object Typography {
        const val PAGE_TITLE_SP = 25f
        const val SECTION_HEADING_SP = 20f
        const val CARD_TITLE_SP = 17.5f
        const val BODY_SP = 15.5f
        const val SECONDARY_SP = 14f
        const val METADATA_SP = 13f
        const val KEY_NUMBER_SP = 28f
        const val HERO_NUMBER_SP = 32f
    }

    object Spacing {
        const val SCREEN_MARGIN_DP = 14f
        const val CARD_PADDING_DP = 14f
        const val SECTION_GAP_DP = 14f
        const val INNER_GAP_DP = 8f
        const val MIN_TOUCH_TARGET_DP = 48f
        const val CORNER_CARD_DP = 14f
        const val CORNER_CONTROL_DP = 10f
        const val CORNER_PILL_DP = 99f
    }

    /**
     * Normalizes high-DPI narrow phone display density and oversized system fontScale so cards,
     * headers, and text fit comfortably on compact screens (e.g. 360dp @ 480dpi with 1.15x fontScale).
     */
    fun compactDisplayContext(newBase: Context): Context {
        val current = newBase.resources.configuration
        val screenW = current.screenWidthDp
        val dpi = current.densityDpi
        val fontScale = current.fontScale
        val compactNarrowPhone = (screenW in 1..400 && dpi >= 360)
        val needsFontTrim = (fontScale > 1.02f) || compactNarrowPhone
        if (!compactNarrowPhone && !needsFontTrim) return newBase
        val cfg = Configuration(current)
        if (compactNarrowPhone) {
            cfg.densityDpi = (dpi * 0.85f).toInt().coerceAtLeast(320)
        }
        cfg.fontScale = when {
            compactNarrowPhone -> (fontScale * 0.86f).coerceIn(0.84f, 1.08f)
            else -> (fontScale * 0.90f).coerceIn(0.85f, 1.12f)
        }
        return newBase.createConfigurationContext(cfg)
    }

    val LIGHT_PALETTE = TropicalPalette(
        isLight = true,
        bg = "#F5EFE3", // Warm Ivory (preserved for test compatibility; harmonized with #F5F0E4)
        surfaceLow = "#E7E1D1", // Pale Sand
        surface = "#F2F8F4EA", // Warm, sufficiently opaque light surface
        surfaceSolid = "#FCF9F2",
        surfaceAlt = "#F0ECE5D5",
        surfaceForest = "#244735", // Forest Green
        elevated = "#E7E1D1",
        floating = "#DFD8C5",
        modal = "#F8F4EA",
        border = "#CFC6B2",
        borderFocus = "#B08A43",
        accentGold = "#B08A43", // Antique Gold
        accentGoldSoft = "#F3EBD8",
        green = "#244735", // Forest Green
        greenSoft = "#DCE8D9", // Soft Sage
        teal = "#2A6D6A",
        tealSoft = "#DCEAE8",
        amber = "#7C5011",
        amberSoft = "#F4E8D2",
        error = "#9E3325",
        errorSoft = "#F6DFDA",
        textPrimary = "#343B32", // Dark botanical text
        textSecondary = "#4E594C",
        textDim = "#525C4F",
        onAccent = "#181C14",
        onForest = "#F5F0E4",
        navBg = "#F4F5F0E4",
        navBorder = "#CFC6B2",
        navActive = "#244735",
        navInactive = "#525C4F",
        headerBg = "#ECF5F0E4",
        headerBorder = "#CFC6B2",
        accentGoldText = "#7A5919",
        borderInput = "#7E7563"
    )

    val DARK_PALETTE = TropicalPalette(
        isLight = false,
        bg = "#071B13", // Deep Forest Green
        surfaceLow = "#102B20", // Dark Surface
        surface = "#EC102B20", // Near-opaque dark surface behind text
        surfaceSolid = "#102B20",
        surfaceAlt = "#F0163427",
        surfaceForest = "#244735", // Card Surface
        elevated = "#F21C3B2D",
        floating = "#244735",
        modal = "#0D241B",
        border = "#2D5240",
        borderFocus = "#D4B56B",
        accentGold = "#D4B56B", // Antique Gold
        accentGoldSoft = "#2B2818",
        green = "#A6D69A", // Muted Sage
        greenSoft = "#193829",
        teal = "#78C2B8",
        tealSoft = "#14312E",
        amber = "#E0B462",
        amberSoft = "#2E2615",
        error = "#E07A68",
        errorSoft = "#341C19",
        textPrimary = "#F1F0E7", // Warm Ivory Text
        textSecondary = "#C2CDC0",
        textDim = "#93A697",
        onAccent = "#0A1B13",
        onForest = "#F1F0E7",
        navBg = "#F2071B13",
        navBorder = "#244735",
        navActive = "#D4B56B",
        navInactive = "#93A697",
        headerBg = "#EA071B13",
        headerBorder = "#244735",
        accentGoldText = "#D4B56B",
        borderInput = "#558C72"
    )

    private const val PREFS_NAME = "strict_records_tropical_theme"
    private const val KEY_MODE = "theme_mode"

    @Volatile
    private var currentMode: ThemeMode = ThemeMode.DARK_TROPICAL_MONSOON

    @Volatile
    private var initialized = false

    private val listeners = mutableSetOf<(ThemeMode) -> Unit>()

    fun ensureInitialized(context: Context, db: StrictRecordsLocalDb? = null): ThemeMode {
        if (!initialized) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getString(KEY_MODE, null)
                ?: runCatching { db?.getConfigValue("appearance_mode", "DARK") }.getOrNull()
                ?: "DARK"
            currentMode = if (saved.equals("LIGHT", ignoreCase = true)) {
                ThemeMode.LIGHT_SUMMER_DAY
            } else {
                ThemeMode.DARK_TROPICAL_MONSOON
            }
            initialized = true
        }
        return currentMode
    }

    fun getMode(context: Context? = null): ThemeMode {
        if (!initialized && context != null) {
            ensureInitialized(context)
        }
        return currentMode
    }

    fun isLight(context: Context? = null): Boolean = getMode(context) == ThemeMode.LIGHT_SUMMER_DAY

    fun palette(context: Context? = null): TropicalPalette =
        if (isLight(context)) LIGHT_PALETTE else DARK_PALETTE

    fun setMode(context: Context, mode: ThemeMode, db: StrictRecordsLocalDb? = null) {
        currentMode = mode
        initialized = true
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.storageKey)
            .apply()

        if (db != null) {
            runCatching {
                db.setConfigValue("appearance_mode", mode.storageKey)
                val today = db.nowDate()
                db.setAppearanceMode(today, false, mode.storageKey)
                db.setAppearanceMode(today, true, mode.storageKey)
            }
        }
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { runCatching { it(mode) } }
    }

    fun toggleMode(context: Context, db: StrictRecordsLocalDb? = null): ThemeMode {
        val next = if (isLight(context)) ThemeMode.DARK_TROPICAL_MONSOON else ThemeMode.LIGHT_SUMMER_DAY
        setMode(context, next, db)
        return next
    }

    fun addListener(listener: (ThemeMode) -> Unit) {
        synchronized(listeners) { listeners.add(listener) }
    }

    fun removeListener(listener: (ThemeMode) -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    // ── Typography (Serif Display + Modern Sans + Numeric Mono) ──────────

    private var cachedSerifBold: Typeface? = null
    private var cachedSerifRegular: Typeface? = null
    private var cachedSansBold: Typeface? = null
    private var cachedSansRegular: Typeface? = null
    private var cachedMonoBold: Typeface? = null
    private var cachedMonoRegular: Typeface? = null

    private fun loadFont(context: Context, resId: Int, fallback: Typeface, style: Int): Typeface {
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.resources.getFont(resId) }.getOrDefault(fallback)
        } else {
            fallback
        }
        return Typeface.create(base, style)
    }

    fun serifBold(context: Context): Typeface =
        cachedSerifBold ?: loadFont(context, R.font.playfair_display, Typeface.SERIF, Typeface.BOLD).also {
            cachedSerifBold = it
        }

    fun serifRegular(context: Context): Typeface =
        cachedSerifRegular ?: loadFont(context, R.font.playfair_display, Typeface.SERIF, Typeface.NORMAL).also {
            cachedSerifRegular = it
        }

    fun sansBold(context: Context): Typeface =
        cachedSansBold ?: loadFont(context, R.font.manrope, Typeface.DEFAULT_BOLD, Typeface.BOLD).also {
            cachedSansBold = it
        }

    fun sansRegular(context: Context): Typeface =
        cachedSansRegular ?: loadFont(context, R.font.manrope, Typeface.DEFAULT, Typeface.NORMAL).also {
            cachedSansRegular = it
        }

    fun monoBold(context: Context): Typeface =
        cachedMonoBold ?: loadFont(context, R.font.jetbrains_mono, Typeface.MONOSPACE, Typeface.BOLD).also {
            cachedMonoBold = it
        }

    fun monoRegular(context: Context): Typeface =
        cachedMonoRegular ?: loadFont(context, R.font.jetbrains_mono, Typeface.MONOSPACE, Typeface.NORMAL).also {
            cachedMonoRegular = it
        }

    // ── Screen-Specific Artwork & Atmospheric Overlays ───────────────────

    data class SceneBackdropSpec(
        val drawableResId: Int,
        val cropBiasX: Float, // 0f = left, 0.5f = center, 1f = right
        val cropBiasY: Float, // 0f = top, 0.5f = center, 1f = bottom
        val zoom: Float,      // 1.0f = standard center-crop, >1.0f = closer framing
        val scrimColors: IntArray,
        val imageAlpha: Float
    )

    fun backdropFor(scene: TropicalScene, light: Boolean = isLight()): SceneBackdropSpec {
        return if (light) {
            when (scene) {
                TropicalScene.HOME_DASHBOARD -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_tropical_day_coast,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.35f,
                    zoom = 1.0f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1FFBF8F0"),
                        Color.parseColor("#38FAF5EA"),
                        Color.parseColor("#54F8F2E4"),
                        Color.parseColor("#6BF6EFE0")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.TASKS_SCHEDULE -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_tasks_day_bg_1796450482539,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.42f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1CFBF8F0"),
                        Color.parseColor("#36FAF5EA"),
                        Color.parseColor("#59F7F1E3")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.DEVICES -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_devices_day_bg_1796447269169,
                    cropBiasX = 0.50f,
                    cropBiasY = 0.48f,
                    zoom = 1.24f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1CFBF7EE"),
                        Color.parseColor("#38FAF4E8"),
                        Color.parseColor("#59F7F0E2")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.STRICT_SESSION -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_tropical_day_garden,
                    cropBiasX = 0.52f,
                    cropBiasY = 0.42f,
                    zoom = 1.04f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1FFBF7EE"),
                        Color.parseColor("#3AF9F4E7"),
                        Color.parseColor("#5CF6EFE0")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.ROUTINE_SETUP -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_tropical_day_garden,
                    cropBiasX = 0.45f,
                    cropBiasY = 0.45f,
                    zoom = 1.05f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#24FBF7EE"),
                        Color.parseColor("#40FAF4E7"),
                        Color.parseColor("#61F7F0E2")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.MARKETPLACE -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_rewards_day_bg_1796447272183,
                    cropBiasX = 0.50f,
                    cropBiasY = 0.44f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1CFBF6E9"),
                        Color.parseColor("#38F9F2E2"),
                        Color.parseColor("#59F6EEDC")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.DIET_HEALTH -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_health_day_bg_1796450484033,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.45f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1CFBF9F2"),
                        Color.parseColor("#36F9F6EC"),
                        Color.parseColor("#57F6F1E5")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.GYM_ACTIVITY -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_gym_bg_1796447272399,
                    cropBiasX = 0.50f,
                    cropBiasY = 0.42f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1CFBF7EE"),
                        Color.parseColor("#38F9F4E8"),
                        Color.parseColor("#59F6EFE1")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.FAMILY_MODE -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_family_day_bg_1796450486097,
                    cropBiasX = 0.50f,
                    cropBiasY = 0.45f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1CFBF7EE"),
                        Color.parseColor("#36FAF4E8"),
                        Color.parseColor("#57F7EFE2")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.EVIDENCE_HISTORY -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_history_day_bg_1796450487462,
                    cropBiasX = 0.50f,
                    cropBiasY = 0.45f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1CFBF8F0"),
                        Color.parseColor("#36FAF5EA"),
                        Color.parseColor("#57F7F0E3")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.SETTINGS -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_settings_day_bg_1796450484715,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.45f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1CFBF8F0"),
                        Color.parseColor("#38FAF4E8"),
                        Color.parseColor("#59F7F0E2")
                    ),
                    imageAlpha = 1.0f
                )
            }
        } else {
            when (scene) {
                TropicalScene.HOME_DASHBOARD -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_tropical_monsoon_coast,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.40f,
                    zoom = 1.0f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#26081414"),
                        Color.parseColor("#450A1715"),
                        Color.parseColor("#660A1614"),
                        Color.parseColor("#80081211")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.TASKS_SCHEDULE -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_tasks_bg_1796385489768,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.45f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#2607120E"),
                        Color.parseColor("#47081510"),
                        Color.parseColor("#6907130E"),
                        Color.parseColor("#8206100C")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.DEVICES -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_devices_bg_1796385493922,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.34f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#1F071314"),
                        Color.parseColor("#3D081516"),
                        Color.parseColor("#5E071313"),
                        Color.parseColor("#7A061010")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.STRICT_SESSION -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_tropical_monsoon_pavilion,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.42f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#24071312"),
                        Color.parseColor("#45081513"),
                        Color.parseColor("#66071311"),
                        Color.parseColor("#7F06100E")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.ROUTINE_SETUP -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_botanical_setup_bg,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.5f,
                    zoom = 1.0f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#33070D09"),
                        Color.parseColor("#52070D09"),
                        Color.parseColor("#66070D09"),
                        Color.parseColor("#4A070D09")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.MARKETPLACE -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_rewards_bg_1796385493644,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.42f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#240A140F"),
                        Color.parseColor("#470B1610"),
                        Color.parseColor("#6909130E"),
                        Color.parseColor("#8208110C")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.DIET_HEALTH -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_health_bg_1796385492784,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.48f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#29071510"),
                        Color.parseColor("#4A081711"),
                        Color.parseColor("#6B08150F"),
                        Color.parseColor("#8206110C")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.GYM_ACTIVITY -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_gym_bg_1796447272399,
                    cropBiasX = 0.50f,
                    cropBiasY = 0.45f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#330A1713"),
                        Color.parseColor("#570B1814"),
                        Color.parseColor("#7A091512")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.FAMILY_MODE -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_family_bg_1796447272577,
                    cropBiasX = 0.50f,
                    cropBiasY = 0.46f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#2E081416"),
                        Color.parseColor("#520A1616"),
                        Color.parseColor("#75091413")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.EVIDENCE_HISTORY -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_history_bg_1796447273307,
                    cropBiasX = 0.50f,
                    cropBiasY = 0.45f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#36081412"),
                        Color.parseColor("#59091613"),
                        Color.parseColor("#7D081311")
                    ),
                    imageAlpha = 1.0f
                )
                TropicalScene.SETTINGS -> SceneBackdropSpec(
                    drawableResId = R.drawable.img_settings_bg_1796385492792,
                    cropBiasX = 0.5f,
                    cropBiasY = 0.45f,
                    zoom = 1.02f,
                    scrimColors = intArrayOf(
                        Color.parseColor("#26071310"),
                        Color.parseColor("#4A081512"),
                        Color.parseColor("#6B07130F"),
                        Color.parseColor("#8206100D")
                    ),
                    imageAlpha = 1.0f
                )
            }
        }
    }

    // ── Legacy Surface & Color Remapper (Zero Dark-Bleed in Light Mode) ──

    /**
     * Maps legacy hardcoded dark-cyberpunk hex colors used inside existing MainActivity builders
     * into the active tropical palette so every card, badge, and pill matches both Summer Day
     * and Tropical Monsoon harmoniously without altering backend or business logic.
     */
    fun remapColorHex(rawHex: String): String {
        val p = palette()
        val norm = rawHex.trim().uppercase(Locale.US)
        return when (norm) {
            // Legacy pitch-black / navy card backgrounds
            "#0A0D10", "#07090D", "#060912", "#0A0F1E", "#060A0F", "#070A0E", "#0C1420",
            "#0B0F17", "#0D1117", "#0F172A", "#0F161D", "#101820", "#060A10", "#090D16",
            "#08131C", "#0D131C", "#0B132B", "#030907", "#07120D" -> p.bg
            "#101419", "#0B131E", "#0D1520", "#0E1724", "#0F1A26", "#101519", "#0A0B10",
            "#111726", "#131B23", "#090D11", "#0E1620", "#0E1A29", "#111827", "#0B1913" -> p.surfaceLow
            "#161C24", "#131926", "#142231", "#1A222D", "#1E2638", "#0E1D2C", "#101A26",
            "#161B22", "#161E26", "#18232D", "#18242C", "#15202D", "#0F2231", "#10221A",
            "#13221C" -> p.surface
            "#1F2633", "#262A30", "#142236", "#1E2F42", "#1A2B3C", "#18334A",
            "#1E293B", "#1B2933", "#1A252F", "#1A2C3D", "#21262D", "#1B2430", "#1C2C3C",
            "#1F2937", "#1F384C", "#1E1E24" -> p.elevated

            // Legacy tinted dark badges & panels
            "#09221C", "#07221B", "#0A2E1A", "#0F2E1E", "#0B2B22", "#0B2E1E", "#0F2820",
            "#1B4D3E", "#0E2C22", "#14382F", "#15312C", "#102821", "#064E3B", "#14532D",
            "#071E17", "#0B1B18", "#0D2322", "#122A26", "#142E28", "#15352F", "#0E2A1B" -> p.greenSoft
            "#0A1E2B", "#0B1C28", "#0C2338", "#0A1E24", "#0B263B", "#143448", "#143836",
            "#092022", "#082F49", "#172554", "#0F2D3D", "#0E2A38", "#083344" -> p.tealSoft
            "#2D2415", "#2E2516", "#431407", "#451A03", "#2D2614", "#2B2110" -> p.amberSoft
            "#2A1212", "#3D1B1B", "#2A1215", "#1E1012", "#251318", "#450A0A", "#301A1E",
            "#2C1216" -> p.errorSoft
            "#1E1E38", "#170B28", "#250F3E", "#1E1B4B", "#3B0764" -> p.accentGoldSoft

            // Legacy borders
            "#243042", "#244154", "#1E2F46", "#334155", "#29343F", "#293641", "#30363D", "#475569",
            "#1E3F3B", "#256455", "#27374A", "#2B435B", "#2E5877", "#64232A", "#294638" -> p.border

            // Legacy neon accents -> natural tropical green, lagoon teal, antique gold, muted terracotta
            "#00E599", "#10B981", "#45E8AE", "#70F59B", "#20D6A1", "#35D6AB", "#3FB950", "#22C55E",
            "#238636", "#55DDBA", "#43E2B6", "#7EE787", "#6EE7B7", "#34D399", "#39F56A" -> p.green
            "#00D2FF", "#50D7EF", "#38BDF8", "#3B82F6", "#93C5FD", "#58A6FF", "#1F6FEB", "#2563EB",
            "#1D4ED8", "#60A5FA", "#0284C7", "#388BFD" -> p.teal
            "#6366F1", "#818CF8", "#A855F7", "#8957E5" -> p.accentGold
            "#F59E0B", "#FBBF24", "#F4C46A", "#F4B860", "#F0883E", "#E4BC73", "#9E6A03", "#F1C40F",
            "#FFB547" -> p.amber
            "#EF4444", "#FF4444", "#FF5555", "#FF8C91", "#F85149", "#DA3633", "#FF5B65", "#FF6B6B",
            "#F87171", "#FF505A" -> p.error

            // Legacy text
            "#F8FAFC", "#FFFFFF", "#EDF5FB", "#F5F7F8", "#E2E8F0", "#CBD5E1", "#E6EDF3", "#F0F4F7",
            "#C9D1D9", "#F5FAF6" -> p.textPrimary
            "#94A3B8", "#9BA9AF", "#A8BBCB", "#98A6B5", "#9BAAB8", "#8B949E", "#AAB7C5", "#A7B5C6",
            "#A1B1C2", "#8E9DAE", "#A1B5A8" -> p.textSecondary
            "#64748B", "#6F8295", "#6E877A" -> p.textDim
            else -> rawHex
        }
    }

    /**
     * Public view-hierarchy theme repair hook for MainActivity and dialogs.
     * Ensures typography, Light/Dark contrast, EditText/Spinner/ProgressBar styling, and icon tints
     * stay readable across both Summer Day (Light) and Tropical Monsoon (Dark).
     */
    fun applyThemeToViewHierarchy(context: Context, root: ViewGroup) {
        applyThemeTypographyAndContrast(context, root)
    }

    /**
     * Styles AlertDialog surfaces and Positive/Negative/Neutral action buttons to match the
     * active tropical palette with WCAG AA contrast.
     */
    fun styleThemeDialog(context: Context, dialog: AlertDialog) {
        val p = palette(context)
        val density = context.resources.displayMetrics.density
        dialog.window?.apply {
            val bg = GradientDrawable().apply {
                setColor(Color.parseColor(p.modal))
                cornerRadius = 18f * density
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor(p.borderFocus))
            }
            setBackgroundDrawable(bg)
        }
        dialog.findViewById<ViewGroup>(android.R.id.content)?.let { content ->
            applyThemeTypographyAndContrast(context, content)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            setTextColor(Color.parseColor(p.green))
            typeface = sansBold(context)
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
            setTextColor(Color.parseColor(p.textSecondary))
            typeface = sansBold(context)
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
            setTextColor(Color.parseColor(p.accentGoldText))
            typeface = sansBold(context)
        }
    }

    /**
     * Post-render typography and readability pass:
     * - Applies Manrope for body/controls, JetBrains Mono for numeric telemetry,
     *   and Playfair Display for editorial major headings tagged `"editorial_serif"`.
     * - In Light Mode ("Summer Day"), automatically ensures legacy `Color.WHITE` or near-white
     *   text sitting on light surfaces switches to deep forest green for AAA readability,
     *   dark text sitting inside solid dark fills switches to `onForest`, and inputs/spinners/
     *   progress indicators maintain crisp borders and contrast.
     */
    fun applyThemeTypographyAndContrast(context: Context, root: ViewGroup) {
        val p = palette(context)
        val primaryTextInt = Color.parseColor(p.textPrimary)
        val secondaryTextInt = Color.parseColor(p.textSecondary)
        val dimTextInt = Color.parseColor(p.textDim)
        val onForestInt = Color.parseColor(p.onForest)
        val goldInt = Color.parseColor(p.accentGold)
        val goldTextInt = Color.parseColor(p.accentGoldText)
        val inputFillInt = Color.parseColor(p.surfaceAlt)
        val inputBorderInt = Color.parseColor(p.borderInput)
        val density = context.resources.displayMetrics.density
        val scaledDensity = context.resources.displayMetrics.scaledDensity
        val isLight = p.isLight
        val serifBoldTf = serifBold(context)
        val serifRegTf = serifRegular(context)
        val monoBoldTf = monoBold(context)
        val monoRegTf = monoRegular(context)
        val sansBoldTf = sansBold(context)
        val sansRegTf = sansRegular(context)
        val lowContrastMutedInts = setOf(
            Color.parseColor("#94A3B8"),
            Color.parseColor("#CBD5E1"),
            Color.parseColor("#A8BBCB"),
            Color.parseColor("#9BA9AF"),
            Color.parseColor("#8B949E"),
            Color.parseColor("#64748B"),
            Color.parseColor("#697366"),
            Color.parseColor("#6E877A"),
            Color.parseColor("#A1B5A8")
        )

        fun walk(view: View, insideDarkFill: Boolean) {
            var currentDarkFill = insideDarkFill
            val bg = view.background
            if (bg is ColorDrawable) {
                if (Color.alpha(bg.color) > 150) {
                    currentDarkFill = isDarkColor(bg.color)
                }
            } else if (bg is GradientDrawable) {
                val fill = bg.color?.defaultColor
                if (fill != null && Color.alpha(fill) > 150) {
                    currentDarkFill = isDarkColor(fill)
                }
            }

            if (view is EditText) {
                if (view.tag != "tropical_preserve_color") {
                    if (bg !is GradientDrawable || (bg.color == null)) {
                        view.background = GradientDrawable().apply {
                            cornerRadius = 10f * density
                            setColor(inputFillInt)
                            setStroke((1.25f * density).toInt().coerceAtLeast(1), inputBorderInt)
                        }
                        currentDarkFill = !isLight
                    }
                    view.setTextColor(if (currentDarkFill) onForestInt else primaryTextInt)
                    view.setHintTextColor(if (currentDarkFill) Color.parseColor("#C2CDC0") else dimTextInt)
                }
            } else if (view is Spinner) {
                if (view.tag != "tropical_preserve_color" && isLight) {
                    if (bg !is GradientDrawable) {
                        view.background = GradientDrawable().apply {
                            cornerRadius = 10f * density
                            setColor(inputFillInt)
                            setStroke((1.25f * density).toInt().coerceAtLeast(1), inputBorderInt)
                        }
                    }
                    for (i in 0 until view.childCount) {
                        walk(view.getChildAt(i), insideDarkFill = false)
                    }
                }
                return
            } else if (view is ProgressBar) {
                val greenInt = Color.parseColor(p.green)
                if (view.isIndeterminate) {
                    view.indeterminateTintList = ColorStateList.valueOf(greenInt)
                }
                return
            } else if (view is ImageView) {
                if (isLight && view.tag != "tropical_preserve_color") {
                    val tint = view.imageTintList?.defaultColor
                    if (tint != null && !currentDarkFill && isVeryLightColor(tint)) {
                        view.imageTintList = ColorStateList.valueOf(primaryTextInt)
                    }
                }
                return
            }

            if (view is TextView) {
                val orig = view.typeface
                val isBold = orig?.isBold == true
                val tag = view.tag
                val isMono = tag == "telemetry_type"
                val isSerif = tag == "editorial_serif"
                val spSize = view.textSize / scaledDensity

                val targetTf = when {
                    isSerif -> if (isBold) serifBoldTf else serifRegTf
                    isMono -> if (isBold) monoBoldTf else monoRegTf
                    spSize >= 18.5f && isBold -> serifBoldTf
                    isBold -> sansBoldTf
                    else -> sansRegTf
                }
                if (view.typeface !== targetTf) {
                    view.typeface = targetTf
                }
                if (view.includeFontPadding) {
                    view.includeFontPadding = false
                }

                if (isLight && tag != "tropical_preserve_color") {
                    val c = view.currentTextColor
                    if (currentDarkFill) {
                        if (isDarkColor(c)) {
                            view.setTextColor(onForestInt)
                        }
                    } else {
                        if (isVeryLightColor(c)) {
                            view.setTextColor(primaryTextInt)
                        } else if (c == goldInt) {
                            view.setTextColor(goldTextInt)
                        } else if (c in lowContrastMutedInts) {
                            view.setTextColor(secondaryTextInt)
                        }
                    }
                }
            } else if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i), currentDarkFill)
                }
            }
        }

        walk(root, insideDarkFill = !isLight)
    }

    /** Computes WCAG 2.1 relative luminance in [0.0, 1.0] for an sRGB color int. */
    fun relativeLuminance(color: Int): Double {
        fun lin(channel: Int): Double {
            val s = channel / 255.0
            return if (s <= 0.04045) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * lin(Color.red(color)) +
            0.7152 * lin(Color.green(color)) +
            0.0722 * lin(Color.blue(color))
    }

    /** Computes WCAG 2.1 contrast ratio in [1.0, 21.0] between foreground and background colors. */
    fun contrastRatio(fgColor: Int, bgColor: Int): Double {
        val l1 = relativeLuminance(fgColor)
        val l2 = relativeLuminance(bgColor)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun isDarkColor(color: Int): Boolean = relativeLuminance(color) < 0.25

    private fun isVeryLightColor(color: Int): Boolean = relativeLuminance(color) > 0.62
}
