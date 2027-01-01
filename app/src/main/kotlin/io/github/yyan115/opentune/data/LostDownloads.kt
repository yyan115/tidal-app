package io.github.yyan115.opentune.data

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.DEVICE_ID_PREFIX
import io.github.yyan115.opentune.core.DocumentKey

/**
 * A repair of a damaged library copies each table by itself, so a download can keep its song and
 * lose the record of its file. The record is written again from the address of the song. Without it
 * a folder scan lists the file a second time.
 */
internal fun LibraryStore.recordLostDownloads(context: Context) {
    val unrecorded = readableDatabase.rawQuery(
        "SELECT id FROM tracks WHERE payload LIKE '%content:%' AND substr(id, 1, ?)<>? " +
            "AND id NOT IN (SELECT track_id FROM download_files)",
        arrayOf("${DEVICE_ID_PREFIX.length}", DEVICE_ID_PREFIX)
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
    for (id in unrecorded) {
        val address = get(id)?.localUri?.let(Uri::parse)?.takeIf { it.scheme == "content" }
        val key = address?.let { downloadKey(context, it) } ?: continue
        recordDownloadFile(key, id)
    }
}

/** The key that a folder scan gives to the file of a download at [address], or null. */
@OptIn(UnstableApi::class)
private fun downloadKey(context: Context, address: Uri): String? {
    if (address.authority != MediaStore.AUTHORITY) return DocumentKey.of(address.toString())
    // The media store names a file by a number, and the download folder holds it under its name.
    return context.contentResolver.query(
        address,
        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
        null,
        null,
        null
    )?.use { if (it.moveToFirst()) it.getString(0) else null }?.let(DownloadFiles::keyOf)
}
