package com.abhishek.ame.music.ui.components.sky

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * ============================================================================
 * DitheredSky — Production Background Component for Android Jetpack Compose
 * ============================================================================
 *
 * Stack target:
 * - Kotlin 2.3.20 + Jetpack Compose (Material 3)
 * - minSdk = 26, targetSdk = 36, compileSdk = 37, JVM 17
 * - Zero external Gradle dependencies (no SurfaceView/GLSurfaceView, no strings.xml)
 * - Safe inside rounded containers, Haze glass surfaces, and horizontal LazyRows
 * - Zero overlay UI — renders strictly the pure atmospheric sky canvas
 */

// ============================================================================
// [LOCATION, WEATHER & SOLAR CLOCK SYNC BRIDGE]
// ============================================================================

/**
 * Unified weather & seasonal states supported by [DitheredSky].
 */
enum class SkyWeather(
    val blend: Float,
    val cloudBoost: Float,
    val raysMult: Float,
    val celestialMult: Float,
    val starMult: Float,
    val haze: Float,
    val defaultPrecip: Float,
) {
    Clear(blend = 0.00f, cloudBoost = 0.00f, raysMult = 1.00f, celestialMult = 1.00f, starMult = 1.00f, haze = 0.00f, defaultPrecip = 0.00f),
    Cloudy(blend = 0.70f, cloudBoost = 0.65f, raysMult = 0.22f, celestialMult = 0.54f, starMult = 0.14f, haze = 0.18f, defaultPrecip = 0.00f),
    Rain(blend = 0.84f, cloudBoost = 0.82f, raysMult = 0.06f, celestialMult = 0.24f, starMult = 0.00f, haze = 0.48f, defaultPrecip = 0.72f),
    Thunderstorm(blend = 0.92f, cloudBoost = 1.00f, raysMult = 0.02f, celestialMult = 0.14f, starMult = 0.00f, haze = 0.56f, defaultPrecip = 1.00f),
    Snow(blend = 0.82f, cloudBoost = 0.58f, raysMult = 0.22f, celestialMult = 0.58f, starMult = 0.18f, haze = 0.34f, defaultPrecip = 0.65f),
    Autumn(blend = 0.74f, cloudBoost = 0.22f, raysMult = 0.92f, celestialMult = 0.98f, starMult = 0.48f, haze = 0.22f, defaultPrecip = 0.25f),
}

enum class SkyDitherMode(val shaderValue: Float) {
    Bayer8x8(0f),
    Bayer4x4(1f),
    StippleIgn(2f),
}

enum class SkyHemisphere { North, South }

@Immutable
data class SkyLocation(
    val latitude: Double,
    val longitude: Double,
    val hemisphere: SkyHemisphere = if (latitude >= 0.0) SkyHemisphere.North else SkyHemisphere.South,
    val source: String = "default",
)

/**
 * Controls how the sky advances time.
 */
sealed interface SkyTimeSource {
    /** Automatically stays synced with the device's real local clock (default). */
    data object Clock : SkyTimeSource

    /** Continuously loops the 24-hour left-to-right sun/moon orbit (useful for demos/ambient screens). */
    @Immutable
    data class AutoOrbit(val hoursPerSecond: Float = 0.35f) : SkyTimeSource

    /** Locks to an exact hour in [0f, 24f). */
    @Immutable
    data class ManualHour(val hour: Float) : SkyTimeSource
}

/**
 * Scroll metrics driving smooth sun/moon upward parallax and gradual dimming
 * toward the cohesive lower tint as the user scrolls down the home screen.
 */
@Immutable
data class SkyScrollMetrics(
    val scrollOffsetPx: Float = 0f,
    val scrollProgress: Float = 0f,
)

/**
 * Full atmosphere state passed into [DitheredSky].
 */
@Immutable
data class SkyAtmosphereState(
    val timeSource: SkyTimeSource = SkyTimeSource.Clock,
    val weather: SkyWeather = SkyWeather.Clear,
    val wmoCode: Int = 0,
    val cloudCover: Float? = null,
    val precipitationIntensity: Float = weather.defaultPrecip,
    val moonPhase: Float = WmoWeatherMapper.computeAstronomicalMoonPhase(),
    val location: SkyLocation? = null,
)

/**
 * Tuning parameters matching the finalized Unified Dither Sky preview defaults.
 */
@Immutable
data class DitheredSkyConfig(
    val ditherMode: SkyDitherMode = SkyDitherMode.Bayer8x8,
    val ditherStrength: Float = 0.86f,
    val pixelScaleDp: Float = 2.2f,
    val colorSteps: Float = 9f,
    val celestialScale: Float = 0.62f,
    val reducedMotion: Boolean = false,
)

interface SkyLocationProvider {
    fun peekCachedLocation(): SkyLocation? = null
    suspend fun resolveLocation(): SkyLocation?
}

class DefaultSkyLocationProvider(
    private val fallbackLocation: SkyLocation? = null,
) : SkyLocationProvider {
    override suspend fun resolveLocation(): SkyLocation? = fallbackLocation
}

/**
 * Zero-dependency Android [LocationManager]-backed [SkyLocationProvider].
 * Checks runtime coarse/fine location permissions, uses recent cached fixes when
 * available (< 20 min), and requests a bounded single fresh fix otherwise.
 * Gracefully returns `null` if permission is not granted.
 */
class AndroidSkyLocationProvider(context: Context) : SkyLocationProvider {
    private val appContext = context.applicationContext

    @Volatile
    private var cachedLocation: SkyLocation? = null

    override fun peekCachedLocation(): SkyLocation? {
        cachedLocation?.let { return it }
        if (!hasLocationPermission(appContext)) return null
        val manager = appContext.getSystemService(LocationManager::class.java) ?: return null
        val fineGranted = hasFineLocationPermission(appContext)
        return findBestLastKnownLocation(manager, fineGranted)
            ?.toSkyLocation(sourceFallback = "last-known")
            ?.also { cachedLocation = it }
    }

    override suspend fun resolveLocation(): SkyLocation? {
        if (!hasLocationPermission(appContext)) {
            cachedLocation = null
            return null
        }

        val manager = appContext.getSystemService(LocationManager::class.java) ?: return null
        val fineGranted = hasFineLocationPermission(appContext)
        val bestLastKnown = findBestLastKnownLocation(manager, fineGranted)
        val nowMs = System.currentTimeMillis()

        if (bestLastKnown != null && bestLastKnown.time > 0L && (nowMs - bestLastKnown.time) <= FRESH_FIX_MAX_AGE_MS) {
            return bestLastKnown.toSkyLocation(sourceFallback = "cached").also { cachedLocation = it }
        }

        val fresh = requestFreshLocation(manager, fineGranted)
        if (fresh != null) {
            return fresh.toSkyLocation(sourceFallback = "live").also { cachedLocation = it }
        }

        if (bestLastKnown != null) {
            return bestLastKnown.toSkyLocation(sourceFallback = "last-known").also { cachedLocation = it }
        }

        return cachedLocation
    }

    @SuppressLint("MissingPermission")
    private fun findBestLastKnownLocation(
        manager: LocationManager,
        fineGranted: Boolean,
    ): Location? {
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (fineGranted) {
                add(LocationManager.GPS_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        var best: Location? = null
        for (provider in providers) {
            val candidate = runCatching { manager.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (best == null || candidate.time > best.time) {
                best = candidate
            }
        }
        return best
    }

    private suspend fun requestFreshLocation(
        manager: LocationManager,
        fineGranted: Boolean,
    ): Location? {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isProviderUsable(manager, LocationManager.FUSED_PROVIDER)) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (isProviderUsable(manager, LocationManager.NETWORK_PROVIDER)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
            if (fineGranted && isProviderUsable(manager, LocationManager.GPS_PROVIDER)) {
                add(LocationManager.GPS_PROVIDER)
            }
        }
        for (provider in candidates) {
            val loc = withTimeoutOrNull(FIX_TIMEOUT_MS) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    awaitCurrentLocationApi30(manager, provider)
                } else {
                    awaitSingleUpdateLegacy(manager, provider)
                }
            }
            if (loc != null) return loc
        }
        return null
    }

