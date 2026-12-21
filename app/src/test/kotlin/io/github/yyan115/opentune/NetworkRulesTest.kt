package io.github.yyan115.opentune

import io.github.yyan115.opentune.AllowedServers.Origin
import io.github.yyan115.opentune.AllowedServers.Use
import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The privacy promise of the app as rules on its code: it talks only to the servers of
 * [AllowedServers], and every place where it can open a connection is known. A new place or a new
 * host fails a test here until it is entered with its reason. The device tests check the
 * connections that the running app opens, see [ConnectionRecorder].
 */
class NetworkRulesTest {
    private val sources = listOf("src/main/kotlin", "../core/src/main/kotlin").flatMap { root ->
        File(root).walkTopDown().filter { it.extension == "kt" }.toList()
    }
    private val code = sources.associate { it.name to SourceText.code(it.readText()) }

    /** The ways to open a connection, or to hand an address to something that does. */
    private enum class Kind(val pattern: Regex) {
        CLIENT(Regex("""OkHttpClient(?:\.Builder)?\(""")),
        REQUEST(Regex("""\.newCall\(""")),
        DATA_SOURCE(Regex("""DataSource\.Factory\(""")),
        PLAYER(
            Regex("""ExoPlayer\.Builder\(|DefaultMediaSourceFactory\(|DashDownloader\.Factory\(""")
        ),
        PLAYER_ADDRESS(Regex("""\.setUri\(|MediaItem\.fromUri\(""")),
        IMAGE(
            Regex(
                """AsyncImage\(|ImageRequest\.Builder\(|ImageLoader\.Builder\(|""" +
                    """SingletonImageLoader\.get\(|rememberAsyncImagePainter\("""
            )
        ),
        MEDIA_FILE(Regex("""\.setDataSource\(""")),
        BROWSER(Regex("""CustomTabsIntent\.Builder\(|Intent\.ACTION_VIEW""")),

        /** Ways that no code of the app uses. */
        FORBIDDEN(
            Regex(
                """\bURL\(|HttpURLConnection|openConnection|openStream\(|""" +
                    """\b(?:Datagram|Server|SSL)?Socket\(|WebView|WebSocket|InetAddress\.|""" +
                    """DownloadManager|ProcessBuilder"""
            )
        )
    }

    private class Place(val file: String, val kind: Kind, val count: Int, val reason: String)

    private val places = listOf(
        Place("TidalClient.kt", Kind.CLIENT, 1, "Default of the TIDAL client, unused by the app"),
        Place("OpenTuneApp.kt", Kind.CLIENT, 1, "The client of the app, parent of the others"),
        Place("TidalClient.kt", Kind.REQUEST, 3, "Requests to api.tidal.com and auth.tidal.com"),
        Place("ListenBrainz.kt", Kind.REQUEST, 2, "Listens and token check, scrobbling server"),
        Place("RangedDownload.kt", Kind.REQUEST, 1, "Song file download from an address of TIDAL"),
        Place("OfflineExporter.kt", Kind.REQUEST, 1, "Cover for the tags of an exported file"),
        Place("PlaybackService.kt", Kind.REQUEST, 1, "Cover for the home screen widget"),
        Place("UpdateChecker.kt", Kind.REQUEST, 1, "Check for a new release at api.github.com"),
        Place("AudioSources.kt", Kind.DATA_SOURCE, 6, "Sources of the player and the downloads"),
        Place("PlayerFactory.kt", Kind.PLAYER, 1, "The music player, on those sources"),
        Place("ResolvingSource.kt", Kind.PLAYER, 1, "Media source of a song, on those sources"),
        Place("DownloadWorker.kt", Kind.PLAYER, 1, "Segment download through those sources"),
        Place("AudioSources.kt", Kind.PLAYER, 1, "Removal of download segments, store only"),
        Place("VideoPlayer.kt", Kind.PLAYER, 1, "Video player with the default Media3 HTTP source"),
        Place("AudioSources.kt", Kind.PLAYER_ADDRESS, 3, "Address of a stream, download or file"),
        Place("DownloadWorker.kt", Kind.PLAYER_ADDRESS, 1, "Manifest of a stream to download"),
        Place("QueueItems.kt", Kind.PLAYER_ADDRESS, 1, "Placeholder address opentune://track/..."),
        Place("VideoPlayer.kt", Kind.PLAYER_ADDRESS, 1, "Music video address from TIDAL"),
        Place("Components.kt", Kind.IMAGE, 2, "Cover drawing by the image loader"),
        Place("MainViewModel.kt", Kind.IMAGE, 2, "Cover preload for the playing and next song"),
        Place("LocalImporter.kt", Kind.MEDIA_FILE, 2, "Tags of a picked file, by its address"),
        Place("MainActivity.kt", Kind.BROWSER, 2, "Incoming links of TIDAL and the sign-in"),
        Place("Root.kt", Kind.BROWSER, 1, "Release page in the browser"),
        Place("Screens.kt", Kind.BROWSER, 2, "TIDAL sign-in tab and source page")
    )

