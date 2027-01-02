package io.github.yyan115.opentune.core

import java.security.MessageDigest
import kotlin.math.abs

/**
 * The start of the id of a song of a restored backup whose file was not on the phone. The song
 * keeps this id when its file is added. The id of every other file of a phone starts otherwise.
 */
const val MISSING_ID_PREFIX = "local:missing:"

/**
 * Which file of a phone is the one that a song of a backup stands for. The audio is not in the
 * backup, and another phone has other places for its files, so a file is told by what stays with
 * it. It is the same one when all of these hold:
 * - its size in bytes is the same
 * - its length is the same to within a second
 * - its title, artist and album are the same, or its name is the same
 *
 * The tags let a renamed file be found, and the name one whose tags changed without its size. When
 * several fit, the one with the same tags and the same name is taken, and of several copies of one
 * file any one. Else none of them is it, and the song stays missing: a wrong song is worse than a
 * missing one. A file that is added after a restore is compared with the songs that wait at that
 * moment, so it can take one that a file added later would fit as well.
 */
object SameFile {
    private const val LENGTH_SLACK_MS = 1_000L
    private const val ID_CHARS = 24

    fun fits(song: Track, file: Track): Boolean = song.fileSize > 0 &&
        song.fileSize == file.fileSize &&
        abs(song.durationMs - file.durationMs) <= LENGTH_SLACK_MS &&
        (sameTags(song, file) || sameName(song, file))

    /**
     * Whether [file], which is the document of the same id, is still [song]. A file whose tags were
     * written anew has another size, and it keeps its length to the millisecond. The size of a file
     * on a storage that is away can be unknown.
     */
    fun stillThere(song: Track, file: Track): Boolean {
        if (fits(song, file)) return true
        val named = song.durationMs > 0 && sameName(song, file)
        return song.durationMs == file.durationMs && (sameTags(song, file) || named)
    }

    /**
     * Whether [file] can be another copy of [song] that took its place, such as a better one: it
     * has its name and tags, and its length to within a second. That alone does not tell one file
     * from another, so more has to show that the place holds the same song.
     */
    fun copyInItsPlace(song: Track, file: Track): Boolean = sameName(song, file) &&
        sameTags(song, file) && abs(song.durationMs - file.durationMs) <= LENGTH_SLACK_MS

    /**
     * Whether the tags tell that [file] holds the sound of [song]. Without an album, two files with
     * a title such as "Track 01" need not hold one sound.
     */
    fun tagsTell(song: Track, file: Track): Boolean = song.album.isNotEmpty() &&
        sameTags(song, file) && song.durationMs == file.durationMs &&
        song.albumArtist == file.albumArtist && song.discNumber == file.discNumber &&
        song.trackNumber == file.trackNumber

    /** The one of [candidates] that is [song], or null when none or several could be it. */
    fun pick(song: Track, candidates: List<Track>): Track? {
        val fitting = candidates.filter { fits(song, it) }
        if (fitting.size == 1) return fitting.first()
        val alike = fitting.filter { sameTags(song, it) && sameName(song, it) }
        return alike.firstOrNull()?.takeIf { alike.size == 1 || areCopies(alike) }
    }

    /**
     * Whether [alike], which have one size, one name and the same tags, are copies of one file.
     * Without an album, two files of a name such as "Track 01" need not be.
     */
    private fun areCopies(alike: List<Track>) = alike.first().album.isNotEmpty() &&
        alike.all { it.durationMs == alike.first().durationMs }

    /**
     * The id under which [song] waits for its file, as the copy number [copy] of the songs of its
     * backup that are told the same way. The same song of the same backup always gets the same one,
     * so a second restore adds nothing, and the backup of another phone with the same file gets the
     * same one too. Without the size or the name of the file, the id of the phone tells it apart.
     */
    fun missingId(song: Track, copy: Int = 0): String {
        if (song.id.startsWith(MISSING_ID_PREFIX)) return song.id
        val facts = listOf(
            song.id.takeIf { song.fileSize <= 0 || song.fileName.isEmpty() }.orEmpty(),
            copy,
            song.title,
            song.artist,
            song.album,
            song.durationMs,
            song.fileSize,
            song.fileName
        )
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(facts.joinToString("\n").toByteArray())
        val hex = digest.joinToString("") { "%02x".format(it) }
        return MISSING_ID_PREFIX + hex.take(ID_CHARS)
    }

    private fun sameTags(one: Track, other: Track) = one.title == other.title &&
        one.artist == other.artist &&
        one.album == other.album

    private fun sameName(one: Track, other: Track) =
        one.fileName.isNotEmpty() && one.fileName == other.fileName
}
