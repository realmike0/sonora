@file:OptIn(ExperimentalFoundationApi::class, androidx.media3.common.util.UnstableApi::class)

package com.sonora.music.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import coil.imageLoader
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.sonora.music.AudioStore
import com.sonora.music.Store
import com.sonora.music.Track
import kotlinx.coroutines.delay
import java.util.Locale

fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.getDefault(), "%d:%02d", total / 60, total % 60)
}

private val GOOGLE_SIZE = Regex("=(w\\d+-h\\d+|s\\d+)[^/=]*$")
private val YT_FILE = Regex("/(default|mqdefault|hqdefault|sddefault|maxresdefault)\\.(jpg|webp)$")

/**
 * Le copertine arrivano piccole (es. 120–226 px): le richiediamo alla risoluzione che serve davvero,
 * altrimenti risultano sgranate quando vengono ingrandite.
 */
fun String.sized(px: Int): String = when {
    contains("googleusercontent.com") || contains("ggpht.com") ->
        if (GOOGLE_SIZE.containsMatchIn(this)) replace(GOOGLE_SIZE, "=w$px-h$px-l90-rj") else this

    contains("i.ytimg.com/vi") -> {
        val base = substringBefore('?')
        val file = if (px >= 480) "sddefault" else "hqdefault"
        if (YT_FILE.containsMatchIn(base)) base.replace(YT_FILE, "/$file.jpg") else this
    }

    else -> this
}

/** [px] = lato in pixel che serve davvero: lista 256, riquadri 400, player 800. */
@Composable
fun Artwork(url: String?, modifier: Modifier, shape: Shape, px: Int = 256) {
    Box(
        modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (url == null) {
            Icon(Icons.Rounded.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val context = LocalContext.current
            val request = remember(url, px) {
                ImageRequest.Builder(context)
                    .data(url.sized(px))
                    .size(px)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * Indicatore di caricamento Material 3 (non determinato): una forma che ruota e si trasforma di continuo
 * (triangolo morbido → fiore → biscotto → ovale), nei colori del tema.
 */
@Composable
fun BouncyLoader(size: androidx.compose.ui.unit.Dp = 56.dp) {
    val t = rememberInfiniteTransition(label = "loader")
    val rot by t.animateFloat(0f, 360f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "rot")
    val morph by t.animateFloat(0f, 5f, infiniteRepeatable(tween(5000, easing = LinearEasing)), label = "morph")
    val shape = MaterialTheme.colorScheme.primary
    val bg = MaterialTheme.colorScheme.primaryContainer
    // (numero di lobi, ampiezza) di ogni forma
    val forms = listOf(3 to 0.17f, 5 to 0.12f, 9 to 0.07f, 2 to 0.13f, 7 to 0.09f)
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2f
        drawCircle(bg, radius = r)
        val i = morph.toInt() % forms.size
        val j = (i + 1) % forms.size
        val f0 = morph - morph.toInt()
        val f = f0 * f0 * (3f - 2f * f0)
        val path = androidx.compose.ui.graphics.Path()
        val steps = 120
        for (k in 0..steps) {
            val a = (k.toFloat() / steps) * 2f * Math.PI.toFloat()
            val rr = r * 0.62f * (1f +
                (1f - f) * forms[i].second * kotlin.math.cos(forms[i].first * a) +
                f * forms[j].second * kotlin.math.cos(forms[j].first * a))
            val x = center.x + rr * kotlin.math.cos(a)
            val y = center.y + rr * kotlin.math.sin(a)
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        rotate(rot, center) { drawPath(path, shape) }
    }
}

/** Logo di Sonora, in un solo colore (lo usiamo quasi invisibile, tinto sulla copertina). */
@Composable
fun SonoraMark(color: Color, alpha: Float, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Image(
        painter = androidx.compose.ui.res.painterResource(com.sonora.music.R.drawable.ic_launcher_monochrome),
        contentDescription = null,
        modifier = modifier,
        alpha = alpha,
        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color)
    )
}

/** Colore chiaro e sobrio preso dalla copertina (media dei pixel), per tingere il logo. */
@Composable
fun rememberCoverColor(url: String?): Color {
    val ctx = LocalContext.current
    var color by remember(url) { mutableStateOf(Color.White) }
    androidx.compose.runtime.LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(url.sized(64)).size(32).allowHardware(false).build())
        val bmp = (r.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        val s = android.graphics.Bitmap.createScaledBitmap(bmp, 8, 8, true)
        var rr = 0L; var gg = 0L; var bb = 0L
        for (x in 0 until 8) for (y in 0 until 8) {
            val p = s.getPixel(x, y)
            rr += android.graphics.Color.red(p); gg += android.graphics.Color.green(p); bb += android.graphics.Color.blue(p)
        }
        val hsl = FloatArray(3)
        androidx.core.graphics.ColorUtils.RGBToHSL((rr / 64).toInt(), (gg / 64).toInt(), (bb / 64).toInt(), hsl)
        hsl[1] = hsl[1].coerceAtMost(0.8f)
        hsl[2] = hsl[2].coerceAtLeast(0.72f)
        color = Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
    }
    return color
}

/**
 * Testo che si "scrive" lettera per lettera. Lo spazio è riservato fin dall'inizio
 * (le lettere non ancora scritte sono trasparenti), quindi il layout non salta.
 */
@Composable
fun TypewriterText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.headlineMedium,
    textAlign: TextAlign = TextAlign.Start,
    color: Color = Color.Unspecified,
    enabled: Boolean = true,
    startDelay: Long = 0,
    charDelay: Long = 40,
    onDone: () -> Unit = {}
) {
    var count by remember(text) { mutableStateOf(0) }
    val currentOnDone by rememberUpdatedState(onDone)

    LaunchedEffect(text, enabled) {
        if (!enabled) return@LaunchedEffect
        count = 0
        delay(startDelay)
        for (i in 1..text.length) {
            count = i
            delay(charDelay)
        }
        currentOnDone()
    }

    val annotated = buildAnnotatedString {
        append(text.take(count))
        withStyle(SpanStyle(color = Color.Transparent)) { append(text.drop(count)) }
    }
    Text(text = annotated, modifier = modifier, style = style, textAlign = textAlign, color = color)
}

/**
 * Fa comparire un elemento con effetto molla (sale, si ingrandisce e rimbalza).
 * Lo spazio è riservato, quindi gli altri elementi non si spostano.
 */
@Composable
fun Reveal(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    delayMs: Long = 0,
    content: @Composable () -> Unit
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(enabled) {
        if (enabled) {
            delay(delayMs)
            progress.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow))
        }
    }
    Box(
        modifier.graphicsLayer {
            val p = progress.value
            alpha = p.coerceIn(0f, 1f)
            val s = 0.8f + 0.2f * p
            scaleX = s
            scaleY = s
            translationY = (1f - p) * 48.dp.toPx()
        }
    ) { content() }
}

