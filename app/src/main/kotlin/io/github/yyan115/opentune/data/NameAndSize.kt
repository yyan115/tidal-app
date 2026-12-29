package io.github.yyan115.opentune.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns

/**
 * What a provider says of the name and the size of the file at [address]. A column that it leaves
 * out gives no name, or 0. Null when it knows no file there.
 */
fun ContentResolver.nameAndSize(address: Uri): Pair<String?, Long>? = query(
    address,
    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
    null,
    null,
    null
)?.use { row ->
    if (!row.moveToFirst()) return null
    val name = row.getColumnIndex(OpenableColumns.DISPLAY_NAME)
    val size = row.getColumnIndex(OpenableColumns.SIZE)
    val named = if (name < 0) null else row.getString(name)
    named to if (size < 0 || row.isNull(size)) 0L else row.getLong(size)
}
