package com.abhishek.ame.music.ui.onboarding

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhishek.ame.music.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * App integration wrapper bridging [MainActivity] state into [AmeOnboardingScreen].
 */
@Composable
fun OnboardingScreen(
    signedIn: Boolean,
    initialName: String,
    onNameChosen: (String) -> Unit,
    onSignIn: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
    darkTheme: Boolean = isSystemInDarkTheme(),
    isSigningIn: Boolean = false,
    paused: Boolean = false,
) {
    val currentOnFinish by rememberUpdatedState(onFinish)
    var authLaunched by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(signedIn, authLaunched) {
        if (signedIn && authLaunched) {
            currentOnFinish()
        }
    }

    AmeOnboardingScreen(
        modifier = modifier,
        darkTheme = darkTheme,
        initialName = initialName,
        isSigningIn = isSigningIn,
        paused = paused,
        onNameChosen = onNameChosen,
        onGoogleSignInClick = { chosenName, _ ->
            if (chosenName.isNotBlank()) onNameChosen(chosenName)
            if (signedIn) {
                onFinish()
            } else {
                authLaunched = true
                onSignIn()
            }
        },
        onSkipClick = { chosenName, _ ->
            if (chosenName.isNotBlank()) onNameChosen(chosenName)
            onFinish()
        },
    )
}

private const val MIN_AGE = 13
private const val MAX_AGE = 99
private const val NAME_LIMIT = 40
private const val FLOW_SPEED_RATE = 1.2f

// Exact FocusBlurResolve curve & timing
private const val FOCUS_BLUR_DURATION_MS = 760
private val FocusBlurEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

