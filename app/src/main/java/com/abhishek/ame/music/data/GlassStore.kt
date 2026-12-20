package com.abhishek.ame.music.data

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import com.abhishek.ame.music.R
import com.abhishek.ame.music.ui.glass.DeviceGlassTier
import com.abhishek.ame.music.ui.glass.GlassEffectConfig
import com.abhishek.ame.music.ui.glass.GlassStyle
import com.abhishek.ame.music.ui.glass.detectDeviceGlassTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the glass costs, as three answers rather than eight sliders.
 *
 * Every glass surface in this app records the screen behind it and runs a chain
 * of shaders over the recording — a saturation pass, a blur, and a lens that
 * bends the edges. That is the look, and it is also the single most expensive
 * thing the interface does: on the bottom bar alone it happens on every frame
 * the bar is moving. Whether it is worth it depends on the phone, and the phone
 * is the one thing this project cannot test on.
 *
 * So the profile is the setting most people should ever touch, and the numbers
 * below it are for whoever wants them. The order is deliberate: the cheapest
 * option first, because someone opening this page is usually here because
 * something felt slow.
 */
enum class GlassProfile(
    val key: String,
    @StringRes val label: Int,
    @StringRes val note: Int,
) {
    /**
     * No capture at all: a tinted film over the content, and nothing sampled.
     *
     * Not a degraded blur — a different material, and the one this app already
     * falls back to on phones that cannot run the shaders. Costs about as much
     * as drawing a rectangle, because that is what it is.
     */
    /**
     * Clean tinted glass with nothing sampled from behind it.
     * Costs about as much as drawing a rectangle.
     */
    Translucent("translucent", R.string.glass_performance, R.string.glass_performance_note),

    /** Solid frosted blur without refractive lens bending or chromatic distortion. */
    Frost("frost", R.string.glass_frost, R.string.glass_frost_note),

    /** Full Liquid Glass: refractive lens, vibrancy, blurred backdrop, and specular rim. */
    Full("full", R.string.glass_full, R.string.glass_full_note);

    /** The material this profile means, before any of the sliders. */
    fun config(): GlassEffectConfig = when (this) {
        Translucent -> GlassEffectConfig(
            style = GlassStyle.TRANSPARENT,
            highlightOpacity = 0.26f,
            surfaceOpacity = 0.86f,
            freezeOnScroll = true,
            richFrostColors = true,
        )

        Frost -> GlassEffectConfig(
            style = GlassStyle.BLUR,
            vibrancy = 1.50f,
            blurRadius = 22f,
            lensHeight = 0f,
            lensAmount = 0f,
            highlightOpacity = 0.24f,
            surfaceOpacity = 0.58f,
            freezeOnScroll = true,
            richFrostColors = true,
        )

        Full -> GlassEffectConfig()
    }

    companion object {
        fun fromKey(key: String?): GlassProfile? = when (key) {
            "translucent", "performance" -> Translucent
            "frost" -> Frost
            "full", "balanced", "quality" -> Full
            else -> null
        }
    }
}

/**
 * The glass, as the listener has it.
 *
 * A profile, plus whatever they have moved since choosing it. Overrides are
 * stored separately from the profile rather than flattened into it, so picking a
 * profile again is a way back: it clears them.
 */
class GlassStore(private val context: Context) {

    init {
        migratePrefs(context, LEGACY_FILE_NAME, FILE_NAME)
    }

    private val prefs = context.applicationContext
        .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    val deviceTier: DeviceGlassTier = detectDeviceGlassTier(context)

    private val _profile = MutableStateFlow(
        GlassProfile.fromKey(prefs.getString(KEY_PROFILE, null))
            ?: defaultProfile(context),
    )
    val profile: StateFlow<GlassProfile> = _profile.asStateFlow()

    private val _config = MutableStateFlow(read())
    val config: StateFlow<GlassEffectConfig> = _config.asStateFlow()

