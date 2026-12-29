package com.sonora.music

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sincronizzazione LAN via UDP per "Ascolta insieme".
 *
 * Quando due telefoni sono sulla stessa rete si scambiano pacchetti DHCP-free su broadcast/multicast:
 *  - `ping`/`pong` misurano l'offset tra gli orologi dei due dispositivi (stile NTP, 4 timestamp);
 *  - `hello`/`ready` confermano che entrambi sono connessi alla stanza e pronti;
 *  - `start` fa partire la riproduzione nello stesso istante preciso (startAt sull'orologio dell'host).
 *
 * È un acceleratore locale: se i dispositivi sono su reti diverse, la sincronizzazione continua
 * a passare dal server (REST/WebSocket) usando comunque lo stesso `startAt` concordato.
 */
class RoomUdp(
    private val context: Context,
    private val code: String,
    private val did: String,
    private val name: String,
    private val onMessage: (JSONObject) -> Unit,
) {
    companion object {
        private const val PORT = 42172
        private val GROUP: InetAddress = InetAddress.getByName("239.255.42.172")
        private val BROADCAST: InetAddress = InetAddress.getByName("255.255.255.255")
        private const val MAX_AGE_MS = 4000L
    }

    private val ui = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private var socket: MulticastSocket? = null
    private var lock: WifiManager.MulticastLock? = null
    private var thread: Thread? = null

    /** Offset (orologio host - orologio locale) misurato via UDP, null se non ancora disponibile. */
    @Volatile var hostOffsetMs: Long? = null
        private set
    @Volatile var rttMs: Long? = null
        private set
    @Volatile var lastPeerAt = 0L
        private set
    private val peerOffsets = HashMap<String, Long>()

    fun peerOffsetMs(peerDid: String): Long? = synchronized(peerOffsets) { peerOffsets[peerDid] }

    fun hasPeer(): Boolean = System.currentTimeMillis() - lastPeerAt < MAX_AGE_MS

    fun start() {
        if (!running.compareAndSet(false, true)) return
        try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CHANGE_WIFI_MULTICAST_STATE) == PackageManager.PERMISSION_GRANTED) {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                lock = wm?.createMulticastLock("sonora-room-udp")?.apply { setReferenceCounted(false); acquire() }
            }
        } catch (_: Exception) { /* il broadcast funziona anche senza multicast lock */ }

        try {
            val s = MulticastSocket(null)
            s.reuseAddress = true
            s.broadcast = true
            s.bind(InetSocketAddress(PORT))
            try { s.joinGroup(GROUP) } catch (_: Exception) { /* broadcast resta attivo */ }
            s.soTimeout = 400
            socket = s
        } catch (_: Exception) {
            running.set(false)
            return
        }

        thread = Thread({
            val buf = ByteArray(2048)
            val pkt = DatagramPacket(buf, buf.size)
            while (running.get()) {
                try {
                    val s = socket ?: break
                    s.receive(pkt)
                    val raw = String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8)
                    val o = try { JSONObject(raw) } catch (_: Exception) { continue }
                    if (o.optString("c") != code || o.optString("d") == did) continue
                    handle(o)
                } catch (e: java.net.SocketTimeoutException) {
                    // normale: controlla running e riprova
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "sonora-room-udp").apply { isDaemon = true; start() }

        hello()
        ping()
    }

    private fun handle(o: JSONObject) {
        val now = System.currentTimeMillis()
        val from = o.optString("d")
        if (from.isBlank()) return
        lastPeerAt = now
        when (o.optString("t")) {
            "ping" -> {
                val t0 = o.optLong("at", now)
                val t1 = now
                val t2 = System.currentTimeMillis()
                send(JSONObject()
                    .put("t", "pong").put("c", code).put("d", did).put("to", from)
                    .put("t0", t0).put("t1", t1).put("t2", t2).put("at", t2))
                ui.post { onMessage(o) }
            }
            "pong" -> {
                if (o.optString("to") != did) return
                val t0 = o.optLong("t0")
                val t1 = o.optLong("t1")
                val t2 = o.optLong("t2")
                val t3 = now
                val rtt = (t3 - t0) - (t2 - t1)
                if (t0 <= 0L || t1 < t0 || t2 < t1 || rtt < 0L || rtt > 600L) return
                // Stima NTP: offset = ((t1 - t0) + (t2 - t3)) / 2  (orologio del peer - locale)
                val offset = ((t1 - t0) + (t2 - t3)) / 2L
                rttMs = rtt
                hostOffsetMs = offset
                synchronized(peerOffsets) { peerOffsets[from] = offset }
                ui.post { onMessage(o) }
            }
            else -> ui.post { onMessage(o) }
        }
    }

    fun ping() {
        send(JSONObject().put("t", "ping").put("c", code).put("d", did).put("n", name).put("at", System.currentTimeMillis()))
    }

    fun hello() {
        send(JSONObject().put("t", "hello").put("c", code).put("d", did).put("n", name).put("at", System.currentTimeMillis()))
    }

    fun ready() {
        send(JSONObject().put("t", "ready").put("c", code).put("d", did).put("n", name).put("at", System.currentTimeMillis()))
    }

    fun send(o: JSONObject) {
        val s = socket ?: return
        val bytes = o.toString().toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > 1400) return
        val pkt = DatagramPacket(bytes, bytes.size)
        try {
            synchronized(s) {
                pkt.address = BROADCAST
                pkt.port = PORT
                s.send(pkt)
                try {
                    pkt.address = GROUP
                    s.send(pkt)
                } catch (_: Exception) { /* some networks block multicast */ }
            }
        } catch (_: Exception) { /* LAN non disponibile: si usa il server */ }
    }

    fun stop() {
        running.set(false)
        socket?.close()
        socket = null
        thread?.interrupt()
        thread = null
        try { lock?.release() } catch (_: Exception) { }
        lock = null
    }
}
