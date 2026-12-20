package app.lite

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.util.Log

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val nm = getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(NotificationChannel("e", "Error", NotificationManager.IMPORTANCE_HIGH))
                val s = Log.getStackTraceString(e).take(1500)
                nm.notify(2, Notification.Builder(this, "e")
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("Crash: " + e.javaClass.simpleName)
                    .setContentText(e.message ?: "")
                    .setStyle(Notification.BigTextStyle().bigText(s))
                    .build())
                Thread.sleep(400)
            } catch (_: Throwable) {}
            old?.uncaughtException(t, e)
        }
    }
}
