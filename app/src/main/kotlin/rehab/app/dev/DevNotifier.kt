package rehab.app.dev

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import rehab.app.RehabApp
import rehab.app.service.RehabAccessibilityService
import rehab.app.ui.DevText

/**
 * Notification permanente et silencieuse pendant une session de test, avec l'action « Fermer », et alarme qui ferme
 * la session à son expiration même si rien ne la lit. Sans permission de notification : pas de notification, le
 * bandeau de l'Accueil reste.
 */
class DevNotifier(private val context: Context) {

    fun update(state: DevSession.State?) {
        val nm = NotificationManagerCompat.from(context)
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (state == null) {
            nm.cancel(NOTIFICATION_ID)
            alarms.cancel(pending(ACTION_EXPIRE))
            return
        }
        // Alarme inexacte mais tenue en veille profonde : le blocage revient de toute façon à l'heure, l'état de session
        // étant relu à chaque décision ; l'alarme retire la notification.
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, state.expiresAtMillis + 1000, pending(ACTION_EXPIRE))
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(rehab.app.R.drawable.ic_launcher_monochrome)
            .setContentTitle(DevText.notificationTitle(state))
            .setContentText(DevText.notificationText(state))
            .setSilent(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Android 14 laisse balayer une notification permanente : elle est aussitôt reposée.
            .setDeleteIntent(pending(ACTION_REPOST))
            .addAction(0, DevText.CLOSE, pending(ACTION_CLOSE))
            .build()
        nm.notify(NOTIFICATION_ID, n)
    }

    private fun pending(action: String): PendingIntent = PendingIntent.getBroadcast(
        context, action.hashCode(),
        Intent(context, DevSessionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL_ID = "dev_session"
        const val NOTIFICATION_ID = 1002
        const val ACTION_CLOSE = "rehab.app.dev.CLOSE"
        const val ACTION_EXPIRE = "rehab.app.dev.EXPIRE"
        const val ACTION_REPOST = "rehab.app.dev.REPOST"

        fun createChannel(context: Context) {
            val channel = NotificationChannel(CHANNEL_ID, DevText.CHANNEL, NotificationManager.IMPORTANCE_LOW)
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}

/** Récepteur non exporté : seules les notifications et alarmes de Rehab l'atteignent. */
class DevSessionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = (context.applicationContext as RehabApp).graph
        val result = goAsync()
        // Hors fil principal : la fermeture touche Room.
        Thread({
            try {
                when (intent.action) {
                    DevNotifier.ACTION_CLOSE -> graph.session.close(DevSession.Closure.USER)
                    DevNotifier.ACTION_EXPIRE -> graph.session.closeIfExpired()
                    DevNotifier.ACTION_REPOST -> graph.devNotifier.update(graph.session.state())
                }
                RehabAccessibilityService.instance?.reevaluate()
            } finally {
                result.finish()
            }
        }, "rehab-dev-receiver").start()
    }
}
