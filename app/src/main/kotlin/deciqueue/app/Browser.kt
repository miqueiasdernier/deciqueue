package deciqueue.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import deciqueue.v1.WebLinks

/**
 * Opens a web link in the phone's browser. Never silent: a link the browser
 * cannot open, or a phone with nothing to open it, is said in a toast (a card
 * whose button did nothing, D-393, was a link that reached the app empty).
 * Returns whether the browser was asked to open it.
 */
object Browser {
    fun open(context: Context, url: String?): Boolean {
        val target = WebLinks.openable(url)
        if (target == null) {
            Toast.makeText(context, "Este link não pode ser aberto: ${url?.takeIf { it.isNotBlank() } ?: "endereço vazio"}", Toast.LENGTH_LONG).show()
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).addCategory(Intent.CATEGORY_BROWSABLE)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "Nenhum navegador neste aparelho abre este link.", Toast.LENGTH_LONG).show()
            false
        } catch (e: SecurityException) {
            Toast.makeText(context, "O Android não deixou abrir o link: ${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }
}
