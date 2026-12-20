package com.abhishek.ame.music.ui.components

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.OptIn
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.abhishek.ame.music.data.profile.ProfileCloudApi
import com.abhishek.ame.music.data.profile.ProfileStore
import com.abhishek.ame.music.ui.rememberIsForeground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Renders profile avatar or banner media cleanly:
 * - Static images (file or HTTPS URL) via Coil [AsyncImage].
 * - When [allowAnimated] is false (e.g. Home top-bar or Settings icons), animated GIFs
 *   and videos render strictly as crisp static images (Coil still frame or extracted
 *   video poster) without running any animation outside the Profile page.
 * - When [allowAnimated] is true, GIFs use native API 28+ [AnimatedImageDrawable] and
 *   videos use silent [ExoPlayer], either looping smoothly ([animateOnce] = false) or
 *   playing through once and stopping cleanly ([animateOnce] = true).
 */
@Composable
fun ProfileMediaSurface(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    allowAnimated: Boolean = true,
    animateOnce: Boolean = false,
    posterModel: Any? = null,
) {
    val context = LocalContext.current
    val remoteUrl = model as? String
    val remoteExt = remoteUrl
        ?.substringBefore('?')
        ?.substringAfterLast('.', "")
        ?.lowercase()
        .orEmpty()
    val isRemoteAnimated = allowAnimated && remoteUrl != null && remoteUrl.startsWith("https://") &&
        (remoteExt == "gif" || remoteExt in ProfileStore.VIDEO_EXTENSIONS)

    val cachedRemoteFile by produceState<File?>(
        initialValue = null,
        key1 = remoteUrl,
        key2 = isRemoteAnimated,
    ) {
        value = if (isRemoteAnimated && remoteUrl != null) {
            ProfileCloudApi.resolveRemoteAnimatedFile(context, remoteUrl)
        } else {
            null
        }
    }

    val file = (model as? File) ?: cachedRemoteFile
    val ext = file?.extension?.lowercase().orEmpty()

    if (isRemoteAnimated) {
        // Poster-first instant rendering: show tiny ~20 KB Frame-0 WebP poster immediately (~40ms),
        // then smoothly crossfade into the full looping GIF/video the moment it finishes caching.
        val animatedReady = file != null && (ext == "gif" || ext in ProfileStore.VIDEO_EXTENSIONS)
        val animAlpha by animateFloatAsState(
            targetValue = if (animatedReady) 1f else 0f,
            animationSpec = tween(durationMillis = 240),
            label = "remote_anim_crossfade",
        )
        Box(modifier = modifier) {
            if (posterModel != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(posterModel)
                        .crossfade(false)
                        .build(),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (file != null && ext in ProfileStore.VIDEO_EXTENSIONS) {
                VideoProfileSurface(
                    videoFile = file,
                    loop = !animateOnce,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = animAlpha },
                )
            } else if (file != null && ext == "gif" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                AnimatedGifSurface(
                    gifFile = file,
                    repeatCount = if (animateOnce) 0 else AnimatedImageDrawable.REPEAT_INFINITE,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = animAlpha },
                )
            }
        }
        return
    }

    when {
        file != null && ext in ProfileStore.VIDEO_EXTENSIONS && allowAnimated -> {
            VideoProfileSurface(
                videoFile = file,
                loop = !animateOnce,
                modifier = modifier,
            )
        }
        file != null && ext in ProfileStore.VIDEO_EXTENSIONS -> {
            val posterFile = remember(file.absolutePath) {
                ProfileStore.posterForVideo(file)?.takeIf { it.isFile }
            }
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(posterFile ?: file)
                    .crossfade(true)
                    .build(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = modifier,
            )
        }
        file != null && ext == "gif" && allowAnimated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
            AnimatedGifSurface(
                gifFile = file,
                repeatCount = if (animateOnce) 0 else AnimatedImageDrawable.REPEAT_INFINITE,
                modifier = modifier,
            )
        }
        else -> {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(model)
                    .crossfade(true)
                    .build(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun AnimatedGifSurface(
    gifFile: File,
    repeatCount: Int,
    modifier: Modifier = Modifier,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
    val drawable by produceState<Drawable?>(
        initialValue = null,
        key1 = gifFile.absolutePath,
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val src = ImageDecoder.createSource(gifFile)
                ImageDecoder.decodeDrawable(src)
            }.getOrNull()
        }
    }

    DisposableEffect(drawable, repeatCount) {
        val anim = drawable as? AnimatedImageDrawable
        if (anim != null) {
            anim.repeatCount = repeatCount
            if (!anim.isRunning) anim.start()
        }
        onDispose {
            anim?.stop()
        }
    }

    Box(modifier = modifier) {
        if (drawable != null) {
            AndroidView(
                factory = { ctx ->
                    ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageDrawable(drawable)
                        (drawable as? AnimatedImageDrawable)?.let { anim ->
                            anim.repeatCount = repeatCount
                            if (!anim.isRunning) anim.start()
                        }
                    }
                },
                update = { view ->
                    if (view.drawable !== drawable) {
                        view.setImageDrawable(drawable)
                        (drawable as? AnimatedImageDrawable)?.let { anim ->
                            anim.repeatCount = repeatCount
                            if (!anim.isRunning) anim.start()
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoProfileSurface(
    videoFile: File,
    loop: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val foreground = rememberIsForeground()
    val scope = rememberCoroutineScope()
    var videoAspect by remember(videoFile.absolutePath) { mutableFloatStateOf(0f) }
    val loopDipAlpha = remember { Animatable(1f) }

    val exoPlayer = remember(videoFile.absolutePath, loop) {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            volume = 0f
            setMediaItem(MediaItem.fromUri(videoFile.toURI().toString()))
            prepare()
            playWhenReady = foreground
        }
    }

    LaunchedEffect(foreground) {
        exoPlayer.playWhenReady = foreground
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoAspect = videoSize.width.toFloat() / videoSize.height.toFloat()
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (loop && reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    // Subtle micro-ease at the loop seam so short 3-4s clips feel soft rather than abrupt.
                    scope.launch {
                        loopDipAlpha.snapTo(0.84f)
                        loopDipAlpha.animateTo(1f, tween(durationMillis = 260))
                    }
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.setVideoTextureView(null)
            exoPlayer.release()
        }
    }

    AndroidView(
        factory = { ctx ->
            FrameLayout(ctx).apply {
                clipChildren = true
                val textureView = TextureView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
                addView(textureView)
                exoPlayer.setVideoTextureView(textureView)
            }
        },
        update = { container ->
            val tv = container.getChildAt(0) as? TextureView ?: return@AndroidView
            val vw = container.width.toFloat()
            val vh = container.height.toFloat()
            if (vw > 0f && vh > 0f && videoAspect > 0f) {
                val viewAspect = vw / vh
                val sx: Float
                val sy: Float
                if (videoAspect > viewAspect) {
                    sx = videoAspect / viewAspect
                    sy = 1f
                } else {
                    sx = 1f
                    sy = viewAspect / videoAspect
                }
                tv.scaleX = sx
                tv.scaleY = sy
            }
        },
        modifier = modifier.graphicsLayer { alpha = loopDipAlpha.value },
    )
}
