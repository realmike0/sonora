package com.sonora.music

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.sonora.music.ui.sized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val thumb: String?,
    val durationSec: Long
)

fun Track.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setArtworkUri(thumb?.sized(544)?.let(Uri::parse))
                .setDurationMs(durationSec * 1000)
                .build()
        )
        .build()

/** Modalità video originale: quando è attiva i brani si riproducono con il flusso video di YouTube. */
object VideoMode {
    @Volatile var on = false
}

const val VIDEO_SCHEME = "ytmv"

fun trackVideoUri(videoId: String): Uri =
    Uri.Builder().scheme(VIDEO_SCHEME).authority("track").appendPath(videoId).build()

/** Informazioni extra sul brano, mostrate nel menu a tendina. */
data class TrackDetails(val published: String?, val views: Long?)

/** Formato e livello di qualità scelti dall'utente (YouTube offre solo M4A/AAC e WebM/Opus). */
object AudioPrefs {
    @Volatile var codec = "m4a"      // "m4a" | "webm"
    @Volatile var level = "high"     // "high" | "medium" | "low"

    fun load(c: android.content.Context) {
        val p = c.getSharedPreferences("sonora", android.content.Context.MODE_PRIVATE)
        codec = p.getString("aq_codec", "m4a") ?: "m4a"
        level = p.getString("aq_level", "high") ?: "high"
    }

    fun save(c: android.content.Context, codec: String, level: String) {
        this.codec = codec
        this.level = level
        c.getSharedPreferences("sonora", android.content.Context.MODE_PRIVATE)
            .edit().putString("aq_codec", codec).putString("aq_level", level).apply()
    }
}

object MusicRepository {

    private val detailsCache = ConcurrentHashMap<String, TrackDetails>()

    private fun StreamInfo.toDetails(): TrackDetails {
        val date = runCatching {
            uploadDate?.offsetDateTime()?.toLocalDate()
                ?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(Locale.ITALY))
        }.getOrNull() ?: textualUploadDate
        return TrackDetails(date?.takeIf { it.isNotBlank() }, viewCount.takeIf { it >= 0 })
    }

    /** Data di pubblicazione e visualizzazioni (con cache in memoria). */
    suspend fun details(videoId: String): TrackDetails? = withContext(Dispatchers.IO) {
        detailsCache[videoId]?.let { return@withContext it }
        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            info.toDetails().also { detailsCache[videoId] = it }
        } catch (e: Exception) {
            null
        }
    }

    private const val STREAM_TTL_MS = 3 * 60 * 60 * 1000L // gli URL di YouTube scadono dopo ~6h

    private val streamCache = ConcurrentHashMap<String, Pair<String, Long>>()

    /** Cerca brani su YouTube Music. */
    suspend fun search(query: String): List<Track> = withContext(Dispatchers.IO) {
        val extractor = ServiceList.YouTube.getSearchExtractor(
            query,
            listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
            ""
        )
        extractor.fetchPage()
        extractor.initialPage.items
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { it.toTrack() }
            .distinctBy { it.id }
    }

    /**
     * Restituisce l'URL diretto del miglior stream audio. Chiamata bloccante:
     * va usata solo da thread di caricamento (es. il DataSource di ExoPlayer).
     */
    fun resolveAudioUrl(videoId: String): String {
        val now = System.currentTimeMillis()
        streamCache[videoId]?.let { (url, time) ->
            if (now - time < STREAM_TTL_MS) return url
        }

        val info = StreamInfo.getInfo(
            ServiceList.YouTube,
            "https://www.youtube.com/watch?v=$videoId"
        )
        val candidates = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val wanted = candidates.filter { it.format?.suffix == AudioPrefs.codec }.ifEmpty { candidates }
        val sorted = wanted.sortedBy { it.averageBitrate }
        val best = when (AudioPrefs.level) {
            "low" -> sorted.firstOrNull()
            "medium" -> sorted.getOrNull(sorted.size / 2)
            else -> sorted.lastOrNull()
        } ?: info.audioStreams.firstOrNull { it.isUrl }
            ?: throw IOException("Nessuno stream audio disponibile")

        streamCache[videoId] = best.content to now
        return best.content
    }

    private val videoCache = ConcurrentHashMap<String, Pair<String, Long>>()

    /** URL del miglior flusso video con audio già insieme (progressivo, di solito 360p/720p). Chiamata bloccante. */
    fun resolveVideoUrl(videoId: String): String {
        val now = System.currentTimeMillis()
        videoCache[videoId]?.let { (url, time) -> if (now - time < STREAM_TTL_MS) return url }
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        val best = info.videoStreams
            .filter { it.isUrl && !it.isVideoOnly && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.height }
            ?: throw IOException("Video non disponibile per questo brano")
        videoCache[videoId] = best.content to now
        return best.content
    }

    fun invalidate(videoId: String) {
        streamCache.remove(videoId)
        videoCache.remove(videoId)
    }

    /** Estrae l'id di un brano da un link di YouTube Music, YouTube o youtu.be (anche dentro un testo condiviso). */
    fun idFromLink(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return Regex("(?:youtube\\.com/(?:watch\\?[^\\s]*?v=|shorts/|embed/)|youtu\\.be/)([\\w-]{11})").find(text)?.groupValues?.get(1)
    }

    /** Carica titolo, artista e copertina di un brano dal suo id (per i link condivisi). */
    suspend fun trackFromId(id: String): Track? = withContext(Dispatchers.IO) {
        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
            Track(
                id = id,
                title = info.name,
                artist = (info.uploaderName ?: "").removeSuffix(" - Topic"),
                thumb = info.thumbnails.maxByOrNull { it.height }?.url ?: info.thumbnails.lastOrNull()?.url,
                durationSec = info.duration
            )
        } catch (e: Exception) {
            null
        }
    }

    internal fun StreamInfoItem.toTrack(): Track? {
        val id = Uri.parse(url).getQueryParameter("v") ?: return null
        return Track(
            id = id,
            title = name,
            artist = (uploaderName ?: "").removeSuffix(" - Topic"),
            thumb = thumbnails.maxByOrNull { it.height }?.url ?: thumbnails.lastOrNull()?.url,
            durationSec = duration
        )
    }
}
