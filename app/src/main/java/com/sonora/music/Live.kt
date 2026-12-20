package com.sonora.music

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Connessione in tempo reale (WebSocket) col server: Sonora Connect, stanze "Ascolta insieme"
 * e aggiornamenti live per moderatori. Si riconnette da sola finché non viene chiusa.
 */
class LiveSocket(
    private val c: Context,
    private val query: String,
    private val onOpen: () -> Unit = {},
    private val onMsg: (JSONObject) -> Unit,
    private val onDown: (String?) -> Unit = {},
) {
    private val ui = Handler(Looper.getMainLooper())
    private var ws: WebSocket? = null
    private var gen = 0
    private var tries = 0
    @Volatile var connected = false
        private set

    private val client by lazy {
        Http.client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    }

    fun start() {
        val my = ++gen
        ws?.cancel()
        val url = Tracking.serverUrl(c) + "/v1/live/ws?" + query +
            "&did=" + Framework.deviceId(c) + "&name=" + URLEncoder.encode(Framework.deviceName(), "UTF-8")
        val rb = Request.Builder().url(url)
        SonoraId.authHeader()?.let { rb.header("Authorization", it) }
        ws = client.newWebSocket(rb.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                ui.post { if (my == gen) { tries = 0; connected = true; onOpen() } }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = try { JSONObject(text) } catch (e: Exception) { return }
                ui.post { if (my == gen) onMsg(o) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = down(my, null)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                // 401/403/404/426/503: inutile riprovare con gli stessi dati (non autorizzato o funzione non disponibile sul server).
                val fatal = code == 401 || code == 403 || code == 404 || code == 426 || code == 503
                val msg = when {
                    code == 401 || code == 403 -> "Accedi di nuovo con il tuo Sonora ID"
                    code == 503 -> "Il server non supporta ancora questa funzione (aggiorna il server)"
                    fatal -> response?.message?.ifBlank { null } ?: "Errore $code"
                    else -> null
                }
                down(my, msg, fatal)
            }
        })
    }

    private fun down(my: Int, fatalMsg: String?, fatal: Boolean = false) {
        ui.post {
            if (my != gen) return@post
            connected = false
            onDown(fatalMsg)
            if (fatal) return@post
            tries++
            ui.postDelayed({ if (my == gen) start() }, minOf(1000L * tries, 8000L))
        }
    }

    fun send(o: JSONObject): Boolean = ws?.send(o.toString()) ?: false

    fun close() {
        gen++
        connected = false
        ui.removeCallbacksAndMessages(null)
        ws?.close(1000, "bye")
        ws = null
    }
}
