package com.abhishek.ame.music.ui.components

import android.media.AudioFormat
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhishek.ame.music.R
import com.abhishek.ame.music.data.NerdStats
import com.abhishek.ame.music.data.settings.AppSettings
import com.abhishek.ame.music.playback.AudioOutputStatus
import com.abhishek.ame.music.playback.audio.bitperfect.BitPerfectOutput
import com.abhishek.ame.music.playback.dsd.DsdFilter
import com.abhishek.ame.music.playback.dsd.DsdFormat
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

private val PIPELINE_RAIL_X = 20.dp
private val PIPELINE_RAIL_INDENT = 8.dp
private val PIPELINE_CONTENT_START = 48.dp
private val PIPELINE_STAGE_DEPTHS = intArrayOf(0, 1, 1, 1, 0)
private val PIPELINE_STAGE_IDS = listOf("track", "decoder", "resampler", "dsp", "output")

/**
 * Whether decoded samples are reaching the output unaltered, and what is
 * altering them when they aren't.
 *
 * Worth stating outright rather than leaving to be inferred from the rows
 * above it, because it is the one claim in this dialog a listener might act
 * on, and because the app otherwise breaks bit-exactness whenever the
 * equaliser or spatial audio is switched on without saying so anywhere.
 *
 * There are two independent ways to lose it, and the ordering names the
 * *first* one in the signal chain, which is also the first thing someone
 * would change to get it back:
 *
 * 1. A DSP stage is running. Every one of these is a filter or a gain, and
 *    none of them can run and leave the output bit-exact.
 * 2. The output encoding cannot carry the source — a 24-bit stream on a route
 *    that will not open a float track, or 32-bit integer PCM, which no
 *    AudioTrack route can carry. [outputExact] is the sink's own verdict on
 *    that; see `PrecisionAudioSink.publishOutputExactness`.
 *
 * Exactness here stops at the app: Android's mixer may still resample what
 * leaves it. The exclusive output ([bitPerfect], set under Settings → Bit-perfect
 * output) is the one path where it reaches the DAC unchanged, and every DSP
 * stage is bypassed there, so only the source itself can make it inexact.
 */
private fun bitExactVerdict(
    dsd: Boolean,
    bitPerfect: BitPerfectOutput.Status,
    outputExact: Boolean,
    outputExactDetail: String?,
    loudnessActive: Boolean,
    eqActive: Boolean,
    spatialActive: Boolean,
): String = when {
    // Not a fault to fix: there is no DSD output path (native DSD or DoP)
    // here, so the PCM conversion is a deviation every DSD track carries,
    // whatever the stages after it do.
    dsd -> "No — DSD converted to PCM"
    bitPerfect.active && bitPerfect.dacLimited ->
        "No — ${bitPerfect.sourceBits}-bit / ${rateText(bitPerfect.sourceRateHz)} converted to " +
            "${bitPerfect.deviceName}'s max"
    // Every DSP stage is bypassed on the exclusive output, so the only
    // question left is whether the source itself was integer PCM.
    bitPerfect.active && bitPerfect.exact -> "Yes — bit-perfect to ${bitPerfect.deviceName}"
    bitPerfect.active -> "No — source isn't lossless PCM"
    loudnessActive -> "No — loudness normalization"
    eqActive -> "No — equalizer"
    spatialActive -> "No — spatial audio"
    outputExact -> "Yes${outputExactDetail?.let { " ($it)" }.orEmpty()}"
    else -> "No — ${outputExactDetail ?: "converted downstream"}"
}

/**
 * Full audio playback pipeline inspection surface, opened from the "Audio Pipeline"
 * row at the bottom of [com.abhishek.ame.music.ui.player.AudioOutputSheet].
 *
 * Displays live, authoritative details for each stage in the audio pipeline:
 * Track Info -> Decoder -> Resampler -> DSP -> Output Device.
 *
 * Same frosted card shape as [LyricsSourcesDialog] and [UpdateAvailableDialog] —
 * header with a title and subtitle, hairline-separated groups, a full-width
 * closing action — fixed to this player's own dark palette rather than the
 * theme-adaptive one those settings dialogs use, since everything else on this
 * screen is drawn in [Color.White] alphas regardless of the app's light/dark theme.
 */
