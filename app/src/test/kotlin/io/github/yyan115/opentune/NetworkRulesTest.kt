package io.github.yyan115.opentune

import io.github.yyan115.opentune.AllowedServers.Origin
import io.github.yyan115.opentune.AllowedServers.Service
import io.github.yyan115.opentune.AllowedServers.Use
import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The privacy promise of the app as rules on its code: it talks only to the servers of
 * [AllowedServers], and every place where it can open a connection is known. A new place, a new
 * host or a new library fails a test here until it is entered with its reason.
 */
class NetworkRulesTest {
    /** The ways to open a connection, or to hand an address to something that does. */
    private enum class Kind(pattern: String) {
        CLIENT("""OkHttpClient(?:\.Builder)?\(|\bhttp\.newBuilder\("""),
        REQUEST("""\.newCall\("""),
        DATA_SOURCE("""DataSource\.Factory\("""),
        PLAYER(
            """ExoPlayer\.Builder\(|(?<!set)MediaSourceFactory\(|MediaSource\.Factory\(|""" +
                """Downloader\.Factory\(|\bMediaPlayer\b|\bSoundPool\b|\bRingtone"""
        ),
        PLAYER_ADDRESS("""\.setUri\(|MediaItem\.fromUri\(|DataSpec\("""),
        IMAGE(
            """AsyncImage\(|ImageRequest\.Builder\(|ImageLoader(?:\.Builder)?\(|""" +
                """SingletonImageLoader\.\w+\(|rememberAsyncImagePainter\("""
        ),
        MEDIA_FILE("""\.setDataSource\("""),
        BROWSER(
            """CustomTabsIntent\.Builder\(|ACTION_VIEW|action\.VIEW|ACTION_WEB_SEARCH|""" +
                """\bopenUri\(|LinkAnnotation|Linkify|URLSpan"""
        ),
        OTHER_APP("""\bstartActivity(?:ForResult)?\(|startIntentSender|bindService\("""),

        /** Ways that no code of the app uses. */
        FORBIDDEN(
            """\bURL\(|toURL\(|URLConnection|openConnection|openStream\(|Socket\w*\(|""" +
                """SocketChannel|DatagramChannel|WebView|WebSocket|InetAddress|HttpEngine|""" +
                """Cronet|CustomTabsClient|DownloadManager|ProcessBuilder|\.exec\(|""" +
                """loadLibrary|proxySelector|\.proxy\(|\.dns\("""
        );

        val regex = Regex(pattern)
    }

    private class Place(val file: String, val kind: Kind, val count: Int, val reason: String)

