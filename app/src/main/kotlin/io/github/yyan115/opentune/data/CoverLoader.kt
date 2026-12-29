package io.github.yyan115.opentune.data

import android.content.Context
import android.os.StatFs
import coil3.ImageLoader
import coil3.Uri
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.intercept.Interceptor
import coil3.network.CacheStrategy
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.Options
import java.io.IOException
import okio.Path.Companion.toOkioPath

/** The files of the covers take this share of the storage of the phone, between two sizes. */
private const val SHARE_OF_STORAGE = 0.02
private const val SMALLEST_BYTES = 10L * 1024 * 1024
private const val LARGEST_BYTES = 250L * 1024 * 1024

/**
 * Loads the covers. Only a picture goes into the files that Coil keeps. By itself, Coil also keeps
 * an answer such as "not found" and gives it to every later request, so a cover that was missing
 * once would stay away after the server has it.
 */
@OptIn(ExperimentalCoilApi::class)
fun coverLoader(context: Context, files: () -> DiskCache): ImageLoader =
    ImageLoader.Builder(context)
        .components {
            add(OnlyAllowedPictures)
            add(OkHttpNetworkFetcherFactory(cacheStrategy = { KeepsOnlyPictures }))
        }
        .diskCache(files)
        .build()

/**
 * The files of the covers, in the folder that Coil takes by itself, so that the covers on a phone
 * stay. Their room follows the size of the whole storage, as Coil set it until 3.6. Since 3.7 it
 * follows the free space, so a full phone would drop most of its covers, and they would be missing
 * offline. Two of these objects on one folder damage each other.
 */
fun coverFiles(context: Context): DiskCache {
    val storage = try {
        StatFs(context.dataDir.path).totalBytes
        //noinspection SilentCatch: a storage that cannot be read gives the smallest room
    } catch (_: IllegalArgumentException) {
        0
    }
    return DiskCache.Builder()
        .directory(context.cacheDir.resolve("coil3_disk_cache").toOkioPath())
        .maxSizeBytes(
            (storage * SHARE_OF_STORAGE).toLong().coerceIn(SMALLEST_BYTES, LARGEST_BYTES)
        )
        .build()
}

/** Why a picture was not loaded: its address is neither one of TIDAL nor a file of the phone. */
class PictureRefused : IOException("A picture of another server")

/** Refuses an address before anything asks its server, see [mayLoadPicture]. */
private object OnlyAllowedPictures : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val data = chain.request.data
        val address = if (data is String || data is Uri || data is android.net.Uri) {
            data.toString()
        } else {
            null
        }
        return if (address == null || mayLoadPicture(address)) {
            chain.proceed()
        } else {
            ErrorResult(null, chain.request, PictureRefused())
        }
    }
}

@OptIn(ExperimentalCoilApi::class)
private object KeepsOnlyPictures : CacheStrategy by CacheStrategy.DEFAULT {
    override suspend fun write(
        cacheResponse: NetworkResponse?,
        networkRequest: NetworkRequest,
        networkResponse: NetworkResponse,
        options: Options
    ): CacheStrategy.WriteResult = if (networkResponse.code in 200..299) {
        CacheStrategy.DEFAULT.write(cacheResponse, networkRequest, networkResponse, options)
    } else {
        CacheStrategy.WriteResult.DISABLED
    }
}