// ============================================================================
// EXACT 1:1 AGSL PORT OF FERALUI SKY FRAGMENT SHADER
// ============================================================================
private const val FERALUI_SKY_AGSL = """
uniform float2 u_res;
uniform float  u_t;
uniform float3 u_main;
uniform float3 u_low;
uniform float3 u_mid;
uniform float3 u_high;
uniform float  u_wind;         // SWIRL / 100.0 * 0.36
uniform float  u_warp;         // DISTORTION / 100.0 * 0.47
uniform float  u_nscale;       // 0.35 + SCALE / 100.0 * 1.15
uniform float2 u_dirv;         // (cos, sin) of direction quarter-turn
uniform float  u_grainOpacity; // GRAIN / 200.0 (overlay film grain)
uniform float  u_pageOffset;   // subtle camera parallax across onboarding steps
uniform shader u_noise;        // 256x256 REPEAT BitmapShader (RG: uniform, B: triangular grain)

const float FBM_STRENGTH   = 0.912;
const float BLUR_RADIUS    = 1.2673;
const float ZOOM           = 0.3971;
const float GRAIN_SCALE    = 2.5;
const float GRAIN_STRENGTH = 0.014;

float3 burn(float3 base, float3 blend, float op) {
    return max(base + blend - float3(1.0), float3(0.0)) * op + base * (1.0 - op);
}

float rand2(float2 n) {
    return fract(sin(dot(n, float2(12.9898, 4.1414))) * 43758.5453);
}

float noise2(float2 p) {
    float2 ip = floor(p);
    float2 u = fract(p);
    u = u * u * (3.0 - 2.0 * u);
    float m = mix(
        mix(rand2(ip), rand2(ip + float2(1.0, 0.0)), u.x),
        mix(rand2(ip + float2(0.0, 1.0)), rand2(ip + float2(1.0, 1.0)), u.x),
        u.y
    );
    return m * m;
}

float fbm4(float2 x) {
    float v = 0.0;
    float a = 0.5;
    float2 shift = float2(100.0);
    // cos(0.5) = 0.87758256, sin(0.5) = 0.47942554
    float2x2 rot = float2x2(0.87758256, 0.47942554, -0.47942554, 0.87758256);
    for (int i = 0; i < 4; i++) {
        v += a * noise2(x);
        x = rot * x * 2.0 + shift;
        a *= 0.5;
    }
    return v;
}

float4 permute4(float4 x) {
    return mod((x * 34.0 + 1.0) * x, 289.0);
}

float4 tisqrt(float4 r) {
    return 1.79284291400159 - 0.85373472095314 * r;
}

float3 fade3(float3 t) {
    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
}

float cnoise(float3 P) {
    float3 Pi0 = floor(P);
    float3 Pi1 = Pi0 + float3(1.0);
    Pi0 = mod(Pi0, 289.0);
    Pi1 = mod(Pi1, 289.0);
    float3 Pf0 = fract(P);
    float3 Pf1 = Pf0 - float3(1.0);

    float4 ix = float4(Pi0.x, Pi1.x, Pi0.x, Pi1.x);
    float4 iy = float4(Pi0.y, Pi0.y, Pi1.y, Pi1.y);
    float4 iz0 = float4(Pi0.z);
    float4 iz1 = float4(Pi1.z);

    float4 ixy = permute4(permute4(ix) + iy);
    float4 ixy0 = permute4(ixy + iz0);
    float4 ixy1 = permute4(ixy + iz1);

    float4 gx0 = ixy0 / 7.0;
    float4 gy0 = fract(floor(gx0) / 7.0) - 0.5;
    gx0 = fract(gx0);
    float4 gz0 = float4(0.5) - abs(gx0) - abs(gy0);
    float4 sz0 = step(gz0, float4(0.0));
    gx0 -= sz0 * (step(float4(0.0), gx0) - 0.5);
    gy0 -= sz0 * (step(float4(0.0), gy0) - 0.5);

    float4 gx1 = ixy1 / 7.0;
    float4 gy1 = fract(floor(gx1) / 7.0) - 0.5;
    gx1 = fract(gx1);
    float4 gz1 = float4(0.5) - abs(gx1) - abs(gy1);
    float4 sz1 = step(gz1, float4(0.0));
    gx1 -= sz1 * (step(float4(0.0), gx1) - 0.5);
    gy1 -= sz1 * (step(float4(0.0), gy1) - 0.5);

    float3 g000 = float3(gx0.x, gy0.x, gz0.x);
    float3 g100 = float3(gx0.y, gy0.y, gz0.y);
    float3 g010 = float3(gx0.z, gy0.z, gz0.z);
    float3 g110 = float3(gx0.w, gy0.w, gz0.w);
    float3 g001 = float3(gx1.x, gy1.x, gz1.x);
    float3 g101 = float3(gx1.y, gy1.y, gz1.y);
    float3 g011 = float3(gx1.z, gy1.z, gz1.z);
    float3 g111 = float3(gx1.w, gy1.w, gz1.w);

    float4 n0 = tisqrt(float4(dot(g000, g000), dot(g010, g010), dot(g100, g100), dot(g110, g110)));
    g000 *= n0.x; g010 *= n0.y; g100 *= n0.z; g110 *= n0.w;

    float4 n1 = tisqrt(float4(dot(g001, g001), dot(g011, g011), dot(g101, g101), dot(g111, g111)));
    g001 *= n1.x; g011 *= n1.y; g101 *= n1.z; g111 *= n1.w;

    float n000 = dot(g000, Pf0);
    float n100 = dot(g100, float3(Pf1.x, Pf0.y, Pf0.z));
    float n010 = dot(g010, float3(Pf0.x, Pf1.y, Pf0.z));
    float n110 = dot(g110, float3(Pf1.x, Pf1.y, Pf0.z));
    float n001 = dot(g001, float3(Pf0.x, Pf0.y, Pf1.z));
    float n101 = dot(g101, float3(Pf1.x, Pf0.y, Pf1.z));
    float n011 = dot(g011, float3(Pf0.x, Pf1.y, Pf1.z));
    float n111 = dot(g111, Pf1);

    float3 fx = fade3(Pf0);
    float4 nz = mix(float4(n000, n100, n010, n110), float4(n001, n101, n011, n111), fx.z);
    float2 ny = mix(nz.xy, nz.zw, fx.y);
    return 2.2 * mix(ny.x, ny.y, fx.x);
}

float sampleNoiseGrain(float2 texUv, float xf) {
    float r = float(u_noise.eval(texUv * 256.0).r) - 0.5;
    float g = float(u_noise.eval(float2(texUv.x, 1.0 - texUv.y) * 256.0).g) - 0.5;
    return mix(r, g, xf) * GRAIN_STRENGTH;
}

float overlayChannel(float base, float blend) {
    return base < 0.5
        ? (2.0 * base * blend)
        : (1.0 - 2.0 * (1.0 - base) * (1.0 - blend));
}

half4 main(float2 fragCoord) {
    float2 safeRes = max(u_res, float2(1.0, 1.0));
    // AGSL runs top-down; flip Y to match WebGL bottom-up gl_FragCoord
    float2 fc = float2(fragCoord.x, safeRes.y - fragCoord.y);
    float2 st = fc / safeRes - 0.5;
    st.x *= safeRes.x / safeRes.y;
    st = float2x2(u_dirv.x, u_dirv.y, -u_dirv.y, u_dirv.x) * st;

    // Gentle onboarding camera parallax (zero offset on welcome page)
    st += float2(u_pageOffset * 0.10, u_pageOffset * 0.03);

    float time = u_t * 0.85;
    float2 uv = st * (1.0 / (2.0 * ZOOM)) + 0.5;

    float noiseX = cnoise(float3(uv * u_nscale + float2(0.0, 74.8572), time * 0.3));
    float noiseY = cnoise(float3(uv * u_nscale + float2(203.91282, 10.0), time * 0.3));
    uv += float2(noiseX * 2.0, noiseY) * u_warp;

    float noiseA = cnoise(float3(uv * 18.0 + float2(344.91282, 0.0), time * 0.3))
                 + cnoise(float3(uv * 39.6 + float2(723.937, 0.0), time * 0.4)) * 0.5;
    uv += noiseA * 0.02;
    uv.y -= 0.09;

    float xf = (sin(time) + 1.0) * 0.5;
    float2 texUv = uv * GRAIN_SCALE;
    float d0 = sampleNoiseGrain(texUv, xf);
    texUv += float2(63.861, 368.937);
    float d1 = sampleNoiseGrain(texUv, xf);
    texUv += float2(453.163, 1649.808);
    float d3 = sampleNoiseGrain(texUv, xf);

    uv += d0;
    float2 stF = uv * u_nscale;
    float2 q = float2(fbm4(stF * 0.5 + u_wind * time));
    float2 r = float2(
        fbm4(stF + q + float2(0.3, 9.2) + 0.15 * time),
        fbm4(stF + q + float2(8.3, 0.8) + 0.126 * time)
    );
    float fv = fbm4(stF + r - q);
    float full = (fv + 0.6 * fv * fv + 0.7 * fv + 0.5) * 0.5;
    full = pow(max(full, 1e-5), 0.55) * FBM_STRENGTH;

    float blurR = BLUR_RADIUS * 1.5;

    float2 uvA = uv + float2((full - 0.5) * 1.2) + float2(0.0, 0.025) + d0;
    float snA = noise2(uvA * 2.0 + float2(0.0, time * 0.5)) * 3.0;
    float lA = pow(max(smoothstep(snA - 1.2 * blurR, snA + 1.2 * blurR, (uvA.y - 0.5) * 5.0 + 0.5), 1e-5), 0.8);

    float2 uvB = uv + float2((full - 0.5) * 0.85) + float2(0.0, 0.025) + d1;
    float snB = noise2(uvB * 4.0 + float2(293.0, time)) * 2.8;
    float lB = pow(max(smoothstep(snB - 0.9 * blurR, snB + 0.9 * blurR, (uvB.y - 0.6) * 5.0 + 0.5), 1e-5), 0.9);

    float2 uvC = uv + float2((full - 0.5) * 1.1) + d3;
    float snC = noise2(uvC * 6.0 + float2(153.0, time * 1.2)) * 2.6;
    float lC = smoothstep(snC - 0.7 * blurR, snC + 0.7 * blurR, (uvC.y - 0.9) * 6.0 + 0.5);

    float3 col = burn(u_main, u_low, 1.0 - lA);
    col = burn(col, mix(u_main, u_mid, 1.0 - lB), lA);
    col = mix(col, mix(u_main, u_high, 1.0 - lC), lA * lB);

    // Exact CSS mix-blend-mode: overlay film grain (Blue sky: 4/200, Ink sky: 10/200)
    if (u_grainOpacity > 0.0) {
        float gVal = float(u_noise.eval(fragCoord).b);
        float3 grained = float3(
            overlayChannel(col.r, gVal),
            overlayChannel(col.g, gVal),
            overlayChannel(col.b, gVal)
        );
        col = mix(col, grained, u_grainOpacity);
    }

    return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
}
"""

