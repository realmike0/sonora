package com.sonora.music.ui

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Forma "biscotto" morbida usata per avatar/anteprime. */
val CookieShape: androidx.compose.ui.graphics.Shape = object : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density
    ): androidx.compose.ui.graphics.Outline {
        val path = androidx.compose.ui.graphics.Path()
        val cx = size.width / 2f; val cy = size.height / 2f
        val r = minOf(cx, cy) * 0.96f
        val amp = 0.07f
        val lobes = 9
        for (i in 0..180) {
            val a = (i / 180f) * 2f * Math.PI.toFloat()
            val rr = r * (1f + amp * kotlin.math.cos(lobes * a))
            val x = cx + rr * kotlin.math.cos(a); val y = cy + rr * kotlin.math.sin(a)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return androidx.compose.ui.graphics.Outline.Generic(path)
    }
}


/** Stili grafici dell'app. */
enum class StyleId(val key: String, val label: String, val description: String) {
    EXPRESSIVE("expressive", "Material 3 Expressive", "Forme morbide, animazioni elastiche e colori vivaci"),
    YOU("you", "Material You", "I veri colori dinamici del tuo telefono, in stile Android"),
    GLASS("glass", "Liquid Glass", "Lente reale con rifrazione, dispersione e riflessi (Android 13+; classico su 12)"),
    MIUIX("miuix", "MIUI", "Stile pulito e ordinato ispirato a Xiaomi/HyperOS")
}

object AppStyle {
    var id by mutableStateOf(StyleId.EXPRESSIVE)
        private set

    // Personalizzazione Liquid Glass (salvata)
    var glassAlpha by mutableFloatStateOf(0.26f)   // trasparenza delle superfici
        private set
    var glassBlur by mutableFloatStateOf(24f)       // intensità sfocatura (dp)
        private set
    var glassBorder by mutableFloatStateOf(0.18f)   // evidenza bordo
        private set

    private fun p(c: Context) = c.getSharedPreferences("sonora", Context.MODE_PRIVATE)

    fun load(c: Context) {
        val prefs = p(c)
        val k = prefs.getString("style", null)
        id = StyleId.values().firstOrNull { it.key == k } ?: StyleId.EXPRESSIVE
        glassAlpha = prefs.getFloat("glass_alpha", 0.26f).coerceIn(0.08f, 0.60f)
        glassBlur = prefs.getFloat("glass_blur", 24f).coerceIn(0f, 40f)
        glassBorder = prefs.getFloat("glass_border", 0.18f).coerceIn(0f, 0.45f)
    }

    fun set(c: Context, value: StyleId) {
        id = value
        p(c).edit().putString("style", value.key).apply()
    }

    fun setGlassAlpha(c: Context, v: Float) { glassAlpha = v.coerceIn(0.08f, 0.60f); p(c).edit().putFloat("glass_alpha", glassAlpha).apply() }
    fun setGlassBlur(c: Context, v: Float) { glassBlur = v.coerceIn(0f, 40f); p(c).edit().putFloat("glass_blur", glassBlur).apply() }
    fun setGlassBorder(c: Context, v: Float) { glassBorder = v.coerceIn(0f, 0.45f); p(c).edit().putFloat("glass_border", glassBorder).apply() }