@Composable
fun AudioPipelineDialog(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
) {
    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    val outputStatus by AudioOutputStatus.current.collectAsStateWithLifecycle()
    val bitPerfect by BitPerfectOutput.status.collectAsStateWithLifecycle()

    val eqEnabled by AppSettings.equalizerEnabled.collectAsStateWithLifecycle()
    val eqPreset by AppSettings.equalizerPreset.collectAsStateWithLifecycle()
    val spatialAudio by AppSettings.spatialAudio.collectAsStateWithLifecycle()
    val loudnessNormalization by AppSettings.loudnessNormalization.collectAsStateWithLifecycle()

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val isReducedMotion = rememberReducedMotion()
    val scrollState = rememberScrollState()
    val tocState = rememberRailTocState(scrollState)

    val railXPx = with(density) { PIPELINE_RAIL_X.toPx() }
    val indentPx = with(density) { PIPELINE_RAIL_INDENT.toPx() }
    val offsetPx = with(density) { 48.dp.toPx() }
    val turnSlackPx = with(density) { RAIL_TURN_SLACK.toPx() }
    val planeHolePx = with(density) { RAIL_PLANE_HOLE.toPx() }
    val nodeHolePx = with(density) { RAIL_NODE_HOLE.toPx() }
    val planeSizePx = with(density) { RAIL_PLANE_SIZE.toPx() }

    val rowCenters = remember { mutableStateListOf(0f, 0f, 0f, 0f, 0f) }
    val rowsMeasuredMask = remember { mutableStateListOf(false, false, false, false, false) }
    val allRowsMeasured by remember {
        derivedStateOf { rowsMeasuredMask.all { it } }
    }

    val polyline by remember(railXPx, indentPx) {
        derivedStateOf {
            if (!allRowsMeasured) return@derivedStateOf null
            val nodes = PIPELINE_STAGE_DEPTHS.mapIndexed { i, depth ->
                Offset(x = railXPx + depth * indentPx, y = rowCenters[i])
            }
            PolylinePath.fromNodes(nodes)
        }
    }

    val distanceAnim = remember { Animatable(0f) }
    val headingAnim = remember { Animatable(180f) }

    var placed by remember { mutableStateOf(false) }
    var facing by remember { mutableIntStateOf(1) }
    var turnFrom by remember { mutableFloatStateOf(0f) }
    var headingTarget by remember { mutableFloatStateOf(180f) }

    var autoFlowStage by remember { mutableIntStateOf(0) }
    var userScrolled by remember { mutableStateOf(false) }

    LaunchedEffect(scrollState.interactionSource) {
        scrollState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                tocState.pinnedIndex = null
                userScrolled = true
            }
        }
    }

    // While audio is playing and the user isn't pinning/scrolling manually, cycle the
    // RailToc paper plane through the 5 signal stages using the exact spring + turn physics.
    LaunchedEffect(isPlaying, isReducedMotion, tocState.pinnedIndex, userScrolled) {
        if (!isPlaying || isReducedMotion || tocState.pinnedIndex != null || userScrolled) {
            return@LaunchedEffect
        }
        while (isActive) {
            delay(if (autoFlowStage == 4) 950L else 680L)
            autoFlowStage = (autoFlowStage + 1) % PIPELINE_STAGE_IDS.size
        }
    }

    val targetDistance by remember(polyline, offsetPx, isPlaying, isReducedMotion) {
        derivedStateOf {
            val geom = polyline ?: return@derivedStateOf null
            val nodeLengths = geom.nodeLengths
            if (nodeLengths.isEmpty()) return@derivedStateOf null

            val pinned = tocState.pinnedIndex
            if (pinned != null) {
                return@derivedStateOf nodeLengths.getOrElse(pinned) { nodeLengths.first() }
            }

            if (isPlaying && !isReducedMotion && !userScrolled) {
                return@derivedStateOf nodeLengths.getOrElse(autoFlowStage) { nodeLengths.first() }
            }

            val scrollTop = scrollState.value.toFloat()
            val viewHeight = tocState.viewportHeight
            val remaining = (scrollState.maxValue - scrollState.value)
                .coerceAtLeast(0)
                .toFloat()
            val line = min(offsetPx, scrollTop)
            val anchor = line + max(0f, viewHeight - line - remaining)

            val tops = PIPELINE_STAGE_IDS.map { id ->
                val contentY = tocState.getSectionContentY(id)
                if (contentY != null) contentY - scrollTop else Float.POSITIVE_INFINITY
            }

            val index = tops.indexOfLast { it <= anchor }
            when {
                index == -1 -> nodeLengths.first()
                index == nodeLengths.lastIndex -> nodeLengths.last()
                else -> {
                    val span = tops[index + 1] - tops[index]
                    val progress = if (span > 0f) {
                        ((anchor - tops[index]) / span).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    nodeLengths[index] + progress * (nodeLengths[index + 1] - nodeLengths[index])
                }
            }
        }
    }

    LaunchedEffect(polyline, isReducedMotion) {
        var travelJob: Job? = null
        snapshotFlow { targetDistance }.collect { next ->
            val geom = polyline ?: return@collect
            if (next == null || geom.totalLength <= 0f) return@collect

            if ((next - turnFrom) * facing > 0f) {
                turnFrom = next
            } else if (abs(next - turnFrom) > turnSlackPx) {
                facing = -facing
                turnFrom = next
            }

            if (!placed) {
                placed = true
                distanceAnim.snapTo(next)
                val behind = geom.pointAt((next - 1f).coerceAtLeast(0f))
                val ahead = geom.pointAt((next + 1f).coerceAtMost(geom.totalLength))
                val initialAngle = Math.toDegrees(
                    atan2((ahead.y - behind.y).toDouble(), (ahead.x - behind.x).toDouble()),
                ).toFloat() + 90f + if (facing < 0) 180f else 0f
                headingTarget = initialAngle
                headingAnim.snapTo(initialAngle)
            } else {
                travelJob?.cancel()
                travelJob = launch {
                    if (isReducedMotion) {
                        distanceAnim.snapTo(next)
                    } else {
                        distanceAnim.animateTo(next, RAIL_TRAVEL_SPRING)
                    }
                }
            }
        }
    }

    LaunchedEffect(polyline, isReducedMotion) {
        var turnJob: Job? = null
        snapshotFlow { distanceAnim.value to facing }.collect { (l, currentFacing) ->
            val geom = polyline ?: return@collect
            if (!placed || geom.totalLength <= 0f) return@collect

            val behind = geom.pointAt((l - 1f).coerceAtLeast(0f))
            val ahead = geom.pointAt((l + 1f).coerceAtMost(geom.totalLength))
            val rawAngle = Math.toDegrees(
                atan2((ahead.y - behind.y).toDouble(), (ahead.x - behind.x).toDouble()),
            ).toFloat() + 90f + if (currentFacing < 0) 180f else 0f

            val unwrapped = rawAngle + 360f * round((headingTarget - rawAngle) / 360f)
            if (abs(unwrapped - headingTarget) > 0.05f) {
                headingTarget = unwrapped
                turnJob?.cancel()
                turnJob = launch {
                    if (isReducedMotion) {
                        headingAnim.snapTo(unwrapped)
                    } else {
                        headingAnim.animateTo(unwrapped, RAIL_TURN_SPRING)
                    }
                }
            }
        }
    }

    val reached by remember(polyline) {
        derivedStateOf {
            val geom = polyline ?: return@derivedStateOf 1
            geom.nodeLengths.count { it <= distanceAnim.value + 0.5f }.coerceAtLeast(1)
        }
    }
    val activeStageIndex = (reached - 1).coerceIn(0, PIPELINE_STAGE_IDS.lastIndex)

    var columnCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val onStageHeaderPositioned: (Int, Float) -> Unit = { idx, centerY ->
        if (abs(rowCenters[idx] - centerY) > 0.5f) {
            rowCenters[idx] = centerY
        }
        if (!rowsMeasuredMask[idx]) {
            rowsMeasuredMask[idx] = true
        }
    }
    val onStageSelected: (Int) -> Unit = { idx ->
        tocState.pinnedIndex = if (tocState.pinnedIndex == idx && isPlaying && !isReducedMotion) {
            userScrolled = false
            null
        } else {
            idx
        }
        val contentY = tocState.getSectionContentY(PIPELINE_STAGE_IDS[idx])
        if (contentY != null) {
            val targetScroll = (contentY - offsetPx)
                .roundToInt()
                .coerceIn(0, scrollState.maxValue)
            scope.launch {
                if (isReducedMotion) {
                    scrollState.scrollTo(targetScroll)
                } else {
                    scrollState.animateScrollTo(targetScroll)
                }
            }
        }
    }

    val foregroundColor = Color.White
    val railColor = remember { lerp(Color(0xFF131315), Color.White, 0.55f) }
    val layerPaint = remember { Paint() }
    val filledSubPath = remember { Path() }
    val planePath = remember(planeSizePx) { buildPlanePath(planeSizePx) }

    AudioPopupCard(
        hazeState = hazeState,
        title = stringResource(R.string.audio_pipeline),
        subtitle = stringResource(R.string.audio_pipeline_subtitle),
        doneLabel = stringResource(R.string.done),
        onDismiss = onDismiss,
        modifier = modifier,
        scrollState = scrollState,
        tocState = tocState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { columnCoordinates = it },
        ) {
            // 1. Track Info Stage
            val sourceName = nerdStats?.sourceName ?: "—"
            // DSD is the one source whose own rate is not the rate the
            // rest of the pipeline runs at: DsdExtractor hands the
            // renderer 176.4 kHz PCM, so every stage after this one has
            // to be told that rate instead of the DSD bit rate.
            val dsdRateHz = nerdStats?.takeIf { it.mimeType?.startsWith("audio/dsd") == true }?.sampleRateHz
            val pcmRateHz = if (dsdRateHz != null) DsdFormat.PCM_RATE else nerdStats?.sampleRateHz
            val codec = NerdStats.codecLabel(nerdStats?.mimeType) ?: nerdStats?.mimeType ?: "—"
            val format = nerdStats?.container?.let { "$codec ($it)" } ?: codec
            // A lossy codec has no bit depth of its own; the decoder's PCM
            // depth is not the source's, so it is only shown for lossless.
            val bitDepth = if (nerdStats?.isLossless == true) {
                nerdStats?.bitDepth?.let { "$it-bit" }
                    ?: nerdStats?.claimed?.bitDepth?.let { "$it-bit" }
                    ?: "—"
            } else {
                "—"
            }
            val sampleRate = nerdStats?.sampleRateHz?.let(::rateText)
                ?: nerdStats?.claimed?.sampleRateHz?.let(::rateText)
                ?: "—"
            val bitrate = nerdStats?.bitrateKbps?.let { "$it kbps" } ?: "—"
            val pcmDataRate = nerdStats?.pcmDataRateKbps?.let { "$it kbps" } ?: "—"
            val channels = when (nerdStats?.channels) {
                1 -> stringResource(R.string.mono)
                2 -> stringResource(R.string.stereo)
                null -> "—"
                else -> "${nerdStats?.channels} (Surround)"
            }

            PipelineRule()
            PipelineSection(
                stageIndex = 0,
                stageId = PIPELINE_STAGE_IDS[0],
                icon = Icons.AutoMirrored.Rounded.InsertDriveFile,
                title = stringResource(R.string.pipeline_track_info),
                tocState = tocState,
                columnCoordinates = columnCoordinates,
                isActive = activeStageIndex == 0,
                onStageHeaderPositioned = onStageHeaderPositioned,
                onSelect = onStageSelected,
            ) {
                PipelineRow(stringResource(R.string.pipeline_source), sourceName)
                PipelineRow(stringResource(R.string.pipeline_format), format)
                PipelineRow(stringResource(R.string.pipeline_bit_depth), bitDepth)
                PipelineRow(stringResource(R.string.pipeline_sample_rate), sampleRate)
                PipelineRow(stringResource(R.string.pipeline_bitrate), bitrate)
                PipelineRow(stringResource(R.string.pipeline_pcm_data_rate), pcmDataRate)
                PipelineRow(stringResource(R.string.pipeline_channels), channels)
            }

            // 2. Decoder Stage
            val decoderName = if (dsdRateHz != null) {
                "DSD to PCM (native FIR decimator)"
            } else {
                outputStatus.decoderName ?: "—"
            }

            PipelineRule()
            PipelineSection(
                stageIndex = 1,
                stageId = PIPELINE_STAGE_IDS[1],
                icon = Icons.Rounded.Memory,
                title = stringResource(R.string.pipeline_decoder),
                tocState = tocState,
                columnCoordinates = columnCoordinates,
                isActive = activeStageIndex == 1,
                onStageHeaderPositioned = onStageHeaderPositioned,
                onSelect = onStageSelected,
            ) {
                PipelineRow(stringResource(R.string.pipeline_decoder_name), decoderName)
                outputStatus.decoderOutputEncoding?.let {
                    val withRate = if (dsdRateHz != null) "$it / ${rateText(DsdFormat.PCM_RATE)}" else it
                    PipelineRow(stringResource(R.string.pipeline_format), withRate)
                }
            }

            // 3. Resampler Stage
            // For DSD this is the decimation DsdExtractor did: the one
            // step that actually changes the rate, so it is described
            // as what it is rather than as a resample, and its output
            // side is the PCM it produced, not the DSD rate.
            val inRate = dsdRateHz ?: nerdStats?.sampleRateHz
            val outRate = when {
                dsdRateHz != null -> DsdFormat.PCM_RATE
                bitPerfect.active -> bitPerfect.sampleRateHz
                else -> outputStatus.actualSampleRateHz
            }
            val isPassthrough = inRate != null && outRate != null && inRate == outRate
            val ioRateText = if (inRate != null && outRate != null) {
                "${rateText(inRate)} → ${rateText(outRate)}"
            } else if (inRate != null) {
                "${rateText(inRate)} → —"
            } else if (outRate != null) {
                "— → ${rateText(outRate)}"
            } else {
                "—"
            }
            val resamplerType = when {
                dsdRateHz != null ->
                    "FIR decimation ×${dsdRateHz / DsdFormat.PCM_RATE}, ${DsdFormat.tapsFor(dsdRateHz)} taps"
                inRate == null || outRate == null -> "—"
                isPassthrough -> "None"
                else -> "Resampler"
            }
            val cutoffText = if (dsdRateHz != null) rateText(DsdFilter.CUTOFF_HZ) else "—"
            val qualityText = when {
                dsdRateHz != null -> "DSD to PCM, full band below the cutoff"
                inRate == null || outRate == null -> "—"
                isPassthrough -> "Passthrough"
                else -> "Resampled"
            }

            PipelineRule()
            PipelineSection(
                stageIndex = 2,
                stageId = PIPELINE_STAGE_IDS[2],
                icon = Icons.Rounded.Tune,
                title = if (dsdRateHz != null) "DSD to PCM" else stringResource(R.string.pipeline_resampler),
                tocState = tocState,
                columnCoordinates = columnCoordinates,
                isActive = activeStageIndex == 2,
                onStageHeaderPositioned = onStageHeaderPositioned,
                onSelect = onStageSelected,
            ) {
                PipelineRow(stringResource(R.string.pipeline_io_rate), ioRateText)
                PipelineRow(stringResource(R.string.pipeline_type), resamplerType)
                PipelineRow(stringResource(R.string.pipeline_cutoff), cutoffText)
                PipelineRow(stringResource(R.string.pipeline_quality), qualityText)
            }

            // 4. DSP Stage
            val pcmFormat = outputStatus.dspFormat
            val dspRate = outputStatus.actualSampleRateHz ?: pcmRateHz
            val dspRateText = dspRate?.let(::rateText) ?: "—"
            val eqPresetText = if (eqEnabled) {
                eqPreset.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
            } else {
                "Flat"
            }
            val stereoExpandText = if (spatialAudio) "250%" else "100%"
            val buffersText = outputStatus.bufferSize?.let { size ->
                val rate = outputStatus.actualSampleRateHz
                val bytesPerSample = when (outputStatus.actualEncoding) {
                    AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                    else -> 2
                }
                val channelCount = nerdStats?.channels ?: 2
                val bytesPerFrame = bytesPerSample * channelCount
                val frames = if (bytesPerFrame > 0) size / bytesPerFrame else 0
                if (rate != null && rate > 0 && frames > 0) {
                    val ms = (frames * 1000L) / rate
                    "2x (${ms}ms, $frames frames)"
                } else {
                    "—"
                }
            } ?: "—"

            // Loudness reads before the rest of the DSP stage because
            // that is the order the samples meet them in — see
            // [DspChain] on why the level correction goes first.
            val loudnessGainText = when {
                !loudnessNormalization -> stringResource(R.string.off)
                outputStatus.loudnessGainDb == null -> "—"
                else -> stringResource(
                    R.string.loudness_gain_db,
                    "%+.1f".format(Locale.ROOT, outputStatus.loudnessGainDb),
                )
            }
            val loudnessMeasuredText = outputStatus.loudnessLufs?.let {
                stringResource(R.string.loudness_lufs, "%+.1f".format(Locale.ROOT, it))
            } ?: "—"

            PipelineRule()
            PipelineSection(
                stageIndex = 3,
                stageId = PIPELINE_STAGE_IDS[3],
                icon = Icons.Rounded.GraphicEq,
                title = stringResource(R.string.pipeline_dsp),
                tocState = tocState,
                columnCoordinates = columnCoordinates,
                isActive = activeStageIndex == 3,
                onStageHeaderPositioned = onStageHeaderPositioned,
                onSelect = onStageSelected,
            ) {
                PipelineRow(stringResource(R.string.pipeline_pcm_format), pcmFormat)
                PipelineRow(stringResource(R.string.pipeline_sample_rate), dspRateText)
                PipelineRow(stringResource(R.string.pipeline_loudness_gain), loudnessGainText)
                PipelineRow(stringResource(R.string.pipeline_loudness_measured), loudnessMeasuredText)
                PipelineRow(stringResource(R.string.pipeline_eq_preset), eqPresetText)
                PipelineRow(stringResource(R.string.pipeline_stereo_expand), stereoExpandText)
                PipelineRow(stringResource(R.string.pipeline_buffers), buffersText)
                PipelineRow(stringResource(R.string.pipeline_output_api), outputStatus.sink.ifBlank { "AAudio" })
                // The verdict, rather than the settings. Names whichever
                // stage is altering samples — or, when none is, whether
                // the route can carry the decoder's own encoding —
                // instead of leaving the reader to infer it from four
                // rows above.
                PipelineRow(
                    stringResource(R.string.pipeline_bit_exact),
                    bitExactVerdict(
                        dsd = dsdRateHz != null,
                        bitPerfect = bitPerfect,
                        outputExact = outputStatus.outputExact,
                        outputExactDetail = outputStatus.outputExactDetail,
                        loudnessActive = loudnessNormalization && outputStatus.loudnessGainDb != null,
                        eqActive = eqEnabled,
                        spatialActive = spatialAudio,
                    ),
                )
            }

            // 5. Output Device Stage
            val deviceName = outputStatus.deviceName.ifBlank { "System default" }
            val audioTrackEncoding = when (outputStatus.actualEncoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> "Float32"
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM24"
                AudioFormat.ENCODING_PCM_32BIT -> "PCM32"
                AudioFormat.ENCODING_PCM_16BIT -> "PCM16"
                else -> null
            }
            val audioTrackRate = outputStatus.actualSampleRateHz
            val audioTrackText = when {
                audioTrackEncoding != null && audioTrackRate != null ->
                    "$audioTrackEncoding / ${rateText(audioTrackRate)}"
                audioTrackEncoding != null -> audioTrackEncoding
                audioTrackRate != null -> rateText(audioTrackRate)
                else -> "—"
            }

            PipelineRule()
            PipelineSection(
                stageIndex = 4,
                stageId = PIPELINE_STAGE_IDS[4],
                icon = Icons.AutoMirrored.Rounded.VolumeUp,
                title = stringResource(R.string.pipeline_output_device),
                tocState = tocState,
                columnCoordinates = columnCoordinates,
                isActive = activeStageIndex == 4,
                onStageHeaderPositioned = onStageHeaderPositioned,
                onSelect = onStageSelected,
            ) {
                PipelineRow(stringResource(R.string.pipeline_device_name), deviceName)
                PipelineRow("Route", outputStatus.routeKind.name)
                PipelineRow("Transport", bitPerfect.driver.takeIf { bitPerfect.active } ?: outputStatus.transportType.label)

                val directStatusText = when {
                    bitPerfect.active ->
                        "Active (${bitPerfect.driver}, bypasses mixer)"
                    outputStatus.directPlaybackActual ->
                        "Active (Direct AudioTrack, Bypasses Mixer)"
                    outputStatus.directPlaybackRejected ->
                        "Rejected"
                    outputStatus.directPlaybackSupported ->
                        "Supported (Framework Mixed)"
                    else ->
                        "Not Supported (Mixed Path)"
                }
                PipelineRow("Direct", directStatusText)
                PipelineRow(
                    if (bitPerfect.active) "Output" else "AudioTrack",
                    if (bitPerfect.active) "PCM${bitPerfect.outputBits} / ${rateText(bitPerfect.sampleRateHz)}" else audioTrackText,
                )

                val mixerText = when {
                    bitPerfect.active ->
                        if (bitPerfect.dacLimited) "Bypassed (DAC max)" else "Bypassed (bit-perfect)"
                    outputStatus.directPlaybackActual ->
                        "Direct path active; endpoint format not independently verified"
                    outputStatus.systemMixerRateHz != null -> {
                        val hal = outputStatus.halFormat
                        val mixerRate = outputStatus.systemMixerRateHz?.let(::rateText)
                        if (hal != null) {
                            "AudioFlinger Mixer $mixerRate, HAL $hal"
                        } else {
                            "AudioFlinger Mixer $mixerRate"
                        }
                    }
                    else -> null
                }
                mixerText?.let {
                    PipelineRow("System", it)
                }

                outputStatus.usbEndpointFormat?.let {
                    PipelineRow("USB Device Capability", formatUsbCapability(it))
                    PipelineNote("Reported by Android for the connected USB device. This describes device capabilities and may differ from the active playback format.")
                }

                if (outputStatus.routeKind == com.abhishek.ame.music.playback.AudioRouting.Kind.BLUETOOTH) {
                    val bt = outputStatus.bluetoothTelemetry
                    outputStatus.bluetoothProfile?.let { PipelineRow("Bluetooth", it) }
                    if (bt != null && bt.isConnected) {
                        PipelineRow("Codec", if (bt.hasNamedCodec) bt.codecName else "System Managed")
                        bt.bitDepth?.let { PipelineRow("Codec Bits", "$it-bit") }
                        bt.sampleRateHz?.let { PipelineRow("Codec Sample Rate", rateText(it)) }
                        PipelineRow("Codec Bitrate", bt.bitrateLabel)
                        bt.mode?.let { PipelineRow("Codec Mode", it) }
                    } else {
                        PipelineRow("Codec", "System Managed")
                    }
                }

                if (outputStatus.fallbackReason != com.abhishek.ame.music.playback.audio.FallbackReason.NONE) {
                    val fallbackText = outputStatus.fallbackDetail ?: outputStatus.fallbackReason.label
                    PipelineRow("Fallback", fallbackText)
                }
            }
        }

        val geom = polyline
        if (geom != null && geom.totalLength > 0f) {
            Canvas(modifier = Modifier.matchParentSize()) {
                drawRailTocOverlay(
                    geom = geom,
                    currentDist = distanceAnim.value,
                    headingDeg = headingAnim.value,
                    reached = reached,
                    foregroundColor = foregroundColor,
                    railColor = railColor,
                    layerPaint = layerPaint,
                    filledSubPath = filledSubPath,
                    planePath = planePath,
                    nodeHolePx = nodeHolePx,
                    planeHolePx = planeHolePx,
                    planeSizePx = planeSizePx,
                )
            }
        }
    }
}

