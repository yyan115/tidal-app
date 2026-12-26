package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import io.github.yyan115.opentune.StandInServers.Answer
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * The servers of other people that the app asks in almost every test, as they are for the device
 * tests: GitHub has no release that is newer than the app, and every cover of TIDAL is there. The
 * other servers of TIDAL are [FakeTidal], which knows the library of a test.
 */
object StandIns {
    const val GITHUB = "api.github.com"
    const val COVERS = "resources.tidal.com"

    val servers = StandInServers(
        mapOf(
            GITHUB to { releases(BuildConfig.VERSION_NAME) },
            COVERS to { cover }
        )
    )

    /** The answer of GitHub to the question for the releases, with one release for each version. */
    fun releases(vararg versions: String) = Answer(
        "application/json",
        JSONArray(
            versions.map {
                JSONObject().put("tag_name", "v$it").put("draft", false)
                    .put("html_url", "https://github.com/yyan115/tidal-app/releases/tag/v$it")
            }
        ).toString().toByteArray()
    )

    const val COVER_PIXELS = 64

    private val cover by lazy {
        val picture = Bitmap.createBitmap(COVER_PIXELS, COVER_PIXELS, Bitmap.Config.ARGB_8888)
        picture.eraseColor(Color.rgb(96, 64, 128))
        val file = ByteArrayOutputStream()
        picture.compress(Bitmap.CompressFormat.PNG, 100, file)
        Answer("image/png", file.toByteArray())
    }
}