// ============================================================================
// FERALUI SKY PRESETS & DESIGN TOKENS (LIGHT: Blue sky | DARK: Ink sky)
// ============================================================================
@Immutable
data class SkyShaderPreset(
    val main: Color,
    val low: Color,
    val mid: Color,
    val high: Color,
    val speed: Float,
    val startT: Float,
    val scale: Float,
    val distortion: Float,
    val swirl: Float,
    val direction: Int = 0,
    val grain: Float,
) {
    val nScale: Float get() = 0.35f + (scale / 100f) * 1.15f
    val warp: Float get() = (distortion / 100f) * 0.47f
    val wind: Float get() = (swirl / 100f) * 0.36f
    val grainOpacity: Float get() = grain / 200f
}

val BlueSkyPreset = SkyShaderPreset(
    main = Color(0xFFB3D9FF),
    low = Color(0xFF6699E6),
    mid = Color(0xFF80B3FF),
    high = Color(0xFFE6F2FF),
    speed = 22f,
    startT = 49.18266f,
    scale = 45f,
    distortion = 50f,
    swirl = 40f,
    direction = 0,
    grain = 4f,
)

val InkSkyPreset = SkyShaderPreset(
    main = Color(0xFFC4C6C9),
    low = Color(0xFF55585E),
    mid = Color(0xFF8E9094),
    high = Color(0xFFF2F2F0),
    speed = 24f,
    startT = 51.81908f,
    scale = 48f,
    distortion = 58f,
    swirl = 44f,
    direction = 0,
    grain = 10f,
)

