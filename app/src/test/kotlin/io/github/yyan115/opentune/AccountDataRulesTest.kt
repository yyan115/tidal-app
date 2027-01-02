package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.ui.AppState
import io.github.yyan115.opentune.ui.AskedDownload
import io.github.yyan115.opentune.ui.OpenQuestions
import io.github.yyan115.opentune.ui.signedOut
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every place where the app keeps something, each with what a sign-out does to it. The next
 * listener who signs in sees, hears and sends nothing of the one before, so a new place has to be
 * thought about: it is forgotten by AccountData, or it is named here with the reason why it stays.
 */
class AccountDataRulesTest {
    private val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
        .associate { it.name to SourceText.code(it.readText()) }

    private fun code(name: String) = sources.getValue(name)

    private val forgetting = code("AccountData.kt").substringAfter("fun signOut(")

    private fun find(pattern: String, code: String = sources.values.joinToString("\n")) =
        Regex(pattern).findAll(code).map { it.groupValues[1] }.toSortedSet().toList()

    private fun assertListed(what: String, listed: Set<String>, found: List<String>) = assertEquals(
        "$what: AccountData forgets a new one, or it is named here with why it stays",
        listed.sorted(),
        found
    )

    /** The tables of the library. A step of AccountData stands for a table that it empties. */
    private val tables = mapOf(
        "cloud_cache" to "library.forgetAccount(",
        "download_queue" to "list.removeFailed(",
        "download_files" to "device: the files of finished downloads",
        "folder_tracks" to "device: the files of its folders",
        "local_folders" to "device: its folders",
        "local_sources" to "device: where its files are",
        "pending_favorites" to "each row names its account and is sent for no other one",
        "pending_scrobbles" to "library.changeListener(",
        "playlists" to "device: the playlists that were made on it",
        "playlist_tracks" to "device: the playlists that were made on it",
        "plays" to "device: its plays",
        "repeat_releases" to "device: its plays",
        "tracks" to "device: what its playlists, plays and files name, see forgetAccount"
    )

    @Test fun everyTableOfTheLibraryIsForgottenOrStaysForAReason() {
        val found = find("""CREATE TABLE (\w+)""", code("LibraryStore.kt"))
        assertListed("A table of the library", tables.keys, found)
        assertForgotten(tables)
    }

    /** The files of the preferences. */
    private val preferences = mapOf(
        "SEARCHES" to "getSharedPreferences(SEARCHES,",
        "FILE" to "WidgetState.clear(",
        "debug" to "device: which exits of the app are in the log",
        "name" to "each file of this list, whose writes a sign-out waits for",
        "download_progress" to "downloads.dropKept(",
        "folder_pictures" to "device: what the covers of its folders showed",
        "output" to "device: what its audio output can do",
        "playback" to "SavedQueueFiles(app).forgetSource(",
        "playback_place" to "SavedQueueFiles(app).forgetSource(",
        "private_session" to "tidal.signOut(",
        "settings" to "device: its settings"
    )

    @Test fun everyFileOfThePreferencesIsForgottenOrStaysForAReason() {
        val found = find("""getSharedPreferences\(\s*(?:AccountData\.)?"?(\w+)""")
        assertListed("A file of the preferences", preferences.keys, found)
        assertForgotten(preferences)
    }

    /** The files and folders of the app. */
    private val files = mapOf(
        "artwork" to "device: the covers of its files",
        "cut-download-files.txt" to "device: files of downloads to remove",
        "debug" to "device: the log, which holds no name of an account",
        "debug/events.log" to "device: the log, which holds no name of an account",
        "downloads" to "downloads.dropKept(",
        "offline_audio" to "downloads.dropKept(",
        "stream_records" to "sources.clearStreamingCache(",
        "streaming_audio" to "sources.clearStreamingCache(",
        "unsaved-download-files.txt" to "device: files of downloads to remove",
        "widget-artwork.png" to "WidgetState.clear("
    )

