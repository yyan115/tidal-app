package io.github.yyan115.opentune.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract

/**
 * The access to the files and folders that the listener picked. Android keeps it for a limited
 * number of them for each app, and when one more is taken than fit, it drops the ones that were
 * taken longest ago without a word. A folder holds many songs and the downloads, so each folder is
 * taken again before anything new, which leaves the files that were added one by one the oldest.
 * No file is taken that would push another one out.
 */
class PickedAccess(private val context: Context, private val debugLog: DebugLog) {
    /** What taking the access to a file came to. */
    enum class File {
        /** The access is new, and it is given back when the file is not used. */
        NEW,

        /** The app had the access already. */
        HELD,

        /** Android keeps no more, and taking this one would end the access to another one. */
        NO_ROOM
    }

    private val resolver get() = context.contentResolver

    /** Takes the access to a folder that the listener picked, for [flags]. */
    fun takeFolder(tree: Uri, flags: Int) {
        keepFolders()
        resolver.takePersistableUriPermission(tree, flags)
    }

    /** Takes the access to read a file that the listener added by hand. */
    fun takeFile(uri: Uri): File {
        val kept = resolver.persistedUriPermissions
        if (kept.any { it.uri == uri && it.isReadPermission }) return File.HELD
        if (kept.size >= mostKept - ROOM_FOR_FOLDERS) return File.NO_ROOM
        keepFolders()
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return File.NEW
    }

    /** Gives the access of [flags] back. */
    fun release(uri: Uri, flags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION) {
        try {
            resolver.releasePersistableUriPermission(uri, flags)
        } catch (error: SecurityException) {
            debugLog.add(
                DebugLog.Category.APP,
                "permission not released: ${DebugLog.describe(error)}"
            )
        }
    }

    // Android drops the access that was taken longest ago, and each take renews the time.
    private fun keepFolders() {
        for (kept in resolver.persistedUriPermissions.toList()) {
            if (!DocumentsContract.isTreeUri(kept.uri)) continue
            val read = if (kept.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
            val write = if (kept.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
            try {
                resolver.takePersistableUriPermission(kept.uri, read or write)
            } catch (error: SecurityException) {
                debugLog.add(
                    DebugLog.Category.APP,
                    "permission of a folder not renewed: ${DebugLog.describe(error)}"
                )
            }
        }
    }

    /** How many files and folders Android keeps the access to for one app. */
    private val mostKept: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            KEPT_FROM_ANDROID_11
        } else {
            KEPT_ON_ANDROID_10
        }

    private companion object {
        const val KEPT_ON_ANDROID_10 = 128
        const val KEPT_FROM_ANDROID_11 = 512

        /** Left free, so that a folder that is picked later pushes nothing out. */
        const val ROOM_FOR_FOLDERS = 8
    }
}