    /** Lo stile più adatto al telefono: MIUI per Xiaomi/Redmi/POCO, Material You per gli altri Android moderni. */
    fun suggested(): StyleId {
        val b = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in b } -> StyleId.MIUIX
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> StyleId.YOU
            else -> StyleId.EXPRESSIVE
        }
    }

    val bouncy: Boolean get() = id == StyleId.EXPRESSIVE
    val glass: Boolean get() = id == StyleId.GLASS
    val miui: Boolean get() = id == StyleId.MIUIX

    /** Raggio degli angoli delle schede. */
    val card: Dp
        get() = when (id) {
            StyleId.EXPRESSIVE -> 28.dp
            StyleId.YOU -> 24.dp
            StyleId.GLASS -> 28.dp
            StyleId.MIUIX -> 18.dp
        }

    /** Trasparenza delle schede. */
    val cardAlpha: Float
        get() = when (id) {
            StyleId.EXPRESSIVE -> 0.48f
            StyleId.YOU -> 0.72f
            StyleId.GLASS -> glassAlpha
            StyleId.MIUIX -> 1f
        }

    /** Elevazione/ombra percepita. */
    val elevation: Dp
        get() = when (id) {
            StyleId.EXPRESSIVE -> 0.dp
            StyleId.YOU -> 0.dp
            StyleId.GLASS -> 0.dp
            StyleId.MIUIX -> 0.dp
        }

    val shapes: Shapes
        get() = when (id) {
            StyleId.EXPRESSIVE -> Shapes(
                extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(18.dp),
                medium = RoundedCornerShape(24.dp), large = RoundedCornerShape(30.dp), extraLarge = RoundedCornerShape(38.dp)
            )
            StyleId.YOU -> Shapes(
                extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(14.dp),
                medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp), extraLarge = RoundedCornerShape(36.dp)
            )
            StyleId.GLASS -> Shapes(
                extraSmall = RoundedCornerShape(14.dp), small = RoundedCornerShape(20.dp),
                medium = RoundedCornerShape(26.dp), large = RoundedCornerShape(32.dp), extraLarge = RoundedCornerShape(40.dp)
            )
            StyleId.MIUIX -> Shapes(
                extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(14.dp),
                medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp)
            )
        }
}

/** Tema: colori dinamici o colore scelto a mano (cerchio dei colori), e chiaro / scuro / come il dispositivo. */
object AppTheme {
    var dynamic by mutableStateOf(true)
        private set
    var hue by mutableStateOf(220f)
        private set
    var mode by mutableStateOf("system")
        private set

    private fun p(c: Context) = c.getSharedPreferences("sonora", Context.MODE_PRIVATE)

    fun load(c: Context) {
        dynamic = p(c).getBoolean("theme_dynamic", true)
        hue = p(c).getFloat("theme_hue", 220f)
        mode = p(c).getString("theme_mode", "system") ?: "system"
    }

    fun setDynamic(c: Context, v: Boolean) { dynamic = v; p(c).edit().putBoolean("theme_dynamic", v).apply() }
    fun setHue(c: Context, h: Float) { hue = h; p(c).edit().putFloat("theme_hue", h).apply() }
    fun setMode(c: Context, m: String) { mode = m; p(c).edit().putString("theme_mode", m).apply() }

    fun dark(system: Boolean) = when (mode) { "light" -> false; "dark" -> true; else -> system }
}

/** Tavolozza Material 3 costruita da un solo colore (tonalità): per chi spegne i colori dinamici. */
fun seedScheme(hue: Float, dark: Boolean): ColorScheme {
    fun c(h: Float, s: Float, l: Float) = Color.hsl(((h % 360f) + 360f) % 360f, s, l)
    val h = hue
    return if (dark) darkColorScheme(
        primary = c(h, .75f, .76f), onPrimary = c(h, .60f, .16f),
        primaryContainer = c(h, .45f, .27f), onPrimaryContainer = c(h, .85f, .90f),
        secondary = c(h + 18, .32f, .72f), onSecondary = c(h + 18, .30f, .16f),
        secondaryContainer = c(h + 18, .26f, .27f), onSecondaryContainer = c(h + 18, .45f, .90f),
        tertiary = c(h + 60, .45f, .75f), onTertiary = c(h + 60, .40f, .16f),
        tertiaryContainer = c(h + 60, .32f, .28f), onTertiaryContainer = c(h + 60, .55f, .90f),
        background = c(h, .14f, .08f), onBackground = c(h, .18f, .92f),
        surface = c(h, .14f, .08f), onSurface = c(h, .18f, .92f),
        surfaceVariant = c(h, .12f, .22f), onSurfaceVariant = c(h, .16f, .78f),
        surfaceContainerLowest = c(h, .14f, .05f), surfaceContainerLow = c(h, .14f, .10f), surfaceContainer = c(h, .14f, .12f),
        surfaceContainerHigh = c(h, .14f, .16f), surfaceContainerHighest = c(h, .14f, .20f),
        outline = c(h, .10f, .55f)
    ) else lightColorScheme(
        primary = c(h, .55f, .38f), onPrimary = Color.White,
        primaryContainer = c(h, .85f, .90f), onPrimaryContainer = c(h, .70f, .14f),
        secondary = c(h + 18, .25f, .40f), onSecondary = Color.White,
        secondaryContainer = c(h + 18, .50f, .90f), onSecondaryContainer = c(h + 18, .50f, .14f),
        tertiary = c(h + 60, .30f, .40f), onTertiary = Color.White,
        tertiaryContainer = c(h + 60, .60f, .90f), onTertiaryContainer = c(h + 60, .60f, .14f),
        background = c(h, .40f, .98f), onBackground = c(h, .20f, .10f),
        surface = c(h, .40f, .98f), onSurface = c(h, .20f, .10f),
        surfaceVariant = c(h, .30f, .90f), onSurfaceVariant = c(h, .15f, .30f),
        surfaceContainerLowest = Color.White, surfaceContainerLow = c(h, .40f, .96f), surfaceContainer = c(h, .35f, .94f),
        surfaceContainerHigh = c(h, .32f, .92f), surfaceContainerHighest = c(h, .30f, .90f),
        outline = c(h, .10f, .45f)
    )
}

