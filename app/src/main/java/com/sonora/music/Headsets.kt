package com.sonora.music

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Tipo di dispositivo audio collegato: decide il modello 3D e i testi. */
enum class DeviceKind(val key: String, val title: String) {
    EARBUDS("earbuds", "Auricolari collegati"),
    HEADPHONES("headphones", "Cuffie collegate"),
    SPEAKER("speaker", "Speaker collegato"),
    CAR("car", "Auto collegata")
}

data class HeadsetInfo(val name: String, val kind: DeviceKind)

/** Se l'app è in primo piano la notifica non serve: la schermata di benvenuto è dentro l'app. */
object AppState {
    @Volatile var visible = false
}

object Headsets {

    const val ACTION_START_FAVORITES = "com.sonora.music.START_FAVORITES"
    const val CH_KEEPALIVE = "keepalive"
    const val CH_HEADSET = "headset"
    const val ID_KEEPALIVE = 4101
    const val ID_HEADSET = 4102

    private val CAR_WORDS = listOf(
        "car", "auto", "carplay", "bmw", "audi", "mercedes", "volkswagen", "vw ", "fiat", "ford", "toyota",
        "honda", "hyundai", "kia", "tesla", "jeep", "alfa", "skoda", "seat", "opel", "peugeot", "renault",
        "citroen", "uconnect", "sync", "bluelink", "mazda", "volvo", "nissan", "lexus"
    )
    private val SPEAKER_WORDS = listOf(
        "speaker", "boom", "jbl", "flip", "charge", "xtreme", "soundlink", "sonos", "echo", "homepod",
        "soundcore", "megaboom", "wonderboom", "marshall", "emberton", "tribit", "soundbar", "party",
        "stanmore", "woburn", "acton", "nuki", "ue ", "bose"
    )
    private val EARBUD_WORDS = listOf(
        "buds", "airpods", "pods", "earbuds", "earphone", "tws", "freebuds", "liberty", "wf-", "nothing ear",
        "elite", "bud", "ear (", "aeropex", "air "
    )
    private val HEADPHONE_WORDS = listOf(
        "headphone", "headset", "wh-", "xm", "qc", "studio", "over-ear", "momentum", "solo", "cuffie", "px7", "px8"
    )

