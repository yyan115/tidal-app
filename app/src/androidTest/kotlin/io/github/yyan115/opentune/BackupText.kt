package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.data.BackupManager
import java.io.ByteArrayOutputStream
import java.io.File

/** The backup of the app as text. A test of a short history reads it whole. */
@UnstableApi
fun BackupManager.text(): String =
    ByteArrayOutputStream().also(::write).toByteArray().toString(Charsets.UTF_8)

/** Restores a backup that is given as text. */
@UnstableApi
@IgnorableReturnValue
fun BackupManager.restore(text: String) = restore { text.byteInputStream() }

/** Writes the backup to a file, as the app does for a document that the listener picked. */
@UnstableApi
fun BackupManager.writeTo(file: File) = file.outputStream().use(::write)

/** Restores a backup from a file. */
@UnstableApi
fun BackupManager.restoreFrom(file: File) = restore { file.inputStream() }
