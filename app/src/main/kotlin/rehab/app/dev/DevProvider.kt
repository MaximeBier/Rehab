package rehab.app.dev

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import rehab.app.RehabApp

/**
 * Porte d'entrée du mode développeur : `adb shell content call --uri content://rehab.app.dev --method <commande>`.
 *
 * Deux verrous, pour qu'aucune autre app du téléphone ne puisse rien déclencher :
 * - le manifeste exige `android.permission.DUMP`, que seuls le shell et le système détiennent ;
 * - [call] refuse tout appelant qui n'est pas le shell d'adb (uid 2000) ou root, Rehab compris.
 * Aucun écran de Rehab ne l'appelle : le mode développeur ne s'ouvre jamais depuis le téléphone.
 */
class DevProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (!isAdb(Binder.getCallingUid())) throw SecurityException("Mode développeur : commandes réservées à adb")
        val app = context!!.applicationContext as RehabApp
        val reply = DevCommands(app, app.graph).run(method, extras)
        return Bundle().apply {
            putBoolean("ok", reply.ok)
            putString("result", reply.text)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "rehab.app.dev"

        /** Shell d'adb ou root : jamais une app, Rehab comprise. */
        fun isAdb(uid: Int): Boolean = uid == Process.SHELL_UID || uid == Process.ROOT_UID
    }
}