    fun isHeadsetDevice(d: AudioDeviceInfo): Boolean {
        if (!d.isSink) return false
        return when (d.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET -> true
            else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    }

    /** Riconosce il tipo di dispositivo: tipo audio, nome e (se c'è il permesso) classe Bluetooth. */
    fun classify(context: Context, d: AudioDeviceInfo): HeadsetInfo {
        val name = d.productName?.toString().orEmpty().ifBlank { "Dispositivo audio" }
        val kind = when (d.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET -> DeviceKind.HEADPHONES
            else -> byName(name) ?: byBluetoothClass(context, d.address, name) ?: DeviceKind.HEADPHONES
        }
        return HeadsetInfo(name, kind)
    }

    /** Nome leggibile da un dispositivo BT (gestisce il caso in cui il nome non è esposto). */
    private fun btName(context: Context, dev: android.bluetooth.BluetoothDevice): String {
        val n = try { dev.name } catch (e: SecurityException) { null }
        return n?.takeIf { it.isNotBlank() } ?: "Dispositivo Bluetooth"
    }

    /** Classifica da nome/classe Bluetooth (usato soprattutto su Android < 12). */
    fun classifyName(context: Context, name: String, deviceClass: Int? = null): HeadsetInfo {
        val safe = name.ifBlank { "Dispositivo audio" }
        val kind = byName(safe) ?: when (deviceClass) {
            BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> DeviceKind.CAR
            BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
            BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO -> DeviceKind.SPEAKER
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES -> DeviceKind.HEADPHONES
            BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET -> DeviceKind.EARBUDS
            else -> DeviceKind.HEADPHONES
        }
        return HeadsetInfo(safe, kind)
    }

    /**
     * Ricerca robusta del dispositivo connesso.
     * - Android 12+ (S): preferisce i controlli/media routing (AudioDeviceInfo) perché riflette l'uscita attiva.
     * - Android < 12: usa direttamente i dispositivi Bluetooth A2DP/Headset (nome BT affidabile), perché
     *   i "controlli multimediali/output switcher" moderni non ci sono e AudioDeviceInfo può essere incompleto.
     */
    @SuppressLint("MissingPermission")
    fun detect(context: Context, am: AudioManager): HeadsetInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val d = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { isHeadsetDevice(it) }
            if (d != null) return classify(context, d)
        }
        // Fallback (e percorso principale < Android 12): nome dal Bluetooth connesso.
        val hasBtPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        if (hasBtPerm) {
            try {
                val bm = context.getSystemService(BluetoothManager::class.java)
                val adapter = bm?.adapter
                val profiles = listOf(android.bluetooth.BluetoothProfile.A2DP, android.bluetooth.BluetoothProfile.HEADSET)
                for (p in profiles) {
                    val connected = try { bm?.getConnectedDevices(p).orEmpty() } catch (e: Exception) { emptyList() }
                    val dev = connected.firstOrNull() ?: continue
                    return classifyName(context, btName(context, dev), dev.bluetoothClass?.deviceClass)
                }
                // Ultimo tentativo: device bonded connesso via nome (alcuni OEM)
                val bonded = adapter?.bondedDevices.orEmpty()
                if (bonded.isNotEmpty()) {
                    // Se l'audio è instradato a BT ma non troviamo il profilo, prendi il bonded più plausibile.
                    val audioBt = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                    if (audioBt) {
                        val dev = bonded.firstOrNull()
                        if (dev != null) return classifyName(context, btName(context, dev), dev.bluetoothClass?.deviceClass)
                    }
                }
            } catch (_: Exception) {
                // nessun permesso o BT non disponibile
            }
        }
        // Ultimo fallback: scan classico (funziona per jack/usb e a volte BT)
        val d = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { isHeadsetDevice(it) }
        return d?.let { classify(context, it) }
    }

    private fun byName(name: String): DeviceKind? {
        val n = " ${name.lowercase()} "
        return when {
            CAR_WORDS.any { n.contains(it) } -> DeviceKind.CAR
            SPEAKER_WORDS.any { n.contains(it) } -> DeviceKind.SPEAKER
            EARBUD_WORDS.any { n.contains(it) } -> DeviceKind.EARBUDS
            HEADPHONE_WORDS.any { n.contains(it) } -> DeviceKind.HEADPHONES
            else -> null
        }
    }

    @SuppressLint("MissingPermission")
    private fun byBluetoothClass(context: Context, address: String?, name: String): DeviceKind? {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) return null
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
            val dev = adapter.bondedDevices.firstOrNull {
                (!address.isNullOrBlank() && it.address.equals(address, ignoreCase = true)) || it.name == name
            } ?: return null
            return when (dev.bluetoothClass?.deviceClass) {
                BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> DeviceKind.CAR
                BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO -> DeviceKind.SPEAKER
                BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES -> DeviceKind.HEADPHONES
                BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET -> DeviceKind.EARBUDS
                else -> null
            }
        } catch (e: Exception) {
            return null
        }
    }

    fun scan(context: Context, am: AudioManager): HeadsetInfo? =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { isHeadsetDevice(it) }
            ?.let { classify(context, it) }

    /** Fotogramma del modello 3D (usato nella notifica, dove non si può animare). */
    fun frameRes(context: Context, kind: DeviceKind, variant: Int, frame: Int): Int =
        context.resources.getIdentifier("m_${kind.key}${variant}_${"%02d".format(frame)}", "drawable", context.packageName)

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_KEEPALIVE, "Rilevamento cuffie", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Tiene Sonora pronta a riconoscere cuffie, auricolari e speaker"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_HEADSET, "Dispositivo collegato", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Avviso con il pulsante per iniziare ad ascoltare"
            }
        )
    }

    fun keepAliveEnabled(context: Context): Boolean =
        context.getSharedPreferences("sonora", Context.MODE_PRIVATE).getBoolean("keep_alive", true)

    fun setKeepAlive(context: Context, on: Boolean) {
        context.getSharedPreferences("sonora", Context.MODE_PRIVATE).edit().putBoolean("keep_alive", on).apply()
        if (on) startService(context) else context.stopService(Intent(context, HeadsetService::class.java))
    }

    fun startService(context: Context) {
        if (!keepAliveEnabled(context)) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, HeadsetService::class.java))
        } catch (e: Exception) {
            // Android può rifiutare l'avvio dallo sfondo: riproveremo alla prossima apertura.
        }
    }

    private const val BLUE = 0xFF1F5BFF.toInt()

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 2,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Notifica discreta che tiene viva l'app. */
    fun keepAliveNotification(context: Context): Notification {
        ensureChannels(context)
        return NotificationCompat.Builder(context, CH_KEEPALIVE)
            .setSmallIcon(R.drawable.ic_splash_logo)
            .setContentTitle("Sonora è pronta")
            .setContentText("Riconosco cuffie, auricolari e speaker quando si collegano")
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    /**
     * Notifica "dispositivo collegato": colore pieno (tutta blu), come le altre notifiche importanti.
     */
    fun connectedNotification(context: Context, info: HeadsetInfo): Notification {
        ensureChannels(context)
        val start = PendingIntent.getService(
            context, 1,
            Intent(context, HeadsetService::class.java).setAction(ACTION_START_FAVORITES),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val view = RemoteViews(context.packageName, R.layout.notif_mod).apply {
            setInt(R.id.root, "setBackgroundColor", BLUE)
            setTextViewText(R.id.title, info.kind.title)
            setTextViewText(R.id.text, info.name + "  •  Tocca \"Inizia ad ascoltare\"")
            setTextColor(R.id.title, android.graphics.Color.WHITE)
            setTextColor(R.id.text, android.graphics.Color.WHITE)
        }
        val big = RemoteViews(context.packageName, R.layout.notif_mod).apply {
            setInt(R.id.root, "setBackgroundColor", BLUE)
            setTextViewText(R.id.title, info.kind.title)
            setTextViewText(R.id.text, info.name + "\nTocca \"Inizia ad ascoltare\" per avviare la musica.")
            setTextColor(R.id.title, android.graphics.Color.WHITE)
            setTextColor(R.id.text, android.graphics.Color.WHITE)
            setInt(R.id.text, "setMaxLines", 6)
        }
        // Pulsante dentro la notifica: mantiene il colore pieno e rende cliccabile l'azione
        // anche quando le notifiche usano una custom view (dove addAction può non comparire).
        listOf(view, big).forEach { rv ->
            rv.setViewVisibility(R.id.action, android.view.View.VISIBLE)
            rv.setInt(R.id.action, "setBackgroundColor", BLUE)
            rv.setTextViewText(R.id.action, "▶  Inizia ad ascoltare")
            rv.setTextColor(R.id.action, android.graphics.Color.WHITE)
            rv.setOnClickPendingIntent(R.id.action, start)
        }
        return NotificationCompat.Builder(context, CH_HEADSET)
            .setSmallIcon(R.drawable.ic_splash_logo)
            .setContentTitle(info.kind.title)
            .setContentText(info.name)
            .setStyle(NotificationCompat.BigTextStyle().bigText(info.name))
            .setColor(BLUE)
            .setColorized(true)
            .setCustomContentView(view)
            .setCustomBigContentView(big)
            .setCustomHeadsUpContentView(view)
            .setContentIntent(openApp(context))
            .addAction(0, "Inizia ad ascoltare", start)
            .setOngoing(true)
            .setOnlyAlertOnce(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}

/** Servizio sempre attivo (notifica discreta): riconosce quando si collega un dispositivo audio. */
class HeadsetService : Service() {

    private var callback: AudioDeviceCallback? = null
    private var btReceiver: BroadcastReceiver? = null
    private var lastKey: String? = null
    private var lastTime = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val restore = Runnable { showKeepAlive() }

    private fun fgsType(): Int =
        if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0

    private fun showKeepAlive() {
        try {
            ServiceCompat.startForeground(this, Headsets.ID_KEEPALIVE, Headsets.keepAliveNotification(this), fgsType())
            NotificationManagerCompat.from(this).cancel(Headsets.ID_HEADSET)
        } catch (e: Exception) {
            // ignorato
        }
    }

    private fun showConnected(info: HeadsetInfo) {
        handler.removeCallbacks(restore)
        try {
            ServiceCompat.startForeground(this, Headsets.ID_HEADSET, Headsets.connectedNotification(this, info), fgsType())
            // Dopo due minuti senza risposta torna la notifica discreta.
            handler.postDelayed(restore, 2 * 60 * 1000L)
        } catch (e: Exception) {
            showKeepAlive()
        }
    }

    private fun handleDetected(source: String) {
        if (AppState.visible) return // l'app è aperta: ci pensa lei
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val info = Headsets.detect(this, am) ?: return
        val now = System.currentTimeMillis()
        // Un dispositivo può annunciarsi più volte di fila: una sola notifica.
        if (info.name == lastKey && now - lastTime < 20_000L) return
        lastKey = info.name
        lastTime = now
        showConnected(info)
    }

    override fun onCreate() {
        super.onCreate()
        Headsets.ensureChannels(this)
        try {
            ServiceCompat.startForeground(this, Headsets.ID_KEEPALIVE, Headsets.keepAliveNotification(this), fgsType())
        } catch (e: Exception) {
            stopSelf()
            return
        }

        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // Android 12+: uso i controlli/uscite audio (AudioDeviceCallback). È il modo affidabile con l'output switcher.
        // Android < 12: mi affido soprattutto agli eventi Bluetooth (nome dispositivo) perché i controlli moderni non ci sono.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    if (addedDevices.none { Headsets.isHeadsetDevice(it) }) return
                    handleDetected("audio")
                }
            }
            callback = cb
            am.registerAudioDeviceCallback(cb, handler)
        }

        // Fallback/primario per <12: ascolto connessione BT e leggo il nome dal Bluetooth.
        val br = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED,
                    android.bluetooth.BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED,
                    AudioManager.ACTION_HEADSET_PLUG -> {
                        // piccolo ritardo: l'uscita audio diventa attiva subito dopo la connessione
                        handler.postDelayed({ handleDetected("bt") }, 800)
                    }
                }
            }
        }
        btReceiver = br
        val f = android.content.IntentFilter().apply {
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(br, f, RECEIVER_NOT_EXPORTED) else registerReceiver(br, f)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Headsets.ACTION_START_FAVORITES) {
            // Tocco su "Inizia ad ascoltare": torna la notifica discreta e parte un brano dei preferiti.
            handler.removeCallbacks(restore)
            showKeepAlive()
            try {
                startService(Intent(this, PlaybackService::class.java).setAction(Headsets.ACTION_START_FAVORITES))
            } catch (e: Exception) {
                // ignorato
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacks(restore)
        callback?.let {
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(it)
        }
        btReceiver?.let { runCatching { unregisterReceiver(it) } }
        super.onDestroy()
    }
}

/** Riavvia il rilevamento dopo l'accensione del telefono o l'aggiornamento dell'app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Headsets.startService(context)
    }
}
