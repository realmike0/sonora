package com.sonora.music

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Sonora ID: account con email e password per sincronizzare i brani preferiti tra dispositivi. */
object SonoraId {
    private fun prefs(c: Context) = c.getSharedPreferences("sonora", Context.MODE_PRIVATE)

    var email by mutableStateOf<String?>(null)
        private set
    var verified by mutableStateOf(true)
        private set
    var syncing by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    private var token: String? = null

    val signedIn: Boolean get() = token != null

    fun authHeader(): String? = token?.let { "Bearer $it" }

    fun init(c: Context) {
        token = prefs(c).getString("sid_token", null)
        email = prefs(c).getString("sid_email", null)
        verified = prefs(c).getBoolean("sid_verified", true)
        if (token == null) email = null
        pull(c)
    }

    /**
     * Se c'è il Framework, è lui a decidere quale account è attivo (puoi cambiarlo da lì).
     * La prima volta Sonora gli passa l'account che ha già; dopo, se tolgono l'account dal Framework, esce anche Sonora.
     */
    fun pull(c: Context) {
        if (!Framework.installed(c)) return
        val st = Framework.state(c) ?: return
        val p = prefs(c)
        val migrated = p.getBoolean("fw_migrated", false)
        if (st.email != null && !st.token.isNullOrEmpty()) {
            p.edit().putBoolean("fw_migrated", true).apply()
            if (st.email != email || st.token != token || st.verified != verified) {
                token = st.token
                email = st.email
                verified = st.verified
                p.edit().putString("sid_token", st.token).putString("sid_email", st.email).putBoolean("sid_verified", st.verified).apply()
            }
        } else if (token != null && !migrated) {
            p.edit().putBoolean("fw_migrated", true).apply()
            Framework.adopt(c, email.orEmpty(), token!!, verified)
        } else if (token != null && migrated) {
            clearLocal(c, tellFramework = false)
        }
    }