    private fun found(code: Map<String, String>): Map<Pair<String, Kind>, Int> =
        code.flatMap { (name, text) ->
            val body = text.lines().filterNot { it.trimStart().startsWith("import ") }
                .joinToString("\n")
            Kind.entries.mapNotNull { kind ->
                kind.pattern.findAll(body).count().takeIf { it > 0 }?.let { (name to kind) to it }
            }
        }.toMap()

    /** What differs between the entry points that [code] holds and the table. */
    private fun differences(code: Map<String, String>): List<String> {
        val expected = places.associate { (it.file to it.kind) to it.count }
        val actual = found(code)
        return (expected.keys + actual.keys).sortedBy { "${it.first} ${it.second}" }
            .filter { expected[it] != actual[it] }
            .map {
                "${it.first}: ${it.second} ${actual[it] ?: 0} times, table ${expected[it] ?: 0}"
            }
    }

    @Test fun theSourcesAreFoundAndTheirNamesAreUnique() {
        assertTrue("Only ${sources.size} sources found", sources.size > 150)
        assertEquals(sources.size, sources.map { it.name }.toSet().size)
        assertEquals(places.size, places.map { it.file to it.kind }.toSet().size)
        assertTrue(Kind.FORBIDDEN !in places.map { it.kind })
    }

    @Test fun everyNetworkEntryPointIsOneOfTheKnownPlaces() {
        val problems = differences(code)
        assertTrue(
            "A way to open a connection is new or gone. Enter it in places of NetworkRulesTest " +
                "with its reason, and in AllowedServers when it needs a host:\n" +
                problems.joinToString("\n"),
            problems.isEmpty()
        )
    }

    @Test fun aNewClientADataSourceOrAWebViewFailsTheRule() {
        val planted = mapOf(
            "Tracker.kt" to "val client = OkHttpClient.Builder().build()",
            "Pixel.kt" to "val view = WebView(context)",
            "Plain.kt" to "val socket = Socket(host, 80)",
            "AudioSources.kt" to code.getValue("AudioSources.kt") + "\nOkHttpDataSource.Factory(c)"
        )
        val problems = differences(code + planted) - differences(code).toSet()
        assertEquals(
            listOf(
                "AudioSources.kt: DATA_SOURCE 7 times, table 6",
                "Pixel.kt: FORBIDDEN 1 times, table 0",
                "Plain.kt: FORBIDDEN 1 times, table 0",
                "Tracker.kt: CLIENT 1 times, table 0"
            ),
            problems
        )
    }

    @Test fun aSourceThatNoLongerHoldsAKnownPlaceFailsTheRule() {
        val gone = code + ("UpdateChecker.kt" to "class UpdateChecker")
        assertEquals(
            listOf("UpdateChecker.kt: REQUEST 0 times, table 1"),
            differences(gone) - differences(code).toSet()
        )
    }

    /** The hosts that a text names, by an address of a web service or as a name of a host. */
    private fun hosts(text: String): List<String> {
        val address = Regex("""\b(?:https?|wss?|ftps?|rtsp|rtmp)://([^/\s"'?#:\\]+)""")
        val name = Regex(
            "(?<![A-Za-z0-9_.-])((?:[a-z0-9-]+\\.)+" +
                "(?:com|org|net|io|dev|app|tv|fm|me|co|info|xyz|invalid|example|local|test|cloud|" +
                "ai|eu|uk|de|us|so|to|ly|gg|cc|edu|gov))(?![A-Za-z0-9_-])",
            RegexOption.IGNORE_CASE
        )
        return (address.findAll(text) + name.findAll(text)).map { it.groupValues[1] }.toList()
    }