    private fun isProviderUsable(manager: LocationManager, provider: String): Boolean =
        runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)

    @RequiresApi(Build.VERSION_CODES.R)
    @SuppressLint("MissingPermission")
    private suspend fun awaitCurrentLocationApi30(
        manager: LocationManager,
        provider: String,
    ): Location? = suspendCancellableCoroutine { cont ->
        val signal = CancellationSignal()
        cont.invokeOnCancellation { signal.cancel() }
        try {
            manager.getCurrentLocation(
                provider,
                signal,
                appContext.mainExecutor,
            ) { location ->
                if (cont.isActive) cont.resume(location)
            }
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private suspend fun awaitSingleUpdateLegacy(
        manager: LocationManager,
        provider: String,
    ): Location? = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { cont ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    runCatching { manager.removeUpdates(this) }
                    if (cont.isActive) cont.resume(location)
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

                override fun onProviderEnabled(provider: String) {}

                override fun onProviderDisabled(provider: String) {}
            }
            cont.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
            try {
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            } catch (_: Throwable) {
                runCatching { manager.removeUpdates(listener) }
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun Location.toSkyLocation(sourceFallback: String): SkyLocation = SkyLocation(
        latitude = latitude,
        longitude = longitude,
        source = provider ?: sourceFallback,
    )

    companion object {
        private const val FRESH_FIX_MAX_AGE_MS = 20L * 60L * 1000L
        private const val FIX_TIMEOUT_MS = 5_500L

        val PERMISSIONS: Array<String> = arrayOf(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )

        fun hasLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun hasFineLocationPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Maps Open-Meteo WMO weather codes (0..99), cloud cover, and hemisphere/month
 * to [SkyWeather], and computes the real astronomical lunar phase.
 */
object WmoWeatherMapper {

    @Immutable
    data class MappedWeather(
        val weather: SkyWeather,
        val cloudCover: Float,
        val precipitationIntensity: Float,
    )

    fun mapWmoToSkyWeather(
        wmoCode: Int,
        cloudCoverPct: Float,
        month1To12: Int = LocalDate.now().monthValue,
        hemisphere: SkyHemisphere = SkyHemisphere.North,
    ): MappedWeather {
        val cloudCover = (cloudCoverPct / 100f).coerceIn(0f, 1f)

        return when {
            wmoCode >= 95 -> MappedWeather(
                weather = SkyWeather.Thunderstorm,
                cloudCover = max(cloudCover, 0.90f),
                precipitationIntensity = 1.0f,
            )

            wmoCode in 71..77 || wmoCode == 85 || wmoCode == 86 -> {
                val heavy = wmoCode == 75 || wmoCode == 86
                MappedWeather(
                    weather = SkyWeather.Snow,
                    cloudCover = max(cloudCover, 0.65f),
                    precipitationIntensity = if (heavy) 0.95f else 0.65f,
                )
            }

            wmoCode in 51..67 || wmoCode in 80..82 -> {
                val heavy = wmoCode >= 63 || wmoCode >= 81
                MappedWeather(
                    weather = SkyWeather.Rain,
                    cloudCover = max(cloudCover, 0.78f),
                    precipitationIntensity = if (heavy) 0.90f else 0.58f,
                )
            }

            wmoCode == 2 || wmoCode == 3 || wmoCode == 45 || wmoCode == 48 || cloudCover > 0.62f -> {
                MappedWeather(
                    weather = SkyWeather.Cloudy,
                    cloudCover = max(cloudCover, 0.72f),
                    precipitationIntensity = 0.0f,
                )
            }

            else -> {
                val isAutumn = when (hemisphere) {
                    SkyHemisphere.North -> month1To12 in 9..11
                    SkyHemisphere.South -> month1To12 in 3..5
                }
                if (isAutumn && wmoCode <= 1 && cloudCover < 0.45f) {
                    MappedWeather(
                        weather = SkyWeather.Autumn,
                        cloudCover = max(cloudCover, 0.25f),
                        precipitationIntensity = 0.25f,
                    )
                } else {
                    MappedWeather(
                        weather = SkyWeather.Clear,
                        cloudCover = cloudCover,
                        precipitationIntensity = 0.0f,
                    )
                }
            }
        }
    }

    /**
     * Returns normalized lunar phase in [0f, 1f):
     * 0.00 = New Moon, 0.22 = Waxing Crescent, 0.50 = Full Moon, 0.78 = Waning Crescent.
     */
    fun computeAstronomicalMoonPhase(nowEpochMillis: Long = Instant.now().toEpochMilli()): Float {
        val synodicMonthDays = 29.53058867
        val referenceNewMoonMs = 947_182_440_000L
        val daysSince = (nowEpochMillis - referenceNewMoonMs) / 86_400_000.0
        val cycle = ((daysSince % synodicMonthDays) + synodicMonthDays) % synodicMonthDays
        return (cycle / synodicMonthDays).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * Zero-dependency Open-Meteo weather fetcher with built-in 15-minute in-memory caching.
 */
object SkyWeatherRepository {
    private const val CACHE_TTL_MS = 15L * 60L * 1000L

    @Volatile
    private var lastFetchMs: Long = 0L

    @Volatile
    private var cachedState: SkyAtmosphereState? = null

    suspend fun fetchAtmosphereForLocation(
        location: SkyLocation,
        forceRefresh: Boolean = false,
    ): SkyAtmosphereState? {
        val now = System.currentTimeMillis()
        val cached = cachedState
        if (!forceRefresh && cached != null && (now - lastFetchMs) < CACHE_TTL_MS) {
            return cached
        }

        return withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                val urlStr =
                    "https://api.open-meteo.com/v1/forecast" +
                        "?latitude=${location.latitude}&longitude=${location.longitude}" +
                        "&current=weather_code,cloud_cover,precipitation&timezone=auto"
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 4_500
                    readTimeout = 4_500
                }
                if (conn.responseCode !in 200..299) return@withContext cached

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val current = JSONObject(body).optJSONObject("current") ?: return@withContext cached
                val wmoCode = current.optInt("weather_code", 0)
                val cloudCoverPct = current.optDouble("cloud_cover", 20.0).toFloat()

                val mapped = WmoWeatherMapper.mapWmoToSkyWeather(
                    wmoCode = wmoCode,
                    cloudCoverPct = cloudCoverPct,
                    hemisphere = location.hemisphere,
                )
                val next = SkyAtmosphereState(
                    timeSource = SkyTimeSource.Clock,
                    weather = mapped.weather,
                    wmoCode = wmoCode,
                    cloudCover = mapped.cloudCover,
                    precipitationIntensity = mapped.precipitationIntensity,
                    moonPhase = WmoWeatherMapper.computeAstronomicalMoonPhase(),
                    location = location,
                )
                cachedState = next
                lastFetchMs = now
                next
            } catch (_: Throwable) {
                cached
            } finally {
                conn?.disconnect()
            }
        }
    }
}

/**
 * Convenience composable that keeps [SkyAtmosphereState] synced with [locationProvider]
 * and Open-Meteo every [refreshIntervalMs] (default 15 min). If location access is not
 * yet granted or [enabled] is false, it safely retains local-clock Clear/seasonal defaults.
 */
@Composable
fun rememberSyncedSkyAtmosphereState(
    enabled: Boolean = true,
    locationProvider: SkyLocationProvider = run {
        val context = LocalContext.current.applicationContext
        remember(context) { AndroidSkyLocationProvider(context) }
    },
    fallbackWeather: SkyWeather = SkyWeather.Clear,
    refreshIntervalMs: Long = 15L * 60L * 1000L,
    syncTrigger: Int = 0,
): State<SkyAtmosphereState> {
    val state = remember {
        val initialLocation = locationProvider.peekCachedLocation()
        mutableStateOf(
            SkyAtmosphereState(
                timeSource = SkyTimeSource.Clock,
                weather = fallbackWeather,
                moonPhase = WmoWeatherMapper.computeAstronomicalMoonPhase(),
                location = initialLocation,
            ),
        )
    }

    LaunchedEffect(enabled, locationProvider, refreshIntervalMs, syncTrigger) {
        if (!enabled) return@LaunchedEffect
        while (true) {
            val loc = try {
                locationProvider.resolveLocation()
            } catch (_: Throwable) {
                null
            }
            var waitMs = refreshIntervalMs
            if (loc != null) {
                val synced = SkyWeatherRepository.fetchAtmosphereForLocation(loc)
                if (synced != null) {
                    state.value = synced
                } else {
                    state.value = state.value.copy(
                        location = loc,
                        moonPhase = WmoWeatherMapper.computeAstronomicalMoonPhase(),
                    )
                    waitMs = min(refreshIntervalMs, 30_000L)
                }
            } else {
                state.value = state.value.copy(
                    weather = fallbackWeather,
                    wmoCode = 0,
                    cloudCover = null,
                    precipitationIntensity = fallbackWeather.defaultPrecip,
                    location = null,
                    moonPhase = WmoWeatherMapper.computeAstronomicalMoonPhase(),
                )
            }
            delay(waitMs)
        }
    }

    return state
}

private class SkyScrollTracker {
    private val itemStrides = HashMap<Int, Int>(32)

    fun computeScrollOffsetPx(listState: LazyListState, fallbackItemPx: Float): Float {
        val layoutInfo = listState.layoutInfo
        val visibleItems = layoutInfo.visibleItemsInfo
        if (visibleItems.isEmpty()) return 0f

        val totalItems = layoutInfo.totalItemsCount
        if (itemStrides.size > totalItems) {
            itemStrides.keys.removeAll { it >= totalItems }
        }

        val spacing = layoutInfo.mainAxisItemSpacing
        for (i in 0 until visibleItems.size) {
            val info = visibleItems[i]
            val next = if (i + 1 < visibleItems.size) visibleItems[i + 1] else null
            // Exact inter-item stride (handles varying shelf heights, 0px items, and spacing)
            val stride = if (next != null && next.index == info.index + 1) {
                (next.offset - info.offset).coerceAtLeast(0)
            } else {
                (info.size + spacing).coerceAtLeast(0)
            }
            itemStrides[info.index] = stride
        }

        val firstIndex = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        if (firstIndex == 0) {
            return firstOffset.toFloat().coerceAtLeast(0f)
        }

        var accumulatedPx = 0f
        for (index in 0 until firstIndex) {
            val measuredStride = itemStrides[index]
            accumulatedPx += if (measuredStride != null) {
                measuredStride.toFloat()
            } else {
                fallbackItemPx + spacing.toFloat()
            }
        }
        return (accumulatedPx + firstOffset.toFloat()).coerceAtLeast(0f)
    }
}

/**
 * Zero-jank helper that maps a [LazyListState] into [SkyScrollMetrics] for smooth
 * sun/moon parallax and gradual bottom dimming across heterogeneous item heights.
 */
@Composable
fun rememberSkyScrollMetrics(
    listState: LazyListState,
    fullDimDistanceDp: Dp = 560.dp,
    estimatedItemHeightDp: Dp = 140.dp,
): State<SkyScrollMetrics> {
    val density = LocalDensity.current
    val fullDimPx = with(density) { fullDimDistanceDp.toPx().coerceAtLeast(1f) }
    val estItemPx = with(density) { estimatedItemHeightDp.toPx().coerceAtLeast(1f) }
    val tracker = remember(listState) { SkyScrollTracker() }

    return remember(listState, fullDimPx, estItemPx, tracker) {
        derivedStateOf {
            val rawOffset = tracker.computeScrollOffsetPx(listState, estItemPx)
            SkyScrollMetrics(
                scrollOffsetPx = rawOffset,
                scrollProgress = (rawOffset / fullDimPx).coerceIn(0f, 1f),
            )
        }
    }
}

/**
 * Solar & lunar continuous left-to-right arc calculator across the open top sky pocket.
 */
object SolarClockSync {
    @Immutable
    data class CelestialArc(
        val x: Float,
        val yFromTop: Float,
        val moonMix: Float,
        val horizonVisibility: Float,
        val progress: Float,
        val isDay: Boolean,
    )

    fun currentLocalHour(): Float {
        val now = LocalTime.now()
        return now.hour + now.minute / 60f + now.second / 3600f
    }

    /**
     * Sun arcs left-to-right between sunrise and sunset, and moon arcs left-to-right
     * between sunset and next sunrise. Uses astronomical solar elevation from
     * [SkyLocation] when provided, falling back to 05:30 -> 18:45 otherwise.
     */
    fun computeCelestialArc(hour: Float, location: SkyLocation? = null): CelestialArc {
        val h = wrapHour(hour)
        val (sunrise, sunset) = computeSolarWindow(location)
        val isDay = h >= sunrise && h < sunset

        if (isDay) {
            val daySpan = max(4.0f, sunset - sunrise)
            val p = ((h - sunrise) / daySpan).coerceIn(0f, 1f)
            val arcLift = sin(p * PI.toFloat())
            val edgeFade = (arcLift * 2.6f).coerceIn(0f, 1f).pow(0.65f)
            return CelestialArc(
                x = lerpFloat(0.08f, 0.92f, p),
                yFromTop = lerpFloat(0.195f, 0.092f, arcLift.coerceAtLeast(0f).pow(0.85f)),
                moonMix = 0f,
                horizonVisibility = edgeFade,
                progress = p,
                isDay = true,
            )
        }

        val nightSpan = max(4.0f, (24.0f - sunset) + sunrise)
        val elapsed = if (h >= sunset) (h - sunset) else (h + (24.0f - sunset))
        val p = (elapsed / nightSpan).coerceIn(0f, 1f)
        val arcLift = sin(p * PI.toFloat())
        val edgeFade = (arcLift * 2.6f).coerceIn(0f, 1f).pow(0.65f)
        return CelestialArc(
            x = lerpFloat(0.10f, 0.90f, p),
            yFromTop = lerpFloat(0.192f, 0.095f, arcLift.coerceAtLeast(0f).pow(0.85f)),
            moonMix = 1f,
            horizonVisibility = edgeFade,
            progress = p,
            isDay = false,
        )
    }

    private fun computeSolarWindow(location: SkyLocation?): Pair<Float, Float> {
        location ?: return 5.5f to 18.75f
        return try {
            val dayOfYear = LocalDate.now().dayOfYear
            val gamma = 2.0 * PI / 365.0 * (dayOfYear - 1)
            val decl = 0.006918 -
                0.399912 * cos(gamma) + 0.070257 * sin(gamma) -
                0.006758 * cos(2.0 * gamma) + 0.000907 * sin(2.0 * gamma) -
                0.002697 * cos(3.0 * gamma) + 0.00148 * sin(3.0 * gamma)
            val eqTimeMin = 229.18 * (
                0.000075 +
                    0.001868 * cos(gamma) - 0.032077 * sin(gamma) -
                    0.014615 * cos(2.0 * gamma) - 0.040849 * sin(2.0 * gamma)
                )
            val latRad = Math.toRadians(location.latitude.coerceIn(-63.0, 63.0))
            val zenithRad = Math.toRadians(90.833)
            val cosHa = (cos(zenithRad) / (cos(latRad) * cos(decl)) - tan(latRad) * tan(decl))
                .coerceIn(-0.98, 0.98)
            val haHours = Math.toDegrees(acos(cosHa)) / 15.0
            val tzOffsetHours = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 3_600_000.0
            val solarNoonLocal = 12.0 + tzOffsetHours - location.longitude / 15.0 - eqTimeMin / 60.0
            val sunrise = (solarNoonLocal - haHours).toFloat().coerceIn(4.0f, 8.5f)
            val sunset = (solarNoonLocal + haHours).toFloat().coerceIn(16.0f, 21.0f)
            sunrise to sunset
        } catch (_: Throwable) {
            5.5f to 18.75f
        }
    }
}

// ============================================================================
// PUBLIC COMPOSABLE — PURE DITHERED SKY (ZERO OVERLAY UI)
// ============================================================================

/**
 * Full-bleed Unified Dithered Atmospheric Sky background for `ame`.
 *
 * Pass [scrollMetricsProvider] as a lambda so scrolling your home [LazyColumn]
 * updates parallax & dimming directly on the draw pass with zero recompositions.
 * Pass [isScrolling] to suspend background clock/particle ticks during active
 * scroll flings while still keeping parallax responsive.
 */
@Composable
fun DitheredSky(
    modifier: Modifier = Modifier,
    atmosphereState: SkyAtmosphereState = SkyAtmosphereState(),
    config: DitheredSkyConfig = DitheredSkyConfig(),
    scrollMetricsProvider: () -> SkyScrollMetrics = { SkyScrollMetrics() },
    isScrolling: () -> Boolean = { false },
) {
    val density = LocalDensity.current.density
    val engine = remember { UnifiedSkyEngine(initialState = atmosphereState) }

    // Keep engine synchronized with caller state changes
    engine.targetState = atmosphereState
    engine.reducedMotion = config.reducedMotion

    // Single monotonic frame-tick state read strictly inside Canvas draw lambda
    var frameTick by remember { mutableLongStateOf(0L) }
    val currentIsScrolling by rememberUpdatedState(isScrolling)

    // Keep reduced-motion mode visually synced when weather/hour changes
    LaunchedEffect(config.reducedMotion, atmosphereState) {
        if (config.reducedMotion) {
            engine.snapToTarget()
            frameTick++
        }
    }

    LaunchedEffect(config.reducedMotion) {
        if (config.reducedMotion) return@LaunchedEffect
        var lastNanos = Long.MIN_VALUE
        while (true) {
            if (currentIsScrolling()) {
                snapshotFlow { currentIsScrolling() }.first { !it }
                // Re-anchor monotonic clock on the first post-scroll vsync
                // without stepping simulation or injecting a synthetic dt jump.
                lastNanos = withFrameNanos { it }
            }
            withFrameNanos { frameNanos ->
                if (currentIsScrolling()) {
                    lastNanos = frameNanos
                } else if (lastNanos == Long.MIN_VALUE) {
                    lastNanos = frameNanos
                } else {
                    val rawDt = (frameNanos - lastNanos) / 1_000_000_000f
                    lastNanos = frameNanos
                    if (rawDt > 0f) {
                        engine.step(dt = rawDt.coerceIn(0.0005f, 0.05f))
                        frameTick++
                    }
                }
            }
            // Adaptive pacing: ~24-30 FPS calm, ~30 FPS rain, ~60 FPS only during active bolts/meteors
            delay(engine.recommendedFrameGapMs())
        }
    }

    Box(modifier = modifier.clipToBounds()) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AgslUnifiedDitheredSkyCanvas(
                modifier = Modifier.fillMaxSize(),
                engine = engine,
                config = config,
                density = density,
                frameTickProvider = { frameTick },
                scrollMetricsProvider = scrollMetricsProvider,
            )
        } else {
            LegacyUnifiedDitheredSkyCanvas(
                modifier = Modifier.fillMaxSize(),
                engine = engine,
                config = config,
                density = density,
                frameTickProvider = { frameTick },
                scrollMetricsProvider = scrollMetricsProvider,
            )
        }
    }
}

// ============================================================================
// API 33+ UNIFIED AGSL GPU SHADER RENDERER
// ============================================================================

private class FxShaderBindingCache {
    var boundEmpty: Boolean = false
    var lastFxVersion: Long = -1L
    var cachedFxShader: BitmapShader? = null
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslUnifiedDitheredSkyCanvas(
    modifier: Modifier,
    engine: UnifiedSkyEngine,
    config: DitheredSkyConfig,
    density: Float,
    frameTickProvider: () -> Long,
    scrollMetricsProvider: () -> SkyScrollMetrics,
) {
    val shader = remember { RuntimeShader(UNIFIED_SKY_AGSL_SHADER) }
    val shaderBrush = remember(shader) { ShaderBrush(shader) }
    val emptyFxShader = remember {
        val emptyBmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        BitmapShader(emptyBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    val fxBinding = remember { FxShaderBindingCache() }

    Canvas(modifier = modifier) {
        // Subscribe draw phase to frame ticks without triggering recomposition
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTickProvider()
        if (size.width <= 1f || size.height <= 1f) return@Canvas

        val scroll = scrollMetricsProvider()
        val scrollShiftNorm = scroll.scrollOffsetPx / max(size.height, 1f)
        val scrollDim = scroll.scrollProgress.coerceIn(0f, 1f)

        // 1. Bind offscreen FX bitmap only when FX are actually active (zero empty clears/uploads)
        if (engine.hasActiveFx()) {
            val fxBitmap = engine.renderOffscreenFx(
                viewWidthPx = size.width,
                viewHeightPx = size.height,
                density = density,
                scrollShiftNorm = scrollShiftNorm,
            )
            val version = engine.fxVersion
            if (fxBinding.boundEmpty || fxBinding.lastFxVersion != version || fxBinding.cachedFxShader == null) {
                val fxShader = BitmapShader(fxBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                fxBinding.cachedFxShader = fxShader
                fxBinding.lastFxVersion = version
                fxBinding.boundEmpty = false
                shader.setInputShader("uFxTex", fxShader)
            }
            shader.setFloatUniform("uHasFx", 1f)
            shader.setFloatUniform("uFxSize", fxBitmap.width.toFloat(), fxBitmap.height.toFloat())
        } else {
            if (!fxBinding.boundEmpty) {
                shader.setInputShader("uFxTex", emptyFxShader)
                fxBinding.boundEmpty = true
            }
            shader.setFloatUniform("uHasFx", 0f)
            shader.setFloatUniform("uFxSize", 1f, 1f)
        }

        // 2. Bind sky uniforms
        val orbit = SolarClockSync.computeCelestialArc(engine.currentHour, engine.targetState.location)
        val scrolledCelY = orbit.yFromTop - scrollShiftNorm * 0.85f
        val cur = engine.smoothed
        val pixelScalePx = (config.pixelScaleDp * density).coerceIn(1.2f, 18f)

        shader.setFloatUniform("uResolution", size.width, size.height)
        shader.setFloatUniform("uTime", engine.shaderTime)

        shader.setFloatUniform("uZenith", cur.zenith.red, cur.zenith.green, cur.zenith.blue)
        shader.setFloatUniform("uUpper", cur.upper.red, cur.upper.green, cur.upper.blue)
        shader.setFloatUniform("uMid", cur.mid.red, cur.mid.green, cur.mid.blue)
        shader.setFloatUniform("uLowerTint", cur.lowerTint.red, cur.lowerTint.green, cur.lowerTint.blue)
        shader.setFloatUniform("uBottomTint", cur.bottomTint.red, cur.bottomTint.green, cur.bottomTint.blue)

        shader.setFloatUniform("uScrollDim", scrollDim)
        shader.setFloatUniform("uCelestialPos", orbit.x, scrolledCelY)
        shader.setFloatUniform(
            "uCelestialColor",
            cur.celestialColor.red,
            cur.celestialColor.green,
            cur.celestialColor.blue,
        )
        shader.setFloatUniform("uCelestialIntensity", cur.celestialIntensity * orbit.horizonVisibility)
        shader.setFloatUniform("uCelestialScale", config.celestialScale.coerceIn(0.3f, 1.25f))
        shader.setFloatUniform("uMoonMix", orbit.moonMix)
        shader.setFloatUniform("uMoonPhase", engine.targetState.moonPhase.coerceIn(0f, 1f))
        shader.setFloatUniform("uRaysStrength", cur.raysScale)

        shader.setFloatUniform("uCloudLight", cur.cloudLight.red, cur.cloudLight.green, cur.cloudLight.blue)
        shader.setFloatUniform("uCloudDark", cur.cloudDark.red, cur.cloudDark.green, cur.cloudDark.blue)
        shader.setFloatUniform("uCloudCoverage", cur.cloudCoverage)
        shader.setFloatUniform("uStormDarken", cur.stormDarken)
        shader.setFloatUniform("uDrizzleHaze", cur.drizzleHaze)
        shader.setFloatUniform("uStarVisibility", cur.stars)
        shader.setFloatUniform("uLightningFlash", engine.lightningFlash)
        shader.setFloatUniform("uLightningPos", engine.lightningPosX, engine.lightningPosY)

        shader.setFloatUniform("uDitherMode", config.ditherMode.shaderValue)
        shader.setFloatUniform("uDitherStrength", config.ditherStrength.coerceIn(0f, 1f))
        shader.setFloatUniform("uPixelScale", pixelScalePx)
        shader.setFloatUniform("uColorSteps", config.colorSteps.coerceIn(2f, 24f))

        // 3. Draw single unified GPU pass using cached ShaderBrush
        drawRect(brush = shaderBrush, size = size)
    }
}

private const val UNIFIED_SKY_AGSL_SHADER = """
uniform shader uFxTex;
uniform float  uHasFx;
uniform float2 uFxSize;
uniform float2 uResolution;
uniform float  uTime;

// 5-stop full-viewport atmospheric tint (never pure black)
uniform float3 uZenith;
uniform float3 uUpper;
uniform float3 uMid;
uniform float3 uLowerTint;
uniform float3 uBottomTint;

// Scroll dimming & celestial orbit
uniform float  uScrollDim;
uniform float2 uCelestialPos;
uniform float3 uCelestialColor;
uniform float  uCelestialIntensity;
uniform float  uCelestialScale;
uniform float  uMoonMix;
uniform float  uMoonPhase;
uniform float  uRaysStrength;

// Clouds, stars, drizzle haze & internal storm lightning flash
uniform float3 uCloudLight;
uniform float3 uCloudDark;
uniform float  uCloudCoverage;
uniform float  uStormDarken;
uniform float  uDrizzleHaze;
uniform float  uStarVisibility;
uniform float  uLightningFlash;
uniform float2 uLightningPos;

// Unified ordered dither pipeline
uniform float  uDitherMode;     // 0: Bayer 8x8, 1: Bayer 4x4, 2: Stipple IGN
uniform float  uDitherStrength;
uniform float  uPixelScale;
uniform float  uColorSteps;

float hash21(float2 p) {
    p = fract(p * float2(234.34, 435.345));
    p += dot(p, p + 34.23);
    return fract(p.x * p.y);
}

float valueNoise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(
        mix(hash21(i), hash21(i + float2(1.0, 0.0)), u.x),
        mix(hash21(i + float2(0.0, 1.0)), hash21(i + float2(1.0, 1.0)), u.x),
        u.y
    );
}

// Range-matched 2-octave fBM (normalized to 4-octave [0, 0.9375] range)
float fbm2(float2 p) {
    float2x2 rot = float2x2(0.80, 0.60, -0.60, 0.80);
    float v = 0.5 * valueNoise(p);
    p = rot * p * 2.03 + float2(17.1, 31.7);
    v += 0.25 * valueNoise(p);
    return v * 1.25;
}

// Range-matched 3-octave fBM (normalized to 4-octave [0, 0.9375] range)
float fbm3(float2 p) {
    float2x2 rot = float2x2(0.80, 0.60, -0.60, 0.80);
    float v = 0.5 * valueNoise(p);
    p = rot * p * 2.03 + float2(17.1, 31.7);
    v += 0.25 * valueNoise(p);
    p = rot * p * 2.03 + float2(17.1, 31.7);
    v += 0.125 * valueNoise(p);
    return v * 1.0714286;
}

// Optimized domain-warped cloud: 2-octave low-freq warps + 3-octave detail (11 noise evals vs 20)
float3 warpedCloud(float2 p, float t) {
    float2 q = float2(
        fbm2(p + float2(t * 0.050, t * 0.011)),
        fbm2(p + float2(5.2, 1.3) - float2(t * 0.036, -t * 0.014))
    );
    float2 r = float2(
        fbm2(p + 1.9 * q + float2(1.7, 9.2) + float2(t * 0.066, -t * 0.015)),
        fbm2(p + 1.9 * q + float2(8.3, 2.8) + float2(t * 0.040, t * 0.018))
    );
    float n = fbm3(p + 1.5 * r + float2(t * 0.034, 0.0));
    return float3(n, r.x, r.y);
}

// Lightweight wispy upper cloud layer (7 noise evals vs 20)
float warpedCloudLight(float2 p, float t) {
    float2 q = float2(
        fbm2(p + float2(t * 0.050, t * 0.011)),
        fbm2(p + float2(5.2, 1.3) - float2(t * 0.036, -t * 0.014))
    );
    return fbm3(p + 1.8 * q + float2(1.7, 9.2) + float2(t * 0.052, 0.0));
}

float starLayer(float2 uv, float scale, float threshold, float t) {
    float2 gv = fract(uv * scale) - 0.5;
    float2 id = floor(uv * scale);
    float rnd = hash21(id);
    if (rnd < threshold) return 0.0;
    float2 off = (float2(hash21(id + 13.7), hash21(id + 47.2)) - 0.5) * 0.62;
    float d = length(gv - off);
    float r = mix(0.022, 0.058, fract(rnd * 71.3));
    float core = smoothstep(r, 0.0, d);
    float tw = 0.55 + 0.45 * sin(t * (1.4 + fract(rnd * 19.1) * 3.0) + rnd * 62.8318);
    return core * tw * mix(0.5, 1.0, fract(rnd * 33.7));
}

float bayer2(float2 a) {
    float2 m = floor(a);
    m = m - 2.0 * floor(m * 0.5);
    return fract(m.x * 0.5 + m.y * m.y * 0.75);
}

float bayer4(float2 a) {
    return bayer2(a * 0.5) * 0.25 + bayer2(a) + (0.5 / 16.0);
}

float bayer8(float2 a) {
    return (bayer2(a * 0.25) * 0.25 + bayer2(a * 0.5)) * 0.25 + bayer2(a) + (0.5 / 64.0);
}

float ign(float2 p) {
    float2 q = p - 4096.0 * floor(p / 4096.0);
    return fract(52.9829189 * fract(dot(q, float2(0.06711056, 0.00583715))));
}

half4 main(float2 fragCoord) {
    float2 res = max(uResolution, float2(1.0));
    float px = max(uPixelScale, 1.0);
    float2 cellCoord = floor(fragCoord / px);
    float2 snappedPx = cellCoord * px + px * 0.5;
    float2 snappedUv = snappedPx / res;

    // In AGSL/Skia, fragCoord.y = 0 is top of view, so yFromTop = snappedUv.y directly
    float yFromTop = snappedUv.y;
    float aspect = res.x / res.y;
    float2 aspectUV = float2(snappedUv.x * aspect, yFromTop);

    // Smooth native-pixel coordinates for sub-cell celestial disc gliding
    float2 exactUv = fragCoord / res;
    float2 exactAspectUV = float2(exactUv.x * aspect, exactUv.y);

    // Smooth scroll dimming curves (uScrollDim: 0.0 at top -> 1.0 at bottom)
    float scrollLight = mix(1.0, 0.22, smoothstep(0.0, 1.0, uScrollDim));
    float scrollCalm  = mix(1.0, 0.52, smoothstep(0.0, 1.0, uScrollDim));

    // 1. 5-Stop Full-Viewport Atmospheric Tint (No Black Bottom Cutoff)
    float3 sky = mix(uZenith, uUpper, smoothstep(0.0, 0.24, yFromTop));
    sky = mix(sky, uMid, smoothstep(0.18, 0.46, yFromTop));
    sky = mix(sky, uLowerTint, smoothstep(0.38, 0.74, yFromTop));
    sky = mix(sky, uBottomTint, smoothstep(0.66, 1.0, yFromTop));

    float3 calmTint = mix(uLowerTint, uBottomTint, yFromTop);
    sky = mix(sky, calmTint, uScrollDim * 0.62);

    // 2. Subtle Twinkling Starfield (Night / Midnight — skipped below yFromTop >= 0.64)
    if (uStarVisibility > 0.01 && yFromTop < 0.64) {
        float starFade = smoothstep(0.64, 0.04, yFromTop);
        float2 starUV = aspectUV + float2(0.0, uScrollDim * 0.16);
        float s1 = starLayer(starUV, 22.0, 0.925, uTime);
        float s2 = starLayer(starUV + float2(14.3, 8.7), 44.0, 0.942, uTime * 1.1) * 0.65;
        sky += float3(0.88, 0.94, 1.0) * (s1 + s2) * starFade * uStarVisibility * scrollCalm;
    }

    // 3. Refined Celestial Bodies (Smooth Sub-Cell Sun & Organic 3D-Shaded Moon)
    float2 celCenter = float2(uCelestialPos.x * aspect, uCelestialPos.y);
    float2 toPixel = aspectUV - celCenter;
    float dist = length(toPixel);
    float2 exactToPixel = exactAspectUV - celCenter;
    float exactDist = length(exactToPixel);

    float sunWeight  = 1.0 - uMoonMix;
    float moonWeight = uMoonMix;
    float celestialDiscMask = 0.0;

    if (sunWeight > 0.01) {
        float sunR = 0.023 * uCelestialScale;

        // Evaluate the small sun disc & core on smooth native-pixel coordinates
        // with a softened ramp and steady corona (zero radius-pulse edge flicker)
        float sunDisc = smoothstep(sunR * 1.42, sunR * 0.50, exactDist);
        float sunCore = smoothstep(sunR * 0.72, 0.0, exactDist);
        float corona  = exp(-exactDist / max(sunR * 2.60, 0.001)) * 0.60;
        float bloom   = exp(-dist / max(sunR * 8.2, 0.001)) * 0.34;

        celestialDiscMask = max(
            celestialDiscMask,
            smoothstep(sunR * 1.75, sunR * 0.55, exactDist) * sunWeight * uCelestialIntensity * scrollLight
        );

        float godRays = 0.0;
        if (uRaysStrength > 0.005 && dist > sunR * 0.45 && dist < 2.2) {
            float angle = atan(toPixel.y, toPixel.x + 0.00001);
            float2 rayTargetDir = normalize(float2((0.5 - uCelestialPos.x) * 0.55, 1.0));
            float2 pixelDir = toPixel / max(dist, 0.0001);
            float dirBias = smoothstep(-0.32, 0.84, dot(pixelDir, rayTargetDir));
            float raysA = pow(0.5 + 0.5 * sin(angle * 7.0 + uTime * 0.22), 3.4);
            float raysB = pow(0.5 + 0.5 * sin(angle * 12.0 - uTime * 0.17 + 1.3), 4.2);
            float rayMask = exp(-dist * 1.95) * smoothstep(sunR * 0.45, sunR * 2.1, dist);
            godRays = (raysA * 0.58 + raysB * 0.42) * rayMask * (0.28 + 0.72 * dirBias) * uRaysStrength;
        }

        float3 sunLight = uCelestialColor * (bloom + corona + godRays * 0.40)
                        + mix(uCelestialColor, float3(1.0, 0.99, 0.94), 0.65) * (sunDisc * 0.85 + sunCore * 0.55);

        sky += sunLight * uCelestialIntensity * sunWeight * scrollLight;
    }

    if (moonWeight > 0.01) {
        float moonR = 0.023 * uCelestialScale;
        float2 mLocal = exactToPixel / max(moonR, 0.0001);
        float rLen = length(mLocal);

        float haloNoise = (dist < moonR * 18.0)
            ? (0.90 + 0.14 * fbm2(toPixel * 22.0 + float2(1.7, 3.3)))
            : 1.0;
        float moonHalo = (exp(-exactDist / max(moonR * 3.0, 0.001)) * 0.36
                        + exp(-dist / max(moonR * 8.2, 0.001)) * 0.16) * haloNoise;
        float3 moonLight = uCelestialColor * moonHalo;

        // Only evaluate 3D lunar surface shading & maria noise on pixels near the disc
        if (rLen < 1.25) {
            float limbScatter = (fbm2(mLocal * 3.8 + float2(4.2, 1.9)) - 0.5) * 0.045;
            float moonDisc = smoothstep(1.08 + limbScatter, 0.80, rLen);

            celestialDiscMask = max(
                celestialDiscMask,
                smoothstep(1.25, 0.75, rLen) * moonWeight * uCelestialIntensity * scrollLight * 0.75
            );

            float zSphere = sqrt(max(0.0, 1.0 - min(rLen * rLen, 1.0)));
            float3 mNorm = normalize(float3(mLocal.x, -mLocal.y, zSphere));

            float phaseAngle = uMoonPhase * 6.2831853;
            float3 lightDir = normalize(float3(sin(phaseAngle), 0.16, -cos(phaseAngle)));
            float ndotl = dot(mNorm, lightDir);

            float maria = fbm3(mLocal * 2.2 + float2(7.3, 2.8));
            float craters = fbm2(mLocal * 5.8 + float2(1.4, 9.1));
            float dustNoise = (maria * 0.65 + craters * 0.35 - 0.5) * 0.18;
            float litMask = smoothstep(-0.10, 0.26, ndotl + dustNoise);

            float albedo = mix(0.64, 1.08, smoothstep(0.24, 0.78, maria * 0.68 + craters * 0.32));
            float earthshine = moonDisc * (1.0 - litMask) * 0.095 * mix(0.75, 1.0, maria);
            float3 moonLitCol = mix(uCelestialColor, float3(0.96, 0.98, 1.0), 0.58) * albedo;

            moonLight += moonLitCol * (moonDisc * litMask * 1.04) + uCelestialColor * earthshine;
        }

        sky += moonLight * uCelestialIntensity * moonWeight * scrollLight;
    }

    // 4. Domain-Warped Smoky Clouds
    float verticalCloudFade = smoothstep(0.96, 0.15, yFromTop);
    float covNorm = clamp((uCloudCoverage - 0.4) / 1.4, 0.0, 1.0);
    float midVertical = mix(verticalCloudFade, 1.0, covNorm * 0.36);

    if (midVertical > 0.002 || uLightningFlash > 0.005) {
        float2 cCoord = float2((snappedUv.x - 0.5) * aspect, yFromTop + uScrollDim * 0.20);

        float nHi = 0.0;
        float hiMask = 0.0;
        if (verticalCloudFade > 0.002) {
            nHi = warpedCloudLight(cCoord * float2(1.85, 2.75) + float2(2.4, 0.5), uTime * 0.56);
            hiMask = smoothstep(0.46, 0.84, nHi) * verticalCloudFade;
        }

        float3 midRes = warpedCloud(cCoord * float2(2.25, 2.95) + float2(0.0, 0.28), uTime * 0.88);
        float nMid = midRes.x;
        float2 warpMid = midRes.yz;

        float lowEdge = mix(0.62, 0.22, covNorm);
        float midMask = smoothstep(lowEdge, lowEdge + 0.36, nMid) * midVertical;

        float clearPocket = mix(smoothstep(0.025, 0.12, dist), 1.0, covNorm * 0.85);
        midMask *= mix(0.36, 1.0, clearPocket);

        float celProx = exp(-dist * 2.6) * scrollLight;
        float ridge = smoothstep(0.25, 0.78, warpMid.y * 0.6 + (1.0 - yFromTop) * 0.34);
        float lit = clamp(ridge * 0.54 + celProx * 0.52, 0.0, 1.0);

        float3 colHi  = mix(uCloudDark, uCloudLight, clamp(0.42 + celProx * 0.42, 0.0, 1.0));
        float3 colMid = mix(uCloudDark, uCloudLight, lit) + uCelestialColor * celProx * 0.17 * uCelestialIntensity;

        // Volumetric cloud-anvil lightning backlighting
        if (uLightningFlash > 0.005) {
            float2 fPos = float2(uLightningPos.x * aspect, uLightningPos.y);
            float fDist = length(aspectUV - fPos);
            float coreScatter = exp(-fDist * 3.1) * uLightningFlash;
            float wideAnvil   = exp(-fDist * 1.15) * uLightningFlash;
            float cloudTrans  = smoothstep(0.18, 0.82, nMid * 0.72 + nHi * 0.28);
            float rimCrevice  = smoothstep(0.32, 0.76, warpMid.x * 0.55 + ridge * 0.45);
            float3 stormCoreCol = float3(0.84, 0.90, 1.0);
            float3 stormEdgeCol = float3(0.56, 0.64, 0.98);

            colMid += stormCoreCol * (coreScatter * (0.55 + 0.95 * cloudTrans))
                    + stormEdgeCol * (wideAnvil * (0.32 + 0.52 * rimCrevice));
            colHi  += stormCoreCol * (wideAnvil * 0.48);
            sky    += mix(stormEdgeCol, stormCoreCol, 0.45)
                    * (coreScatter * 0.52 + wideAnvil * 0.18 * smoothstep(0.85, 0.0, yFromTop));
        }

        float cloudStrength = clamp(uCloudCoverage, 0.0, 1.45) * mix(0.64, 0.88, covNorm) * scrollCalm;
        sky = mix(sky, colHi, hiMask * 0.26 * scrollCalm);
        sky = mix(sky, colMid, clamp(midMask * cloudStrength, 0.0, 0.88));
    }

    // Damp atmospheric haze for Rain, Storm & Morning Mist
    if (uDrizzleHaze > 0.01) {
        float hazeNoise = fbm2(float2(snappedUv.x * 5.0 + uTime * 0.14, yFromTop * 3.0 - uTime * 0.32));
        sky = mix(sky, mix(uMid, uCloudLight, 0.22), uDrizzleHaze * 0.18 * (0.6 + 0.4 * hazeNoise));
    }

    sky *= (1.0 - uStormDarken * 0.32);

    // 5. Composite Premultiplied Offscreen FX Bitmap BEFORE Unified Dithering (skipped when no FX)
    if (uHasFx > 0.5) {
        half4 fxSample = uFxTex.eval(float2(snappedUv.x * uFxSize.x, yFromTop * uFxSize.y));
        float fxScrollFade = mix(1.0, 0.46, uScrollDim);
        float fxAlpha = clamp(float(fxSample.a) * fxScrollFade, 0.0, 1.0);
        sky = sky * (1.0 - fxAlpha) + float3(fxSample.rgb) * fxScrollFade;
    }

    // Maintain cohesive atmospheric tint floor (never collapse to black)
    float3 tintFloor = uBottomTint * 0.78;
    float3 col = max(clamp(sky, 0.0, 1.0), tintFloor);

    // 6. Unified Ordered Dithering & Color Quantization Pass
    // Protect the tiny celestial disc perimeter from coarse block popping while
    // keeping the sky, clouds, bloom, and god rays crisply Bayer-dithered.
    float threshold = 0.5;
    if (uDitherMode < 0.5) {
        threshold = bayer8(cellCoord);
    } else if (uDitherMode < 1.5) {
        threshold = bayer4(cellCoord);
    } else {
        threshold = ign(cellCoord);
    }

    float localDither = uDitherStrength * (1.0 - clamp(celestialDiscMask, 0.0, 1.0) * 0.85);
    if (localDither > 0.001) {
        float steps = max(uColorSteps, 2.0);
        float spread = (threshold - 0.5) / steps;
        float3 dithered = floor((col + spread) * steps + 0.5) / steps;
        dithered = max(clamp(dithered, 0.0, 1.0), tintFloor * 0.92);
        col = mix(col, dithered, localDither);
    }

    return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
}
"""

// ============================================================================
// API 26–32 COMPOSE CANVAS + TILED BAYER DITHER FALLBACK
// ============================================================================

@Composable
private fun LegacyUnifiedDitheredSkyCanvas(
    modifier: Modifier,
    engine: UnifiedSkyEngine,
    config: DitheredSkyConfig,
    density: Float,
    frameTickProvider: () -> Long,
    scrollMetricsProvider: () -> SkyScrollMetrics,
) {
    val pixelScaleInt = (config.pixelScaleDp * density).roundToInt().coerceIn(2, 10)
    val ditherTile: ImageBitmap = remember(config.ditherMode, pixelScaleInt) {
        createLegacyDitherTile(config.ditherMode, pixelScaleInt)
    }
    val ditherBrush = remember(ditherTile) {
        ShaderBrush(ImageShader(ditherTile, TileMode.Repeated, TileMode.Repeated))
    }
    val stars = remember { generateLegacyStars(58) }
    val cloudPuffs = remember { generateLegacyClouds(14) }

    Canvas(modifier = modifier) {
        @Suppress("UNUSED_VARIABLE")
        val tick = frameTickProvider()
        if (size.width <= 1f || size.height <= 1f) return@Canvas

        val scroll = scrollMetricsProvider()
        val scrollDim = scroll.scrollProgress.coerceIn(0f, 1f)
        val scrollShiftNorm = scroll.scrollOffsetPx / max(size.height, 1f)
        val scrollLight = lerpFloat(1f, 0.22f, scrollDim)
        val scrollCalm = lerpFloat(1f, 0.52f, scrollDim)

        val cur = engine.smoothed
        val orbit = SolarClockSync.computeCelestialArc(engine.currentHour, engine.targetState.location)
        val scrolledCelY = orbit.yFromTop - scrollShiftNorm * 0.85f

        // 1. 5-stop full-viewport atmospheric tint with scroll calming
        val calmTop = lerp(cur.zenith, cur.lowerTint, scrollDim * 0.62f)
        val calmUpper = lerp(cur.upper, cur.lowerTint, scrollDim * 0.62f)
        val calmMid = lerp(cur.mid, cur.lowerTint, scrollDim * 0.62f)
        val calmLower = lerp(cur.lowerTint, cur.bottomTint, scrollDim * 0.45f)

        drawRect(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0.00f to calmTop,
                    0.24f to calmUpper,
                    0.46f to calmMid,
                    0.74f to calmLower,
                    1.00f to cur.bottomTint,
                ),
            ),
            size = size,
        )

        // 2. Twinkling stars
        if (cur.stars > 0.02f) {
            for (star in stars) {
                val yNorm = star.y - scrollDim * 0.16f
                if (yNorm < 0f || yNorm > 0.68f) continue
                val twinkle = 0.55f + 0.45f * sin(engine.shaderTime * star.speed + star.phase)
                val alpha = (cur.stars * twinkle * scrollCalm).coerceIn(0f, 1f)
                if (alpha > 0.02f) {
                    drawCircle(
                        color = Color(0xFFE0EEFF).copy(alpha = alpha),
                        radius = star.radiusDp * density,
                        center = Offset(size.width * star.x, size.height * yNorm),
                    )
                }
            }
        }

        // 3. Sun or crescent moon
        val celCenter = Offset(size.width * orbit.x, size.height * scrolledCelY)
        val celAlpha = (cur.celestialIntensity * orbit.horizonVisibility * scrollLight).coerceIn(0f, 1f)
        if (celAlpha > 0.01f) {
            val baseRadius = size.height * 0.023f * config.celestialScale
            val haloRadius = baseRadius * 8.0f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        cur.celestialColor.copy(alpha = 0.55f * celAlpha),
                        cur.celestialColor.copy(alpha = 0.20f * celAlpha),
                        Color.Transparent,
                    ),
                    center = celCenter,
                    radius = haloRadius,
                ),
                radius = haloRadius,
                center = celCenter,
            )
            drawCircle(
                color = lerp(cur.celestialColor, Color.White, 0.58f).copy(alpha = celAlpha),
                radius = baseRadius,
                center = celCenter,
            )
            if (orbit.moonMix > 0.5f) {
                val phaseOffset = cos(engine.targetState.moonPhase * 2f * PI.toFloat())
                drawCircle(
                    color = calmTop.copy(alpha = 0.90f),
                    radius = baseRadius * 0.96f,
                    center = Offset(celCenter.x + baseRadius * 0.62f * phaseOffset, celCenter.y - baseRadius * 0.08f),
                )
            }
        }

        // 4. Layered drifting smoky clouds + lightning flash boost
        val flash = engine.lightningFlash
        val cloudAlphaScale = (cur.cloudCoverage * 0.45f * scrollCalm).coerceIn(0.15f, 0.88f)
        for (puff in cloudPuffs) {
            val driftX = ((puff.x + engine.shaderTime * 0.012f * puff.speed) % 1.4f) - 0.2f
            val center = Offset(size.width * driftX, size.height * (puff.y - scrollDim * 0.16f))
            val radius = size.width * puff.radiusRatio
            val baseTint = lerp(cur.cloudDark, cur.cloudLight, puff.highlight)
            val tint = if (flash > 0.02f) lerp(baseTint, Color(0xFFD4E3FF), (flash * 0.6f).coerceIn(0f, 0.7f)) else baseTint

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        tint.copy(alpha = (puff.alpha * cloudAlphaScale).coerceIn(0f, 0.85f)),
                        cur.cloudDark.copy(alpha = (puff.alpha * cloudAlphaScale * 0.4f).coerceIn(0f, 0.6f)),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }

        // 5. Draw offscreen FX bitmap only when FX are active
        if (engine.hasActiveFx()) {
            val fxBitmap = engine.renderOffscreenFx(
                viewWidthPx = size.width,
                viewHeightPx = size.height,
                density = density,
                scrollShiftNorm = scrollShiftNorm,
            )
            val fxImage = engine.cachedFxImageBitmap ?: fxBitmap.asImageBitmap()
            drawImage(
                image = fxImage,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(fxBitmap.width, fxBitmap.height),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                alpha = lerpFloat(1f, 0.46f, scrollDim),
            )
        }

        // 6. Tiled Bayer / Stipple dither overlay over the entire unified scene
        val overlayAlpha = (config.ditherStrength * 0.26f).coerceIn(0f, 0.34f)
        if (overlayAlpha > 0.01f) {
            drawRect(
                brush = ditherBrush,
                size = size,
                alpha = overlayAlpha,
                blendMode = BlendMode.Overlay,
            )
        }
    }
}

