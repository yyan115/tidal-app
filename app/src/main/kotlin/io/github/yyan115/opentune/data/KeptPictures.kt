package io.github.yyan115.opentune.data

import android.content.Context
import coil3.SingletonImageLoader
import io.github.yyan115.opentune.core.ArtworkSize
import java.io.File
import java.security.MessageDigest

/**
 * The pictures that the app keeps, in memory and in the folder of the picture library. Every page
 * that an account opened leaves its covers there, and only the covers of the songs that the device
 * keeps stay when the account goes.
 */
internal object KeptPictures {
    /** The files of a picture are named by the hash of its address and a number, as in 0ab1.0. */
    private val picture = Regex("[0-9a-f]{64}")

    /**
     * Removes every picture except those of the [covers]. A picture whose file is gone is loaded
     * again when it is shown, as Android can empty this folder at any time.
     */
    fun keepOnly(context: Context, covers: Collection<String>) {
        val loader = SingletonImageLoader.get(context)
        loader.memoryCache?.clear()
        val folder = loader.diskCache?.directory?.toFile() ?: return
        val stay = covers.flatMap {
            listOfNotNull(it, ArtworkSize.large(it))
        }.mapTo(HashSet(), ::hash)
        folder.listFiles().orEmpty().filter { file ->
            val name = file.name.substringBefore('.')
            picture.matches(name) && name !in stay
        }.forEach(File::delete)
    }

    private fun hash(address: String) = MessageDigest.getInstance("SHA-256")
        .digest(address.toByteArray()).joinToString("") { "%02x".format(it) }
}
