package dev.freezerx.app.channel

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import dev.freezerx.common.ipc.Ipc
import dev.freezerx.common.ipc.IpcEnvelope

/**
 * The app-side end of the status channel. The module inside system_server calls it to fetch the
 * config and to push status snapshots and log records.
 *
 * The provider is exported because system_server is a different process, but only the system
 * may use it: the manifest protects it with `android.permission.DUMP` and, as a hard second
 * check, every call verifies that `Binder.getCallingUid() == Process.SYSTEM_UID`.
 */
class ModuleProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        // Clearing the Binder identity would make this check meaningless; it must come first.
        if (Binder.getCallingUid() != Process.SYSTEM_UID) {
            return Bundle().apply { putString(Ipc.KEY_ENVELOPE, "") }
        }
        val request = extras?.getString(Ipc.KEY_ENVELOPE)?.let(Ipc::decode)?.getOrNull()
            ?: IpcEnvelope(method = method)
        val reply = when {
            // Unknown protocol versions get an empty reply so the sender stops using them.
            !request.isCompatible -> null
            request.method == Ipc.Method.HELLO -> IpcEnvelope(method = Ipc.Method.HELLO, payload = Ipc.PROTOCOL_VERSION.toString())
            else -> ClientChannel.get().onModuleCall(request)
        }
        return Bundle().apply { putString(Ipc.KEY_ENVELOPE, reply?.let(Ipc::encode) ?: "") }
    }

    // The channel only uses call(); the data interface is intentionally empty.
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
