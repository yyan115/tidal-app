package io.github.yyan115.opentune.core

import java.net.URLDecoder

/**
 * Where a document lies on a storage volume, for display. [segments] are the folders and the file
 * name in order.
 */
data class DocumentLocation(val volume: String, val segments: List<String>) {
    val folders get() = segments.dropLast(1)
    val fileName get() = segments.lastOrNull().orEmpty()
}

/**
 * Identifies a document of a system document provider independently of the route that led to it. A
 * file that the listener added directly and the same file found by a folder scan have different
 * addresses, but the same key.
 */
object DocumentKey {
    // These providers name a file by a number, which is no path.
    private val numbered = setOf(
        "com.android.providers.media.documents",
        "com.android.providers.downloads.documents"
    )
    private val document = Regex("^content://([^/]+)/(?:tree/[^/]+/)?document/([^/?#]+)")

    // The overload that takes a Charset exists from Android 13. The one that takes the name works
    // on every version.
    @Suppress("DEPRECATION")
    private fun decode(value: String) =
        //noinspection SilentRunCatching: a document id that is not encoded keeps its own text, which is its key
        runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)

    /** The key of an address. An address that is not a document keeps its own text. */
    fun of(uri: String): String =
        document.find(uri)?.let { "${it.groupValues[1]}|${decode(it.groupValues[2])}" } ?: uri

    /**
     * The location of a file that the media store describes by the path relative to the volume,
     * such as Music/OpenTune/, and by its name.
     */
    fun fromPath(volume: String, relativePath: String, name: String): DocumentLocation =
        DocumentLocation(volume, relativePath.split('/').filter(String::isNotEmpty) + name)

    private val tree = Regex("^content://([^/]+)/tree/([^/?#]+)")

    /**
     * The volume and the folders of a folder that the listener picked, or null for a provider that
     * does not use paths.
     */
    fun treeLocation(uri: String): DocumentLocation? {
        val match = tree.find(uri) ?: return null
        val id = decode(match.groupValues[2])
        return located(id)
    }

    /**
     * The volume and the folders that an id of the storage provider names, such as
     * primary:Music/OpenTune. Android 10 names the folder Documents of the main storage as a volume
     * of its own, home.
     */
    private fun located(id: String): DocumentLocation? {
        val volume = id.substringBefore(':', "")
        if (volume.isEmpty() || ':' !in id) return null
        val folders = id.substringAfter(':').split('/').filter(String::isNotEmpty)
        return if (volume == "home") {
            DocumentLocation("primary", listOf("Documents") + folders)
        } else {
            DocumentLocation(volume, folders)
        }
    }

    /**
     * The volume and the path of a document on external storage, or null for a provider that does
     * not use paths.
     */
    fun location(uri: String): DocumentLocation? {
        val match = document.find(uri)?.takeIf { it.groupValues[1] !in numbered }
            ?: return null
        return located(decode(match.groupValues[2]))
    }
}
