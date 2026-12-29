package io.github.yyan115.opentune.core

/**
 * What the values of a song or a playlist of a backup may be at most. The file of a backup can come
 * from anyone, and Android reads no row of the database above two megabytes, so one very long text
 * stops the app from reading its library.
 */
object BackupBounds {
    /** The chars of a title, a name or another text. */
    const val TEXT = 20_000

    /** The tags of a song. */
    const val TAGS = 16

    /** The longest time that one play can count. */
    const val LISTENED_MS = 7 * 24 * 60 * 60 * 1_000L

    // The id of TIDAL is a number or a UUID, and it goes into the address of requests. An id of the
    // device holds a prefix and a hash.
    private val id = Regex("local:[A-Za-z0-9._:-]{1,100}|[A-Za-z0-9._-]{1,100}")

    /** Whether [value] has the form of the id of a song. */
    fun isId(value: String): Boolean = id.matches(value) && ".." !in value

    fun text(value: String): String = value.takeWholeSigns(TEXT)

    /**
     * The time of a play. A time ahead of this phone stays as it is, because one of the two
     * phones can have a wrong clock, and plays that were moved to one time would count as one. The
     * avoid-repeats window passes over such a play.
     */
    fun playedAt(value: Long): Long = value.coerceAtLeast(0)

    fun listened(value: Long): Long = value.coerceIn(0, LISTENED_MS)

    /** [track] with every text held to its size. */
    fun track(track: Track): Track = track.copy(
        title = text(track.title),
        artist = text(track.artist),
        album = text(track.album),
        albumId = text(track.albumId),
        artistId = text(track.artistId),
        albumArtist = text(track.albumArtist),
        artwork = track.artwork?.takeIf { it.length <= TEXT },
        tags = track.tags.take(TAGS).map(::text),
        fileName = text(track.fileName)
    )
}