/** One pipeline stage: header icon + title aligned past the rail lane, and telemetry rows below. */
@Composable
private fun PipelineSection(
    stageIndex: Int,
    stageId: String,
    icon: ImageVector,
    title: String,
    tocState: RailTocState,
    columnCoordinates: LayoutCoordinates?,
    isActive: Boolean,
    onStageHeaderPositioned: (Int, Float) -> Unit,
    onSelect: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    var headerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val titleColor by animateColorAsState(
        targetValue = if (isActive) Color.White else Color.White.copy(alpha = 0.62f),
        animationSpec = tween(200),
        label = "pipelineStageTitleColor",
    )
    val iconColor by animateColorAsState(
        targetValue = if (isActive) Color.White else Color.White.copy(alpha = 0.72f),
        animationSpec = tween(200),
        label = "pipelineStageIconColor",
    )

    fun reportCenter(child: LayoutCoordinates?, parent: LayoutCoordinates?) {
        if (child == null || parent == null || !child.isAttached || !parent.isAttached) return
        val center = parent.localPositionOf(
            child,
            Offset(0f, child.size.height / 2f),
        )
        onStageHeaderPositioned(stageIndex, center.y)
    }

    LaunchedEffect(headerCoordinates, columnCoordinates) {
        reportCenter(headerCoordinates, columnCoordinates)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .railTocSection(tocState, stageId)
            .padding(start = PIPELINE_CONTENT_START, end = 16.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    headerCoordinates = coords
                    reportCenter(coords, columnCoordinates)
                }
                .clickable(role = Role.Button) { onSelect(stageIndex) },
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 11.5.sp,
                    fontWeight = if (isActive) FontWeight.W700 else FontWeight.W600,
                    letterSpacing = 0.5.sp,
                ),
                color = titleColor,
            )
        }
        Spacer(Modifier.height(7.dp))
        content()
    }
}