/** Colori dello stile scelto. */
fun styleScheme(context: Context, dark: Boolean): ColorScheme {
    return when (AppStyle.id) {
        StyleId.MIUIX -> miuiScheme(dark)
        StyleId.YOU -> {
            // "Vero" Material You: usa i colori dinamici del dispositivo quando disponibili.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else seedScheme(AppTheme.hue, dark)
        }
        StyleId.EXPRESSIVE, StyleId.GLASS -> {
            when {
                AppTheme.dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                else -> seedScheme(AppTheme.hue, dark)
            }
        }
    }
}

/** Tavolozza MIUI/HyperOS: neutra, pulita, accento blu. */
private fun miuiScheme(dark: Boolean): ColorScheme {
    val blue = Color(0xFF3482FF)
    return if (dark) darkColorScheme(
        primary = blue, onPrimary = Color.White,
        primaryContainer = Color(0xFF15325F), onPrimaryContainer = Color(0xFFD7E6FF),
        secondary = Color(0xFF8EAAD4), onSecondary = Color(0xFF10223F),
        secondaryContainer = Color(0xFF242629), onSecondaryContainer = Color(0xFFF1F1F1),
        tertiary = blue, onTertiary = Color.White,
        tertiaryContainer = Color(0xFF2A2A2C), onTertiaryContainer = Color(0xFFF1F1F1),
        background = Color(0xFF000000), onBackground = Color(0xFFF5F5F5),
        surface = Color(0xFF161618), onSurface = Color(0xFFF5F5F5),
        surfaceVariant = Color(0xFF242628), onSurfaceVariant = Color(0xFF9A9AA0),
        surfaceContainerLowest = Color(0xFF0D0D0E), surfaceContainerLow = Color(0xFF141416),
        surfaceContainer = Color(0xFF1C1C1E), surfaceContainerHigh = Color(0xFF262628),
        surfaceContainerHighest = Color(0xFF323234),
        outline = Color(0xFF5A5A5E), outlineVariant = Color(0xFF3A3A3C)
    ) else lightColorScheme(
        primary = blue, onPrimary = Color.White,
        primaryContainer = Color(0xFFD7E6FF), onPrimaryContainer = Color(0xFF0B2A57),
        secondary = Color(0xFF5B7399), onSecondary = Color.White,
        secondaryContainer = Color(0xFFF0F0F0), onSecondaryContainer = Color(0xFF1A1A1A),
        tertiary = blue, onTertiary = Color.White,
        tertiaryContainer = Color(0xFFF2F2F2), onTertiaryContainer = Color(0xFF1A1A1A),
        background = Color(0xFFF6F6F7), onBackground = Color(0xFF1A1A1A),
        surface = Color(0xFFFFFFFF), onSurface = Color(0xFF1A1A1A),
        surfaceVariant = Color(0xFFF0F0F2), onSurfaceVariant = Color(0xFF6B6B6F),
        surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFAFAFA),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFF5F5F5),
        surfaceContainerHighest = Color(0xFFEDEDEF),
        outline = Color(0xFFC8C8CC), outlineVariant = Color(0xFFE2E2E5)
    )
}
