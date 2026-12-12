package deciqueue.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import deciqueue.v1.AppEngine
import deciqueue.v1.ConnectionStatus
import org.unifiedpush.android.connector.UnifiedPush
import java.text.DateFormat
import java.util.Date

/**
 * Everything that has to hold for a card to notify while the app is closed,
 * checked on the phone, each with the way to fix it. A notification that
 * never comes is invisible; this list makes it visible.
 */
object NotifyHealth {
    enum class Fix { NOTIFICATIONS, BATTERY, INSTALL_DISTRIBUTOR, USE_DISTRIBUTOR, RETRY_RELAY, AUTOSTART }

    data class Check(val id: String, val label: String, val ok: Boolean?, val detail: String, val fix: Fix? = null, val fixLabel: String? = null)

    private const val PREFS = "notify-health"
    const val NTFY = "io.heckel.ntfy"

    /** The background check ran (the periodic one or a push): when, for the list. */
    fun ranInBackground(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("last_run", System.currentTimeMillis()).apply()

    fun registrationFailed(context: Context, reason: String) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("push_failed", reason).apply()

    fun registrationOk(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("push_failed").apply()

    fun isXiaomi() = Build.MANUFACTURER.equals("xiaomi", true) || Build.BRAND.equals("poco", true) || Build.BRAND.equals("redmi", true)

    fun checks(context: Context, engine: AppEngine): List<Check> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val state = engine.state()
        val live = state.connections.filter { it.status != ConnectionStatus.ENDED }
        val out = mutableListOf<Check>()

        val notifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
        out += Check("notifications", "Permissão de notificação", notifications,
            if (notifications) "O app pode notificar." else "As notificações do DeciQueue estão desligadas no Android.",
            if (notifications) null else Fix.NOTIFICATIONS, "Ligar")

        val power = context.getSystemService(PowerManager::class.java)
        val battery = power.isIgnoringBatteryOptimizations(context.packageName)
        out += Check("battery", "Bateria sem restrição", battery,
            if (battery) "O Android não adia as verificações do app." else "Com economia de bateria, o Android adia ou cancela a verificação com o app fechado.",
            if (battery) null else Fix.BATTERY, "Liberar")

        if (isXiaomi()) out += Check("autostart", "Início automático (Xiaomi)", null,
            "No MIUI/HyperOS, ligue o início automático do DeciQueue; sem isso o sistema mata o app fechado. O Android não deixa o app conferir esta opção.",
            Fix.AUTOSTART, "Abrir")

        val distributors = UnifiedPush.getDistributors(context)
        val chosen = UnifiedPush.getAckDistributor(context)
        val failed = prefs.getString("push_failed", null)
        out += when {
            chosen != null -> Check("distributor", "Aviso na hora (UnifiedPush)", true, "Pelo distribuidor $chosen.")
            distributors.isNotEmpty() -> Check("distributor", "Aviso na hora (UnifiedPush)", false,
                "Há um distribuidor instalado (${distributors.joinToString()}), mas o app não está registrado nele" + (failed?.let { ": $it." } ?: "."),
                Fix.USE_DISTRIBUTOR, "Registrar")
            else -> Check("distributor", "Aviso na hora (UnifiedPush)", false,
                "Nenhum distribuidor instalado. Sem ele, o aviso depende da verificação a cada 15 minutos, que o Android pode adiar. Instale o ntfy e volte aqui.",
                Fix.INSTALL_DISTRIBUTOR, "Instalar o ntfy")
        }

        if (chosen != null) {
            val endpoint = state.pushEndpoint
            val pending = live.filter { endpoint == null || state.pushRegistered[it.id] != endpoint }
            out += Check("relay", "Relé sabe para onde avisar", endpoint != null && pending.isEmpty(),
                when {
                    endpoint == null -> "O distribuidor ainda não entregou o endereço de aviso."
                    pending.isEmpty() -> "Todas as conexões avisam por ele."
                    else -> "${pending.size} conexão(ões) ainda sem o endereço de aviso no relé."
                },
                if (endpoint != null && pending.isNotEmpty()) Fix.RETRY_RELAY else null, "Tentar de novo")
        }

        val last = prefs.getLong("last_run", 0L)
        val stale = last == 0L || System.currentTimeMillis() - last > 60 * 60_000L
        out += Check("background", "Última verificação com o app fechado", if (stale) false else true,
            if (last == 0L) "Ainda não aconteceu nenhuma." else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last)) +
                (if (stale) " (há mais de uma hora: o Android está segurando o app)" else ""))
        return out
    }

    fun fix(activity: Activity, fix: Fix, retry: () -> Unit) {
        val pkg = activity.packageName
        fun go(vararg intents: Intent) {
            for (i in intents) try { activity.startActivity(i); return } catch (e: ActivityNotFoundException) { } catch (e: SecurityException) { }
        }
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        when (fix) {
            Fix.NOTIFICATIONS -> go(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg), details)
            @Suppress("BatteryLife")
            Fix.BATTERY -> go(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg")),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), details)
            Fix.AUTOSTART -> go(
                Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                details)
            Fix.INSTALL_DISTRIBUTOR -> go(
                Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$NTFY")),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/$NTFY/")))
            Fix.USE_DISTRIBUTOR -> Push.start(activity)
            Fix.RETRY_RELAY -> retry()
        }
    }
}
