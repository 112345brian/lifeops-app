package com.lifeops.briefing

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.firebase.FirebaseApp
import com.lifeops.briefing.sync.FirebaseProject
import com.lifeops.briefing.sync.Firestore
import com.lifeops.briefing.sync.SyncException
import com.lifeops.briefing.sync.isEncryptedSyncKey
import com.lifeops.briefing.sync.isSyncKey
import java.io.IOException

/** The phone's side of syncing with the computer: the pasted key and how it went. */
object PhoneCloud {
    private fun prefs(context: Context) = context.getSharedPreferences("cloud_sync", Context.MODE_PRIVATE)

    fun isOn(context: Context): Boolean = WidgetConfigStore.getSyncKey(context) != null

    /** False under a key made before sync was encrypted. */
    fun isEncrypted(context: Context): Boolean =
        WidgetConfigStore.getSyncKey(context)?.let(::isEncryptedSyncKey) == true

    /** False when [key] is not the shape the computer makes. Null turns sync off. */
    fun setKey(context: Context, key: String?): Boolean {
        val trimmed = key?.trim()
        if (trimmed != null && !isSyncKey(trimmed)) return false
        WidgetConfigStore.saveSyncKey(context, trimmed)
        prefs(context).edit().clear().apply()
        // Another key is another computer.
        ComputerMoney.forget(context)
        context.getSharedPreferences(WidgetKeys.YNAB_REFRESH_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_MONEY_PULLED_AT).apply()
        if (trimmed != null) forgetFolder(context)
        return true
    }

    /** Null when off, or when the build has no Firebase project. */
    fun remote(context: Context): Firestore? {
        val key = WidgetConfigStore.getSyncKey(context)?.takeIf(::isSyncKey) ?: return null
        return runCatching {
            val options = FirebaseApp.getInstance().options
            Firestore(FirebaseProject(options.projectId!!, options.apiKey), key)
        }.getOrNull()
    }

    /** Ends the key for every device and turns sync off. Null when it worked. Blocks. */
    fun revoke(context: Context, remote: Firestore? = remote(context)): String? {
        if (remote == null) return "Sync is off"
        return try {
            remote.revoke()
            setKey(context, null)
            null
        } catch (e: IOException) {
            failed(context, e)
            e.message
        }
    }

    fun lastSynced(context: Context): Long? = prefs(context).getLong("at", 0).takeIf { it > 0 }

    fun problem(context: Context): String? = prefs(context).getString("problem", null)

    fun succeeded(context: Context) {
        prefs(context).edit().putLong("at", System.currentTimeMillis()).remove("problem").apply()
    }

    fun failed(context: Context, error: Exception) {
        prefs(context).edit().putString("problem", (error as? SyncException)?.message ?: "Sync failed").apply()
    }

    /** "Offline · synced 5 min ago", for Settings. */
    fun status(context: Context, now: Long = System.currentTimeMillis()): String {
        if (!isOn(context)) return "Off"
        val synced = lastSynced(context)?.let {
            val minutes = (now - it).coerceAtLeast(0) / 60_000
            when {
                minutes < 1 -> "Synced just now"
                minutes < 60 -> "Synced $minutes min ago"
                minutes < 24 * 60 -> "Synced ${minutes / 60} h ago"
                else -> "Synced ${minutes / (24 * 60)} d ago"
            }
        }
        return listOfNotNull(problem(context), synced).joinToString(" · ").ifEmpty { "Not synced yet" }
    }

    /** Drops the folder the earlier folder-based sync held on to. Its files stay. */
    private fun forgetFolder(context: Context) {
        val old = context.getSharedPreferences("snapshot_export", Context.MODE_PRIVATE)
        old.getString("folder_uri", null)?.let {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(it),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        old.edit().clear().apply()
    }
}
