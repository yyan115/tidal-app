package io.github.yyan115.opentune

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gives a [FakeTidal] enough made-up music that every page of the app has something to show and to
 * press: an account with songs, albums, artists, playlists and folders, the pages of TIDAL with
 * their rows, a search that always finds something, lyrics, credits, covers, and a stream for each
 * song. The pages are built from the real answers in the fixtures of the core module, and each row
 * is filled up with copies of its items under numbers of their own.
 *
 * Every address in the answers leads to the phone. TIDAL names a cover by a number, and the app
 * makes an address of TIDAL from it, but it takes an address as it is. So each cover here is an
 * address at a closed port of the phone, and [coverOf] turns it into the address of the picture on
 * the fake server, for the image loader. A video needs an address with HTTPS, which the fake server
 * does not speak, so the page of a video shows its controls and that the video cannot be played.
 */
class MadeUpTidal(private val tidal: FakeTidal) {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private fun read(name: String) =
        JSONObject(assets.open(name).bufferedReader().use { it.readText() })

    private val artist = filled(read("live/artist.json"))
    private val home = filled(read("live/home.json")).also { page ->
        page.getJSONArray("rows").put(row(mixes()))
    }
    private val pages = mapOf(
        "pages/artist" to artist,
        "pages/album" to filled(read("live/album.json")),
        "pages/mix" to filled(read("mix-long.json")),
        "pages/explore" to read("explore.json"),
        "pages/my_collection_my_mixes" to JSONObject().put("id", "mixes").put("title", "Mixes")
            .put("rows", JSONArray().put(row(mixes())))
    )
    private val rows = (pages.values + home).flatMap(::modules)
    private val search = read("live/search.json").also { answer ->
        val videos = rows.first { it.optString("type") == "VIDEO_LIST" }.getJSONObject("pagedList")
        answer.put("videos", JSONObject(videos.toString()))
        listOf("artists", "albums", "playlists", "tracks").forEach {
            fill(answer.getJSONObject(it))
        }
    }

    /** Puts everything in place. The app may start after it. */
    fun stock() {
        tidal.tracks.addAll(1..120)
        tidal.albums.addAll(201..230)
        tidal.artists.addAll(301..320)
        val playlists = (1..12).map { "playlist-$it" }
        tidal.playlists.addAll(playlists)
        tidal.owned.addAll(playlists.take(6))
        playlists.forEachIndexed { index, id ->
            tidal.playlistItems[id] = java.util.concurrent.CopyOnWriteArrayList(
                (1..15).map { it + index * 5 }
            )
        }
        tidal.folders["f1"] = "Evening"
        tidal.folders["f2"] = "Travel"
        listOf("playlist-1" to "f1", "playlist-2" to "f1", "playlist-3" to "f2").forEach {
            tidal.folderOf[it.first] = it.second
        }
        tidal.albumTracks.addAll(1..12)
        tidal.radio.addAll(40..70)
        tidal.marked.addAll(listOf(5, 45))
        // The run sends many thousands of requests, and nobody reads the list of them.
        tidal.logs = { false }
        tidal.pages = ::page
        tidal.more = ::more
        tidal.rewrite = { it.replace(coverField, "\"$1\":\"$COVER\"").replace(coverUrl, COVER) }
        val stream = FlacStream(assets.open("night-walk.flac").use { it.readBytes() })
        tidal.manifestFor = { id ->
            if (id in NOT_PLAYABLE) null else stream.manifest(tidal.audioAddress + id + "/")
        }
        tidal.audio += stream.files()
        tidal.audio[COVER_FILE] = picture()
        // Each file of a stream takes a moment, as on a phone, so that a song that loads and a
        // download that runs are on the screen for longer than one touch.
        tidal.slow = "audio/" to FILE_MS
    }

    /** The address at which the fake server has the picture of the cover [address]. */
    fun coverOf(address: String) =
        if (address.startsWith(OnlyThisPhone.CLOSED)) tidal.audioAddress + COVER_FILE else address

    private fun page(path: String, offset: Int): String = when {
        path.startsWith("pages/data/") -> rest(path, offset)

        path.startsWith("pages/single-module-page/") -> {
            val module = rows.firstOrNull {
                it.optJSONObject("showMore")?.optString("apiPath")
                    ?.substringBefore('?') == path
            }
            val whole = module?.let { JSONObject(it.toString()) } ?: mixes()
            whole.remove("showMore")
            JSONObject().put("id", "all").put("title", "All").put(
                "rows",
                JSONArray().put(row(whole))
            )
        }

        else -> pages[path] ?: home
    }.toString()

    /** The items of a row after the ones that its page showed. */
    private fun rest(path: String, offset: Int): JSONObject {
        val list = rows.mapNotNull { it.optJSONObject("pagedList") }.firstOrNull {
            it.optString("dataApiPath").substringBefore('?') == path
        }
        val first = list?.optJSONArray("items")?.optJSONObject(0)
        val items = JSONArray()
        if (first != null) (offset until ROW_TOTAL).forEach { items.put(numbered(first, it)) }
        return JSONObject().put("items", items).put("totalNumberOfItems", ROW_TOTAL)
    }

