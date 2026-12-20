package com.sonora.music

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Notifiche degli avvisi dell'amministrazione: gialla per il reclamo, grigia per la sospensione, rossa per il ban. */
object ModNotify {
    private const val CH = "sonora_moderation"
    const val YELLOW = 0xFFFFC107.toInt()
    const val GREY = 0xFF757575.toInt()
    const val RED = 0xFFD32F2F.toInt()
    private const val GREEN = 0xFF2E7D32.toInt()
    private const val BLUE = 0xFF1976D2.toInt()

    fun color(kind: String) = when (kind) {
        "warn" -> YELLOW; "suspend" -> GREY; "ban" -> RED; "ticket" -> GREEN; else -> BLUE
    }

    fun title(kind: String) = when (kind) {
        "warn" -> "Reclamo dal team di Sonora"; "suspend" -> "Account sospeso"; "ban" -> "Account bannato"
        "ticket" -> "Risposta al tuo ticket"; else -> "Sonora"
    }

    /** Da Android 14 l'avviso a schermo intero va concesso a mano: apre la pagina giusta delle impostazioni. */
    fun fullScreenAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 34 ||
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent()

    fun askFullScreen(context: Context) {
        if (Build.VERSION.SDK_INT >= 34) {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:" + context.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun show(context: Context, n: SonoraId.Notice) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CH, "Avvisi di Sonora", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = PendingIntent.getActivity(
            context, 21,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_INBOX, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val bg = color(n.kind)
        val fg = if (n.kind == "warn") Color.BLACK else Color.WHITE
        val t = title(n.kind)
        val view = RemoteViews(context.packageName, R.layout.notif_mod).apply {
            setInt(R.id.root, "setBackgroundColor", bg)
            setTextViewText(R.id.title, t)
            setTextViewText(R.id.text, n.text)
            setTextColor(R.id.title, fg)
            setTextColor(R.id.text, fg)
        }
        val big = RemoteViews(context.packageName, R.layout.notif_mod).apply {
            setInt(R.id.root, "setBackgroundColor", bg)
            setTextViewText(R.id.title, t)
            setTextViewText(R.id.text, n.text)
            setTextColor(R.id.title, fg)
            setTextColor(R.id.text, fg)
            // più spazio per il messaggio intero, come le notifiche importanti
            setInt(R.id.text, "setMaxLines", 12)
        }
        val notif = NotificationCompat.Builder(context, CH)
            .setSmallIcon(R.drawable.ic_splash_logo)
            .setContentTitle(t)
            .setContentText(n.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
            .setColor(bg)
            .setColorized(true)
            .setCustomContentView(view)
            .setCustomBigContentView(big)
            .setCustomHeadsUpContentView(view)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(4300 + (n.id.hashCode() and 0xff), notif)
        } catch (e: SecurityException) {
            // permesso notifiche non concesso
        }
    }
}
