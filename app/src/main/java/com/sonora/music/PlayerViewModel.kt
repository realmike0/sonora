@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sonora.music

import android.app.Application
import android.content.ComponentName
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import org.json.JSONObject
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class NowPlaying(
    val id: String,
    val title: String,
    val artist: String,
    val artwork: String?,
    val durationSec: Long
)

fun NowPlaying.toTrack() = Track(id, title, artist, artwork, durationSec)

enum class SyncState { Idle, Running, Done, Failed }

class PlayerViewModel(app: Application) : AndroidViewModel(app) {

    /** Profilo locale, Mi piace, playlist e impostazioni. */
    val store = Store(app).also { NotifBridge.store = it }

    // --- Navigazione ---
    var playerOpen by mutableStateOf(false)
    var loginOpen by mutableStateOf(false)
    var settingsOpen by mutableStateOf(false)
    /** Pagina delle impostazioni da aprire subito: "inbox" oppure "ticket-new". */
    var settingsStart by mutableStateOf<String?>(null)
    /** Artista aperto nella sua pagina (null = nessuna). */
    var artistOpen by mutableStateOf<String?>(null)

    var wrappedOpen by mutableStateOf(false)
    var queueOpen by mutableStateOf(false)
    var videoOn by mutableStateOf(false)
    var shuffleOn by mutableStateOf(false)
    var commentsOpen by mutableStateOf(false)
    var dedOpen by mutableStateOf(false)
    var mashupOpen by mutableStateOf(false)
    var toolsOpen by mutableStateOf(false)
    var artistCommunity by mutableStateOf<String?>(null)
    var speed by mutableStateOf(1f)
        private set
    var pitch by mutableStateOf(1f)
        private set

    /** Velocità e tono (come in ArchiveTune): indipendenti l'uno dall'altro. */
    fun setSpeedPitch(s: Float, p: Float) {
        speed = s.coerceIn(0.5f, 2f); pitch = p.coerceIn(0.5f, 2f)
        controller?.playbackParameters = androidx.media3.common.PlaybackParameters(speed, pitch)
    }

    /** minutes: 0 = spento, -1 = a fine brano. */
    fun setSleep(minutes: Int) {
        controller?.sendCustomCommand(
            androidx.media3.session.SessionCommand(CMD_SLEEP, android.os.Bundle.EMPTY),
            android.os.Bundle().apply { putInt("min", minutes) }
        )
    }
    var dedicateTrack by mutableStateOf<Track?>(null)
    var translateOn by mutableStateOf(false)
    var translation by mutableStateOf<List<String>?>(null)
    var translating by mutableStateOf(false)
    var translateFailed by mutableStateOf(false)
    private var translateJob: Job? = null

    /** Coda di riproduzione. */
    var queue by mutableStateOf<List<Track>>(emptyList())
        private set
    var queueIndex by mutableStateOf(0)
        private set

    private var maxPos = 0L

    /** Brano di cui è aperto il menu (pressione prolungata). */
    var menuTrack by mutableStateOf<Track?>(null)

    // --- Home ---
    var home by mutableStateOf<HomeData?>(null)
        private set
    var homeLoading by mutableStateOf(false)
        private set
    var homeError by mutableStateOf<String?>(null)
        private set
    private var homeJob: Job? = null
    private var queueFromSearch = false

    // --- Ricerca ---
    var query by mutableStateOf("")
    var results by mutableStateOf<List<Track>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    // --- Riproduzione ---
    var nowPlaying by mutableStateOf<NowPlaying?>(null)
        private set
    var wantsPlay by mutableStateOf(false)
        private set
    var isBuffering by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set

    val progress: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    // --- Testi ---
    var lyrics by mutableStateOf<Lyrics?>(null)
        private set
    var lyricsLoading by mutableStateOf(false)
        private set
    private var lyricsFor: String? = null
    private var lyricsJob: Job? = null
    private val lyricsCache = HashMap<String, Lyrics>()

