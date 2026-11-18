package io.github.veritasx1.liburn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Card 98cd85a0 point 5: converting takes long – LiBurn keeps running as a foreground service with a notification that
 *  shows how far it is, also when the phone is put away. The work itself runs in the app (BrennerModell). */
class BrennDienst : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = mitteilung(this, intent?.getStringExtra("titel") ?: "LiBurn", -1.0)
        if (Build.VERSION.SDK_INT >= 35) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        else if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, n)
        return START_NOT_STICKY
    }

    companion object {
        private const val ID = 7
        private const val KANAL = "brennen"

        fun starten(c: Context, titel: String) {
            runCatching { c.startForegroundService(Intent(c, BrennDienst::class.java).putExtra("titel", titel)) }
        }

        fun melden(c: Context, titel: String, anteil: Double) {
            runCatching { c.getSystemService(NotificationManager::class.java).notify(ID, mitteilung(c, titel, anteil)) }
        }

        fun beenden(c: Context) { runCatching { c.stopService(Intent(c, BrennDienst::class.java)) } }

        private fun mitteilung(c: Context, titel: String, anteil: Double): Notification {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(KANAL) == null)
                nm.createNotificationChannel(NotificationChannel(KANAL, tr("Brennen"), NotificationManager.IMPORTANCE_LOW))
            val oeffnen = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(c, KANAL).setSmallIcon(R.drawable.ic_vordergrund).setContentTitle(titel)
                .setContentText(if (anteil >= 0) tr("{p} % umgewandelt", "p" to (anteil * 100).toInt()) else tr("Läuft …"))
                .setProgress(100, if (anteil >= 0) (anteil * 100).toInt() else 0, anteil < 0)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(oeffnen).build()
        }
    }
}