    private fun more(path: String): String? = when {
        path == "search" -> search
        path.matches(Regex("tracks/[0-9]+/lyrics")) -> lyrics(path.filter(Char::isDigit).toInt())
        path.matches(Regex("(tracks|albums)/[0-9]+/credits")) -> credits()
        path.matches(Regex("videos/[0-9]+/playbackinfopostpaywall")) -> video()
        else -> null
    }?.toString()

    /** Lyrics with a time for each line for every second song, and without times for the others. */
    private fun lyrics(song: Int): JSONObject {
        val lines = (0..9).map { "Line ${it + 1} of song $song" }
        val timed = lines.mapIndexed { index, line -> "[00:%02d.00] %s".format(index * 3, line) }
        return JSONObject().put("lyrics", lines.joinToString("\n")).put("lyricsProvider", "Example")
            .put("subtitles", if (song % 2 == 0) timed.joinToString("\n") else JSONObject.NULL)
    }

    private fun credits() = JSONObject().put(
        "items",
        JSONArray(
            listOf("Producer", "Composer", "Lyricist", "Mixer").mapIndexed { index, role ->
                val person = JSONObject().put(
                    "name",
                    "Artist ${301 + index}"
                ).put("id", 301 + index)
                JSONObject().put("type", role).put("contributors", JSONArray().put(person))
            }
        )
    )

    private fun video(): JSONObject {
        val manifest = JSONObject().put("encryptionType", "NONE").put(
            "urls",
            JSONArray().put(OnlyThisPhone.CLOSED + "video.m3u8")
        ).toString()
        return JSONObject().put("assetPresentation", "FULL").put(
            "manifest",
            Base64.getEncoder().encodeToString(manifest.toByteArray())
        )
    }

    private fun mixes(): JSONObject {
        val items = (1..6).map {
            JSONObject().put("id", "mix$it").put("title", "Mix $it")
                .put("subTitle", "Artist 301, Artist 302 and more")
                .put("images", JSONObject().put("MEDIUM", JSONObject().put("url", COVER)))
        }
        val list = JSONObject().put("items", JSONArray(items)).put("totalNumberOfItems", 6)
        return JSONObject().put("type", "MIX_LIST").put("id", "mixes").put("title", "Mixes for you")
            .put("pagedList", list)
    }

    private fun row(module: JSONObject) = JSONObject().put("modules", JSONArray().put(module))

    private fun modules(page: JSONObject): List<JSONObject> = objects(page.getJSONArray("rows"))
        .flatMap { objects(it.getJSONArray("modules")) }

    private fun objects(array: JSONArray) = (0 until array.length()).map(array::getJSONObject)

    /** [page] with every row that has items filled up. */
    private fun filled(page: JSONObject) = page.also {
        modules(it).mapNotNull { module -> module.optJSONObject("pagedList") }.forEach(::fill)
    }

    private fun fill(list: JSONObject) {
        val items = list.getJSONArray("items")
        val first = items.optJSONObject(0) ?: return
        while (items.length() < ROW_SHOWN) items.put(numbered(first, items.length()))
        list.put("totalNumberOfItems", ROW_TOTAL)
    }

    /** A copy of [item] with a number and a title of its own. */
    private fun numbered(item: JSONObject, number: Int): JSONObject {
        val copy = JSONObject(item.toString())
        val body = copy.optJSONObject("item") ?: copy
        val key = if (body.has("uuid")) "uuid" else "id"
        val id = body.opt(key)
        body.put(key, if (id is Int) id + number else "$id-$number")
        listOf("title", "name").filter(body::has).forEach {
            body.put(it, "${body.getString(it)}, number ${number + 1}")
        }
        return copy
    }

    /** A picture in the size of a cover, with a pattern, so that it takes the memory of one. */
    private fun picture(): ByteArray {
        val bitmap = Bitmap.createBitmap(COVER_SIZE, COVER_SIZE, Bitmap.Config.ARGB_8888)
        for (x in 0 until COVER_SIZE) {
            for (y in 0 until COVER_SIZE) {
                bitmap.setPixel(
                    x,
                    y,
                    Color.rgb(x * 255 / COVER_SIZE, y * 255 / COVER_SIZE, x xor y)
                )
            }
        }
        return ByteArrayOutputStream().also {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)
            bitmap.recycle()
        }.toByteArray()
    }

    private companion object {
        /** The items that a row of a page shows, and the items that it has when all are loaded. */
        const val ROW_SHOWN = 8
        const val ROW_TOTAL = 24
        const val COVER_FILE = "cover.jpg"
        const val COVER_SIZE = 640
        const val COVER = OnlyThisPhone.CLOSED + COVER_FILE
        const val FILE_MS = 800L

        /** Songs that TIDAL lists and does not play, so that a song and a download can fail. */
        val NOT_PLAYABLE = setOf("13", "31", "47")
        val coverField = Regex(
            "\"(cover|picture|image|squareImage|imageId|selectedAlbumCoverFallback)\"" +
                "\\s*:\\s*\"[^\"]+\""
        )

        // The JSON of Android writes a slash with a backslash before it.
        val coverUrl = Regex("https:(\\\\?/){2}[a-z]+\\.tidal\\.com[^\"]*")
    }
}