/** Cuoricino che "pulsa" quando viene attivato. */
@Composable
fun LikeButton(liked: Boolean, onClick: () -> Unit, tint: androidx.compose.ui.graphics.Color? = null) {
    val scale = remember { Animatable(1f) }
    var initial by remember { mutableStateOf(true) }
    LaunchedEffect(liked) {
        if (initial) {
            initial = false
        } else if (liked) {
            scale.snapTo(0.55f)
            scale.animateTo(1f, spring(Spring.DampingRatioHighBouncy, Spring.StiffnessMedium))
        }
    }
    IconButton(onClick = onClick) {
        Icon(
            imageVector = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = if (liked) "Rimuovi dai Mi piace" else "Mi piace",
            tint = tint ?: if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
        )
    }
}

@Composable
fun TrackRow(
    track: Track,
    selected: Boolean,
    liked: Boolean,
    onClick: () -> Unit,
    onLike: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null
) {
    val haptic = LocalHapticFeedback.current
    val corner by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (selected) 36.dp else 24.dp,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow),
        label = "rowCorner"
    )
    val shape = RoundedCornerShape(corner)
    val downloaded = track.id in AudioStore.downloadedIds
    val cached = track.id in AudioStore.cachedIds

    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onMore()
                }
            )
            .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Artwork(track.thumb, Modifier.size(56.dp), RoundedCornerShape(16.dp), px = 192)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            val titleColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
            Text(
                track.title,
                style = MaterialTheme.typography.titleMedium,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (downloaded || cached) {
                    Icon(
                        if (downloaded) Icons.Rounded.Download else Icons.Rounded.Storage,
                        contentDescription = if (downloaded) "Scaricato" else "In cache",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                }
                val sub = if (track.durationSec > 0) "${track.artist} · ${formatTime(track.durationSec * 1000)}" else track.artist
                Text(
                    sub,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        LikeButton(liked = liked, onClick = onLike)
        IconButton(onClick = onMore) {
            Icon(Icons.Rounded.MoreVert, contentDescription = tr("Altro"))
        }
        trailing?.invoke()
    }
}

@Composable
fun NewPlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Nuova playlist")) },
        text = {
            TextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text(tr("Nome della playlist")) }
            )
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name) }, enabled = name.isNotBlank()) { Text(tr("Crea")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Annulla")) } }
    )
}

@Composable
fun AddToPlaylistDialog(store: Store, track: Track, onDismiss: () -> Unit) {
    var creating by remember { mutableStateOf(false) }

    if (creating) {
        NewPlaylistDialog(
            onDismiss = { creating = false },
            onCreate = { name ->
                val p = store.createPlaylist(name)
                store.addToPlaylist(p.id, track)
                onDismiss()
            }
        )
    } else {
        val mine = store.playlists.filter { !it.fromGoogle }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(tr("Aggiungi a playlist")) },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    item {
                        PlaylistChoice("+ Nuova playlist", null) { creating = true }
                    }
                    items(mine, key = { it.id }) { p ->
                        PlaylistChoice(p.name, "${p.tracks.size} brani") {
                            store.addToPlaylist(p.id, track)
                            onDismiss()
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Chiudi")) } }
        )
    }
}

@Composable
private fun PlaylistChoice(title: String, subtitle: String?, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 4.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Sfocatura che si spegne sui dispositivi poco potenti (sfondo semplice al suo posto). */
fun androidx.compose.ui.Modifier.softBlur(radius: androidx.compose.ui.unit.Dp): androidx.compose.ui.Modifier =
    if (com.sonora.music.Perf.lite.value) this else this.blur(radius)

/** Sfocatura usata dallo stile Liquid Glass: rispetta l'intensità scelta in impostazioni. */
fun androidx.compose.ui.Modifier.glassBlur(default: androidx.compose.ui.unit.Dp = 24.dp): androidx.compose.ui.Modifier {
    val r = if (AppStyle.glass) AppStyle.glassBlur.dp else default
    return if (com.sonora.music.Perf.lite.value || r.value <= 0f) this else this.blur(r)
}