    private val places = listOf(
        Place("AppHttp.kt", Kind.CLIENT, 1, "The client of the app, parent of the others"),
        Place("AppHttp.kt", Kind.REQUEST, 1, "A call with a limit for its whole answer, no host"),
        Place("AudioSources.kt", Kind.CLIENT, 1, "The same client with the waits of a stream"),
        Place("OfflineExporter.kt", Kind.CLIENT, 1, "The same client with a limit for a cover"),
        Place("UpdateChecker.kt", Kind.CLIENT, 1, "The same client with a limit for the check"),
        Place("TidalClient.kt", Kind.REQUEST, 1, "Requests to api.tidal.com and auth.tidal.com"),
        Place("TidalClient.kt", Kind.CLIENT, 1, "The same client, connections kept for hearts"),
        Place("ListenBrainz.kt", Kind.REQUEST, 2, "Listens and token check, scrobbling server"),
        Place("RangedDownload.kt", Kind.REQUEST, 1, "Song file download from an address of TIDAL"),
        Place("OfflineExporter.kt", Kind.REQUEST, 1, "Cover for the tags of an exported file"),
        Place("WidgetCover.kt", Kind.REQUEST, 1, "Cover for the home screen widget"),
        Place("UpdateChecker.kt", Kind.REQUEST, 1, "Check for a new release at api.github.com"),
        Place("AudioSources.kt", Kind.DATA_SOURCE, 6, "Sources of the player and the downloads"),
        Place("PlayerFactory.kt", Kind.PLAYER, 2, "The players of the songs and of a music video"),
        Place("ResolvingSource.kt", Kind.PLAYER, 2, "Media sources of a song, on those sources"),
        Place("DownloadWorker.kt", Kind.PLAYER, 1, "Segment download through those sources"),
        Place("AudioSources.kt", Kind.PLAYER, 1, "Removal of download segments, store only"),
        Place("AudioSources.kt", Kind.PLAYER_ADDRESS, 3, "Address of a stream, download or file"),
        Place("DownloadWorker.kt", Kind.PLAYER_ADDRESS, 1, "Manifest of a stream to download"),
        Place("OfflineExporter.kt", Kind.PLAYER_ADDRESS, 1, "Downloaded segments, store only"),
        Place("QueueItems.kt", Kind.PLAYER_ADDRESS, 1, "Placeholder address opentune://track/..."),
        Place("OpenVideo.kt", Kind.PLAYER_ADDRESS, 1, "Music video address from TIDAL"),
        Place("QualityChange.kt", Kind.PLAYER_ADDRESS, 1, "Takes the address from a queue item"),
        Place("Components.kt", Kind.IMAGE, 2, "Cover drawing by the image loader"),
        Place("MainViewModel.kt", Kind.IMAGE, 2, "Cover preload for the playing and next song"),
        Place("CoverLoader.kt", Kind.IMAGE, 1, "The image loader of those covers"),
        Place("OpenTuneApp.kt", Kind.IMAGE, 1, "The same loader, where the library asks for it"),
        Place("SessionCovers.kt", Kind.IMAGE, 2, "Cover of the notification and the lock screen"),
        Place("LocalImporter.kt", Kind.MEDIA_FILE, 1, "Tags of a picked file, by its address"),
        Place("SongFileReader.kt", Kind.DATA_SOURCE, 1, "Format of a picked file, no server"),
        Place("SongFileReader.kt", Kind.PLAYER_ADDRESS, 1, "Address of that file"),
        Place("MainActivity.kt", Kind.BROWSER, 2, "Incoming links of TIDAL and the sign-in"),
        Place("Root.kt", Kind.BROWSER, 1, "Release page in the browser"),
        Place("Screens.kt", Kind.BROWSER, 2, "TIDAL sign-in tab and source page"),
        Place("AppLog.kt", Kind.OTHER_APP, 1, "Pages in the browser and settings of Android"),
        Place("ClearTask.kt", Kind.OTHER_APP, 1, "An empty screen of the app itself"),
        Place("DebugLogPage.kt", Kind.OTHER_APP, 1, "The debug log that the listener shares"),
        Place("Root.kt", Kind.OTHER_APP, 1, "The link of a song that the listener shares")
    )

    private fun found(code: Map<String, String>): Map<Pair<String, Kind>, Int> =
        code.flatMap { (name, text) ->
            val body = text.lines().filterNot { it.trimStart().startsWith("import ") }
                .joinToString("\n")
            Kind.entries.mapNotNull { kind ->
                kind.regex.findAll(body).count().takeIf { it > 0 }?.let { (name to kind) to it }
            }
        }.toMap()

    /** The entry points of the real sources, which are read once for all rules of a test. */
    private val real by lazy { found(code) }

    /** What differs between the entry points in [actual] and the table. */
    private fun differences(actual: Map<Pair<String, Kind>, Int>): List<String> {
        val expected = places.associate { (it.file to it.kind) to it.count }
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
        val problems = differences(real)
        assertTrue(
            "A way to open a connection is new or gone. Enter it in places of NetworkRulesTest " +
                "with its reason, and in AllowedServers when it needs a host:\n" +
                problems.joinToString("\n"),
            problems.isEmpty()
        )
    }

