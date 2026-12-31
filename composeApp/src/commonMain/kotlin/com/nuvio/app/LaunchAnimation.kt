package com.nuvio.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.alexzhirkevich.compottie.LottieCompositionSpec
import io.github.alexzhirkevich.compottie.rememberLottieComposition
import io.github.alexzhirkevich.compottie.rememberLottiePainter
import com.nuvio.app.features.settings.AppIconOption
import kotlinx.coroutines.flow.first
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.app_brand_name
import nuvio.composeapp.generated.resources.launch_symbol
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

internal val LocalLaunchAnimationLoading = staticCompositionLocalOf<((Boolean) -> Unit)?> { null }

internal val LocalLaunchIcon = staticCompositionLocalOf { AppIconOption.ORIGINAL }

@Composable
internal fun LaunchAnimation(onFinished: () -> Unit) {
    val currentOnFinished by rememberUpdatedState(onFinished)
    val icon = LocalLaunchIcon.current
    val animationPath = if (icon == AppIconOption.ORIGINAL) {
        "files/splash.json"
    } else {
        "files/splash_${icon.key}.json"
    }
    val result = rememberLottieComposition(cache = null) {
        LottieCompositionSpec.JsonString(Res.readBytes(animationPath).decodeToString())
    }
    val setLoading = LocalLaunchAnimationLoading.current
    if (setLoading != null && !result.isComplete) {
        DisposableEffect(setLoading) {
            setLoading(true)
            onDispose { setLoading(false) }
        }
    }
    val progress = remember { Animatable(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(result.isComplete, lifecycle) {
        if (!result.isComplete) return@LaunchedEffect
        result.value?.let { animation ->
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            withFrameNanos { }
            progress.animateTo(1f, tween(animation.duration.inWholeMilliseconds.toInt(), easing = LinearEasing))
        }
        currentOnFinished()
    }

    val composition = result.value
    Image(
        painter = if (composition == null) {
            painterResource(Res.drawable.launch_symbol)
        } else {
            rememberLottiePainter(composition, progress = { progress.value })
        },
        contentDescription = stringResource(Res.string.app_brand_name),
        modifier = Modifier.size(220.dp),
    )
}
