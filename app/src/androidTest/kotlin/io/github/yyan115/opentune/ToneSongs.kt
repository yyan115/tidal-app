package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject

/**
 * Music that can be told by its sound, for a player whose state no test can read. Each song is two
 * tones at a time. The low one belongs to the song, and the high one changes every
 * [PART_SECONDS] seconds, so a short piece of the sound says which song plays and where in it. The
 * stand-in for other apps listens (scripts/watch_standin/Sound.java) and [Ears] asks it.
 *
 * [stock] fills a [FakeTidal] with these songs, an album of them and a music video.
 */
object ToneSongs {
    /** The songs have the numbers from 1 to this one, and "Song 1" and so on as their names. */
    const val SONGS = 5
    const val PARTS = 12
    const val PART_SECONDS = 3
    const val ALBUM = 201
    const val VIDEO = 55
    private const val RATE = 44_100

    /** The tone of a video, which takes the place of the one of a song. */
    const val VIDEO_TONE = 1_300

    fun tone(song: Int) = 500 + 100 * song

    /** The part of a song, from 0, for the high tone that was heard. */
    fun part(tone: Int) = (tone - FIRST_PART_TONE) / PART_TONE_STEP
    private const val FIRST_PART_TONE = 2_000
    private const val PART_TONE_STEP = 200

    private val streams: Map<Int, FlacStream> by lazy {
        // A hundredth of a second holds a whole number of waves of every tone.
        val wave = IntArray(RATE / 100) {
            (Math.sin(2 * Math.PI * it / (RATE / 100)) * LOUDNESS).toInt()
        }
        fun sample(tone: Int, frame: Int) =
            wave[((frame.toLong() * (tone / 100)) % wave.size).toInt()]
        (1..SONGS).associateWith { song ->
            val content = SongFiles.flac(16, RATE, RATE * PARTS * PART_SECONDS) { index ->
                val frame = index / 2
                val part = frame / (RATE * PART_SECONDS)
                sample(tone(song), frame) +
                    sample(FIRST_PART_TONE + PART_TONE_STEP * part, frame)
            }
            FlacStream(content, PARTS)
        }
    }

    /** Fills [tidal]. Its account has saved song 2 and song 3 and an album. */
    fun stock(tidal: FakeTidal) {
        MadeUpTidal(tidal).stock()
        // The names of the covers stay those of TIDAL, and every answer comes at once.
        tidal.rewrite = null
        tidal.slow = null
        tidal.logs = { true }
        tidal.tracks.clear()
        tidal.tracks.addAll(listOf(2, 3))
        tidal.albums.clear()
        tidal.albums.add(ALBUM)
        tidal.albumTracks.clear()
        tidal.albumTracks.addAll(1..SONGS)
        tidal.radio.clear()
        tidal.marked.clear()
        tidal.manifestFor = { id ->
            streams[id.toIntOrNull()]?.manifest("${TidalOnTheNetwork.FILES}$id/")
        }
        streams.forEach { (song, stream) ->
            stream.files().forEach { (name, content) -> tidal.audio["$song/$name"] = content }
        }
        tidal.video = "${TidalOnTheNetwork.FILES}$VIDEO/video.m3u8"
        tidal.audio["video.m3u8"] = PLAYLIST.toByteArray()
        tidal.audio["video.ts"] = asset("video.ts")
        val pages = tidal.pages
        tidal.pages = { path, offset ->
            if (path == "pages/album") album.toString() else pages(path, offset)
        }
        val more = tidal.more
        tidal.more = { path ->
            when (path) {
                "search" -> found(JSONObject(checkNotNull(more(path)))).toString()
                "videos/$VIDEO" -> video.toString()
                else -> more(path)
            }
        }
    }

    private fun asset(name: String) = InstrumentationRegistry.getInstrumentation().context.assets
        .open(name).use { it.readBytes() }

    private fun json(name: String) = JSONObject(asset(name).decodeToString())

    private fun named(item: JSONObject, id: Int, title: String) =
        JSONObject(item.toString()).put("id", id).put("title", title)

    private fun modules(page: JSONObject) = page.getJSONArray("rows").let { rows ->
        (0 until rows.length()).map {
            rows.getJSONObject(it).getJSONArray("modules").getJSONObject(0)
        }
    }

    private fun songs(like: JSONObject) = (1..SONGS).map { song ->
        named(like, song, "Song $song").put("duration", PARTS * PART_SECONDS)
            .put("trackNumber", song).put("ai", false).apply {
                getJSONObject("album").put("id", ALBUM).put("title", "Album $ALBUM")
            }
    }

    /** The page of the album, which is the one of a real answer with the songs in it. */
    private val album: JSONObject by lazy {
        json("live/album.json").also { page ->
            page.put("title", "Album $ALBUM")
            val (header, list) = modules(page)
            header.getJSONObject("album").put("id", ALBUM).put("title", "Album $ALBUM")
            val items = list.getJSONObject("pagedList")
            val first = items.getJSONArray("items").getJSONObject(0)
            items.put("totalNumberOfItems", SONGS).put(
                "items",
                JSONArray(
                    songs(first.getJSONObject("item")).map {
                        JSONObject(first.toString()).put("item", it)
                    }
                )
            )
        }
    }

    private val video: JSONObject by lazy {
        val list = modules(json("live/artist.json")).first { it.optString("type") == "VIDEO_LIST" }
        named(
            list.getJSONObject("pagedList").getJSONArray("items").getJSONObject(0),
            VIDEO,
            "Video $VIDEO"
        )
    }

    /** The answer to a search: the songs, and the album as the first one of the albums. */
    private fun found(answer: JSONObject): JSONObject {
        val tracks = answer.getJSONObject("tracks")
        val songs = songs(tracks.getJSONArray("items").getJSONObject(0))
        tracks.put("items", JSONArray(songs)).put("totalNumberOfItems", SONGS)
        val albums = answer.getJSONObject("albums")
        val first = named(albums.getJSONArray("items").getJSONObject(0), ALBUM, "Album $ALBUM")
        albums.put("items", JSONArray(listOf(first))).put("totalNumberOfItems", 1)
        return answer
    }

    private const val LOUDNESS = 7_000

    /** The list of the files of the video, in the form that TIDAL gives. */
    private val PLAYLIST = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:24
        #EXT-X-PLAYLIST-TYPE:VOD
        #EXTINF:24.0,
        video.ts
        #EXT-X-ENDLIST
    """.trimIndent()
}