    /**
     * The library for pictures and the one for the player session open connections of their own,
     * which the offline switch in the client of the app does not reach. So every request for a
     * picture says what the switch means for it, and the session gets the loader of the app.
     */
    // Fixes: Covers requested from TIDAL in offline mode
    // Fixes the kind (rule): Covers requested from TIDAL in offline mode
    @Test fun everyRequestForAPictureFollowsTheOfflineSwitch() {
        val requests = code.flatMap { (file, text) ->
            text.split("ImageRequest.Builder(").drop(1).map {
                file to it.substringBefore(".build()")
            }
        }
        assertTrue("Only ${requests.size} requests found", requests.size >= 2)
        val open = requests.filterNot { "asOfflineMode(" in it.second }.map { it.first }
        assertEquals("Requests that ask the network in offline mode", emptyList<String>(), open)
        val sessions = code.filterValues { "= MediaLibrarySession.Builder(" in it }
        assertEquals("The sessions", setOf("PlaybackService.kt"), sessions.keys)
        for ((file, text) in sessions) {
            assertTrue(
                "$file gives its session no loader for covers, so Media3 loads them by itself " +
                    "and asks the network in offline mode too",
                SourceText.holds(text, ".setBitmapLoader(covers)")
            )
            assertTrue(
                "$file gives its session a loader that is not SessionCovers, which follows the " +
                    "offline switch",
                SourceText.holds(text, "val covers by lazy { SessionCovers(")
            )
        }
    }

    /** What [planted] sources add to the differences of the real ones. */
    private fun differencesOf(vararg planted: Pair<String, String>): List<String> {
        val added = planted.toMap()
        val others = real.filterKeys { (file, _) -> file !in added }
        return differences(others + found(added)) - differences(real).toSet()
    }

    @Test fun aNewWayToOpenAConnectionFailsTheRule() {
        listOf(
            "val client = OkHttpClient.Builder().build()" to Kind.CLIENT,
            "val client = app.http.newBuilder().build()" to Kind.CLIENT,
            "app.http.newCall(request)" to Kind.REQUEST,
            "val source = DefaultHttpDataSource.Factory()" to Kind.DATA_SOURCE,
            "val player = ExoPlayer.Builder(context).build()" to Kind.PLAYER,
            "val player = MediaPlayer.create(context, uri)" to Kind.PLAYER,
            "player.setMediaItem(MediaItem.fromUri(address))" to Kind.PLAYER_ADDRESS,
            "AsyncImage(address, null)" to Kind.IMAGE,
            "retriever.setDataSource(address)" to Kind.MEDIA_FILE,
            "CustomTabsIntent.Builder().build()" to Kind.BROWSER,
            "LocalUriHandler.current.openUri(address)" to Kind.BROWSER,
            "context.startActivity(intent)" to Kind.OTHER_APP,
            "val view = WebView(context)" to Kind.FORBIDDEN,
            "val socket = Socket(host, 80)" to Kind.FORBIDDEN,
            "URI(address).toURL().readText()" to Kind.FORBIDDEN,
            "builder.dns(resolver)" to Kind.FORBIDDEN
        ).forEach { (line, kind) ->
            assertEquals(
                line,
                listOf("Planted.kt: $kind 1 times, table 0"),
                differencesOf("Planted.kt" to line)
            )
        }
    }

