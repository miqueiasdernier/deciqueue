package deciqueue.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import deciqueue.v1.AppEngine
import java.util.concurrent.TimeUnit

/**
 * One engine per process: the screen, the push service and the background
 * check all go through it, so the state file has a single writer.
 */
class DeciQueueApp : Application() {
    val engine: AppEngine by lazy { AppEngine(SealedStateStore(this)) }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(Notifier.CHANNEL_NOW, "Decisões urgentes", NotificationManager.IMPORTANCE_HIGH)
            .apply { description = "Cards com urgência agora e pedidos de conexão" })
        nm.createNotificationChannel(NotificationChannel(Notifier.CHANNEL_QUEUE, "Novos cards", NotificationManager.IMPORTANCE_DEFAULT)
            .apply { description = "Cards novos na fila" })
        // The check with no third party at all: every 15 minutes (Android's
        // minimum), when there is a network. Push makes it immediate.
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            SyncWorker.PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }

    companion object {
        /** True while the app is on screen: its own long polls are then running. */
        @Volatile var visible = false
    }
}