    private suspend fun call(c: Context, method: String, path: String, body: JSONObject?, auth: Boolean): JSONObject =
        withContext(Dispatchers.IO) {
            val base = Tracking.serverUrl(c)
            if (base.isEmpty()) throw IOException("Server non configurato")
            val b = Request.Builder().url(base + path)
                .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()))
                .header("User-Agent", "Sonora")
                .header("x-device-id", Framework.deviceId(c))
                .header("x-device-name", Framework.deviceName())
            if (auth) b.header("Authorization", "Bearer ${token ?: ""}")
            Http.client.newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                if (auth && r.code == 401) {
                    // Sessione scaduta o revocata: si esce e si chiede di rientrare.
                    clearLocal(c)
                    throw IOException("Sessione scaduta: accedi di nuovo")
                }
                if (auth && r.code == 404 && json.optString("error").startsWith("Nessuna verifica")) {
                    // Account vecchio: il codice parte solo al prossimo accesso.
                    clearLocal(c)
                    throw IOException("Esci e rientra con email e password per ricevere il codice")
                }
                if (!r.isSuccessful) throw IOException(json.optString("error").ifEmpty { "Errore del server (${r.code})" })
                json
            }
        }

    private fun accept(c: Context, mail: String, r: JSONObject) {
        val t = r.optString("token").ifEmpty { throw IOException("Risposta non valida") }
        token = t
        email = mail
        verified = r.optBoolean("verified", false)
        prefs(c).edit().putString("sid_token", t).putString("sid_email", mail).putBoolean("sid_verified", verified).remove("sid_removed").apply()
        Framework.adopt(c, mail, t, verified)
    }

    private fun setVerified(c: Context, v: Boolean) {
        verified = v
        prefs(c).edit().putBoolean("sid_verified", v).apply()
        email?.let { Framework.setVerified(c, it, v) }
    }

    /** Controlla sul server se l'email è già verificata (da chiamare quando si apre il Profilo). */
    suspend fun refreshStatus(c: Context) {
        if (!signedIn) return
        runCatching { setVerified(c, call(c, "GET", "/v1/id/me", null, auth = true).optBoolean("verified", false)) }
    }

    suspend fun verifyEmail(c: Context, code: String) {
        call(c, "POST", "/v1/id/verify", JSONObject().put("code", code.trim()), auth = true)
        setVerified(c, true)
    }

    suspend fun resendCode(c: Context) {
        call(c, "POST", "/v1/id/resend", JSONObject(), auth = true)
    }

    suspend fun register(c: Context, mail: String, password: String) {
        val m = mail.trim()
        val r = call(c, "POST", "/v1/id/register", JSONObject().put("email", m).put("password", password), auth = false)
        accept(c, m, r)
    }

    suspend fun login(c: Context, mail: String, password: String) {
        val m = mail.trim()
        val r = call(c, "POST", "/v1/id/login", JSONObject().put("email", m).put("password", password), auth = false)
        accept(c, m, r)
    }

    private fun clearLocal(c: Context, tellFramework: Boolean = true) {
        if (tellFramework) email?.let { Framework.remove(c, it) }
        token = null
        email = null
        verified = true
        prefs(c).edit().remove("sid_token").remove("sid_email").remove("sid_verified").remove("sid_removed").apply()
    }

    suspend fun logout(c: Context) {
        runCatching { call(c, "POST", "/v1/id/logout", JSONObject(), auth = true) }
        clearLocal(c)
    }

    /** Elimina l'account e i preferiti dal server (sul telefono resta tutto). */
    suspend fun delete(c: Context) {
        call(c, "DELETE", "/v1/id", null, auth = true)
        clearLocal(c)
    }

    /** Ricorda che un brano è stato tolto dai preferiti, così alla prossima sincronizzazione sparisce anche dal server. */
    fun onUnlike(c: Context, id: String) {
        if (!signedIn) return
        val p = prefs(c)
        val set = (p.getStringSet("sid_removed", emptySet()) ?: emptySet()).toMutableSet()
        set.add(id)
        p.edit().putStringSet("sid_removed", set).apply()
    }

    /** Invia i preferiti del telefono e unisce quelli del server. */
    suspend fun sync(c: Context, store: Store) {
        if (!signedIn || syncing) return
        syncing = true
        message = null
        try {
            val p = prefs(c)
            val removed = (p.getStringSet("sid_removed", emptySet()) ?: emptySet()).toList()
            val body = JSONObject()
                .put("likes", JSONArray(store.liked.toList().take(1000).map { t ->
                    JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist)
                        .put("thumb", t.thumb ?: "").put("dur", t.durationSec)
                }))
                .put("removed", JSONArray(removed))
            val r = call(c, "POST", "/v1/id/sync", body, auth = true)
            val arr = r.optJSONArray("likes") ?: JSONArray()
            val remote = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Track(o.getString("id"), o.optString("title"), o.optString("artist"), o.optString("thumb").ifEmpty { null }, o.optLong("dur"))
            }
            store.setLikedFromSync(remote)
            p.edit().remove("sid_removed").apply()
            syncPlaylists(c, store)
            runCatching { avatarPull(c) }
            message = "Sincronizzato"
        } catch (e: IOException) {
            message = e.message ?: "Sincronizzazione non riuscita"
        } finally {
            syncing = false
        }
    }

    /** Sincronizza le playlist create nell'app (quelle importate da Google restano dove sono). */
    private suspend fun syncPlaylists(c: Context, store: Store) {
        val mine = store.playlists.toList().filter { !it.fromGoogle }
        val body = JSONObject()
            .put("playlists", JSONArray(mine.map { pl ->
                JSONObject().put("id", pl.id).put("name", pl.name).put("updated", pl.updated)
                    .put("tracks", JSONArray(pl.tracks.take(500).map { t ->
                        JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist).put("thumb", t.thumb ?: "").put("dur", t.durationSec)
                    }))
            }))
            .put("removed", JSONArray(store.removedPlaylists.toList()))
        val r = call(c, "POST", "/v1/id/sync-playlists", body, auth = true)
        val arr = r.optJSONArray("playlists") ?: JSONArray()
        val remote = ArrayList<Playlist>()
        val deleted = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optBoolean("deleted")) { deleted.add(o.getString("id")); continue }
            val ta = o.optJSONArray("tracks") ?: JSONArray()
            remote.add(Playlist(
                o.getString("id"), o.optString("name", "Playlist"),
                (0 until ta.length()).map { k ->
                    val t = ta.getJSONObject(k)
                    Track(t.getString("id"), t.optString("title"), t.optString("artist"), t.optString("thumb").ifEmpty { null }, t.optLong("dur"))
                },
                false, o.optLong("updated")
            ))
        }
        store.applySyncedPlaylists(remote, deleted)
    }

    // ---- Dediche ----
    data class Dedication(
        val id: String, val from: String, val to: String, val msg: String,
        val track: Track, val mine: Boolean
    )

    suspend fun dedications(c: Context): List<Dedication> {
        val r = call(c, "GET", "/v1/id/ded", null, auth = true)
        val a = r.optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Dedication(
                o.optString("id"), o.optString("from"), o.optString("to"), o.optString("msg"),
                Track(o.optString("track"), o.optString("title"), o.optString("artist"), o.optString("thumb").ifEmpty { null }, 0L),
                o.optBoolean("mine")
            )
        }
    }

    suspend fun dedicate(c: Context, t: Track, to: String, msg: String, from: String) {
        call(
            c, "POST", "/v1/id/ded",
            JSONObject().put("track", t.id).put("title", t.title).put("artist", t.artist)
                .put("thumb", t.thumb ?: "").put("to", to).put("msg", msg).put("from", from),
            auth = true
        )
    }

    suspend fun reportDedication(c: Context, id: String) { call(c, "POST", "/v1/id/ded/$id/report", JSONObject(), auth = true) }
    suspend fun deleteDedication(c: Context, id: String) { call(c, "DELETE", "/v1/id/ded/$id", null, auth = true) }

    // ───────── Commenti Sonora e album in attesa ─────────

    data class SonoraComment(val id: String, val name: String, val text: String, val ts: Long, val mine: Boolean, val role: String = "user", val since: Long = 0L, val av: Long = 0L)
    data class Upcoming(val id: String, val artist: String, val album: String, val cover: String?, val release: Long)

    suspend fun comments(c: Context, trackId: String): List<SonoraComment> {
        val r = call(c, "GET", "/v1/comments?track=$trackId", null, auth = signedIn)
        role = r.optString("me", "user").ifEmpty { "user" }
        val a = r.optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            SonoraComment(o.optString("id"), o.optString("name"), o.optString("text"), o.optLong("ts"), o.optBoolean("mine"),
                o.optString("role", "user"), o.optLong("since"), o.optLong("av"))
        }
    }

    suspend fun postComment(c: Context, trackId: String, name: String, text: String) {
        call(c, "POST", "/v1/id/comments", JSONObject().put("track", trackId).put("name", name).put("text", text), auth = true)
    }

    suspend fun reportComment(c: Context, id: String) { call(c, "POST", "/v1/id/comments/$id/report", JSONObject(), auth = true) }
    suspend fun deleteComment(c: Context, id: String) { call(c, "DELETE", "/v1/id/comments/$id", null, auth = true) }

    suspend fun upcoming(c: Context): List<Upcoming> {
        val r = call(c, "GET", "/v1/upcoming", null, auth = false)
        val a = r.optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Upcoming(o.optString("id"), o.optString("artist"), o.optString("album"), o.optString("cover").ifEmpty { null }, o.optLong("release"))
        }
    }

    // ───────── Ruolo, posta in arrivo, ticket, moderazione ─────────

    /** "admin", "mod" oppure "user". */
    var role by mutableStateOf("user")
    var modSince by mutableStateOf(0L)
    var unread by mutableStateOf(0)
    val isMod: Boolean get() = role == "mod" || role == "admin"

    data class Notice(val id: String, val kind: String, val text: String, val ts: Long)
    data class InboxItem(val id: String, val kind: String, val text: String, val ts: Long, val read: Boolean)
    data class TicketRow(val id: String, val subject: String, val status: String, val updated: Long)
    data class TicketMsg(val side: String, val text: String, val ts: Long)
    data class TicketFull(val id: String, val subject: String, val status: String, val messages: List<TicketMsg>)

    /** Avvisi nuovi (reclami, sospensioni, ban, risposte ai ticket): arrivano una volta sola. Aggiorna anche ruolo e posta non letta. */
    suspend fun notices(c: Context): List<Notice> {
        val r = call(c, "GET", "/v1/id/notices", null, auth = true)
        role = r.optString("role", "user").ifEmpty { "user" }
        modSince = r.optLong("since")
        unread = r.optInt("unread")
        val a = r.optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { val o = a.getJSONObject(it); Notice(o.optString("id"), o.optString("kind"), o.optString("text"), o.optLong("ts")) }
    }

    suspend fun inbox(c: Context): List<InboxItem> {
        val a = call(c, "GET", "/v1/id/inbox", null, auth = true).optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { val o = a.getJSONObject(it); InboxItem(o.optString("id"), o.optString("kind"), o.optString("text"), o.optLong("ts"), o.optBoolean("read")) }
    }

    suspend fun inboxRead(c: Context) { call(c, "POST", "/v1/id/inbox/read", JSONObject(), auth = true); unread = 0 }

    suspend fun tickets(c: Context): List<TicketRow> {
        val a = call(c, "GET", "/v1/id/tickets", null, auth = true).optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { val o = a.getJSONObject(it); TicketRow(o.optString("id"), o.optString("subject"), o.optString("status"), o.optLong("updated")) }
    }

    suspend fun ticket(c: Context, id: String): TicketFull {
        val r = call(c, "GET", "/v1/id/tickets/$id", null, auth = true)
        val a = r.optJSONArray("messages") ?: JSONArray()
        return TicketFull(r.optString("id"), r.optString("subject"), r.optString("status"),
            (0 until a.length()).map { val o = a.getJSONObject(it); TicketMsg(o.optString("side"), o.optString("text"), o.optLong("ts")) })
    }

    suspend fun newTicket(c: Context, subject: String, text: String): String =
        call(c, "POST", "/v1/id/tickets", JSONObject().put("subject", subject).put("text", text), auth = true).optString("id")

    suspend fun ticketMsg(c: Context, id: String, text: String) {
        call(c, "POST", "/v1/id/tickets/$id/msg", JSONObject().put("text", text), auth = true)
    }

    /** Strumenti dei moderatori: remove / suspend / warn / report su un commento. */
    suspend fun modAct(c: Context, comment: String, action: String, days: Int = 0, text: String = "") {
        call(c, "POST", "/v1/id/mod/act", JSONObject().put("comment", comment).put("action", action).put("days", days).put("text", text), auth = true)
    }

    // ───────── Sonora Connect, ascolto insieme e playlist della community ─────────

    data class LiveState(
        val id: String, val title: String, val artist: String, val thumb: String?,
        val pos: Long, val dur: Long, val playing: Boolean, val at: Long = 0L
    )
    data class LiveDevice(val did: String, val name: String, val state: LiveState?, val last: Long = 0L)
    data class LivePing(val now: Long, val devices: List<LiveDevice>, val cmds: List<Pair<String, String>>)
    data class RoomInfo(val now: Long, val host: Boolean, val state: LiveState?)
    data class SharedPl(val id: String, val author: String, val name: String, val descr: String, val count: Int, val saves: Int, val mine: Boolean)

    private fun LiveState.json() = JSONObject().put("id", id).put("title", title).put("artist", artist)
        .put("thumb", thumb ?: "").put("pos", pos).put("dur", dur).put("playing", playing)

    private fun liveState(o: JSONObject?): LiveState? =
        o?.takeIf { it.optString("id").isNotEmpty() }?.let {
            LiveState(
                it.optString("id"), it.optString("title"), it.optString("artist"), it.optString("thumb").ifEmpty { null },
                it.optLong("pos"), it.optLong("dur"), it.optBoolean("playing"), it.optLong("at")
            )
        }

    suspend fun livePing(c: Context, st: LiveState?): LivePing {
        val body = JSONObject().put("did", Framework.deviceId(c)).put("name", Framework.deviceName())
        if (st != null) body.put("state", st.json())
        val r = call(c, "POST", "/v1/live/ping", body, auth = true)
        val d = r.optJSONArray("devices") ?: JSONArray()
        val k = r.optJSONArray("cmds") ?: JSONArray()
        return LivePing(
            r.optLong("now"),
            (0 until d.length()).map { i ->
                val o = d.getJSONObject(i)
                LiveDevice(o.optString("did"), o.optString("name"), liveState(o.optJSONObject("state")), o.optLong("last"))
            },
            (0 until k.length()).map { i -> k.getJSONObject(i).let { it.optString("cmd") to it.optString("arg") } }
        )
    }

    suspend fun liveCmd(c: Context, to: String, cmd: String, arg: String = "") {
        call(c, "POST", "/v1/live/cmd", JSONObject().put("to", to).put("cmd", cmd).put("arg", arg), auth = true)
    }

    suspend fun roomCreate(c: Context, st: LiveState): String =
        call(c, "POST", "/v1/live/room/create", JSONObject().put("state", st.json()).put("did", Framework.deviceId(c)), auth = true).optString("code")

    suspend fun roomGet(c: Context, code: String): RoomInfo {
        val r = call(c, "GET", "/v1/live/room?code=" + code.trim().uppercase(), null, auth = true)
        return RoomInfo(r.optLong("now"), r.optBoolean("host"), liveState(r.optJSONObject("state")))
    }

    suspend fun roomSet(c: Context, code: String, st: LiveState, syncAt: Long = 0L) {
        val body = JSONObject().put("code", code).put("state", st.json().put("syncAt", syncAt))
        call(c, "POST", "/v1/live/room/set", body, auth = true)
    }

    suspend fun roomClose(c: Context, code: String) {
        call(c, "POST", "/v1/live/room/close", JSONObject().put("code", code), auth = true)
    }

    private fun trackJson(t: Track) = JSONObject().put("id", t.id).put("title", t.title).put("artist", t.artist)
        .put("thumb", t.thumb ?: "").put("dur", t.durationSec)

    private fun trackOf(o: JSONObject) = Track(
        o.optString("id"), o.optString("title"), o.optString("artist"), o.optString("thumb").ifEmpty { null }, o.optLong("dur")
    )

    suspend fun sharedPlaylists(c: Context, q: String = ""): List<SharedPl> {
        val qs = if (q.isNotBlank()) "?q=" + java.net.URLEncoder.encode(q.trim(), "UTF-8") else ""
        val r = call(c, "GET", "/v1/community/playlists$qs", null, auth = signedIn)
        val a = r.optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            SharedPl(o.optString("id"), o.optString("author"), o.optString("name"), o.optString("descr"), o.optInt("count"), o.optInt("saves"), o.optBoolean("mine"))
        }
    }

    suspend fun sharedTracks(c: Context, id: String): List<Track> {
        val r = call(c, "GET", "/v1/community/playlists/$id", null, auth = false)
        val a = r.optJSONArray("tracks") ?: JSONArray()
        return (0 until a.length()).map { trackOf(a.getJSONObject(it)) }
    }

    suspend fun publishPlaylist(c: Context, name: String, descr: String, author: String, tracks: List<Track>) {
        call(
            c, "POST", "/v1/id/community/playlists",
            JSONObject().put("name", name).put("descr", descr).put("author", author).put("tracks", JSONArray(tracks.take(200).map { trackJson(it) })),
            auth = true
        )
    }

    suspend fun savedShared(c: Context, id: String) { runCatching { call(c, "POST", "/v1/id/community/playlists/$id/save", JSONObject(), auth = true) } }
    suspend fun reportShared(c: Context, id: String) { call(c, "POST", "/v1/id/community/playlists/$id/report", JSONObject(), auth = true) }
    suspend fun deleteShared(c: Context, id: String) { call(c, "DELETE", "/v1/id/community/playlists/$id", null, auth = true) }

    // ───────── Assistenza (chatbot AI), staff e foto profilo ─────────

    data class BotReply(val reply: String, val human: Boolean)
    data class StaffMsg(val id: String, val name: String, val role: String, val kind: String, val text: String, val ts: Long, val mine: Boolean)
    data class StaffDm(val uid: String, val name: String, val last: Long)
    data class StaffState(val enabled: Boolean, val role: String, val me: String, val dms: List<StaffDm>)

    /** Cambia a ogni foto nuova: le schermate che la mostrano si aggiornano. */
    var avatarVersion by mutableStateOf(0)
        private set

    fun avatarFile(c: Context) = java.io.File(c.filesDir, "avatar.jpg")

    suspend fun botAsk(c: Context, text: String, hist: List<Pair<Boolean, String>>): BotReply {
        val h = JSONArray(hist.takeLast(6).map { JSONObject().put("r", if (it.first) "u" else "b").put("t", it.second) })
        val r = call(c, "POST", "/v1/id/support/bot", JSONObject().put("text", text).put("hist", h), auth = true)
        return BotReply(r.optString("reply"), r.optBoolean("human"))
    }

    // Ticket visti dai moderatori
    suspend fun staffTickets(c: Context): List<TicketRow> {
        val a = call(c, "GET", "/v1/id/support/tickets", null, auth = true).optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { val o = a.getJSONObject(it); TicketRow(o.optString("id"), o.optString("subject"), o.optString("status"), o.optLong("updated")) }
    }

    suspend fun staffTicket(c: Context, id: String): TicketFull {
        val r = call(c, "GET", "/v1/id/support/tickets/$id", null, auth = true)
        val a = r.optJSONArray("messages") ?: JSONArray()
        return TicketFull(r.optString("id"), r.optString("subject"), r.optString("status"),
            (0 until a.length()).map { val o = a.getJSONObject(it); TicketMsg(o.optString("side"), o.optString("text"), o.optLong("ts")) })
    }

    suspend fun staffTicketMsg(c: Context, id: String, text: String) {
        call(c, "POST", "/v1/id/support/tickets/$id/msg", JSONObject().put("text", text), auth = true)
    }

    suspend fun staffTicketClose(c: Context, id: String) {
        call(c, "POST", "/v1/id/support/tickets/$id/close", JSONObject(), auth = true)
    }

    // Chat dello staff
    suspend fun staffState(c: Context): StaffState {
        val r = call(c, "GET", "/v1/id/staff/state", null, auth = true)
        val a = r.optJSONArray("dms") ?: JSONArray()
        return StaffState(
            r.optBoolean("enabled", true), r.optString("role", "mod"), r.optString("me"),
            (0 until a.length()).map { val o = a.getJSONObject(it); StaffDm(o.optString("uid"), o.optString("name"), o.optLong("last")) }
        )
    }

    suspend fun staffMsgs(c: Context, thread: String): Pair<Boolean, List<StaffMsg>> {
        val r = call(c, "GET", "/v1/id/staff/msgs?t=" + java.net.URLEncoder.encode(thread, "UTF-8"), null, auth = true)
        val a = r.optJSONArray("items") ?: JSONArray()
        return r.optBoolean("enabled", true) to (0 until a.length()).map {
            val o = a.getJSONObject(it)
            StaffMsg(o.optString("id"), o.optString("name"), o.optString("role"), o.optString("kind"), o.optString("text"), o.optLong("ts"), o.optBoolean("mine"))
        }
    }

    suspend fun staffSend(c: Context, thread: String, name: String, text: String, notice: Boolean = false) {
        call(c, "POST", "/v1/id/staff/msg", JSONObject().put("t", thread).put("name", name).put("text", text).put("notice", notice), auth = true)
    }

    suspend fun staffToggle(c: Context, on: Boolean) {
        call(c, "POST", "/v1/id/staff/toggle", JSONObject().put("on", on), auth = true)
    }

    // Foto profilo
    /** Ritaglia al centro in quadrato, riduce e comprime in JPEG (poche decine di KB), poi la salva e la manda al server. */
    suspend fun setAvatar(c: Context, uri: android.net.Uri) {
        val bytes = withContext(Dispatchers.IO) {
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
            val bmp = c.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
                ?: throw IOException("Immagine non leggibile")
            val side = minOf(bmp.width, bmp.height)
            val sq = android.graphics.Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
            val small = android.graphics.Bitmap.createScaledBitmap(sq, 256, 256, true)
            var q = 85
            var out: ByteArray
            do {
                val s = java.io.ByteArrayOutputStream()
                small.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, s)
                out = s.toByteArray()
                q -= 10
            } while (out.size > 40_000 && q > 25)
            out
        }
        withContext(Dispatchers.IO) { avatarFile(c).writeBytes(bytes) }
        prefs(c).edit().putLong("avatar_updated", System.currentTimeMillis()).apply()
        avatarVersion++
        if (signedIn) {
            call(c, "PUT", "/v1/id/avatar", JSONObject().put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)), auth = true)
        }
    }

    /** Dopo l'accesso o la sincronizzazione: se sul server c'è una foto più recente di quella del telefono, la scarica. */
    suspend fun avatarPull(c: Context) {
        if (!signedIn) return
        val r = call(c, "GET", "/v1/id/avatar", null, auth = true)
        val data = r.optString("data")
        val up = r.optLong("updated")
        val local = prefs(c).getLong("avatar_updated", 0L)
        if (data.isNotEmpty() && up > local) {
            withContext(Dispatchers.IO) { avatarFile(c).writeBytes(android.util.Base64.decode(data, android.util.Base64.DEFAULT)) }
            prefs(c).edit().putLong("avatar_updated", up).apply()
            avatarVersion++
        } else if (data.isEmpty() && avatarFile(c).exists() && local > 0) {
            // Foto scelta prima di accedere: si carica ora.
            val b = withContext(Dispatchers.IO) { avatarFile(c).readBytes() }
            call(c, "PUT", "/v1/id/avatar", JSONObject().put("data", android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)), auth = true)
        }
    }

    fun avatarUrl(c: Context, commentId: String, v: Long) = Tracking.serverUrl(c) + "/v1/avatar/c/$commentId?v=$v"
}
