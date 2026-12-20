package com.sonora.music.ui

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.liquidglass.GlassMaterial
import com.example.liquidglass.LiquidGlassView

/**
 * Real liquid glass backdrop (QWEA0/Liquid-Glass-Android) rendered behind Compose content.
 *
 * - Uses the library AGSL lens pipeline on API 33+.
 * - Captures the app decor view as backdrop so glass refracts real content behind it.
 * - Falls back to a plain container on unsupported devices / lite mode.
 */
@Composable
fun RealLiquidGlassBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 28.dp,
    material: GlassMaterial = GlassMaterial.REGULAR,
    refractionHeight: Dp = 10.dp,
    bevelWidth: Dp = 18.dp,
    refractionFalloff: Float = 1.8f,
    dispersionStrength: Float = 0.08f,
    enableDynamicBackground: Boolean = true,
    enableAdaptiveTint: Boolean = true,
    enableSensorHighlight: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val root = LocalView.current.rootView.findViewById<View>(android.R.id.content) ?: LocalView.current.rootView
    val enabled = Build.VERSION.SDK_INT >= 33 && !com.sonora.music.Perf.lite.value

    if (!enabled) {
        Box(modifier = modifier, content = content)
        return
    }

    val glassHolder = remember { arrayOfNulls<LiquidGlassView>(1) }
    val cornerPx = with(density) { cornerRadius.toPx() }
    val refractionPx = with(density) { refractionHeight.toPx() }
    val bevelPx = with(density) { bevelWidth.toPx() }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { context ->
                LiquidGlassView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    this.material = material
                    this.cornerRadius = cornerPx
                    this.refractionHeight = refractionPx
                    this.bevelWidth = bevelPx
                    this.refractionFalloff = refractionFalloff
                    this.dispersionStrength = dispersionStrength
                    this.enableSensorHighlight = enableSensorHighlight
                    this.enableAdaptiveTint = enableAdaptiveTint
                    // Capture from app decor (activity content) so glass refracts real screen content.
                    this.backdropSource = root
                    this.enableDynamicBackground = enableDynamicBackground
                    // Keep childless: this view is just the optical layer.
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isClickable = false
                    isFocusable = false
                    glassHolder[0] = this
                }
            },
            update = { view ->
                view.material = material
                view.cornerRadius = cornerPx
                view.refractionHeight = refractionPx
                view.bevelWidth = bevelPx
                view.refractionFalloff = refractionFalloff
                view.dispersionStrength = dispersionStrength
                view.enableSensorHighlight = enableSensorHighlight
                view.enableAdaptiveTint = enableAdaptiveTint
                view.backdropSource = root
                view.enableDynamicBackground = enableDynamicBackground
                view.invalidate()
            }
        )

        Box(
            modifier = Modifier.matchParentSize(),
            content = content
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            // Release backdrop reference to avoid leaking the activity decor view.
            glassHolder[0]?.backdropSource = null
            glassHolder[0] = null
        }
    }
}