@Immutable
private data class AmeOnboardingColors(
    val fgPrimary: Color,
    val fgSecondary: Color,
    val fgMuted: Color,
    val glassBg: Color,
    val glassBorder: Color,
    val glassFocusBorder: Color,
    val ctaBg: Color,
    val ctaFg: Color,
    val googleBg: Color,
    val googleBorder: Color,
    val googleFg: Color,
    val tickMajor: Color,
    val tickMinor: Color,
    val needle: Color,
    val error: Color,
    val scrimColors: List<Color>,
    val fallbackGradient: List<Color>,
    val skyPreset: SkyShaderPreset,
)

private val LightBlueSkyColors = AmeOnboardingColors(
    fgPrimary = Color(0xFF0B162C),
    fgSecondary = Color(0xA80B162C),
    fgMuted = Color(0x750B162C),
    glassBg = Color(0xC7FFFFFF),
    glassBorder = Color(0xE6FFFFFF),
    glassFocusBorder = Color(0x660B162C),
    ctaBg = Color(0xFF0B162C),
    ctaFg = Color(0xFFFFFFFF),
    googleBg = Color(0xDBFFFFFF),
    googleBorder = Color(0xF2FFFFFF),
    googleFg = Color(0xFF0B162C),
    tickMajor = Color(0x780B162C),
    tickMinor = Color(0x300B162C),
    needle = Color(0xFF0B162C),
    error = Color(0xFFB91C1C),
    scrimColors = listOf(
        Color(0x14FFFFFF),
        Color(0x00FFFFFF),
        Color(0x1A0B162C),
    ),
    fallbackGradient = listOf(
        Color(0xFFE6F2FF),
        Color(0xFFB3D9FF),
        Color(0xFF80B3FF),
        Color(0xFF6699E6),
    ),
    skyPreset = BlueSkyPreset,
)

private val DarkInkSkyColors = AmeOnboardingColors(
    fgPrimary = Color(0xFFF5F6F8),
    fgSecondary = Color(0xB8F5F6F8),
    fgMuted = Color(0x7AF5F6F8),
    glassBg = Color(0x9E101218),
    glassBorder = Color(0x2BF2F2F0),
    glassFocusBorder = Color(0x7AF2F2F0),
    ctaBg = Color(0xFFF2F2F0),
    ctaFg = Color(0xFF111318),
    googleBg = Color(0xB3101218),
    googleBorder = Color(0x30F2F2F0),
    googleFg = Color(0xFFF5F6F8),
    tickMajor = Color(0x94F5F6F8),
    tickMinor = Color(0x3DF5F6F8),
    needle = Color(0xFFF2F2F0),
    error = Color(0xFFFF9494),
    scrimColors = listOf(
        Color(0x470C0E13),
        Color(0x380C0E13),
        Color(0x660C0E13),
    ),
    fallbackGradient = listOf(
        Color(0xFFF2F2F0),
        Color(0xFFC4C6C9),
        Color(0xFF8E9094),
        Color(0xFF55585E),
    ),
    skyPreset = InkSkyPreset,
)

// ============================================================================
// NATIVE ANDROID HAPTICS HELPER
// ============================================================================
private class AmeHaptics(private val view: View) {
    fun tick() {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun lightImpact() {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    fun mediumImpact() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }

    fun error() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.performHapticFeedback(HapticFeedbackConstants.REJECT)
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }
}

@Composable
private fun rememberAmeHaptics(): AmeHaptics {
    val view = LocalView.current
    return remember(view) { AmeHaptics(view) }
}