    fun setProfile(profile: GlassProfile) {
        if (profile == _profile.value) return
        _profile.value = profile
        // The profile is the answer, so choosing one drops the tuning that was
        // sitting on top of the last: a screen where the profile says "fastest"
        // and the sliders say otherwise is a screen that is lying.
        prefs.edit()
            .clear()
            .putString(KEY_PROFILE, profile.key)
            .apply()
        _config.value = read()
        _barFolds.value = prefs.getBoolean(KEY_BAR_FOLDS, true)
    }

    fun setGlobalEnabled(enabled: Boolean) = putBoolean(KEY_GLOBAL_ENABLED, enabled)

    fun setVibrancy(value: Float) = putFloat(KEY_VIBRANCY, value)

    fun setBlur(value: Float) = putFloat(KEY_BLUR, value)

    fun setLensHeight(value: Float) = putFloat(KEY_LENS_HEIGHT, value)

    fun setLensAmount(value: Float) = putFloat(KEY_LENS_AMOUNT, value)

    fun setSurfaceOpacity(value: Float) = putFloat(KEY_FILM, value)

    fun setHighlightOpacity(value: Float) = putFloat(KEY_RIM, value)

    fun setChromaticAberration(value: Boolean) = putBoolean(KEY_DISPERSION, value)

    fun setDepthEffect(value: Boolean) = putBoolean(KEY_DEPTH, value)

    fun setPlayerEnabled(value: Boolean) = putBoolean(KEY_PLAYER, value)

    fun setMiniPlayerEnabled(value: Boolean) = putBoolean(KEY_MINI_PLAYER, value)

    fun setNavBarEnabled(value: Boolean) = putBoolean(KEY_NAV_BAR, value)

    fun setStyle(style: GlassStyle) {
        prefs.edit().putString(KEY_STYLE, style.name).apply()
        _config.value = read()
    }

    fun setBackdropScaleOverride(scale: Float?) {
        val edit = prefs.edit()
        if (scale == null) {
            edit.remove(KEY_BACKDROP_SCALE)
        } else {
            edit.putFloat(KEY_BACKDROP_SCALE, scale.coerceIn(0.20f, 1f))
        }
        edit.apply()
        _config.value = read()
    }

    fun setFreezeOnScroll(value: Boolean) = putBoolean(KEY_FREEZE_ON_SCROLL, value)

    fun setRichFrostColors(value: Boolean) = putBoolean(KEY_RICH_FROST, value)

    /** How strongly the selected tab is washed; see [read]. */
    fun setPuckOpacity(value: Float) = putFloat(KEY_PUCK, value)

    /** A hue of the listener's choosing for the glass; null puts it back to none. */
    fun setTintHue(hue: Float?) {
        val edit = prefs.edit().remove(KEY_TINT_SYSTEM)
        if (hue == null) edit.remove(KEY_TINT_HUE) else edit.putFloat(KEY_TINT_HUE, hue)
        edit.apply()
        _config.value = read()
    }

    /**
     * The phone's own accent, as the glass's colour.
     *
     * Kept as "whatever the system says" rather than as the hue it says today,
     * so a wallpaper that changes the accent changes the glass with it — at the
     * next start, which is when this is read.
     */
    fun setTintFromSystem() {
        prefs.edit().putBoolean(KEY_TINT_SYSTEM, true).remove(KEY_TINT_HUE).apply()
        _config.value = read()
    }

    /** Whether the glass is following the phone's accent; see [setTintFromSystem]. */
    val tintFromSystem: Boolean get() = prefs.getBoolean(KEY_TINT_SYSTEM, false)