    @Test fun everyFileOfTheAppIsForgottenOrStaysForAReason() {
        val found = find("""File\(\s*(?:[\w.]+\.)?(?:filesDir|cacheDir),\s*"([^"]+)"""")
        assertListed("A file of the app", files.keys, found)
        assertForgotten(files)
    }

    /** The parts that ask TIDAL for something, each with what it does with the answer. */
    private val askers = mapOf(
        "MainViewModel.kt" to HOLDER,
        "PagesViewModel.kt" to HOLDER,
        "ReleaseSongs.kt" to "gives the songs to the page, and leaves the copy that is forgotten",
        "AudioSources.kt" to "gives the stream to the player, and keeps formats by song",
        "AutoplayListener.kt" to "puts the songs into the queue of the player",
        "BrowseTree.kt" to "gives the list to the car and keeps none",
        "CreditsLoader.kt" to "gives the credits to their sheet, which the model forgets",
        "DownloadWorker.kt" to "writes the file of a song, and AccountData stops it",
        "OpenVideo.kt" to "plays the video while it is open"
    )

    // Fixes the kind (rule): Home of the previous TIDAL account shown to the next one
    @Test fun everyPartThatAsksTidalForgetsTheAnswerOrKeepsNone() {
        val found = sources.filterKeys { it != "AccountData.kt" }
            .filterValues { Regex("""\btidal\.\w+\(""").containsMatchIn(it) }
        assertListed("A part that asks TIDAL", askers.keys, found.keys.sorted())
        for ((name, kind) in askers) {
            assertEquals("$name is an AccountHolder", kind == HOLDER, holds(code(name)))
        }
    }

    private fun holds(code: String) = "AccountHolder {" in code &&
        Regex("""\baccount\.add(?:Player)?\(""").containsMatchIn(code)

    /** The work of the player that asks TIDAL and puts the answer into the queue. */
    // Fixes the kind (rule): Song of a TIDAL account put into the queue by a car during the sign-out
    @Test fun thePlayerEndsItsWorkForTheAccount() {
        val block = code("PlaybackService.kt").substringAfter("AccountHolder {")
            .substringBefore("\n    }")
        val made = Regex("""val (\w+) by lazy \{\s*(\w+)\(""")
            .findAll(code("PlaybackService.kt"))
            .associate { it.groupValues[2] to it.groupValues[1] }
        val running = listOf("SessionRequests", "AutoplayListener")
            .filterNot { "${made.getValue(it)}.end()" in block }
        assertEquals("Work that goes on after a sign-out", emptyList<String>(), running)
    }

    @Test fun theHoldersAreTheModelsAndThePlayer() {
        val holders = sources.filterValues(::holds).keys
        assertEquals(
            listOf("MainViewModel.kt", "PagesViewModel.kt", "PlaybackService.kt"),
            holders.sorted()
        )
        val inThePlayer = code("PlaybackService.kt").substringAfter("AccountHolder {")
        assertTrue("removeSongsOfAccount(" in inThePlayer.substringBefore("\n    }"))
        assertTrue("account.addPlayer(" in code("PlaybackService.kt"))
    }

    /** What the models keep and do not forget themselves. */
    private val stays = mapOf(
        "MainViewModel.kt" to mapOf(
            "clock" to "device: the place in the song",
            "collectionReady" to "whether the app has started",
            "controller" to "device: its player",
            "coversLoadedFor" to "device: the songs of its player",
            "foregroundJob" to "looks for changes only with an account",
            "linkJob" to "work of the account, which ends with it",
            "loginJob" to "the sign-in itself",
            "lyricsJob" to "work of the account, which ends with it",
            "missingLyrics" to "songs without lyrics, whoever asks",
            "networkCallbackRegistered" to "whether the app has started",
            "queueTracks" to "device: the songs of its player",
            "searchRetry" to "a number of presses",
            "shown" to "whether the app is on the screen",
            "themePreview" to "device: its settings",
            "updateChecked" to "whether the app has started"
        ),
        "PagesViewModel.kt" to emptyMap()
    )

    @Test fun everythingThatAHolderKeepsIsForgottenOrStaysForAReason() {
        val holding = """(?m)^    (?:@\w+ )?(?:private |internal )?(?:var (\w+)|""" +
            """val (\w+)\b[^\n]*""" +
            """(?:MutableStateFlow|mutable\w+Of|Hash(?:Map|Set)|ArrayDeque|QueueTracks\())"""
        for ((name, reasons) in stays) {
            val held = Regex(holding).findAll(code(name).substringAfter("ViewModel("))
                .map { it.groupValues[1] + it.groupValues[2] }.toSet()
            val block = code(name).substringAfter("AccountHolder {").substringBefore("\n    }")
            val forgotten = held.filter { kept ->
                Regex("\\b$kept(?: = |\\.(?:value|update|clear)\\b)").containsMatchIn(block)
            }
            assertTrue("Nothing of $name is found", forgotten.isNotEmpty())
            assertListed("What $name keeps", reasons.keys, (held - forgotten.toSet()).sorted())
            assertTrue("$name ends its work for the account", "work.end()" in block)
        }
    }

    /** The parts of the state of the screens that belong to the device. */
    private val stateOfTheDevice = setOf(
        "settings", "local", "recent", "localPlaylists", "deviceFolders", "folderFiles", "scans",
        "library", "downloads", "playback", "playingTrackQueued", "sleepEndsAt",
        "sleepAtTrackEnd", "questions"
    )

    @Test fun theStateOfTheScreensTakesOverOnlyWhatBelongsToTheDevice() {
        val made = code("SignedOut.kt").substringAfter("= AppState(")
        assertEquals(stateOfTheDevice.sorted(), find("""(?m)^    (\w+) = """, made))
    }

    @Test fun aSignOutForgetsAQuestionAboutALongList() {
        val song = Track("1", "Song", "Artist")
        val asked = OpenQuestions(downloads = listOf(AskedDownload(listOf(song))))
        assertEquals(OpenQuestions(), AppState(questions = asked).signedOut().questions)
    }

    /** The functions of the models whose work goes on after a sign-out. */
    private val withoutAccount = setOf(
        "addDeviceFolder", "addToPlaylist", "allowAgain", "cancelAllDownloads", "cancelDownload",
        "clearDownloadHistory", "clearListeningHistory", "completeBrowserLogin", "connect",
        "createPlaylist", "deletePlaylist", "exportBackup", "foreground", "import", "importBackup",
        "messageShown", "networkCallback", "removeDeviceFolder", "removeLocal",
        "rescanDeviceFolder", "saveScrobbling", "setDownloadFolder", "signOut"
    )

    @Test fun theWorkForTheAccountEndsWithIt() {
        val declared = Regex("""(?m)^    (?:@?\w+ )*(?:fun|val) (?:<[^>]+> )?(\w+)""")
        val found = askers.filterValues { it == HOLDER }.keys.flatMap { name ->
            // The scope of a model is its own name for the scope of Android, with the guard of the
            // library.
            Regex(
                """(?<![\w.])(?:viewModelScope|scope)\.launch"""
            ).findAll(code(name)).map { launch ->
                declared.findAll(code(name).substring(0, launch.range.first)).last().groupValues[1]
            }
        }
        assertEquals(
            "Work for the account runs in AccountWork, which a sign-out ends. Other work of a " +
                "model is named here",
            withoutAccount.sorted(),
            found.distinct().sorted()
        )
    }

    /** A place that does not stay is named with the step of AccountData that forgets it. */
    private fun assertForgotten(places: Map<String, String>) {
        val steps = places.values.filter { it.endsWith("(") || it.endsWith(",") }.toSet()
        assertTrue("No step is found", steps.isNotEmpty())
        val missing = steps.filterNot { SourceText.holds(forgetting, it) }
        assertEquals("AccountData has no such step", emptyList<String>(), missing)
    }

    private companion object {
        const val HOLDER = "forgets it as an AccountHolder"
    }
}
