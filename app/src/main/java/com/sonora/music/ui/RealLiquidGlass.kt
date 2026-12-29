package com.sonora.music.ui

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.liquidglass.GlassAccessibilityMode
import com.example.liquidglass.GlassMaterial
import com.example.liquidglass.LiquidGlassView

/**
 * Vetro liquido reale (QWEA0/Liquid-Glass-Android v2.0.11) dietro ai contenuti Compose.
 *
 * - API 33+: pipeline AGSL con rifrazione SDF, dispersione cromatica, bordo luminoso
 *   e riflesso che segue l'inclinazione del telefono (l'aspetto "iOS Liquid Glass" della foto).
 * - API 26–32: pipeline classica C++/NEON (blur in tempo reale + aberrazione cromatica).
 * - I cursori di Impostazioni regolano in tempo reale tinta, rifrazione e bordo.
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
    enableSensorHighlight: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val root = LocalView.current.rootView.findViewById<View>(android.R.id.content) ?: LocalView.current.rootView
    if (com.sonora.music.Perf.lite.value) {
        Box(modifier = modifier, content = content)
        return
    }

    val glassHolder = remember { arrayOfNulls<LiquidGlassView>(1) }
    val cornerPx = with(density) { cornerRadius.toPx() }
    val blurScale = (AppStyle.glassBlur / 24f).coerceIn(0.15f, 1.7f)
    val refractionPx = with(density) { refractionHeight.toPx() } * (0.65f + blurScale * 0.55f)
    val bevelPx = with(density) { bevelWidth.toPx() }
    val dispersion = (dispersionStrength * (0.6f + blurScale * 0.65f)).coerceIn(0f, 0.25f)
    val surfaceArgb = MaterialTheme.colorScheme.surfaceContainerHigh.toArgb()
    val tintAlpha = (AppStyle.glassAlpha * 0.55f * 255f).toInt().coerceIn(0, 120)
    val tint = (tintAlpha shl 24) or (surfaceArgb and 0x00FFFFFF)
    val edgeOpacity = (35f + AppStyle.glassBorder * 140f).coerceIn(0f, 100f)

    fun LiquidGlassView.applyStyle() {
        this.material = material
        this.cornerRadius = cornerPx
        this.refractionHeight = refractionPx
        this.bevelWidth = bevelPx
        this.refractionFalloff = refractionFalloff
        this.dispersionStrength = dispersion
        this.enableSensorHighlight = enableSensorHighlight
        this.enableAdaptiveTint = enableAdaptiveTint
        this.glassTint = tint
        this.edgeHighlightOpacity = edgeOpacity
        this.blurAmount = (0.0625f * blurScale).coerceIn(0.01f, 0.15f)
        this.aberrationIntensity = 2f * blurScale
        this.accessibilityMode = GlassAccessibilityMode.AUTO
        this.enablePressEffect = false
        this.collectFrameStats = false
        this.backdropSource = root
        this.enableDynamicBackground = enableDynamicBackground
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { context ->
                LiquidGlassView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    applyStyle()
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isClickable = false
                    isFocusable = false
                    glassHolder[0] = this
                }
            },
            update = { view ->
                view.applyStyle()
                view.invalidate()
            }
        )

        Box(modifier = Modifier.matchParentSize(), content = content)
    }

    DisposableEffect(Unit) {
        onDispose {
            // Rilascia il riferimento al decor dell'Activity per evitare memory leak.
            glassHolder[0]?.backdropSource = null
            glassHolder[0] = null
        }
    }
}
