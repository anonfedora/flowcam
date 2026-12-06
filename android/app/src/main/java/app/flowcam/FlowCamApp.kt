package app.flowcam

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import app.flowcam.core.initLogging

class FlowCamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        initLogging()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    companion object {
        const val CHANNEL_ID = "stream"
    }
}