@Composable
private fun PipelineRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
    ) {
        val text = buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color.White)) {
                append("$label: ")
            }
            withStyle(SpanStyle(fontWeight = FontWeight.Normal, color = Color.White.copy(alpha = 0.82f))) {
                append(value)
            }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            ),
        )
    }
}

/** Hairline separator between stages, indented to align with the text column and clear the signal lane. */
@Composable
internal fun PipelineRule(modifier: Modifier = Modifier.padding(start = 52.dp, end = 16.dp)) {
    Box(
        modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(Color.White.copy(alpha = 0.14f)),
    )
}

/** Full-bleed closing action, [AlertAction]'s shape fixed to this screen's white-on-dark palette. */
@Composable
internal fun PipelineDoneAction(label: String, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(ACTION_HEIGHT)
            .background(
                if (pressed) Color.White.copy(alpha = 0.09f) else Color.Transparent,
            )
            .clickable(
                indication = null,
                interactionSource = interactionSource,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 17.sp,
                fontWeight = FontWeight.W600,
            ),
            color = Color.White,
        )
    }
}

@Composable
private fun PipelineNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = Color.White.copy(alpha = 0.60f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 1.dp, bottom = 4.dp),
    )
}

/** 44100 -> "44.1 kHz", 2822400 -> "2.8224 MHz". */
private fun rateText(hz: Int): String =
    NerdStats.megahertzLabel(hz) ?: "${"%.1f".format(Locale.ROOT, hz / 1000f).removeSuffix(".0")} kHz"

internal fun formatUsbCapability(raw: String): String {
    var formatted = raw
        .replace("PCM32", "PCM 32-bit")
        .replace("PCM24", "PCM 24-bit")
        .replace("PCM16", "PCM 16-bit")
        .replace("Float32", "Float 32-bit")

    val hzRegex = Regex("""(\d+)\s*Hz""")
    formatted = hzRegex.replace(formatted) { matchResult ->
        val hz = matchResult.groupValues[1].toIntOrNull()
            ?: return@replace matchResult.value
        rateText(hz)
    }
    return formatted
}