    /** The hosts that the strings of [code] name, with the sources that name them. */
    private fun hostsOfCode(code: Map<String, String>): Map<String, Set<String>> {
        val literal = Regex(""""(?:[^"\\\n]|\\.)*"""")
        val named = mutableMapOf<String, MutableSet<String>>()
        code.forEach { (file, text) ->
            literal.findAll(text).forEach { string ->
                hosts(string.value).forEach {
                    named.getOrPut(it.lowercase()) { mutableSetOf() }.add(file)
                }
            }
        }
        return named
    }

    /** The hosts of the code, the manifest and the resources. */
    private fun namedHosts(): Set<String> {
        val named = hostsOfCode(code).keys.toMutableSet()
        listOf("src/main/AndroidManifest.xml", "src/main/res").map { File(it) }.flatMap {
            it.walkTopDown().filter { file -> file.extension == "xml" }.toList()
        }.forEach { file ->
            // The namespaces of XML are names and not addresses.
            hosts(file.readText().replace(Regex("""xmlns:\w+="[^"]*""""), "")).forEach {
                named.add(it.lowercase())
            }
        }
        return named
    }

    @Test fun everyHostInTheSourcesIsOnTheList() {
        val named = namedHosts()
        assertTrue("The rule finds no host: its patterns are out of date", named.size >= 8)
        val unknown = named.filterNot(AllowedServers::named)
        assertTrue("These hosts are not on the list of AllowedServers: $unknown", unknown.isEmpty())
    }

    @Test fun aNewHostInAStringFailsTheRule() {
        val listed = """val e = "https://api.tidal.com/v1/" // "https://ignored.example.com""""
        val planted = hostsOfCode(
            mapOf(
                "A.kt" to """val a = "https://metrics.example.com/v1/events"""",
                "B.kt" to """val b = "stats.example.org"""",
                "C.kt" to """val c = "wss://push.example.net:443/socket"""",
                "D.kt" to """val d = "http://api.tidal.com.evil.net/x"""",
                "E.kt" to listed
            ).mapValues { SourceText.code(it.value) }
        )
        assertEquals(
            listOf(
                "api.tidal.com.evil.net",
                "metrics.example.com",
                "push.example.net",
                "stats.example.org"
            ),
            planted.keys.filterNot(AllowedServers::named).sorted()
        )
    }

    @Test fun everyFixedHostOfTheListIsStillNamedInTheSources() {
        val named = namedHosts()
        val stale = AllowedServers.entries.filter { it.origin == Origin.FIXED }
            .mapNotNull { it.host }.filter { it !in named }
        assertEquals("Entries that the sources no longer name", emptyList<String>(), stale)
    }

    @Test fun theAppConnectsToTidalTheScrobblingServerAndGitHubOnly() {
        val entries = AllowedServers.entries
        assertEquals(1, entries.count { it.origin == Origin.LISTENER })
        assertEquals(1, entries.count { it.origin == Origin.TIDAL_ANSWER })
        assertEquals(
            listOf(
                "api.tidal.com",
                "auth.tidal.com",
                "resources.tidal.com",
                "*.tidal.com",
                "api.listenbrainz.org",
                "api.github.com"
            ),
            entries.filter { it.use == Use.CONNECTS }.mapNotNull { it.host }
        )
    }

    private class Library(val name: String, val connects: Boolean, val reason: String)

    private val libraries = listOf(
        Library("okhttp", true, "The HTTP client of the app"),
        Library("coil.network", true, "The network source of the image loader"),
        Library("media3.datasource", true, "The OkHttp source of the player"),
        Library("media3.exoplayer", true, "The player, with an HTTP source of its own"),
        Library("media3.dash", true, "Fetches manifests and segments of streams"),
        Library("media3.hls", true, "Fetches playlists of music videos"),
        Library("browser", false, "Builds the intent for the browser tab"),
        Library("work.runtime", false, "Runs the downloads, opens no connection"),
        Library("coil.compose", false, "Shows pictures of the image loader"),
        Library("media3.session", false, "The media session"),
        Library("media3.ui.compose", false, "The video surface"),
        Library("coroutines.core", false, "Threads"),
        Library("coroutines.android", false, "The main thread"),
        Library("lifecycle.compose", false, "Screens"),
        Library("lifecycle.viewmodel", false, "Screens"),
        Library("activity.compose", false, "Screens"),
        Library("compose.ui", false, "Screens"),
        Library("compose.foundation", false, "Screens"),
        Library("compose.material3", false, "Screens")
    )

    @Test fun everyLibraryOfTheAppIsKnown() {
        val used = listOf("build.gradle.kts", "../core/build.gradle.kts").flatMap { file ->
            Regex("""^\s*implementation\(libs\.([A-Za-z0-9.]+)\)""", RegexOption.MULTILINE)
                .findAll(File(file).readText()).map { it.groupValues[1] }.toList()
        }.toSet()
        assertEquals(
            "A library that is new or gone. Enter it in libraries of NetworkRulesTest, and say " +
                "whether it can open a connection. A library that connects by itself, such as " +
                "one for analytics, does not belong in the app.",
            libraries.map { it.name }.toSet(),
            used
        )
    }
}