    @Test fun aSecondWayInAKnownPlaceAndAPlaceThatIsGoneFailTheRule() {
        assertEquals(
            listOf("AudioSources.kt: DATA_SOURCE 7 times, table 6"),
            differencesOf(
                "AudioSources.kt" to
                    code.getValue("AudioSources.kt") + "\nOkHttpDataSource.Factory(c)"
            )
        )
        assertEquals(
            listOf(
                "UpdateChecker.kt: CLIENT 0 times, table 1",
                "UpdateChecker.kt: REQUEST 0 times, table 1"
            ),
            differencesOf("UpdateChecker.kt" to "class UpdateChecker")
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

    /** The hosts of the code, the manifest and the resources, with the files that name them. */
    private fun namedHosts(): Map<String, Set<String>> {
        val named = hostsOfCode(code).toMutableMap()
        listOf("src/main/AndroidManifest.xml", "src/main/res").map { File(it) }.flatMap {
            it.walkTopDown().filter { file -> file.extension == "xml" }.toList()
        }.forEach { file ->
            // The namespaces of XML are names and not addresses.
            hosts(file.readText().replace(Regex("""xmlns:\w+="[^"]*""""), "")).forEach {
                named.merge(it.lowercase(), setOf(file.name)) { known, new -> known + new }
            }
        }
        return named
    }

    @Test fun everyHostInTheSourcesIsOnTheList() {
        val named = namedHosts()
        assertTrue("The rule finds no host: its patterns are out of date", named.size >= 8)
        val unknown = named.filterKeys { !AllowedServers.named(it) }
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
        val named = namedHosts().keys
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

    @Test fun thePrivacyTextOfTheReadmeNamesEveryServiceThatTheAppUses() {
        val privacy = File("../README.md").readText().substringAfter("\n## Privacy\n", "")
            .substringBefore("\n## ")
        assertTrue("The README has no section with the name Privacy", privacy.isNotBlank())
        val unnamed = AllowedServers.entries.filter { it.use != Use.NAME_ONLY }
            .map { it.service }.distinct().filter { it == Service.NONE || it.title !in privacy }
        assertEquals("The privacy text does not name these", emptyList<Service>(), unnamed)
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
        val line = Regex("""(?:implementation|api)\(libs\.([A-Za-z0-9.]+)\)""")
        val used = listOf("build.gradle.kts", "../core/build.gradle.kts").flatMap { file ->
            File(file).readLines().mapNotNull { line.matchEntire(it.trim())?.groupValues?.get(1) }
        }.toSet()
        assertEquals(
            "A library that is new or gone. Enter it in libraries of NetworkRulesTest, and say " +
                "whether it can open a connection. A library that connects by itself, such as " +
                "one for analytics, does not belong in the app.",
            libraries.map { it.name }.toSet(),
            used
        )
    }

    /** The projects of the libraries that the libraries of the app bring along. */
    private val projects = listOf(
        "androidx.",
        "org.jetbrains",
        "org.jspecify",
        "com.squareup.okhttp3",
        "com.squareup.okio",
        "io.coil-kt.coil3",
        "com.google.guava",
        "com.google.accompanist"
    )

    /** Libraries of those projects that hold an HTTP client or a protocol of their own. */
    private val clients = Regex("""cronet|rtmp|rtsp|webkit|media3-cast|\bads\b""")

    private fun unknown(libraries: List<String>) = libraries.filter { library ->
        val (group, name) = library.split(':')
        projects.none { group.startsWith(it) } || clients.containsMatchIn(name)
    }

    @Test fun everyLibraryThatAnotherOneBringsIsOfAKnownProject() {
        val shipped = File("gradle.lockfile").readLines()
            .filter { "releaseRuntimeClasspath" in it.substringAfter('=') }
        assertTrue("Only ${shipped.size} libraries found", shipped.size > 80)
        assertEquals(
            "Libraries of projects that nobody has looked at, or with a client of their own",
            emptyList<String>(),
            unknown(shipped)
        )
        val planted = listOf(
            "com.google.firebase:firebase-analytics:23.0.0",
            "io.sentry:sentry-android-core:8.0.0",
            "androidx.media3:media3-datasource-cronet:1.11.1"
        )
        assertEquals(planted, unknown(planted + "androidx.media3:media3-exoplayer:1.11.1"))
    }

    /** The sources of the app, which are read once for all tests. */
    private companion object {
        val sources = listOf("src/main/kotlin", "../core/src/main/kotlin").flatMap { root ->
            File(root).walkTopDown().filter { it.extension == "kt" }.toList()
        }
        val code = sources.associate { it.name to SourceText.code(it.readText()) }
    }
}