// ============================================================================
// PUBLIC ENTRY COMPOSABLE
// ============================================================================
@Composable
fun AmeOnboardingScreen(
    modifier: Modifier = Modifier,
    darkTheme: Boolean = isSystemInDarkTheme(),
    initialName: String = "",
    isSigningIn: Boolean = false,
    paused: Boolean = false,
    onNameChosen: (name: String) -> Unit = {},
    onGoogleSignInClick: (name: String, age: Int) -> Unit,
    onSkipClick: (name: String, age: Int) -> Unit = { _, _ -> },
) {
    val colors = if (darkTheme) DarkInkSkyColors else LightBlueSkyColors
    val haptics = rememberAmeHaptics()
    val focusManager = LocalFocusManager.current

    var step by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf(initialName) }
    var age by rememberSaveable { mutableIntStateOf(21) }

    BackHandler(enabled = step > 0) {
        focusManager.clearFocus()
        haptics.lightImpact()
        step -= 1
    }

    val animatedPageOffset by animateFloatAsState(
        targetValue = step.toFloat(),
        animationSpec = spring(dampingRatio = 0.88f, stiffness = 220f),
        label = "shaderPageOffset",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } },
    ) {
        // 1. Exact FeralUI SkyGradient AGSL Shader Background (Zero-Recomposition Draw Phase)
        AmeSkyGradientBackground(
            preset = colors.skyPreset,
            fallbackColors = colors.fallbackGradient,
            pageOffset = animatedPageOffset,
            paused = paused,
            modifier = Modifier.fillMaxSize(),
        )

        // Subtle atmospheric readability veil (keeps typography razor-sharp over bright cloud crests)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(colors = colors.scrimColors)),
        )

        // 2. Foreground Content Shell
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Minimal Top Chrome (Left-aligned `ame` SVG on Page 1, Back Button on Pages 2 & 3 — No Dots)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 24.dp),
            ) {
                // Back Button (Pages 2 & 3)
                Box(modifier = Modifier.align(Alignment.CenterStart)) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = step > 0,
                        enter = fadeIn(tween(260)) + scaleIn(initialScale = 0.88f, animationSpec = tween(260)),
                        exit = fadeOut(tween(200)) + scaleOut(targetScale = 0.88f, animationSpec = tween(200)),
                    ) {
                        TactileGlassIconButton(
                            colors = colors,
                            contentDescription = stringResource(R.string.onboarding_back),
                            onClick = {
                                focusManager.clearFocus()
                                haptics.lightImpact()
                                if (step > 0) step -= 1
                            },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                contentDescription = null,
                                tint = colors.fgPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Left-Aligned `ame` SVG Wordmark (Welcome Step Only)
                Box(modifier = Modifier.align(Alignment.CenterStart)) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = step == 0,
                        enter = fadeIn(tween(300)),
                        exit = fadeOut(tween(200)),
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_logo),
                            contentDescription = stringResource(R.string.app_name),
                            contentScale = ContentScale.Fit,
                            colorFilter = ColorFilter.tint(colors.fgPrimary),
                            modifier = Modifier
                                .height(24.dp)
                                .width(64.5.dp),
                        )
                    }
                }
            }

            // 3. SwiftUI-Style Spring Step Transitions
            AnimatedContent(
                targetState = step,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                transitionSpec = {
                    val forward = targetState >= initialState
                    val slideSpec = spring<IntOffset>(
                        dampingRatio = 0.86f,
                        stiffness = 360f,
                    )
                    val fadeSpec = tween<Float>(durationMillis = 320, easing = FocusBlurEasing)

                    val enter = slideInHorizontally(slideSpec) { w -> if (forward) w / 4 else -w / 4 } +
                        fadeIn(fadeSpec) +
                        scaleIn(initialScale = 0.985f, animationSpec = fadeSpec)

                    val exit = slideOutHorizontally(slideSpec) { w -> if (forward) -w / 4 else w / 4 } +
                        fadeOut(tween(220)) +
                        scaleOut(targetScale = 0.985f, animationSpec = tween(220))

                    ContentTransform(enter, exit, sizeTransform = SizeTransform(clip = false))
                },
                label = "onboardingStepTransition",
            ) { currentStep ->
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 520.dp)
                            .padding(horizontal = 24.dp),
                    ) {
                        when (currentStep) {
                            0 -> WelcomeStep(
                                colors = colors,
                                onGetStarted = {
                                    haptics.mediumImpact()
                                    step = 1
                                },
                            )

                            1 -> ProfileStep(
                                colors = colors,
                                haptics = haptics,
                                name = name,
                                age = age,
                                onNameChange = { name = it.take(NAME_LIMIT) },
                                onAgeChange = { age = it.coerceIn(MIN_AGE, MAX_AGE) },
                                onContinue = {
                                    focusManager.clearFocus()
                                    val trimmed = name.trim()
                                    onNameChosen(trimmed)
                                    haptics.mediumImpact()
                                    step = 2
                                },
                            )

                            else -> GoogleLoginStep(
                                colors = colors,
                                name = name.trim(),
                                age = age,
                                isSigningIn = isSigningIn,
                                onEditProfile = {
                                    haptics.lightImpact()
                                    step = 1
                                },
                                onGoogleSignIn = {
                                    haptics.mediumImpact()
                                    onGoogleSignInClick(name.trim(), age)
                                },
                                onSkip = {
                                    haptics.lightImpact()
                                    onSkipClick(name.trim(), age)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// ONBOARDING STEPS + FOCUS BLUR TEXT + HAPTIC AGE RULER
// ============================================================================
@Composable
private fun FocusBlurResolve(
    delayMillis: Int = 0,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val blurDp = remember { Animatable(14f) }
    val alpha = remember { Animatable(0f) }
    val translationY = remember { Animatable(12f) }

    LaunchedEffect(Unit) {
        if (delayMillis > 0) delay(delayMillis.toLong())
        launch {
            blurDp.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = FOCUS_BLUR_DURATION_MS, easing = FocusBlurEasing),
            )
        }
        launch {
            alpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 540, easing = FocusBlurEasing),
            )
        }
        launch {
            translationY.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = FOCUS_BLUR_DURATION_MS, easing = FocusBlurEasing),
            )
        }
    }

    val currentBlur = blurDp.value
    Box(
        modifier = modifier
            .graphicsLayer {
                this.alpha = alpha.value
                this.translationY = translationY.value.dp.toPx()
            }
            .then(
                if (currentBlur > 0.08f) {
                    Modifier.blur(currentBlur.dp, edgeTreatment = BlurredEdgeTreatment.Unbounded)
                } else {
                    Modifier
                },
            ),
    ) {
        content()
    }
}

