package deciqueue.app

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import deciqueue.v1.ConnectionStatus
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage
import java.io.IOException

/**
 * Waking the app while it is closed, without handing any content to a third
 * party: the relay posts an empty request to a UnifiedPush endpoint (a
 * distributor the person chose, such as ntfy, possibly self-hosted). The
 * distributor wakes this app, which reads its encrypted mailboxes itself and
 * builds the notification on the phone. Without a distributor, the periodic
 * check does the same every 15 minutes.
 */
object Push {
    private const val INSTANCE = "deciqueue"

    /** Uses the distributor already chosen, or the person's default; false when there is none. */
    fun start(activity: Activity, done: (Boolean) -> Unit = {}) {
        UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { ok ->
            if (ok) UnifiedPush.register(activity, INSTANCE, "DeciQueue")
            done(ok)
        }
    }

    fun distributor(context: Context): String? = UnifiedPush.getAckDistributor(context)
}

/** Receives the endpoint and the wake-ups from the distributor. */
class WakeService : PushService() {
    private val engine get() = (application as DeciQueueApp).engine

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        NotifyHealth.registrationOk(this)
        Thread { engine.setPush(endpoint.url) }.start()
        SyncWorker.now(this)
    }

    /** The content is ignored on purpose: the relay sends none. */
    override fun onMessage(message: PushMessage, instance: String) = SyncWorker.now(this)

    override fun onRegistrationFailed(reason: FailedReason, instance: String) =
        NotifyHealth.registrationFailed(this, reason.name)

    override fun onUnregistered(instance: String) {
        Thread { engine.setPush(null) }.start()
    }
}

/** Reads every mailbox once, sends what waits in the outbox and notifies. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // On screen, the app's own long polls already read the mailboxes.
        if (DeciQueueApp.visible) return Result.success()
        NotifyHealth.ranInBackground(applicationContext)
        val engine = (applicationContext as DeciQueueApp).engine
        engine.registerPush()
        var failed = false
        for (c in engine.state().connections.filter { it.status != ConnectionStatus.ENDED }) {
            try {
                engine.sync(c.id, waitSeconds = 0)
            } catch (e: IOException) {
                failed = true
            }
        }
        Notifier.notify(applicationContext, engine)
        return if (failed && runAttemptCount < 3) Result.retry() else Result.success()
    }

    companion object {
        const val PERIODIC = "sync-periodic"
        private const val NOW = "sync-now"

        fun now(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NOW, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>().build(),
            )
        }
    }
}

/**
 * Notifications built on the phone from what the mailboxes held: a client
 * asking to connect, each card with urgency "now", and a count of the other
 * new cards. Each card version is notified once.
 */
object Notifier {
    const val CHANNEL_NOW = "now"
    const val CHANNEL_QUEUE = "queue"
    private const val SUMMARY_ID = 1

    fun notify(context: Context, engine: deciqueue.v1.AppEngine) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val prefs = context.getSharedPreferences("notified", Context.MODE_PRIVATE)
        val seen = prefs.getStringSet("cards", emptySet())!!.toMutableSet()
        val nm = NotificationManagerCompat.from(context)
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val current = mutableSetOf<String>()
        var fresh = 0
        for (c in engine.state().connections) {
            if (c.status == ConnectionStatus.ASKING) {
                val key = "ask/${c.id}"
                current += key
                if (key !in seen) post(nm, key.hashCode(), NotificationCompat.Builder(context, CHANNEL_NOW)
                    .setContentTitle("Pedido de conexão")
                    .setContentText("${c.clientName ?: "Um sistema"} quer mandar cards para você. Abra para aceitar.")
                    .setPriority(NotificationCompat.PRIORITY_HIGH).setContentIntent(open))
            }
            if (c.status != ConnectionStatus.ACTIVE) continue
            for (card in c.ordered) {
                val key = "${c.id}/${card.id}/${card.version}"
                current += key
                if (key in seen) continue
                if (card.urgency == "now") {
                    post(nm, "${c.id}/${card.id}".hashCode(), NotificationCompat.Builder(context, CHANNEL_NOW)
                        .setContentTitle("${deciqueue.v1.Origins.of(card, c.clientName).head} · agora")
                        .setContentText(deciqueue.v1.RichText.plain(card.question))
                        .setStyle(NotificationCompat.BigTextStyle().bigText(deciqueue.v1.RichText.plain(card.question)))
                        .setPriority(NotificationCompat.PRIORITY_HIGH).setContentIntent(open))
                } else {
                    fresh++
                }
            }
        }
        if (fresh > 0) post(nm, SUMMARY_ID, NotificationCompat.Builder(context, CHANNEL_QUEUE)
            .setContentTitle(if (fresh == 1) "1 card novo para decidir" else "$fresh cards novos para decidir")
            .setContentText("Abra o DeciQueue para ver a mesa.")
            .setContentIntent(open))
        // Remember only what still exists, so the set does not grow for ever.
        prefs.edit().putStringSet("cards", (seen + current).intersect(current)).apply()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun post(nm: NotificationManagerCompat, id: Int, b: NotificationCompat.Builder) =
        nm.notify(id, b.setSmallIcon(android.R.drawable.ic_dialog_info).setAutoCancel(true).build())

    /** On screen nothing needs a notification: what the person sees counts as notified. */
    fun markSeen(context: Context, engine: deciqueue.v1.AppEngine) {
        val keys = engine.state().connections.flatMap { c ->
            c.ordered.map { "${c.id}/${it.id}/${it.version}" } + (if (c.status == ConnectionStatus.ASKING) listOf("ask/${c.id}") else emptyList())
        }.toSet()
        context.getSharedPreferences("notified", Context.MODE_PRIVATE).edit().putStringSet("cards", keys).apply()
        NotificationManagerCompat.from(context).cancelAll()
    }
}
