package io.github.yyan115.opentune.core

/** What the app asks of the file that a listener picks to restore a backup. */
object BackupFile {
    /**
     * The largest size of a file that can be a backup, 1 GiB. A backup holds every play of the
     * history, one line of about 600 bytes for each, so the file of a history of a million plays is
     * about 600 MB. That is far above the history of a listener, who plays a few hundred songs a
     * day at the most, and far below a video or a disk image, which is what a file picked by
     * mistake is.
     */
    const val MAX_BYTES = 1L shl 30

    /** Whether a file of [bytes] is too large to be a backup. A size that is not known is not. */
    fun tooLarge(bytes: Long) = bytes > MAX_BYTES
}