@Composable
private fun WelcomeStep(
    colors: AmeOnboardingColors,
    onGetStarted: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 24.dp),
    ) {
        Spacer(modifier = Modifier.weight(1f))

        FocusBlurResolve {
            Text(
                text = stringResource(R.string.onboarding_title),
                color = colors.fgPrimary,
                fontSize = 40.sp,
                lineHeight = 45.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1.3).sp,
                fontFamily = FontFamily.SansSerif,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        FocusBlurResolve(delayMillis = 90) {
            Text(
                text = "Lossless playback, word-synced lyrics, and synchronized Listen Together parties — framed inside live atmosphere.",
                color = colors.fgSecondary,
                fontSize = 16.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = (-0.2).sp,
            )
        }

        Spacer(modifier = Modifier.weight(0.55f))

        PrimaryPillButton(
            text = "Get started",
            colors = colors,
            showArrow = true,
            onClick = onGetStarted,
        )
    }
}

@Composable
private fun ProfileStep(
    colors: AmeOnboardingColors,
    haptics: AmeHaptics,
    name: String,
    age: Int,
    onNameChange: (String) -> Unit,
    onAgeChange: (Int) -> Unit,
    onContinue: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val shakeOffset = remember { Animatable(0f) }
    var showNameError by remember { mutableStateOf(false) }
    var isNameFocused by remember { mutableStateOf(false) }

    val validateAndContinue: () -> Unit = {
        if (name.isBlank()) {
            showNameError = true
            haptics.error()
            scope.launch {
                val pattern = listOf(-12f, 12f, -8f, 8f, -4f, 0f)
                for (target in pattern) {
                    shakeOffset.animateTo(target, tween(45))
                }
            }
        } else {
            showNameError = false
            onContinue()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 12.dp, bottom = 24.dp),
    ) {
        FocusBlurResolve {
            Text(
                text = stringResource(R.string.onboarding_name_prompt),
                color = colors.fgPrimary,
                fontSize = 32.sp,
                lineHeight = 37.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.9).sp,
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        FocusBlurResolve(delayMillis = 70) {
            Text(
                text = stringResource(R.string.onboarding_name_footer),
                color = colors.fgSecondary,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Name Input Pill
        val borderColor by animateColorAsState(
            targetValue = when {
                showNameError -> colors.error
                isNameFocused -> colors.glassFocusBorder
                else -> colors.glassBorder
            },
            animationSpec = tween(180),
            label = "nameBorder",
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
                .height(58.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(colors.glassBg)
                .border(1.2.dp, borderColor, RoundedCornerShape(18.dp))
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (name.isEmpty()) {
                    Text(
                        text = stringResource(R.string.onboarding_name_hint),
                        color = colors.fgMuted,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                BasicTextField(
                    value = name,
                    onValueChange = {
                        if (showNameError && it.isNotBlank()) showNameError = false
                        onNameChange(it)
                    },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = colors.fgPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    cursorBrush = SolidColor(colors.fgPrimary),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { validateAndContinue() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isNameFocused = it.isFocused },
                )
            }

            if (name.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable {
                            haptics.lightImpact()
                            onNameChange("")
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = colors.fgSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        AnimatedVisibility(visible = showNameError) {
            Text(
                text = "Please enter your name to continue",
                color = colors.error,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 6.dp, top = 6.dp),
            )
        }

        Spacer(modifier = Modifier.height(28.dp))

        // Age Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = "Your age",
                color = colors.fgSecondary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "$age",
                color = colors.fgPrimary,
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        HapticAgeRuler(
            colors = colors,
            haptics = haptics,
            selectedAge = age,
            onAgeChange = onAgeChange,
        )

        Spacer(modifier = Modifier.weight(1f))

        PrimaryPillButton(
            text = stringResource(R.string.onboarding_next),
            colors = colors,
            showArrow = true,
            onClick = validateAndContinue,
        )
    }
}

@Composable
private fun HapticAgeRuler(
    colors: AmeOnboardingColors,
    haptics: AmeHaptics,
    selectedAge: Int,
    onAgeChange: (Int) -> Unit,
) {
    val itemWidth = 18.dp
    val totalCount = MAX_AGE - MIN_AGE + 1
    val initialIndex = (selectedAge - MIN_AGE).coerceIn(0, totalCount - 1)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val snapFling = rememberSnapFlingBehavior(lazyListState = listState)
    val scope = rememberCoroutineScope()

    val centerAge by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
            val closest = layoutInfo.visibleItemsInfo.minByOrNull { item ->
                abs((item.offset + item.size / 2) - viewportCenter)
            }
            ((closest?.index ?: initialIndex) + MIN_AGE).coerceIn(MIN_AGE, MAX_AGE)
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { centerAge }
            .distinctUntilChanged()
            .collect { newAge ->
                if (newAge != selectedAge) {
                    haptics.tick()
                    onAgeChange(newAge)
                }
            }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(colors.glassBg)
            .border(1.dp, colors.glassBorder, RoundedCornerShape(20.dp)),
    ) {
        val sidePadding = ((maxWidth - itemWidth) / 2f).coerceAtLeast(0.dp)

        LazyRow(
            state = listState,
            flingBehavior = snapFling,
            contentPadding = PaddingValues(horizontal = sidePadding),
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(totalCount) { index ->
                val value = MIN_AGE + index
                val isTen = value % 10 == 0
                val isFive = value % 5 == 0
                val isSelected = value == centerAge

                Column(
                    modifier = Modifier
                        .width(itemWidth)
                        .height(92.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            scope.launch { listState.animateScrollToItem(index) }
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(if (isFive || isSelected) 2.2.dp else 1.4.dp)
                            .height(
                                when {
                                    isSelected -> 34.dp
                                    isTen -> 28.dp
                                    isFive -> 22.dp
                                    else -> 14.dp
                                },
                            )
                            .clip(CircleShape)
                            .background(
                                when {
                                    isSelected -> colors.needle
                                    isFive -> colors.tickMajor
                                    else -> colors.tickMinor
                                },
                            ),
                    )
                    if (isTen) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "$value",
                            color = if (isSelected) colors.fgPrimary else colors.fgMuted,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    } else {
                        Spacer(modifier = Modifier.height(21.dp))
                    }
                }
            }
        }

        // Crisp Center Needle
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .width(2.5.dp)
                .height(10.dp)
                .clip(CircleShape)
                .background(colors.needle),
        )
    }
}

@Composable
private fun GoogleLoginStep(
    colors: AmeOnboardingColors,
    name: String,
    age: Int,
    isSigningIn: Boolean,
    onEditProfile: () -> Unit,
    onGoogleSignIn: () -> Unit,
    onSkip: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 12.dp, bottom = 24.dp),
    ) {
        FocusBlurResolve {
            Text(
                text = stringResource(R.string.onboarding_connect_title),
                color = colors.fgPrimary,
                fontSize = 34.sp,
                lineHeight = 39.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1.0).sp,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        FocusBlurResolve(delayMillis = 80) {
            Text(
                text = stringResource(R.string.onboarding_connect_body),
                color = colors.fgSecondary,
                fontSize = 16.sp,
                lineHeight = 23.sp,
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Personalized Summary Pill
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(colors.glassBg)
                .border(1.dp, colors.glassBorder, CircleShape)
                .clickable(onClick = onEditProfile)
                .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${name.ifBlank { "Listener" }} · $age",
                color = colors.fgPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = null,
                tint = colors.fgSecondary,
                modifier = Modifier.size(15.dp),
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        GoogleAuthPillButton(
            colors = colors,
            isLoading = isSigningIn,
            onClick = onGoogleSignIn,
        )

        Spacer(modifier = Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(CircleShape)
                .clickable(onClick = onSkip),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.onboarding_skip_sign_in),
                color = colors.fgSecondary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

// ============================================================================
// FERALUI SKY SHADER BACKGROUND (API 33+ AGSL + <33 SMOOTH FALLBACK)
// ============================================================================
private fun createSkyNoiseBitmap(): Bitmap {
    val size = 256
    val pixels = IntArray(size * size)
    val rng = Random(4207)
    for (i in pixels.indices) {
        // R & G: uniform [0..255] matching FeralUI's WebGL u_noise texture
        val uniform = rng.nextInt(256)
        // B: triangular distribution matching FeralUI's 256x256 overlay film grain tile
        val grain = ((rng.nextFloat() + rng.nextFloat()) * 127.5f).roundToInt().coerceIn(0, 255)
        pixels[i] = (0xFF shl 24) or (uniform shl 16) or (uniform shl 8) or grain
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

/**
 * Reusable FeralUI SkyGradient background composable.
 */
@Composable
fun AmeSkyGradientBackground(
    preset: SkyShaderPreset,
    fallbackColors: List<Color>,
    modifier: Modifier = Modifier,
    pageOffset: Float = 0f,
    paused: Boolean = false,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember { RuntimeShader(FERALUI_SKY_AGSL) }
        val noiseShader = remember {
            BitmapShader(createSkyNoiseBitmap(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
        val paint = remember(shader, noiseShader) {
            shader.setInputBuffer("u_noise", noiseShader)
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.shader = shader
            }
        }

        val animMain by animateColorAsState(preset.main, tween(450), label = "skyMain")
        val animLow by animateColorAsState(preset.low, tween(450), label = "skyLow")
        val animMid by animateColorAsState(preset.mid, tween(450), label = "skyMid")
        val animHigh by animateColorAsState(preset.high, tween(450), label = "skyHigh")
        val animNScale by animateFloatAsState(preset.nScale, tween(450), label = "skyNScale")
        val animWarp by animateFloatAsState(preset.warp, tween(450), label = "skyWarp")
        val animWind by animateFloatAsState(preset.wind, tween(450), label = "skyWind")
        val animGrain by animateFloatAsState(preset.grainOpacity, tween(450), label = "skyGrain")

        val currentSpeed by rememberUpdatedState(preset.speed)
        val isPaused by rememberUpdatedState(paused)

        var skyTime by remember { mutableFloatStateOf(preset.startT) }

        LaunchedEffect(Unit) {
            var lastNanos = 0L
            while (true) {
                withFrameNanos { now ->
                    if (!isPaused && lastNanos != 0L && currentSpeed > 0f) {
                        val dtSec = min(0.05f, (now - lastNanos) / 1_000_000_000f)
                        val clampedSpeed = currentSpeed.coerceIn(0f, 100f) / 100f
                        skyTime += dtSec * clampedSpeed * FLOW_SPEED_RATE
                    }
                    lastNanos = now
                }
            }
        }

        val angle = (preset.direction % 4) * (PI / 2.0)
        val dirX = cos(angle).toFloat()
        val dirY = sin(angle).toFloat()

        Box(
            modifier = modifier.drawBehind {
                shader.setFloatUniform("u_res", size.width, size.height)
                shader.setFloatUniform("u_t", skyTime)
                shader.setFloatUniform("u_main", animMain.red, animMain.green, animMain.blue)
                shader.setFloatUniform("u_low", animLow.red, animLow.green, animLow.blue)
                shader.setFloatUniform("u_mid", animMid.red, animMid.green, animMid.blue)
                shader.setFloatUniform("u_high", animHigh.red, animHigh.green, animHigh.blue)
                shader.setFloatUniform("u_nscale", animNScale)
                shader.setFloatUniform("u_warp", animWarp)
                shader.setFloatUniform("u_wind", animWind)
                shader.setFloatUniform("u_dirv", dirX, dirY)
                shader.setFloatUniform("u_grainOpacity", animGrain)
                shader.setFloatUniform("u_pageOffset", pageOffset)

                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
                }
            },
        )
    } else {
        Box(
            modifier = modifier.background(
                Brush.verticalGradient(colors = fallbackColors),
            ),
        )
    }
}

// ============================================================================
// TACTILE BUTTONS & NATIVE GOOGLE VECTOR MARK
// ============================================================================
@Composable
private fun PrimaryPillButton(
    text: String,
    colors: AmeOnboardingColors,
    showArrow: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.968f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "ctaPressScale",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(colors.ctaBg)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = colors.ctaFg,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = (-0.15).sp,
        )
        if (showArrow) {
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.ctaFg,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun GoogleAuthPillButton(
    colors: AmeOnboardingColors,
    isLoading: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !isLoading) 0.968f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "googlePressScale",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(colors.googleBg)
            .border(1.dp, colors.googleBorder, CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !isLoading,
                role = Role.Button,
                onClick = onClick,
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                color = colors.googleFg,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Signing in…",
                color = colors.googleFg,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        } else {
            GoogleLogoMark(modifier = Modifier.size(19.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "Continue with Google",
                color = colors.googleFg,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = (-0.15).sp,
            )
        }
    }
}

@Composable
private fun TactileGlassIconButton(
    colors: AmeOnboardingColors,
    contentDescription: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "backBtnScale",
    )

    Box(
        modifier = Modifier
            .size(38.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(colors.glassBg)
            .border(1.dp, colors.glassBorder, CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}

/**
 * Pure Compose Canvas Google "G" mark — crisp at any DPI, zero XML drawable dependency.
 */
@Composable
private fun GoogleLogoMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.21f
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Butt)

        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 105f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 145f,
            sweepAngle = 70f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 45f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -6f,
            sweepAngle = 54f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        drawRoundRect(
            color = Color(0xFF4285F4),
            topLeft = Offset(size.width * 0.50f, size.height * 0.50f - strokeWidth * 0.5f),
            size = Size(size.width * 0.49f, strokeWidth),
            cornerRadius = CornerRadius(strokeWidth * 0.15f, strokeWidth * 0.15f),
        )
    }
}

@Preview(name = "ame Onboarding — Light (Blue sky)", showSystemUi = true)
@Composable
private fun AmeOnboardingLightPreview() {
    AmeOnboardingScreen(
        darkTheme = false,
        onGoogleSignInClick = { _, _ -> },
    )
}

@Preview(name = "ame Onboarding — Dark (Ink sky)", showSystemUi = true)
@Composable
private fun AmeOnboardingDarkPreview() {
    AmeOnboardingScreen(
        darkTheme = true,
        onGoogleSignInClick = { _, _ -> },
    )
}