// ============================================================================
// UNIFIED ATMOSPHERE & OFFSCREEN FX SIMULATION ENGINE
// ============================================================================

@Stable
private class UnifiedSkyEngine(initialState: SkyAtmosphereState) {
    var targetState: SkyAtmosphereState = initialState
    var reducedMotion: Boolean = false

    var currentHour: Float = resolveInitialHour(initialState.timeSource)
        private set
    var shaderTime: Float = 0f
        private set
    var morningMist: Float = 0f
        private set
    var lightningFlash: Float = 0f
        private set
    var lightningPosX: Float = 0.5f
        private set
    var lightningPosY: Float = 0.16f
        private set

    var smoothed: AtmospherePalette = sampleAtmosphere(currentHour, initialState.weather, 0f, initialState.cloudCover)
        private set

    /** Monotonic counter incremented whenever [fxBitmap] pixels are redrawn. */
    var fxVersion: Long = 0L
        private set

    var cachedFxImageBitmap: ImageBitmap? = null
        private set

    // Offscreen FX Bitmap & reusable Android Paints (allocated lazily only when FX appear)
    private var fxBitmap: Bitmap? = null
    private var fxCanvas: AndroidCanvas? = null
    private var simGeneration: Long = 0L
    private var lastFxSimGeneration: Long = -1L
    private var lastFxScrollShiftNorm: Float = Float.NaN

    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val paintBird = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = false
    }
    private val leafPath = Path()

    // FX particle pools & active phenomena
    private val birds = ArrayList<BirdAgent>(12)
    private val meteors = ArrayList<ShootingStar>(4)
    private val bolts = ArrayList<LightningBolt>(4)
    private val rainDrops = ArrayList<RainDrop>(95)
    private val snowFlakes = ArrayList<SnowFlake>(72)
    private val autumnLeaves = ArrayList<AutumnLeaf>(20)

    private var birdCooldown = 9.5f
    private var meteorCooldown = 8.5f
    private var lightningCooldown = 3.4f
    private var clockRefreshAccum = 0f

    init {
        initWeatherPools()
    }

    /** True only when offscreen FX need to be drawn and composited over the sky shader. */
    fun hasActiveFx(): Boolean {
        val weather = targetState.weather
        return bolts.isNotEmpty() ||
            meteors.isNotEmpty() ||
            birds.isNotEmpty() ||
            weather == SkyWeather.Rain ||
            weather == SkyWeather.Thunderstorm ||
            weather == SkyWeather.Snow ||
            weather == SkyWeather.Autumn
    }

    /**
     * Frame delay between VSYNC ticks:
     * - ~60 FPS only during brief active lightning/shooting star bursts
     * - ~30 FPS for rainfall
     * - ~24–30 FPS for calm Clear / Cloudy / Snow / Autumn skies
     */
    fun recommendedFrameGapMs(): Long {
        if (bolts.isNotEmpty() || meteors.isNotEmpty() || lightningFlash > 0.01f) {
            return 10L
        }
        return when (targetState.weather) {
            SkyWeather.Rain, SkyWeather.Thunderstorm -> 25L
            else -> 32L
        }
    }

    /** Immediately aligns palette and hour to [targetState] (used in reduced-motion mode). */
    fun snapToTarget() {
        currentHour = when (val src = targetState.timeSource) {
            SkyTimeSource.Clock -> SolarClockSync.currentLocalHour()
            is SkyTimeSource.AutoOrbit -> currentHour
            is SkyTimeSource.ManualHour -> wrapHour(src.hour)
        }
        val h = wrapHour(currentHour)
        morningMist = if (h in 5.5f..10.2f && targetState.weather == SkyWeather.Clear) 0.31f else 0f
        smoothed = sampleAtmosphere(currentHour, targetState.weather, morningMist, targetState.cloudCover)
        simGeneration++
    }

    fun step(dt: Float) {
        if (dt <= 0f) return
        shaderTime += dt
        simGeneration++

        // Advance time according to SkyTimeSource
        when (val src = targetState.timeSource) {
            SkyTimeSource.Clock -> {
                clockRefreshAccum += dt
                if (clockRefreshAccum >= 1f) {
                    clockRefreshAccum = 0f
                    currentHour = SolarClockSync.currentLocalHour()
                }
            }

            is SkyTimeSource.AutoOrbit -> {
                currentHour = wrapHour(currentHour + dt * src.hoursPerSecond)
            }

            is SkyTimeSource.ManualHour -> {
                currentHour = wrapHour(src.hour)
            }
        }

        // Autonomous Morning Mist breathing (05:30 - 10:12 on Clear mornings)
        val h = wrapHour(currentHour)
        val morningMistEligible = h in 5.5f..10.2f && targetState.weather == SkyWeather.Clear
        morningMist = if (morningMistEligible) {
            val wave = 0.5f + 0.5f * sin(shaderTime * 0.21f)
            lerpFloat(morningMist, wave * 0.62f, 1f - exp(-dt * 0.45f))
        } else {
            lerpFloat(morningMist, 0f, 1f - exp(-dt * 1.4f))
        }

        // Smoothly damp atmospheric palette
        val target = sampleAtmosphere(currentHour, targetState.weather, morningMist, targetState.cloudCover)
        val damp = 1f - exp(-dt * 5.0f)
        smoothed = lerpAtmosphere(smoothed, target, damp)

        // Autonomous Non-Overlapping Phenomenon Scheduler
        val weather = targetState.weather
        val birdsEligible = h in 6.5f..18.2f &&
            (weather == SkyWeather.Clear || weather == SkyWeather.Cloudy || weather == SkyWeather.Autumn)
        val meteorsEligible = (h > 19.5f || h < 4.8f) && weather == SkyWeather.Clear

        if (birdsEligible && meteors.isEmpty()) {
            birdCooldown -= dt
            if (birdCooldown <= 0f) {
                spawnBirdFlock()
                birdCooldown = sampleOrganicDelay(meanSec = 15.0f, minSec = 9.0f, maxSec = 26.0f)
            }
        }

        if (meteorsEligible && birds.isEmpty()) {
            meteorCooldown -= dt
            if (meteorCooldown <= 0f) {
                spawnShootingStar()
                meteorCooldown = if (Random.nextFloat() < 0.16f) {
                    1.1f + Random.nextFloat() * 1.8f
                } else {
                    sampleOrganicDelay(meanSec = 12.5f, minSec = 6.5f, maxSec = 24.0f)
                }
            }
        }

        if (weather == SkyWeather.Thunderstorm) {
            lightningCooldown -= dt
            if (lightningCooldown <= 0f) {
                triggerLightning(forceBolt = false)
                lightningCooldown = sampleOrganicDelay(meanSec = 4.6f, minSec = 2.2f, maxSec = 9.5f)
            }
        }

        // Advance active particle & phenomenon physics strictly during simulation ticks
        stepParticles(dt)
    }

    private fun stepParticles(dt: Float) {
        // 1. Lightning bolts & flash decay
        var activeBoltFlash = 0f
        var bi = bolts.size - 1
        while (bi >= 0) {
            val bolt = bolts[bi]
            bolt.life += dt
            if (bolt.life >= bolt.maxLife) {
                bolts.removeAt(bi)
                bi--
                continue
            }

            val t = bolt.life
            if (t < bolt.leaderDur) {
                val lp = t / max(bolt.leaderDur, 0.001f)
                bolt.leaderProgress = lp
                bolt.trunkEnergy = 0.34f + 0.26f * lp
                bolt.branchEnergy = 0.26f + 0.22f * lp
                activeBoltFlash = max(activeBoltFlash, 0.16f + 0.28f * lp)
            } else {
                bolt.leaderProgress = 1f
                val sinceReturn = t - bolt.leaderDur
                val mainPulse = exp(-sinceReturn * 19.0f)
                var restrikePulse = 0f
                if (bolt.hasRestrike && t >= bolt.restrike1) {
                    restrikePulse = max(restrikePulse, 0.84f * exp(-(t - bolt.restrike1) * 24.0f))
                }
                if (bolt.hasSecondRestrike && t >= bolt.restrike2) {
                    restrikePulse = max(restrikePulse, 0.62f * exp(-(t - bolt.restrike2) * 26.0f))
                }
                val plasmaCool = exp(-sinceReturn * 7.8f) * 0.30f

                bolt.trunkEnergy = (mainPulse + restrikePulse + plasmaCool).coerceIn(0f, 1.15f)
                bolt.branchEnergy = (exp(-sinceReturn * 25.0f) * 0.92f + restrikePulse * 0.22f).coerceIn(0f, 1f)
                activeBoltFlash = max(
                    activeBoltFlash,
                    (mainPulse * 1.05f + restrikePulse * 0.78f + plasmaCool * 0.45f).coerceIn(0f, 1f),
                )
            }
            bi--
        }

        lightningFlash = if (activeBoltFlash > 0.001f) {
            activeBoltFlash
        } else {
            max(0f, lightningFlash - dt * 5.5f)
        }

        // 2. Shooting stars
        var mi = meteors.size - 1
        while (mi >= 0) {
            val m = meteors[mi]
            m.life += dt
            val totalLife = m.burnDuration + m.afterglowDuration
            if (m.life >= totalLife) {
                meteors.removeAt(mi)
                mi--
                continue
            }
            if (m.life <= m.burnDuration) {
                val dragFactor = exp(-m.drag * dt)
                m.vx *= dragFactor
                m.vy *= dragFactor
                m.x += m.vx * dt
                m.y += m.vy * dt
                m.trailX.add(m.x)
                m.trailY.add(m.y)
                if (m.trailX.size > 26) {
                    m.trailX.removeAt(0)
                    m.trailY.removeAt(0)
                }
            }
            mi--
        }

        // 3. Birds
        var birdIdx = birds.size - 1
        while (birdIdx >= 0) {
            val b = birds[birdIdx]
            b.x += b.vx * dt
            b.glidePhase += dt * 1.3f
            b.y += (b.vy + sin(b.glidePhase) * 0.0025f) * dt
            b.flapPhase += dt * b.flapSpeed

            if ((b.vx > 0f && b.x > 1.1f) || (b.vx < 0f && b.x < -0.1f)) {
                birds.removeAt(birdIdx)
            }
            birdIdx--
        }

        // 4. Weather particles (only for the currently active weather)
        val weather = targetState.weather
        when (weather) {
            SkyWeather.Rain, SkyWeather.Thunderstorm -> {
                val heavy = weather == SkyWeather.Thunderstorm
                val intensity = targetState.precipitationIntensity.coerceIn(0.25f, 1f)
                val count = (rainDrops.size * (if (heavy) 1.0f else 0.65f) * intensity)
                    .roundToInt()
                    .coerceIn(20, rainDrops.size)
                val windX = if (heavy) -0.30f else -0.15f
                val speedMult = if (heavy) 1.38f else 1.0f

                for (i in 0 until count) {
                    val drop = rainDrops[i]
                    drop.x += windX * drop.speed * speedMult * dt
                    drop.y += drop.speed * speedMult * dt
                    if (drop.y > 1.05f) {
                        drop.y = -0.05f
                        drop.x = Random.nextFloat() * 1.25f
                    }
                    if (drop.x < -0.1f) drop.x += 1.2f
                }
            }

            SkyWeather.Snow -> {
                for (flake in snowFlakes) {
                    flake.phase += dt * flake.swayFreq
                    flake.y += flake.speedY * dt
                    flake.x += sin(flake.phase) * flake.swayAmp * dt
                    if (flake.y > 1.04f) {
                        flake.y = -0.04f
                        flake.x = Random.nextFloat()
                    }
                    if (flake.x < -0.04f) flake.x += 1.08f
                    if (flake.x > 1.04f) flake.x -= 1.08f
                }
            }

            SkyWeather.Autumn -> {
                for (leaf in autumnLeaves) {
                    leaf.wobblePhase += dt * leaf.wobbleFreq
                    leaf.y += leaf.speedY * dt
                    leaf.x += (leaf.speedX + sin(leaf.wobblePhase) * 0.035f) * dt
                    leaf.rotDeg += leaf.rotSpeedDeg * dt
                    if (leaf.y > 1.05f || leaf.x > 1.08f) {
                        leaf.y = -0.04f - Random.nextFloat() * 0.1f
                        leaf.x = Random.nextFloat() * 0.9f - 0.1f
                    }
                }
            }

            else -> Unit
        }
    }

    fun renderOffscreenFx(
        viewWidthPx: Float,
        viewHeightPx: Float,
        density: Float,
        scrollShiftNorm: Float,
    ): Bitmap {
        val logicalW = (viewWidthPx / max(density, 1f)).roundToInt().coerceIn(220, 460)
        val aspect = viewHeightPx / max(viewWidthPx, 1f)
        val logicalH = (logicalW * aspect).roundToInt().coerceIn(220, 960)

        var bmp = fxBitmap
        val sizeChanged = bmp == null || bmp.width != logicalW || bmp.height != logicalH
        val hasScrollDependentFx = bolts.isNotEmpty() || meteors.isNotEmpty() || birds.isNotEmpty()
        val scrollChanged = hasScrollDependentFx &&
            (lastFxScrollShiftNorm.isNaN() || abs(scrollShiftNorm - lastFxScrollShiftNorm) > 0.0005f)

        if (!sizeChanged && bmp != null && simGeneration == lastFxSimGeneration && !scrollChanged) {
            return bmp
        }

        if (sizeChanged || bmp == null) {
            bmp = Bitmap.createBitmap(logicalW, logicalH, Bitmap.Config.ARGB_8888)
            fxBitmap = bmp
            fxCanvas = AndroidCanvas(bmp)
            cachedFxImageBitmap = bmp.asImageBitmap()
        }

        // eraseColor increments Skia's native generationId so GPU texture updates reliably
        bmp.eraseColor(AndroidColor.TRANSPARENT)
        val canvas = fxCanvas ?: return bmp
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()

        // 1. Physically Accurate Lightning (Stepped Leader -> Return Stroke -> Dart Restrikes)
        for (i in 0 until bolts.size) {
            val bolt = bolts[i]
            val trunkEnergy = bolt.trunkEnergy
            val branchEnergy = bolt.branchEnergy
            val leaderProgress = bolt.leaderProgress

            if (!bolt.isSheetOnly && bolt.segments.isNotEmpty()) {
                val scrollY = scrollShiftNorm * 0.42f
                val originPxX = bolt.originX * w
                val originPxY = (max(0.02f, bolt.originY) - scrollY) * h
                val bloomR = (w * 0.26f).coerceAtLeast(8f)

                paintFill.shader = RadialGradient(
                    originPxX,
                    originPxY,
                    bloomR,
                    intArrayOf(
                        argbFloat(218, 232, 255, (trunkEnergy * 0.62f).coerceIn(0f, 0.75f)),
                        argbFloat(140, 166, 255, (trunkEnergy * 0.26f).coerceIn(0f, 0.35f)),
                        AndroidColor.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(originPxX, originPxY, bloomR, paintFill)
                paintFill.shader = null

                val isHot = trunkEnergy > 0.55f
                val auraR = if (isHot) 146 else 156
                val auraG = if (isHot) 178 else 134
                val auraB = if (isHot) 255 else 246
                val coreR = if (isHot) 248 else 212
                val coreG = if (isHot) 252 else 206
                val coreB = 255

                for (seg in bolt.segments) {
                    if (seg.appearAt > leaderProgress) continue
                    val segEnergy = if (seg.gen == 0) trunkEnergy else branchEnergy
                    if (segEnergy < 0.03f) continue

                    val x1 = seg.x1 * w
                    val y1 = (seg.y1 - scrollY) * h
                    val x2 = seg.x2 * w
                    val y2 = (seg.y2 - scrollY) * h
                    val baseW = (if (seg.gen == 0) 2.4f else if (seg.gen == 1) 1.35f else 0.78f) * seg.thickness

                    // Pass 1: Wide electric violet-blue ionization aura
                    paintStroke.shader = null
                    paintStroke.color = argbFloat(
                        auraR,
                        auraG,
                        auraB,
                        (segEnergy * if (seg.gen == 0) 0.44f else 0.26f).coerceIn(0f, 0.55f),
                    )
                    paintStroke.strokeWidth = baseW * 4.4f
                    canvas.drawLine(x1, y1, x2, y2, paintStroke)

                    // Pass 2: Mid plasma sheath
                    paintStroke.color = argbFloat(196, 222, 255, (segEnergy * 0.72f).coerceIn(0f, 0.85f))
                    paintStroke.strokeWidth = baseW * 1.9f
                    canvas.drawLine(x1, y1, x2, y2, paintStroke)

                    // Pass 3: Hot core
                    paintStroke.color = argbFloat(coreR, coreG, coreB, (segEnergy * 1.05f).coerceIn(0f, 1f))
                    paintStroke.strokeWidth = max(0.7f, baseW * 0.85f)
                    canvas.drawLine(x1, y1, x2, y2, paintStroke)
                }
            }
        }

        // 2. Physically Realistic Shooting Stars (Ablation Flare + Ionized Wake)
        for (i in 0 until meteors.size) {
            val m = meteors[i]
            val scrollY = scrollShiftNorm * 0.48f
            val isBurning = m.life <= m.burnDuration

            val headEnv = if (isBurning) {
                val p = (m.life / max(m.burnDuration, 0.001f)).coerceIn(0f, 1f)
                if (p < m.peakAt) {
                    (p / m.peakAt).pow(1.35f)
                } else {
                    (1f - (p - m.peakAt) / max(0.05f, 1f - m.peakAt)).coerceIn(0f, 1f).pow(0.72f)
                }
            } else {
                0f
            }

            val wakeEnv = if (isBurning) {
                0.28f + 0.72f * headEnv
            } else {
                (1f - (m.life - m.burnDuration) / max(m.afterglowDuration, 0.001f)).coerceIn(0f, 1f).pow(1.8f) * 0.55f
            }

            val count = m.trailX.size
            if (count >= 2) {
                val hx = m.trailX[count - 1] * w
                val hy = (m.trailY[count - 1] - scrollY) * h
                val tx = m.trailX[0] * w
                val ty = (m.trailY[0] - scrollY) * h

                if (abs(hx - tx) + abs(hy - ty) > 0.5f) {
                    paintStroke.shader = if (m.warmTint) {
                        LinearGradient(
                            hx,
                            hy,
                            tx,
                            ty,
                            intArrayOf(
                                argbFloat(255, 250, 236, (wakeEnv * m.brightness).coerceIn(0f, 1f)),
                                argbFloat(255, 214, 156, (wakeEnv * 0.65f * m.brightness).coerceIn(0f, 0.8f)),
                                argbFloat(186, 152, 224, (wakeEnv * 0.24f).coerceIn(0f, 0.35f)),
                                AndroidColor.TRANSPARENT,
                            ),
                            floatArrayOf(0f, 0.28f, 0.68f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    } else {
                        LinearGradient(
                            hx,
                            hy,
                            tx,
                            ty,
                            intArrayOf(
                                argbFloat(250, 254, 255, (wakeEnv * m.brightness).coerceIn(0f, 1f)),
                                argbFloat(182, 232, 255, (wakeEnv * 0.68f * m.brightness).coerceIn(0f, 0.82f)),
                                argbFloat(134, 174, 255, (wakeEnv * 0.22f).coerceIn(0f, 0.35f)),
                                AndroidColor.TRANSPARENT,
                            ),
                            floatArrayOf(0f, 0.25f, 0.65f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    }
                    paintStroke.strokeWidth = if (isBurning) 2.2f * (0.55f + 0.45f * headEnv) else 1.1f
                    canvas.drawLine(hx, hy, tx, ty, paintStroke)

                    if (isBurning && headEnv > 0.08f) {
                        val mx = lerpFloat(hx, tx, 0.55f)
                        val my = lerpFloat(hy, ty, 0.55f)
                        paintStroke.shader = LinearGradient(
                            hx,
                            hy,
                            mx,
                            my,
                            argbFloat(255, 255, 255, (headEnv * m.brightness).coerceIn(0f, 1f)),
                            AndroidColor.TRANSPARENT,
                            Shader.TileMode.CLAMP,
                        )
                        paintStroke.strokeWidth = 1.05f
                        canvas.drawLine(hx, hy, mx, my, paintStroke)

                        val flareR = ((2.4f + 2.6f * headEnv) * m.brightness).coerceAtLeast(1.5f)
                        paintFill.shader = RadialGradient(
                            hx,
                            hy,
                            flareR,
                            intArrayOf(
                                argbFloat(255, 255, 255, (headEnv * 1.1f).coerceIn(0f, 1f)),
                                if (m.warmTint) {
                                    argbFloat(255, 224, 178, (headEnv * 0.55f).coerceIn(0f, 0.7f))
                                } else {
                                    argbFloat(198, 236, 255, (headEnv * 0.58f).coerceIn(0f, 0.72f))
                                },
                                AndroidColor.TRANSPARENT,
                            ),
                            floatArrayOf(0f, 0.45f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                        canvas.drawCircle(hx, hy, flareR, paintFill)
                        paintFill.shader = null
                    }
                    paintStroke.shader = null
                }
            }
        }

        // 3. Very Small Pixel-Dot Birds (3-dot flapping cluster)
        if (birds.isNotEmpty()) {
            paintBird.color = argbFloat(22, 20, 38, 0.86f)
            for (i in 0 until birds.size) {
                val b = birds[i]
                val bx = (b.x * w).roundToInt().toFloat()
                val by = ((b.y - scrollShiftNorm * 0.72f) * h).roundToInt().toFloat()
                if (by in -12f..(h + 12f)) {
                    val dot = max(1.3f, 1.5f * b.size)
                    val flapSin = sin(b.flapPhase)
                    val wingY = if (flapSin > 0.32f) -dot else if (flapSin < -0.32f) dot else 0f

                    canvas.drawRect(bx - dot * 0.5f, by - dot * 0.5f, bx + dot * 0.5f, by + dot * 0.5f, paintBird)
                    canvas.drawRect(
                        bx - dot * 1.9f,
                        by + wingY - dot * 0.5f,
                        bx - dot * 0.8f,
                        by + wingY + dot * 0.4f,
                        paintBird,
                    )
                    canvas.drawRect(
                        bx + dot * 0.8f,
                        by + wingY - dot * 0.5f,
                        bx + dot * 1.9f,
                        by + wingY + dot * 0.4f,
                        paintBird,
                    )
                }
            }
        }

        // 4. Fine Translucent Wind-Slanted Rain Streaks
        val weather = targetState.weather
        if (weather == SkyWeather.Rain || weather == SkyWeather.Thunderstorm) {
            val heavy = weather == SkyWeather.Thunderstorm
            val intensity = targetState.precipitationIntensity.coerceIn(0.25f, 1f)
            val count = (rainDrops.size * (if (heavy) 1.0f else 0.65f) * intensity)
                .roundToInt()
                .coerceIn(20, rainDrops.size)
            val windX = if (heavy) -0.30f else -0.15f

            paintStroke.shader = null
            for (i in 0 until count) {
                val drop = rainDrops[i]
                val rx = drop.x * w
                val ry = drop.y * h
                val len = drop.len * (if (heavy) 1.15f else 1.0f)
                val alpha = (drop.alpha * (1f + lightningFlash * 0.65f)).coerceIn(0.06f, 0.60f)

                paintStroke.color = argbFloat(188, 220, 244, alpha)
                paintStroke.strokeWidth = lerpFloat(0.8f, 1.35f, drop.depth)
                canvas.drawLine(rx, ry, rx + windX * len * 0.85f, ry + len, paintStroke)
            }
        }

        // 5. Soft Tiny Multi-Depth Swaying Snowflakes
        if (weather == SkyWeather.Snow) {
            paintFill.shader = null
            for (flake in snowFlakes) {
                paintFill.color = argbFloat(232, 245, 255, flake.alpha)
                canvas.drawCircle(flake.x * w, flake.y * h, flake.r, paintFill)
            }
        }

        // 6. Sparse Very Small Muted Tumbling Autumn Leaves
        if (weather == SkyWeather.Autumn) {
            paintFill.shader = null
            for (leaf in autumnLeaves) {
                val lx = leaf.x * w
                val ly = leaf.y * h
                val s = leaf.size
                val flip = 0.42f + 0.58f * abs(cos(leaf.wobblePhase * 1.2f))
                val alpha = lerpFloat(0.54f, 0.86f, leaf.depth)

                paintFill.color = withAlpha(leaf.rgb, alpha)
                canvas.save()
                canvas.translate(lx, ly)
                canvas.rotate(leaf.rotDeg)
                canvas.scale(1f, flip)
                leafPath.reset()
                leafPath.moveTo(-s, 0f)
                leafPath.quadTo(0f, -s * 0.68f, s, 0f)
                leafPath.quadTo(0f, s * 0.68f, -s, 0f)
                canvas.drawPath(leafPath, paintFill)
                canvas.restore()
            }
        }

        lastFxSimGeneration = simGeneration
        lastFxScrollShiftNorm = scrollShiftNorm
        fxVersion++
        return bmp
    }

    private fun initWeatherPools() {
        rainDrops.clear()
        snowFlakes.clear()
        autumnLeaves.clear()

        repeat(95) {
            val depth = Random.nextFloat()
            rainDrops.add(
                RainDrop(
                    x = Random.nextFloat() * 1.25f,
                    y = Random.nextFloat(),
                    depth = depth,
                    speed = lerpFloat(0.85f, 1.55f, depth),
                    len = lerpFloat(8f, 21f, depth),
                    alpha = lerpFloat(0.12f, 0.34f, depth),
                ),
            )
        }

        repeat(72) {
            val depth = Random.nextFloat()
            snowFlakes.add(
                SnowFlake(
                    x = Random.nextFloat(),
                    y = Random.nextFloat(),
                    r = lerpFloat(0.85f, 2.15f, depth),
                    speedY = lerpFloat(0.038f, 0.095f, depth),
                    swayAmp = lerpFloat(0.012f, 0.036f, depth),
                    swayFreq = 0.8f + Random.nextFloat() * 1.6f,
                    phase = Random.nextFloat() * 2f * PI.toFloat(),
                    alpha = lerpFloat(0.42f, 0.86f, depth),
                ),
            )
        }

        val leafColors = intArrayOf(0xB45309, 0x9A3412, 0xC2410C, 0xA16207, 0x7C2D12)
        repeat(20) { i ->
            val depth = Random.nextFloat()
            autumnLeaves.add(
                AutumnLeaf(
                    x = Random.nextFloat(),
                    y = Random.nextFloat(),
                    size = lerpFloat(2.1f, 4.1f, depth),
                    speedY = lerpFloat(0.042f, 0.088f, depth),
                    speedX = lerpFloat(0.014f, 0.044f, depth),
                    rotDeg = Random.nextFloat() * 360f,
                    rotSpeedDeg = (Random.nextFloat() - 0.5f) * 126f,
                    wobblePhase = Random.nextFloat() * 2f * PI.toFloat(),
                    wobbleFreq = 1.3f + Random.nextFloat() * 1.9f,
                    depth = depth,
                    rgb = leafColors[i % leafColors.size],
                ),
            )
        }
    }

    private fun spawnBirdFlock() {
        val fromLeft = Random.nextFloat() > 0.45f
        val count = 4 + Random.nextInt(4)
        val baseY = 0.068f + Random.nextFloat() * 0.11f
        val baseSpeed = (0.046f + Random.nextFloat() * 0.026f) * (if (fromLeft) 1f else -1f)
        val startX = if (fromLeft) -0.05f else 1.05f

        for (i in 0 until count) {
            val spreadX = (i * 0.022f + Random.nextFloat() * 0.018f) * (if (fromLeft) -1f else 1f)
            val spreadY = (Random.nextFloat() - 0.5f) * 0.032f + (if (i % 2 == 0) -0.008f else 0.008f)
            birds.add(
                BirdAgent(
                    x = startX + spreadX,
                    y = (baseY + spreadY).coerceIn(0.045f, 0.21f),
                    vx = baseSpeed * (0.92f + Random.nextFloat() * 0.16f),
                    vy = (Random.nextFloat() - 0.5f) * 0.006f,
                    glidePhase = Random.nextFloat() * 2f * PI.toFloat(),
                    flapPhase = Random.nextFloat() * 2f * PI.toFloat(),
                    flapSpeed = 6.4f + Random.nextFloat() * 3.4f,
                    size = 0.72f + Random.nextFloat() * 0.38f,
                ),
            )
        }
    }

    private fun spawnShootingStar() {
        val fromLeft = Random.nextFloat() > 0.48f
        val x = if (fromLeft) (0.08f + Random.nextFloat() * 0.42f) else (0.50f + Random.nextFloat() * 0.42f)
        val y = 0.03f + Random.nextFloat() * 0.14f
        val pitchRad = (20f + Random.nextFloat() * 28f) * (PI.toFloat() / 180f)
        val angle = if (fromLeft) pitchRad else (PI.toFloat() - pitchRad)
        val speed = 0.72f + Random.nextFloat() * 0.52f
        val isBolide = Random.nextFloat() < 0.22f
        val warmTint = Random.nextFloat() < 0.30f

        val trailX = ArrayList<Float>(28).apply { add(x) }
        val trailY = ArrayList<Float>(28).apply { add(y) }

        meteors.add(
            ShootingStar(
                x = x,
                y = y,
                vx = cos(angle) * speed,
                vy = sin(angle) * speed * 0.66f,
                drag = 0.38f + Random.nextFloat() * 0.25f,
                life = 0f,
                burnDuration = if (isBolide) (0.48f + Random.nextFloat() * 0.24f) else (0.30f + Random.nextFloat() * 0.24f),
                afterglowDuration = if (isBolide) 0.46f else 0.26f,
                peakAt = 0.66f + Random.nextFloat() * 0.16f,
                brightness = if (isBolide) 1.15f else (0.72f + Random.nextFloat() * 0.28f),
                warmTint = warmTint,
                trailX = trailX,
                trailY = trailY,
            ),
        )
    }

    private fun generateLeaderChain(
        startX: Float,
        startY: Float,
        targetY: Float,
        baseAngle: Float,
        stepLen: Float,
        gen: Int,
        parentProgress: Float,
        outSegments: MutableList<BoltSegment>,
    ): Pair<Float, Float> {
        var cx = startX
        var cy = startY
        var angle = baseAngle
        val maxSteps = when (gen) {
            0 -> 34
            1 -> 15
            else -> 8
        }
        var steps = 0

        while (steps < maxSteps && cy < targetY && cx in 0.02f..0.98f) {
            val jitter = (Random.nextFloat() - 0.5f) * (if (gen == 0) 0.92f else 1.15f)
            val pullDown = (PI.toFloat() * 0.5f - angle) * (if (gen == 0) 0.26f else 0.14f)
            angle = (angle + jitter + pullDown).coerceIn(0.25f, PI.toFloat() - 0.25f)

            val len = stepLen * (0.68f + Random.nextFloat() * 0.68f)
            val nx = cx + cos(angle) * len * 0.62f
            val ny = cy + sin(angle) * len

            val segProgress = parentProgress + (steps.toFloat() / maxSteps) * (1f - parentProgress)
            val depthTaper = if (gen == 0) {
                lerpFloat(1.0f, 0.72f, steps.toFloat() / maxSteps)
            } else {
                lerpFloat(0.58f / gen, 0.16f / gen, steps.toFloat() / maxSteps)
            }

            outSegments.add(
                BoltSegment(
                    x1 = cx,
                    y1 = cy,
                    x2 = nx,
                    y2 = ny,
                    gen = gen,
                    appearAt = (segProgress * 0.88f).coerceIn(0f, 0.95f),
                    thickness = depthTaper,
                ),
            )

            val branchProb = when (gen) {
                0 -> if (steps in 3 until (maxSteps - 3)) 0.26f else 0.05f
                1 -> 0.20f
                else -> 0f
            }

            if (Random.nextFloat() < branchProb) {
                val side = if (Random.nextBoolean()) 1f else -1f
                val forkAngle = (angle + side * (0.38f + Random.nextFloat() * 0.52f))
                    .coerceIn(0.15f, PI.toFloat() - 0.15f)
                val forkTargetY = min(targetY + 0.04f, ny + (0.07f + Random.nextFloat() * 0.14f) / (gen + 1))
                generateLeaderChain(
                    startX = nx,
                    startY = ny,
                    targetY = forkTargetY,
                    baseAngle = forkAngle,
                    stepLen = stepLen * 0.78f,
                    gen = gen + 1,
                    parentProgress = segProgress,
                    outSegments = outSegments,
                )
            }

            cx = nx
            cy = ny
            steps++
        }

        return cx to cy
    }

    private fun triggerLightning(forceBolt: Boolean) {
        val isSheetOnly = !forceBolt && Random.nextFloat() < 0.28f
        val originX = 0.16f + Random.nextFloat() * 0.68f
        val originY = -0.02f + Random.nextFloat() * 0.05f
        val segments = ArrayList<BoltSegment>(48)
        var impactX = originX
        var impactY = 0.18f + Random.nextFloat() * 0.10f

        if (!isSheetOnly) {
            val targetY = 0.36f + Random.nextFloat() * 0.26f
            val initialAngle = PI.toFloat() * 0.5f + (Random.nextFloat() - 0.5f) * 0.42f
            val (ex, ey) = generateLeaderChain(originX, originY, targetY, initialAngle, 0.019f, 0, 0f, segments)
            impactX = ex
            impactY = ey
        }

        val leaderDur = if (isSheetOnly) 0.015f else (0.045f + Random.nextFloat() * 0.032f)
        val hasRestrike = Random.nextFloat() < 0.74f
        val hasSecondRestrike = hasRestrike && Random.nextFloat() < 0.38f
        val restrike1 = leaderDur + 0.095f + Random.nextFloat() * 0.055f
        val restrike2 = restrike1 + 0.085f + Random.nextFloat() * 0.055f
        val maxLife = (if (hasSecondRestrike) restrike2 else if (hasRestrike) restrike1 else leaderDur + 0.10f) + 0.19f

        bolts.add(
            LightningBolt(
                segments = segments,
                isSheetOnly = isSheetOnly,
                originX = originX,
                originY = originY,
                life = 0f,
                leaderDur = leaderDur,
                hasRestrike = hasRestrike,
                hasSecondRestrike = hasSecondRestrike,
                restrike1 = restrike1,
                restrike2 = restrike2,
                maxLife = maxLife,
            ),
        )

        lightningPosX = lerpFloat(originX, impactX, 0.35f)
        lightningPosY = if (isSheetOnly) {
            0.11f + Random.nextFloat() * 0.08f
        } else {
            lerpFloat(max(0.06f, originY), impactY, 0.32f)
        }
        lightningFlash = if (isSheetOnly) 0.65f else 0.28f
    }

    private fun resolveInitialHour(source: SkyTimeSource): Float = when (source) {
        SkyTimeSource.Clock -> SolarClockSync.currentLocalHour()
        is SkyTimeSource.AutoOrbit -> 16.75f
        is SkyTimeSource.ManualHour -> wrapHour(source.hour)
    }

    private fun sampleOrganicDelay(meanSec: Float, minSec: Float, maxSec: Float): Float {
        val u = max(0.001f, 1f - Random.nextFloat())
        return (-ln(u) * meanSec).coerceIn(minSec, maxSec)
    }
}

private class BirdAgent(
    var x: Float,
    var y: Float,
    val vx: Float,
    val vy: Float,
    var glidePhase: Float,
    var flapPhase: Float,
    val flapSpeed: Float,
    val size: Float,
)

private class ShootingStar(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    val drag: Float,
    var life: Float,
    val burnDuration: Float,
    val afterglowDuration: Float,
    val peakAt: Float,
    val brightness: Float,
    val warmTint: Boolean,
    val trailX: MutableList<Float>,
    val trailY: MutableList<Float>,
)

private class BoltSegment(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val gen: Int,
    val appearAt: Float,
    val thickness: Float,
)

private class LightningBolt(
    val segments: List<BoltSegment>,
    val isSheetOnly: Boolean,
    val originX: Float,
    val originY: Float,
    var life: Float,
    val leaderDur: Float,
    val hasRestrike: Boolean,
    val hasSecondRestrike: Boolean,
    val restrike1: Float,
    val restrike2: Float,
    val maxLife: Float,
    var trunkEnergy: Float = 0.34f,
    var branchEnergy: Float = 0.26f,
    var leaderProgress: Float = 0f,
)

private class RainDrop(
    var x: Float,
    var y: Float,
    val depth: Float,
    val speed: Float,
    val len: Float,
    val alpha: Float,
)

private class SnowFlake(
    var x: Float,
    var y: Float,
    val r: Float,
    val speedY: Float,
    val swayAmp: Float,
    val swayFreq: Float,
    var phase: Float,
    val alpha: Float,
)

private class AutumnLeaf(
    var x: Float,
    var y: Float,
    val size: Float,
    val speedY: Float,
    val speedX: Float,
    var rotDeg: Float,
    val rotSpeedDeg: Float,
    var wobblePhase: Float,
    val wobbleFreq: Float,
    val depth: Float,
    val rgb: Int,
)

// ============================================================================
// 24-HOUR & WEATHER PALETTES (FULL-PAGE TINT, NO BLACK CUTOFF)
// ============================================================================

@Immutable
private data class AtmospherePalette(
    val zenith: Color,
    val upper: Color,
    val mid: Color,
    val lowerTint: Color,
    val bottomTint: Color,
    val celestialColor: Color,
    val celestialIntensity: Float,
    val cloudLight: Color,
    val cloudDark: Color,
    val cloudCoverage: Float,
    val stormDarken: Float,
    val drizzleHaze: Float,
    val stars: Float,
    val raysScale: Float,
)

private data class TimeKeyframe(
    val hour: Float,
    val zenith: Color,
    val upper: Color,
    val mid: Color,
    val lowerTint: Color,
    val bottomTint: Color,
    val celestialColor: Color,
    val celestialIntensity: Float,
    val cloudLight: Color,
    val cloudDark: Color,
    val stars: Float,
    val raysScale: Float,
)

private data class WeatherTintPalette(
    val zenith: Color,
    val upper: Color,
    val mid: Color,
    val lowerTint: Color,
    val bottomTint: Color,
    val cloudLight: Color,
    val cloudDark: Color,
)

private val TIME_KEYFRAMES = listOf(
    // 01:00 — Midnight
    TimeKeyframe(
        hour = 1.0f,
        zenith = Color(0xFF071134),
        upper = Color(0xFF0C1B4D),
        mid = Color(0xFF132663),
        lowerTint = Color(0xFF0E1B47),
        bottomTint = Color(0xFF0A1435),
        celestialColor = Color(0xFFD9E7FF),
        celestialIntensity = 0.94f,
        cloudLight = Color(0xFF4963A3),
        cloudDark = Color(0xFF0D1A42),
        stars = 1.0f,
        raysScale = 0.0f,
    ),
    // 07:15 — Morning
    TimeKeyframe(
        hour = 7.25f,
        zenith = Color(0xFF2C60AD),
        upper = Color(0xFF5F8ECE),
        mid = Color(0xFFBFA2BF),
        lowerTint = Color(0xFF415170),
        bottomTint = Color(0xFF263552),
        celestialColor = Color(0xFFFFE5BC),
        celestialIntensity = 0.98f,
        cloudLight = Color(0xFFFFF4EA),
        cloudDark = Color(0xFF7B93BA),
        stars = 0.0f,
        raysScale = 0.72f,
    ),
    // 12:30 — Noon
    TimeKeyframe(
        hour = 12.5f,
        zenith = Color(0xFF0F52C4),
        upper = Color(0xFF2F82E6),
        mid = Color(0xFF6AB4F5),
        lowerTint = Color(0xFF295085),
        bottomTint = Color(0xFF19355C),
        celestialColor = Color(0xFFFFFDF2),
        celestialIntensity = 1.02f,
        cloudLight = Color(0xFFFFFFFF),
        cloudDark = Color(0xFF76AADF),
        stars = 0.0f,
        raysScale = 0.62f,
    ),
    // 16:45 — Afternoon
    TimeKeyframe(
        hour = 16.75f,
        zenith = Color(0xFF283D87),
        upper = Color(0xFF6E5491),
        mid = Color(0xFFCC7B6C),
        lowerTint = Color(0xFF523248),
        bottomTint = Color(0xFF2F1E36),
        celestialColor = Color(0xFFFFCB7E),
        celestialIntensity = 1.04f,
        cloudLight = Color(0xFFFFD9A8),
        cloudDark = Color(0xFF553A70),
        stars = 0.05f,
        raysScale = 0.85f,
    ),
    // 21:15 — Night
    TimeKeyframe(
        hour = 21.25f,
        zenith = Color(0xFF0A1C5C),
        upper = Color(0xFF122A7A),
        mid = Color(0xFF1A3891),
        lowerTint = Color(0xFF122561),
        bottomTint = Color(0xFF0C1945),
        celestialColor = Color(0xFFD6E7FF),
        celestialIntensity = 0.95f,
        cloudLight = Color(0xFF5072BD),
        cloudDark = Color(0xFF0F2057),
        stars = 0.94f,
        raysScale = 0.0f,
    ),
)

private val WEATHER_PALETTES = mapOf(
    SkyWeather.Cloudy to WeatherTintPalette(
        zenith = Color(0xFF3A4D66),
        upper = Color(0xFF566B87),
        mid = Color(0xFF788DA8),
        lowerTint = Color(0xFF36465C),
        bottomTint = Color(0xFF233042),
        cloudLight = Color(0xFFE2EBF4),
        cloudDark = Color(0xFF42546B),
    ),
    SkyWeather.Rain to WeatherTintPalette(
        zenith = Color(0xFF1E374C),
        upper = Color(0xFF2A4B63),
        mid = Color(0xFF3A5E75),
        lowerTint = Color(0xFF20384A),
        bottomTint = Color(0xFF162837),
        cloudLight = Color(0xFF8EA8BD),
        cloudDark = Color(0xFF1C3040),
    ),
    SkyWeather.Thunderstorm to WeatherTintPalette(
        zenith = Color(0xFF141D36),
        upper = Color(0xFF1F2B4D),
        mid = Color(0xFF2C3B61),
        lowerTint = Color(0xFF18233E),
        bottomTint = Color(0xFF11192E),
        cloudLight = Color(0xFF697BA6),
        cloudDark = Color(0xFF121A30),
    ),
    SkyWeather.Snow to WeatherTintPalette(
        zenith = Color(0xFF375370),
        upper = Color(0xFF567596),
        mid = Color(0xFF809EBB),
        lowerTint = Color(0xFF385069),
        bottomTint = Color(0xFF24374D),
        cloudLight = Color(0xFFEDF6FF),
        cloudDark = Color(0xFF536E8A),
    ),
    SkyWeather.Autumn to WeatherTintPalette(
        zenith = Color(0xFF31264A),
        upper = Color(0xFF6A414D),
        mid = Color(0xFFB56D48),
        lowerTint = Color(0xFF522F37),
        bottomTint = Color(0xFF321E28),
        cloudLight = Color(0xFFF2C496),
        cloudDark = Color(0xFF4A2B3D),
    ),
)

private fun sampleAtmosphere(
    hour: Float,
    weather: SkyWeather,
    morningMist: Float,
    cloudCoverOverride: Float?,
): AtmospherePalette {
    val h = wrapHour(hour)
    val n = TIME_KEYFRAMES.size
    var idxA = n - 1
    var idxB = 0
    for (i in 0 until n) {
        if (h >= TIME_KEYFRAMES[i].hour) {
            idxA = i
            idxB = (i + 1) % n
        }
    }
    val kfA = TIME_KEYFRAMES[idxA]
    val kfB = TIME_KEYFRAMES[idxB]
    var span = kfB.hour - kfA.hour
    if (span <= 0f) span += 24f
    var dist = h - kfA.hour
    if (dist < 0f) dist += 24f
    val t = (1f - cos((dist / span).coerceIn(0f, 1f) * PI.toFloat())) * 0.5f

    var zenith = lerp(kfA.zenith, kfB.zenith, t)
    var upper = lerp(kfA.upper, kfB.upper, t)
    var mid = lerp(kfA.mid, kfB.mid, t)
    var lowerTint = lerp(kfA.lowerTint, kfB.lowerTint, t)
    var bottomTint = lerp(kfA.bottomTint, kfB.bottomTint, t)
    val celestialColor = lerp(kfA.celestialColor, kfB.celestialColor, t)
    val baseCelIntensity = lerpFloat(kfA.celestialIntensity, kfB.celestialIntensity, t)
    var cloudLight = lerp(kfA.cloudLight, kfB.cloudLight, t)
    var cloudDark = lerp(kfA.cloudDark, kfB.cloudDark, t)
    val baseStars = lerpFloat(kfA.stars, kfB.stars, t)
    val baseRays = lerpFloat(kfA.raysScale, kfB.raysScale, t)

    val nightDim = lerpFloat(1.0f, 0.56f, baseStars.coerceIn(0f, 1f))
    val weatherPalette = WEATHER_PALETTES[weather]
    if (weatherPalette != null && weather.blend > 0f) {
        val b = weather.blend
        zenith = lerp(zenith, scaleColor(weatherPalette.zenith, nightDim), b)
        upper = lerp(upper, scaleColor(weatherPalette.upper, nightDim), b)
        mid = lerp(mid, scaleColor(weatherPalette.mid, nightDim), b)
        lowerTint = lerp(lowerTint, scaleColor(weatherPalette.lowerTint, nightDim), b)
        bottomTint = lerp(bottomTint, scaleColor(weatherPalette.bottomTint, nightDim), b)
        cloudLight = lerp(cloudLight, scaleColor(weatherPalette.cloudLight, nightDim), b)
        cloudDark = lerp(cloudDark, scaleColor(weatherPalette.cloudDark, nightDim), b)
    }

    val liveCloudBoost = cloudCoverOverride?.let { it * 0.95f } ?: weather.cloudBoost
    val cloudCoverage = (0.78f + liveCloudBoost + morningMist * 0.42f).coerceIn(0.4f, 2.0f)
    val stormDarken = when (weather) {
        SkyWeather.Thunderstorm -> 0.30f
        SkyWeather.Rain -> 0.14f
        else -> 0.0f
    }

    return AtmospherePalette(
        zenith = zenith,
        upper = upper,
        mid = mid,
        lowerTint = lowerTint,
        bottomTint = bottomTint,
        celestialColor = celestialColor,
        celestialIntensity = baseCelIntensity * weather.celestialMult,
        cloudLight = cloudLight,
        cloudDark = cloudDark,
        cloudCoverage = cloudCoverage,
        stormDarken = stormDarken,
        drizzleHaze = weather.haze + morningMist * 0.24f,
        stars = baseStars * weather.starMult * (1f - morningMist * 0.5f),
        raysScale = baseRays * weather.raysMult * (1f - morningMist * 0.35f),
    )
}

private fun lerpAtmosphere(a: AtmospherePalette, b: AtmospherePalette, t: Float): AtmospherePalette {
    val f = t.coerceIn(0f, 1f)
    return AtmospherePalette(
        zenith = lerp(a.zenith, b.zenith, f),
        upper = lerp(a.upper, b.upper, f),
        mid = lerp(a.mid, b.mid, f),
        lowerTint = lerp(a.lowerTint, b.lowerTint, f),
        bottomTint = lerp(a.bottomTint, b.bottomTint, f),
        celestialColor = lerp(a.celestialColor, b.celestialColor, f),
        celestialIntensity = lerpFloat(a.celestialIntensity, b.celestialIntensity, f),
        cloudLight = lerp(a.cloudLight, b.cloudLight, f),
        cloudDark = lerp(a.cloudDark, b.cloudDark, f),
        cloudCoverage = lerpFloat(a.cloudCoverage, b.cloudCoverage, f),
        stormDarken = lerpFloat(a.stormDarken, b.stormDarken, f),
        drizzleHaze = lerpFloat(a.drizzleHaze, b.drizzleHaze, f),
        stars = lerpFloat(a.stars, b.stars, f),
        raysScale = lerpFloat(a.raysScale, b.raysScale, f),
    )
}

// ============================================================================
// LEGACY API 26-32 DITHER TILE & STAR/CLOUD HELPERS
// ============================================================================

private fun createLegacyDitherTile(mode: SkyDitherMode, pixelScale: Int): ImageBitmap {
    val matrixSize = when (mode) {
        SkyDitherMode.Bayer8x8 -> 8
        SkyDitherMode.Bayer4x4 -> 4
        SkyDitherMode.StippleIgn -> 16
    }
    val texSize = matrixSize * pixelScale
    val bitmap = Bitmap.createBitmap(texSize, texSize, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(texSize * texSize)

    for (my in 0 until matrixSize) {
        for (mx in 0 until matrixSize) {
            val value = when (mode) {
                SkyDitherMode.Bayer8x8 -> BAYER_8X8[my * 8 + mx] / 63f
                SkyDitherMode.Bayer4x4 -> BAYER_4X4[my * 4 + mx] / 15f
                SkyDitherMode.StippleIgn -> {
                    val dot = mx * 0.06711056f + my * 0.00583715f
                    val f1 = dot - floor(dot)
                    val v = 52.9829189f * f1
                    v - floor(v)
                }
            }
            val gray = (value * 255f).roundToInt().coerceIn(0, 255)
            val argb = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray

            for (py in 0 until pixelScale) {
                val rowOffset = (my * pixelScale + py) * texSize + mx * pixelScale
                for (px in 0 until pixelScale) {
                    pixels[rowOffset + px] = argb
                }
            }
        }
    }

    bitmap.setPixels(pixels, 0, texSize, 0, 0, texSize, texSize)
    return bitmap.asImageBitmap()
}

private val BAYER_4X4 = intArrayOf(
    0, 8, 2, 10,
    12, 4, 14, 6,
    3, 11, 1, 9,
    15, 7, 13, 5,
)

private val BAYER_8X8 = intArrayOf(
    0, 32, 8, 40, 2, 34, 10, 42,
    48, 16, 56, 24, 50, 18, 58, 26,
    12, 44, 4, 36, 14, 46, 6, 38,
    60, 28, 52, 20, 62, 30, 54, 22,
    3, 35, 11, 43, 1, 33, 9, 41,
    51, 19, 59, 27, 49, 17, 57, 25,
    15, 47, 7, 39, 13, 45, 5, 37,
    63, 31, 55, 23, 61, 29, 53, 21,
)

private data class LegacyStar(
    val x: Float,
    val y: Float,
    val radiusDp: Float,
    val speed: Float,
    val phase: Float,
)

private data class LegacyCloud(
    val x: Float,
    val y: Float,
    val radiusRatio: Float,
    val speed: Float,
    val highlight: Float,
    val alpha: Float,
)

private fun generateLegacyStars(count: Int): List<LegacyStar> = List(count) { i ->
    val s1 = fractHash(i * 12.9898f + 78.233f)
    val s2 = fractHash(i * 39.346f + 11.135f)
    val s3 = fractHash(i * 73.156f + 52.235f)
    LegacyStar(
        x = s1,
        y = 0.04f + s2 * 0.56f,
        radiusDp = 0.75f + s3 * 1.05f,
        speed = 1.4f + s3 * 2.6f,
        phase = s1 * 2f * PI.toFloat(),
    )
}

private fun generateLegacyClouds(count: Int): List<LegacyCloud> = List(count) { i ->
    val s1 = fractHash(i * 19.19f + 3.71f)
    val s2 = fractHash(i * 47.23f + 9.13f)
    val s3 = fractHash(i * 91.77f + 27.41f)
    LegacyCloud(
        x = s1 * 1.2f,
        y = 0.14f + s2 * 0.54f,
        radiusRatio = 0.28f + s3 * 0.24f,
        speed = 0.6f + s3 * 0.9f,
        highlight = 0.35f + s2 * 0.55f,
        alpha = 0.34f + s1 * 0.30f,
    )
}

// ============================================================================
// MATH & COLOR UTILITIES
// ============================================================================

private fun wrapHour(hour: Float): Float = ((hour % 24f) + 24f) % 24f

private fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun scaleColor(color: Color, factor: Float): Color = Color(
    red = (color.red * factor).coerceIn(0f, 1f),
    green = (color.green * factor).coerceIn(0f, 1f),
    blue = (color.blue * factor).coerceIn(0f, 1f),
    alpha = color.alpha,
)

private fun argbFloat(r: Int, g: Int, b: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
    return AndroidColor.argb(a, r, g, b)
}

private fun withAlpha(rgb: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
    return (a shl 24) or (rgb and 0x00FFFFFF)
}

private fun fractHash(seed: Float): Float {
    val v = sin(seed) * 43758.547f
    return v - floor(v)
}