    // --- Sincronizzazione Google ---
    var syncState by mutableStateOf(SyncState.Idle)
        private set
    var syncStatus by mutableStateOf("")
        private set
    var syncError by mutableStateOf<String?>(null)
        private set

    // --- Aggiornamenti da GitHub ---
    var update by mutableStateOf<Updater.Release?>(null)
        private set
    var updateDismissed by mutableStateOf(false)
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    var updateMessage by mutableStateOf<String?>(null)
        private set
    var checkingUpdate by mutableStateOf(false)
        private set

    // --- Cuffie ---
    var headset by mutableStateOf<HeadsetInfo?>(null)
    var headsetDismissed by mutableStateOf(false)

    private var controller: MediaController? = null
    private var searchJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            shuffleOn = player.shuffleModeEnabled
            sync(player)
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) refreshQueue(player)
        }
    }

    init {
        val context = getApplication<Application>()
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = future.get()
            controller = c
            c.addListener(listener)
            sync(c)
            refreshQueue(c)
        }, ContextCompat.getMainExecutor(context))

        home = HomeRepository.loadCached(app.filesDir)
        loadHome()
        refreshAccount()
        checkUpdate(manual = false)

        // Aggiorna la posizione mentre si ascolta (serve anche ai testi sincronizzati).
        viewModelScope.launch {
            while (true) {
                delay(250)
                controller?.let {
                    if (it.isPlaying) {
                        positionMs = it.currentPosition
                        if (positionMs > maxPos) maxPos = positionMs
                    }
                }
            }
        }
    }

    /** Cerca una release più nuova su GitHub (in automatico al massimo ogni 3 ore). */
    fun checkUpdate(manual: Boolean) {
        if (checkingUpdate) return
        val context = getApplication<Application>()
        val prefs = context.getSharedPreferences("sonora", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && !prefs.getBoolean("auto_update_check", true)) return
        if (!manual && now - prefs.getLong("upd_last", 0L) < 3 * 60 * 60 * 1000L) return
        checkingUpdate = true
        updateMessage = null
        viewModelScope.launch {
            try {
                val rel = Updater.latest()
                prefs.edit().putLong("upd_last", now).apply()
                if (rel != null && Updater.isNewer(rel.tag, Updater.currentVersion(context))) {
                    update = rel
                    updateDismissed = false
                } else {
                    update = null
                    if (manual) updateMessage = "Hai già l'ultima versione"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) updateMessage = "Controllo non riuscito: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                checkingUpdate = false
            }
        }
    }

    fun downloadUpdate() {
        val rel = update ?: return
        if (updateProgress != null) return
        val context = getApplication<Application>()
        updateProgress = 0f
        updateMessage = null
        viewModelScope.launch {
            try {
                val file = Updater.download(context, rel) { updateProgress = it }
                updateProgress = null
                if (!Updater.install(context, file)) {
                    updateMessage = "Consenti a Sonora di installare app, poi tocca di nuovo Aggiorna"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateProgress = null
                updateMessage = "Download non riuscito: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    /** "Inizia ad ascoltare": riproduzione casuale dei brani preferiti. */
    fun startFavorites() {
        val favorites = store.liked.toList().shuffled()
        val tracks = favorites.ifEmpty { home?.picks.orEmpty().shuffled() }
        if (tracks.isNotEmpty()) play(tracks, 0)
    }

    fun seekBy(deltaMs: Long) {
        val c = controller ?: return
        val target = (c.currentPosition + deltaMs).coerceAtLeast(0L)
        c.seekTo(if (durationMs > 0) target.coerceAtMost(durationMs) else target)
    }

    private fun sync(p: Player) {
        wantsPlay = p.playWhenReady && p.playbackState != Player.STATE_ENDED
        isBuffering = p.playbackState == Player.STATE_BUFFERING
        durationMs = p.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        positionMs = p.currentPosition
        val np = p.currentMediaItem?.let {
            NowPlaying(
                id = it.mediaId,
                title = it.mediaMetadata.title?.toString().orEmpty(),
                artist = it.mediaMetadata.artist?.toString().orEmpty(),
                artwork = it.mediaMetadata.artworkUri?.toString(),
                durationSec = (it.mediaMetadata.durationMs ?: 0L) / 1000
            )
        }
        if (np?.id != nowPlaying?.id && np != null) {
            nowPlaying?.let { logPlay(it) }
            maxPos = 0L
            val track = np.toTrack()
            store.recordPlayed(track)
            if (queueFromSearch) store.recordSearchPlay(track)
        }
        val changedNow = np?.id != nowPlaying?.id || wantsPlay != lastWidgetPlaying
        nowPlaying = np
        if (changedNow) {
            lastWidgetPlaying = wantsPlay
            Widgets.setNow(getApplication(), np?.title, np?.artist, wantsPlay, np?.artwork)
        }
        if (np?.id != lyricsFor) {
            lyricsFor = np?.id
            loadLyrics(np)
        }
    }

    private var lastWidgetPlaying = false

    /** Registra l'ascolto (almeno 15 secondi, o metà del brano). */
    private fun logPlay(np: NowPlaying) {
        val dur = np.durationSec * 1000
        if (maxPos >= 15_000L || (dur > 0 && maxPos >= dur / 2)) {
            PlayLog.add(PlayEvent(System.currentTimeMillis(), np.id, np.title, np.artist, np.artwork, maxPos))
        }
    }

    private fun refreshQueue(p: Player) {
        queue = (0 until p.mediaItemCount).map {
            val m = p.getMediaItemAt(it)
            Track(
                m.mediaId, m.mediaMetadata.title?.toString().orEmpty(), m.mediaMetadata.artist?.toString().orEmpty(),
                m.mediaMetadata.artworkUri?.toString(), (m.mediaMetadata.durationMs ?: 0L) / 1000
            )
        }
        queueIndex = p.currentMediaItemIndex
    }

    /** Interruttore audio ↔ video originale: ricarica la coda con il flusso video (o solo audio) dalla posizione attuale. */
    fun setVideo(on: Boolean) {
        val c = controller ?: return
        VideoMode.on = on
        videoOn = on
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, !on).build()
        if (c.mediaItemCount == 0) return
        val idx = c.currentMediaItemIndex
        val pos = c.currentPosition
        val playing = c.playWhenReady
        val items = (0 until c.mediaItemCount).map { c.getMediaItemAt(it) }
        c.setMediaItems(items, idx, pos)
        c.prepare()
        c.playWhenReady = playing
    }

    fun bindVideo(view: android.view.TextureView?) {
        val c = controller ?: return
        if (view != null) c.setVideoTextureView(view) else c.clearVideoSurface()
    }

    fun jumpTo(i: Int) {
        controller?.let { it.seekTo(i, 0L); it.play() }
    }

    fun removeFromQueue(i: Int) {
        controller?.removeMediaItem(i)
    }

    fun moveInQueue(from: Int, to: Int) {
        controller?.moveMediaItem(from, to)
    }

    /** "Riproduci dopo": subito dopo il brano attuale. */
    fun playNext(track: Track) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) play(listOf(track), 0) else c.addMediaItem(c.currentMediaItemIndex + 1, track.toMediaItem())
    }

    fun addToQueue(track: Track) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) play(listOf(track), 0) else c.addMediaItem(track.toMediaItem())
    }

    private fun loadLyrics(np: NowPlaying?) {
        lyricsJob?.cancel()
        translateJob?.cancel()
        translating = false
        translation = null
        lyrics = null
        if (np == null) {
            lyricsLoading = false
            return
        }
        lyricsCache[np.id]?.let {
            lyrics = it
            lyricsLoading = false
            return
        }
        lyricsLoading = true
        lyricsJob = viewModelScope.launch {
            val found = LyricsRepository.fetch(store.lyricsSource, np.title, np.artist, np.durationSec)
            if (found != null) lyricsCache[np.id] = found
            lyrics = found
            lyricsLoading = false
        }
    }

    // ───────── Ricerca e riproduzione ─────────

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        if (playLink(q)) return
        searchJob?.cancel()
        store.markSearched()
        searchJob = viewModelScope.launch {
            loading = true
            error = null
            try {
                val found = MusicRepository.search(q)
                results = found
                if (found.isEmpty()) error = "Nessun risultato per \"$q\""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Ricerca non riuscita: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (isActive) loading = false
            }
        }
    }

    fun play(tracks: List<Track>, index: Int, fromSearch: Boolean = false) {
        if (guestLocked()) return
        val c = controller ?: return
        if (tracks.isEmpty()) return
        queueFromSearch = fromSearch
        c.setMediaItems(tracks.map { it.toMediaItem() }, index.coerceIn(0, tracks.lastIndex), 0L)
        c.prepare()
        c.play()
    }

    fun playFrom(index: Int) = play(results, index, fromSearch = true)

    fun toggleTranslate() {
        translateOn = !translateOn
        translateFailed = false
        if (translateOn) ensureTranslation()
    }

    /** Se la traduzione è accesa e manca per questo testo, la scarica. */
    fun ensureTranslation() {
        val l = lyrics ?: return
        if (!translateOn || translation != null || translating) return
        translating = true
        translateFailed = false
        translateJob = viewModelScope.launch {
            val result = LyricsTranslator.translate(l.lines.map { it.text }, com.sonora.music.ui.Lang.effective())
            if (lyrics === l) {
                translation = result
                translateFailed = result == null
            }
            translating = false
        }
    }

    var mixing by mutableStateOf(false)
    var mixError by mutableStateOf<String?>(null)

    /** "Mix AI": riordina i brani che seguono quello in corso per un flusso fluido e accende la sovrapposizione. */
    fun aiMixQueue() {
        val c = controller ?: return
        val cur = c.currentMediaItemIndex
        val upcoming = queue.drop(cur + 1)
        if (upcoming.size < 3 || mixing) return
        mixing = true
        mixError = null
        viewModelScope.launch {
            try {
                val order = Ai.mixOrder(getApplication(), upcoming)
                // Realizza la nuova sequenza con spostamenti, un brano alla volta.
                order.forEachIndexed { pos, srcIdx ->
                    val currentPositions = (0 until upcoming.size).toMutableList()
                    // calcola dove si trova ora il brano "srcIdx" tenendo conto degli spostamenti già fatti
                    val placed = order.take(pos).toSet()
                    val remaining = (0 until upcoming.size).filter { it !in placed }
                    val from = cur + 1 + pos + remaining.indexOf(srcIdx)
                    val to = cur + 1 + pos
                    if (from != to) c.moveMediaItem(from, to)
                }
                getApplication<Application>().getSharedPreferences("sonora", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("mix_overlap", true).apply()
            } catch (e: Exception) {
                mixError = e.message ?: "Mix non riuscito"
            } finally {
                mixing = false
            }
        }
    }

    fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
        shuffleOn = c.shuffleModeEnabled
    }

    fun togglePlay() {
        if (guestLocked()) return
        val c = controller ?: return
        if (c.playWhenReady && c.playbackState != Player.STATE_ENDED) c.pause() else c.play()
    }

    fun next() {
        if (guestLocked()) return
        controller?.seekToNext()
    }

    fun previous() {
        if (guestLocked()) return
        controller?.seekToPrevious()
    }

    fun seekToFraction(fraction: Float) {
        if (durationMs > 0) seekToMs((fraction * durationMs).toLong())
    }

    // ───────── Sonora Connect, ascolto insieme e link ─────────

    private val livePrefs get() = getApplication<Application>().getSharedPreferences("sonora", android.content.Context.MODE_PRIVATE)
    var connectOn by mutableStateOf(livePrefs.getBoolean("connect_on", false))
        private set
    var liveOpen by mutableStateOf(false)
    var communityOpen by mutableStateOf(false)
    var liveDevices by mutableStateOf<List<SonoraId.LiveDevice>>(emptyList())
        private set
    var liveError by mutableStateOf<String?>(null)
        private set
    var roomCode by mutableStateOf<String?>(null)
        private set
    var roomHost by mutableStateOf(false)
        private set
    var roomMsg by mutableStateOf<String?>(null)
        private set

    private fun myLiveState(): SonoraId.LiveState? = nowPlaying?.let {
        val c = controller
        SonoraId.LiveState(
            it.id, it.title, it.artist, it.artwork, c?.currentPosition ?: positionMs,
            durationMs.takeIf { d -> d > 0 } ?: (it.durationSec * 1000), wantsPlay
        )
    }

    private var connSock: LiveSocket? = null
    private var roomSock: LiveSocket? = null
    private val devMap = LinkedHashMap<String, SonoraId.LiveDevice>()
    var roomCount by mutableIntStateOf(0)
        private set
    private var hostSt: SonoraId.LiveState? = null
    private var hostStAt = 0L
    private var hostLoadAt = 0L
    private var sentId: String? = null
    private var sentPlaying = false
    private var sentPos = 0L
    private var sentT = 0L

    init { startLive() }

    private fun toast(m: String) = android.widget.Toast.makeText(getApplication(), com.sonora.music.ui.tr(m), android.widget.Toast.LENGTH_SHORT).show()

    private fun startConnect() {
        connSock?.close()
        devMap.clear(); liveDevices = emptyList()
        connSock = LiveSocket(getApplication(), "k=u", onOpen = { liveError = null; pushState(true) }, onMsg = { m ->
            when (m.optString("t")) {
                "devs" -> {
                    devMap.clear()
                    val a = m.optJSONArray("list")
                    if (a != null) for (i in 0 until a.length()) devOf(a.getJSONObject(i))?.let { devMap[it.did] = it }
                    liveDevices = devMap.values.toList()
                }
                "dev" -> { devOf(m)?.let { devMap[it.did] = it }; liveDevices = devMap.values.toList() }
                "gone" -> { devMap.remove(m.optString("did")); liveDevices = devMap.values.toList() }
                "cmd" -> runRemote(m.optString("cmd"), m.optString("arg"))
                "err" -> liveError = m.optString("m")
            }
        }, onDown = { fatal ->
            if (fatal != null) {
                // Errore definitivo (sessione scaduta / non autorizzato): fermo senza martellare il server.
                val dead = connSock
                connSock = null
                connectOn = false
                livePrefs.edit().putBoolean("connect_on", false).apply()
                dead?.close()
                liveError = fatal
            } else {
                liveError = "Riconnessione…"
            }
        }).also { it.start() }
    }

    private fun devOf(o: JSONObject): SonoraId.LiveDevice? {
        val did = o.optString("did").ifEmpty { return null }
        val s = o.optJSONObject("state")
        val st = s?.takeIf { it.optString("id").isNotEmpty() }?.let {
            SonoraId.LiveState(it.optString("id"), it.optString("title"), it.optString("artist"), it.optString("thumb").ifEmpty { null },
                it.optLong("pos"), it.optLong("dur"), it.optBoolean("playing"), it.optLong("at"))
        }
        return SonoraId.LiveDevice(did, o.optString("name"), st)
    }

    private fun stateJson(s: SonoraId.LiveState) = JSONObject().put("id", s.id).put("title", s.title).put("artist", s.artist)
        .put("thumb", s.thumb ?: "").put("pos", s.pos).put("dur", s.dur).put("playing", s.playing)

    /** Manda subito il mio stato (Connect) e, se sono l'host, quello della stanza. */
    private fun pushState(force: Boolean = false) {
        val s = myLiveState() ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        val expected = if (sentPlaying) sentPos + (now - sentT) else sentPos
        val changed = s.id != sentId || s.playing != sentPlaying || kotlin.math.abs(s.pos - expected) > 1500L
        if (!force && !changed && now - sentT < 4000L) return
        sentId = s.id; sentPlaying = s.playing; sentPos = s.pos; sentT = now
        val msg = JSONObject().put("t", "state").put("state", stateJson(s))
        if (connectOn) connSock?.takeIf { it.connected }?.send(msg)
        if (roomHost) roomSock?.takeIf { it.connected }?.send(msg)
    }

    private fun startLive() {
        viewModelScope.launch {
            while (true) {
                delay(700L)
                if (!SonoraId.signedIn) continue
                if (connectOn && connSock == null) startConnect()
                pushState()

                // Fallback REST per Sonora Connect (utile se il WebSocket/HUB non è disponibile sul server).
                if (connectOn) {
                    val ws = connSock
                    if (ws == null || !ws.connected) {
                        try {
                            val r = SonoraId.livePing(getApplication(), myLiveState())
                            devMap.clear(); r.devices.forEach { devMap[it.did] = it }
                            liveDevices = devMap.values.toList()
                            r.cmds.forEach { (cmd, arg) -> runRemote(cmd, arg) }
                            if (liveError == "Riconnessione…") liveError = null
                        } catch (_: Exception) {
                            // silenzioso: riprova al prossimo giro
                        }
                    }
                }

                // Fallback REST per Ascolta insieme.
                val code = roomCode
                if (code != null) {
                    val ws = roomSock
                    if (roomHost) {
                        // Host: se il WebSocket non è connesso, pubblico lo stato via REST.
                        if (ws == null || !ws.connected) {
                            try { myLiveState()?.let { SonoraId.roomSet(getApplication(), code, it) } } catch (_: Exception) { }
                        }
                    } else {
                        // Guest: sincronizza anche senza WebSocket.
                        followHost()
                        if (ws == null || !ws.connected) {
                            try {
                                val info = SonoraId.roomGet(getApplication(), code)
                                info.state?.let { st ->
                                    val age = (info.now - st.at).coerceAtLeast(0L)
                                    hostSt = st.copy(pos = st.pos + if (st.playing) age else 0L)
                                    hostStAt = android.os.SystemClock.elapsedRealtime()
                                    followHost()
                                }
                            } catch (_: Exception) { }
                        }
                    }
                }
            }
        }
    }

    private fun runRemote(cmd: String, arg: String) {
        when (cmd) {
            "toggle" -> togglePlay()
            "play" -> controller?.play()
            "pause" -> controller?.pause()
            "next" -> next()
            "prev" -> previous()
            "seek" -> arg.toLongOrNull()?.let { seekToMs(it) }
        }
    }

    fun setConnect(on: Boolean) {
        connectOn = on
        livePrefs.edit().putBoolean("connect_on", on).apply()
        if (on) { if (SonoraId.signedIn) startConnect() else liveError = "Accedi con Sonora ID" }
        else { connSock?.close(); connSock = null; devMap.clear(); liveDevices = emptyList() }
    }

    /** Telecomando: comando istantaneo a un altro tuo dispositivo con Sonora Connect acceso. */
    fun sendRemote(did: String, cmd: String, arg: String = "") {
        val ok = connSock?.send(JSONObject().put("t", "cmd").put("to", did).put("cmd", cmd).put("arg", arg)) ?: false
        if (!ok) liveError = "Non connesso"
    }

    private fun openRoom(code: String, asHost: Boolean = false) {
        roomSock?.close()
        hostSt = null
        roomCode = code; roomHost = asHost; roomCount = 0; roomMsg = null
        roomSock = LiveSocket(getApplication(), "k=r&code=$code", onOpen = {
            roomMsg = null
            if (roomHost) pushState(true)
        }, onMsg = { m ->
            when (m.optString("t")) {
                "hello" -> {
                    val serverHost = m.optString("role") == "host"
                    // Chi ha creato la stanza resta host anche se il server ha dubbi sul device id.
                    roomHost = if (asHost) true else serverHost
                    roomMsg = null
                    roomCount = m.optInt("n", roomCount)
                    if (roomHost) pushState(true) else gotHost(m.optJSONObject("st"), m.optLong("now"))
                }
                "st" -> if (!roomHost) gotHost(m.optJSONObject("st"), m.optLong("now"))
                "n" -> roomCount = m.optInt("n")
                "closed" -> {
                    toast("La stanza è stata chiusa dall'host")
                    val s = roomSock
                    roomSock = null; roomCode = null; roomHost = false; hostSt = null; roomCount = 0
                    s?.close()
                }
                "err" -> roomMsg = m.optString("m")
            }
        }, onDown = { fatal ->
            if (fatal == null) roomMsg = "Connessione al server in corso… (se resta così, aggiorna il server)"
            if (fatal != null) {
                roomMsg = fatal
                val s = roomSock
                roomSock = null; roomCode = null; roomHost = false; hostSt = null; roomCount = 0
                s?.close()
            }
        }).also { it.start() }
    }

    private fun gotHost(o: JSONObject?, serverNow: Long) {
        val s = o?.takeIf { it.optString("id").isNotEmpty() } ?: return
        val st = SonoraId.LiveState(s.optString("id"), s.optString("title"), s.optString("artist"), s.optString("thumb").ifEmpty { null },
            s.optLong("pos"), s.optLong("dur"), s.optBoolean("playing"), s.optLong("at"))
        // Tolgo l'età del dato: la posizione è riferita al momento in cui l'host l'ha inviata.
        val age = (serverNow - st.at).coerceAtLeast(0L)
        hostSt = st.copy(pos = st.pos + if (st.playing) age else 0L)
        hostStAt = android.os.SystemClock.elapsedRealtime()
        followHost()
    }

    fun createRoom() {
        if (roomCode != null) return
        viewModelScope.launch {
            roomMsg = null
            try {
                val st = myLiveState() ?: throw java.io.IOException("Avvia prima un brano")
                val code = SonoraId.roomCreate(getApplication(), st)
                openRoom(code, asHost = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                roomMsg = e.message
            }
        }
    }

    fun joinRoom(code: String) {
        val clean = code.trim().uppercase()
        if (clean.length < 4) return
        roomMsg = null
        openRoom(clean, asHost = false)
        // Fallback REST: se il WebSocket tarda/non arriva, il guest si sincronizza comunque.
        viewModelScope.launch {
            try {
                val info = SonoraId.roomGet(getApplication(), clean)
                if (roomCode == clean && !roomHost) {
                    info.state?.let { st ->
                        val age = (info.now - st.at).coerceAtLeast(0L)
                        hostSt = st.copy(pos = st.pos + if (st.playing) age else 0L)
                        hostStAt = android.os.SystemClock.elapsedRealtime()
                        followHost()
                    }
                }
            } catch (_: Exception) {
                // il WS riproverà
            }
        }
    }

    fun leaveRoom() {
        val code = roomCode ?: return
        if (roomHost) {
            roomSock?.send(JSONObject().put("t", "close"))
            viewModelScope.launch { runCatching { SonoraId.roomClose(getApplication(), code) } }
        }
        val s = roomSock
        roomSock = null
        roomCode = null
        roomHost = false
        roomMsg = null
        hostSt = null
        roomCount = 0
        s?.close()
    }

    /** Chi entra nella stanza segue l'host: stesso brano, stessa posizione, play e pausa insieme. */
    private fun followHost() {
        val st = hostSt ?: return
        val c = controller ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        val target = (st.pos + if (st.playing) now - hostStAt else 0L).coerceAtLeast(0L)
        if (nowPlaying?.id != st.id) {
            if (now - hostLoadAt < 2500L) return
            hostLoadAt = now
            queueFromSearch = false
            c.setMediaItems(listOf(Track(st.id, st.title, st.artist, st.thumb, st.dur / 1000).toMediaItem()), 0, target)
            c.prepare()
            c.playWhenReady = st.playing
            return
        }
        if (c.playbackState == Player.STATE_IDLE || c.playbackState == Player.STATE_ENDED) {
            c.prepare()
            c.playWhenReady = st.playing
        }
        if (c.mediaItemCount > 0 && kotlin.math.abs(c.currentPosition - target) > 2500L && now - hostLoadAt > 2000L) {
            hostLoadAt = now
            c.seekTo(target.coerceAtLeast(0L))
        }
        if (c.playWhenReady != st.playing) c.playWhenReady = st.playing
    }

    /** Chi segue l'host non può comandare la riproduzione. */
    private fun guestLocked(): Boolean {
        if (roomCode != null && !roomHost) { toast("Stai seguendo l'host: i comandi li ha lui"); return true }
        return false
    }

    /** Apre un link di YouTube Music / YouTube (condiviso da un'altra app o incollato nella ricerca). */
    fun playLink(text: String?): Boolean {
        val id = MusicRepository.idFromLink(text) ?: return false
        viewModelScope.launch {
            val t = MusicRepository.trackFromId(id)
            if (t != null) play(listOf(t), 0)
            else android.widget.Toast.makeText(getApplication(), com.sonora.music.ui.tr("Link non valido o brano non disponibile"), android.widget.Toast.LENGTH_LONG).show()
        }
        return true
    }

    fun seekToMs(ms: Long) {
        if (guestLocked()) return
        val c = controller ?: return
        c.seekTo(ms)
        positionMs = ms
    }

    // ───────── Home ─────────

    fun loadHome(force: Boolean = false) {
        val cached = home
        if (!force && cached != null && cached.day == HomeRepository.today()) return
        if (homeJob?.isActive == true) return
        homeJob = viewModelScope.launch {
            homeLoading = true
            homeError = null
            try {
                val personal = store.liked.toList() + store.played.take(30)
                val data = HomeRepository.load(store.googleCookie, personal)
                home = data
                HomeRepository.saveCached(getApplication<Application>().filesDir, data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (home == null) homeError = "Impossibile caricare la Home: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                homeLoading = false
            }
        }
    }

    // ───────── Download ─────────

    fun download(track: Track) {
        store.remember(track)
        AudioStore.download(track)
    }

    fun removeOffline(id: String) = AudioStore.remove(id)

    // ───────── Account Google ─────────

    private fun refreshAccount() {
        val cookie = store.googleCookie ?: return
        viewModelScope.launch {
            GoogleSync.fetchAccount(cookie)?.let { store.updateAccount(it.name, it.photo) }
        }
    }

    fun connectGoogle(cookie: String) {
        store.updateGoogleCookie(cookie)
        loginOpen = false
        refreshAccount()
        syncGoogle()
        loadHome(force = true)
    }

    fun syncGoogle() {
        val cookie = store.googleCookie ?: return
        if (syncState == SyncState.Running) return
        syncState = SyncState.Running
        syncError = null
        syncStatus = ""
        viewModelScope.launch {
            try {
                val imported = GoogleSync.importAll(cookie) { syncStatus = it }
                store.replaceGooglePlaylists(imported)
                syncState = SyncState.Done
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                syncError = e.message ?: "Sincronizzazione non riuscita"
                syncState = SyncState.Failed
            }
        }
    }

    fun disconnectGoogle() {
        store.updateGoogleCookie(null)
        store.updateAccount(null, null)
        syncState = SyncState.Idle
        syncError = null
        CookieManager.getInstance().removeAllCookies(null)
    }

    fun finishOnboarding(name: String) {
        store.completeOnboarding(name)
    }

    override fun onCleared() {
        controller?.run {
            removeListener(listener)
            release()
        }
        controller = null
        super.onCleared()
    }
}