    /** The accent's hue, or null where the phone has no accent to give. */
    private fun systemHue(): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            val argb = context.applicationContext.getColor(android.R.color.system_accent1_400)
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(argb, hsv)
            hsv[0]
        }.getOrNull()
    }

    fun setTintStrength(value: Float) = putFloat(KEY_TINT_STRENGTH, value)


    /**
     * Whether the bottom bar folds away as you scroll.
     *
     * Kept here rather than with the other UI preferences because it is the same
     * decision as the rest of this file: the fold is the app's most expensive
     * animation — a shared element travelling, a gooey layer, and glass whose
     * bounds change on every frame of it — and switching it off is the largest
     * single thing a phone that struggles can be given back.
     */
    fun setBarFolds(value: Boolean) = putBoolean(KEY_BAR_FOLDS, value)

    private val _barFolds = MutableStateFlow(prefs.getBoolean(KEY_BAR_FOLDS, true))
    val barFolds: StateFlow<Boolean> = _barFolds.asStateFlow()

    /** Back to the profile as it comes, with nothing moved. */
    fun reset() {
        prefs.edit()
            .clear()
            .putString(KEY_PROFILE, _profile.value.key)
            .apply()
        _config.value = read()
        _barFolds.value = prefs.getBoolean(KEY_BAR_FOLDS, true)
    }

    /** True while any of the numbers differ from the chosen profile's own. */
    val customised: Boolean
        get() = prefs.all.keys.any { it != KEY_PROFILE }

    /** Snapshot of all Liquid Glass profile & tuning preferences for backup export. */
    fun exportPrefs(): Map<String, Any?> = buildMap {
        put(KEY_PROFILE, _profile.value.key)
        putAll(prefs.all)
    }

    /** Restores Liquid Glass preferences from backup and refreshes active state flows. */
    fun importPrefs(values: Map<String, Any?>) {
        prefs.edit().apply {
            clear()
            writeAllPrefs(this, values)
        }.apply()
        _profile.value = GlassProfile.fromKey(prefs.getString(KEY_PROFILE, null))
            ?: defaultProfile(context)
        _config.value = read()
        _barFolds.value = prefs.getBoolean(KEY_BAR_FOLDS, true)
    }

    private fun putFloat(key: String, value: Float) {
        prefs.edit().putFloat(key, value).apply()
        _config.value = read()
    }

    private fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
        _config.value = read()
        _barFolds.value = prefs.getBoolean(KEY_BAR_FOLDS, true)
    }

    /**
     * The profile's material with the stored overrides laid over it.
     *
     * Read in full on every change rather than patched, because the profile can
     * change underneath and a patched copy would carry the old one's numbers.
     */
    private fun read(): GlassEffectConfig {
        val base = _profile.value.config()
        val storedStyle = prefs.getString(KEY_STYLE, null)?.let { saved ->
            GlassStyle.entries.firstOrNull { it.name == saved }
        }
        val scaleOverride = if (prefs.contains(KEY_BACKDROP_SCALE)) {
            prefs.getFloat(KEY_BACKDROP_SCALE, 0.5f).coerceIn(0.20f, 1f)
        } else {
            base.backdropScaleOverride
        }
        val defaultFreezeOnScroll = base.freezeOnScroll || deviceTier != DeviceGlassTier.HIGH
        return base.copy(
            globalEnabled = prefs.getBoolean(KEY_GLOBAL_ENABLED, base.globalEnabled),
            vibrancy = prefs.getFloat(KEY_VIBRANCY, base.vibrancy),
            blurRadius = prefs.getFloat(KEY_BLUR, base.blurRadius),
            lensHeight = prefs.getFloat(KEY_LENS_HEIGHT, base.lensHeight),
            lensAmount = prefs.getFloat(KEY_LENS_AMOUNT, base.lensAmount),
            surfaceOpacity = prefs.getFloat(KEY_FILM, base.surfaceOpacity),
            highlightOpacity = prefs.getFloat(KEY_RIM, base.highlightOpacity),
            chromaticAberration = prefs.getBoolean(KEY_DISPERSION, base.chromaticAberration),
            depthEffect = prefs.getBoolean(KEY_DEPTH, base.depthEffect),
            style = storedStyle ?: base.style,
            backdropScaleOverride = scaleOverride,
            freezeOnScroll = prefs.getBoolean(KEY_FREEZE_ON_SCROLL, defaultFreezeOnScroll),
            richFrostColors = prefs.getBoolean(KEY_RICH_FROST, base.richFrostColors),
            playerEnabled = prefs.getBoolean(KEY_PLAYER, base.playerEnabled),
            miniPlayerEnabled = prefs.getBoolean(KEY_MINI_PLAYER, base.miniPlayerEnabled),
            navBarEnabled = prefs.getBoolean(KEY_NAV_BAR, base.navBarEnabled),
            // Ame has one appearance, and it is dark glass over artwork. The
            // library's own default asks the Material scheme whether it is light
            // or dark and washes the selection puck accordingly, which here
            // answered "light" and put a solid white slab under the chosen tab.
            // A wash of light instead — but a wash you can see: at the 0.12 this
            // started on, over artwork with anything bright in it, the selected
            // tab was a guess.
            puckColor = androidx.compose.ui.graphics.Color.White,
            puckOpacity = prefs.getFloat(KEY_PUCK, DEFAULT_PUCK_OPACITY),
            tintHue = if (prefs.getBoolean(KEY_TINT_SYSTEM, false)) {
                systemHue() ?: com.abhishek.ame.music.ui.glass.NO_TINT
            } else {
                prefs.getFloat(KEY_TINT_HUE, com.abhishek.ame.music.ui.glass.NO_TINT)
            },
            tintStrength = prefs.getFloat(KEY_TINT_STRENGTH, DEFAULT_TINT_STRENGTH),
        )
    }

    private fun defaultProfile(context: Context): GlassProfile = when (detectDeviceGlassTier(context)) {
        DeviceGlassTier.LOW -> GlassProfile.Translucent
        DeviceGlassTier.MID -> GlassProfile.Frost
        DeviceGlassTier.HIGH -> GlassProfile.Full
    }

    companion object {
        @Volatile
        private var instance: GlassStore? = null

        fun get(context: Context): GlassStore =
            instance ?: synchronized(this) {
                instance ?: GlassStore(context.applicationContext).also { instance = it }
            }
    
        const val FILE_NAME = "ame_glass"
        const val LEGACY_FILE_NAME = "square_glass"
        const val KEY_PROFILE = "profile"
        const val KEY_GLOBAL_ENABLED = "global_enabled"
        const val KEY_VIBRANCY = "vibrancy"
        const val KEY_BLUR = "blur"
        const val KEY_LENS_HEIGHT = "lens_height"
        const val KEY_LENS_AMOUNT = "lens_amount"
        const val KEY_FILM = "film"
        const val KEY_RIM = "rim"
        const val KEY_DISPERSION = "dispersion"
        const val KEY_DEPTH = "depth"
        const val KEY_PLAYER = "player"
        const val KEY_MINI_PLAYER = "mini_player"
        const val KEY_NAV_BAR = "nav_bar"
        const val KEY_BAR_FOLDS = "bar_folds"
        const val KEY_PUCK = "puck"
        const val KEY_STYLE = "style"
        const val KEY_BACKDROP_SCALE = "backdrop_scale"
        const val KEY_FREEZE_ON_SCROLL = "freeze_on_scroll"
        const val KEY_RICH_FROST = "rich_frost"
        const val KEY_TINT_HUE = "tint_hue"
        const val KEY_TINT_SYSTEM = "tint_system"
        const val KEY_TINT_STRENGTH = "tint_strength"

        /** Enough colour to see at a glance, not enough to read as a coloured slab. */
        const val DEFAULT_TINT_STRENGTH = 0.6f

        /** Enough to read as a lit tab over a bright cover, short of a slab. */
        const val DEFAULT_PUCK_OPACITY = 0.26f
    }
}

private fun writeAllPrefs(
    editor: android.content.SharedPreferences.Editor,
    values: Map<String, Any?>,
) {
    values.forEach { (key, value) ->
        when (value) {
            is String -> editor.putString(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
        }
    }
}

private fun migratePrefs(context: Context, legacyName: String, newName: String) {
    val app = context.applicationContext
    val newPrefs = app.getSharedPreferences(newName, Context.MODE_PRIVATE)
    if (newPrefs.all.isNotEmpty()) return
    val legacy = app.getSharedPreferences(legacyName, Context.MODE_PRIVATE)
    if (legacy.all.isEmpty()) return
    newPrefs.edit().apply {
        writeAllPrefs(this, legacy.all)
    }.apply()
}
