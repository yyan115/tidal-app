package io.github.yyan115.opentune

import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.yyan115.opentune.data.Download
import io.github.yyan115.opentune.data.REPAIR_PATIENCE_MS
import io.github.yyan115.opentune.data.REPAIR_PAUSE_MS
import java.io.File
import java.util.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Random orders of what can happen to a library that is damaged, made by a seeded [Random]: the end
 * of the app at any step, an error that passes and one that stays, a full storage, a sign-out,
 * another account, a change by the listener, damage after damage and a clock that is wrong.
 *
 * [Model] holds what the listener has. After each event the library holds the same: nothing that
 * can be read is lost, nothing that the listener took away is back, and nothing of an account that
 * went is there. A library that waits shows nothing at all.
 *
 * A fault names the seed and the events. The full sweep of the night, which sets FAULT_SWEEP to
 * full, makes more orders. LIBRARY_SEED runs the seeds that it lists, LIBRARY_SEEDS their number.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
abstract class DamagedLibraryFaults(val share: Int) {
    // SharesTest makes the classes without a phone to run on.
    private val phone by lazy { DamagedPhone() }

    @Before fun open() {
        WorkManagerTestInitHelper
            .initializeTestWorkManager(phone.app, Configuration.Builder().build())
        phone.startOver()
    }

    @After fun close() = phone.close()

    // Fixes: Library deleted without a message when its file is damaged
    // Fixes the kind (generated): Library deleted without a message when its file is damaged
    @Test fun everyOrderKeepsWhatCanBeRead() {
        val seeds = System.getenv("LIBRARY_SEED")?.split(',')?.map(String::toLong)
            ?: (0L until (System.getenv("LIBRARY_SEEDS")?.toLongOrNull() ?: SEEDS)).toList()
        val faults = seeds.ofShare(share).asSequence().mapNotNull { Run(it).fault() }.take(FAULTS)
        assertEquals("The first faults", "", faults.joinToString("\n\n"))
    }

    /** What the listener has, as a table of the library names it. */
    private data class Model(
        val hearts: Set<String> = emptySet(),
        val names: Map<String, String> = emptyMap(),
        val places: Map<String, List<String>> = emptyMap(),
        val plays: List<Pair<String, Long>> = emptyList(),
        val downloads: List<String> = emptyList(),
        val answers: Set<String> = emptySet(),
        val changes: Set<String> = emptySet(),
        val listener: String? = null,
        /** The songs that the library has a row for, which is not compared. */
        val rows: Set<String> = emptySet()
    ) {
        /** Without the rows of [table]. */
        fun without(table: String, playlist: String): Model = when (table) {
            "tracks" -> copy(hearts = emptySet(), rows = emptySet())

            // A list keeps its songs and gets a stand-in for its name.
            "playlists" -> copy(
                names = places.filterValues {
                    it.isNotEmpty()
                }.mapValues { playlist }
            )

            "playlist_tracks" -> copy(places = emptyMap())

            "plays" -> copy(plays = emptyList())

            "download_queue" -> copy(downloads = emptyList())

            "cloud_cache" -> copy(answers = emptySet(), listener = null)

            "pending_favorites" -> copy(changes = emptySet())

            // An index holds nothing of its own.
            "plays_time" -> this

            else -> Model()
        }

        fun signedOut(account: String) = copy(
            hearts = hearts.filter { it == DamagedPhone.own.id }.toSet(),
            downloads = emptyList(),
            answers = answers - account
        )

        fun signedIn(account: String): Model {
            // Without a note of the last listener, the kept answers can name one.
            val last = listener ?: answers.singleOrNull()
            val before = if (last == account) this else signedOut(last.orEmpty())
            // A save of this account that still waits for TIDAL marks its song again.
            val waiting = before.changes.map { it.split(' ') }
                .filter { (by, song) -> by == account && song in before.rows }
                .map { it[1] }
            return before.copy(
                hearts = before.hearts + waiting,
                listener = account,
                answers = before.answers.filter { it == account }.toSet()
            )
        }
    }

    private inner class Run(private val seed: Long) {
        private val random = Random(seed)
        private val events = mutableListOf<String>()
        private var model = Model()

        /** The tables that are damaged, or that an error closes, since the last repair. */
        private val damaged = mutableSetOf<String>()

        /** The table that an error closes, and until when it does. */
        private var closed: Pair<String, Long>? = null

        /** The starts of the app before this one that met the error. */
        private var refusedStarts = 0
        private var repairs = phone.repairs

        /** Whose sign-out has not reached the library yet. */
        private var leaves: String? = null
        private var lists = 0

        private val library get() = phone.library
        private val storage get() = phone.storage
        private fun <T> List<T>.any() = this[random.nextInt(size)]

        fun fault(): String? = try {
            phone.startOver()
            repeat(EVENTS) {
                event()
                // Damage and an error can also meet what comes next.
                if (random.nextInt(4) > 0) compare()
            }
            events += "the storage works"
            storage.room = null
            closed = null
            storage.time += REPAIR_PAUSE_MS
            compare()
            assertFalse("The library waits on a good storage", library.waits)
            null
        } catch (fault: AssertionError) {
            "Seed $seed: ${events.joinToString(" | ")}\n${fault.message}"
        } catch (fault: Exception) {
            "Seed $seed: ${events.joinToString(" | ")}\n${fault.stackTraceToString()}"
        }

        private fun event() {
            storage.time += random.nextInt(2 * REPAIR_PAUSE_MS.toInt())
            when (random.nextInt(100)) {
                in 0..49 -> change()

                in 50..64 -> damage()

                in 65..69 -> {
                    storage.room = if (storage.room == null) 0L else null
                    events += if (storage.room == null) "room" else "full"
                }

                in 70..76 -> error()

                in 77..81 -> restart()

                in 82..88 -> endInARepair()

                else -> when {
                    phone.account.isBlank() -> signIn()

                    random.nextInt(4) > 0 -> signOut()

                    // This is no sign-out, so the library keeps what is of the account.
                    else -> {
                        events += "lost session"
                        phone.loseSession()
                    }
                }
            }
        }

        /** A change by the listener. One that fails changes nothing. */
        private fun change() {
            // A sign-out that waits is done before the listener sees the library again.
            if (leaves != null) compare()
            val song = DamagedPhone.song(1 + random.nextInt(SONGS))
            val list = model.names.keys.toList().ifEmpty { listOf("") }.any()
            // The clock of the phone can be wrong by years.
            val at = listOf(0L, 1_800_000_000_000L, 4_000_000_000_000L).any() + events.size
            val account = phone.account
            when (random.nextInt(12)) {
                0, 1 -> on("heart ${song.id}", { library.setFavorite(song, true) }) {
                    it.copy(hearts = it.hearts + song.id, rows = it.rows + song.id)
                }

                2, 3 -> on("no heart ${song.id}", { library.setFavorite(song, false) }) {
                    it.copy(hearts = it.hearts - song.id, rows = it.rows + song.id)
                }

                4 -> on("own song", {
                    library.save(DamagedPhone.own)
                    library.setFavorite(DamagedPhone.own, true)
                }) { it.copy(hearts = it.hearts + DamagedPhone.own.id) }

                5 -> newList()

                6 -> if (list.isNotEmpty()) {
                    on("song ${song.id} to ${list.takeLast(4)}", {
                        library.addToPlaylist(list, song)
                    }) {
                        val songs = it.places[list].orEmpty()
                        val held = it.copy(rows = it.rows + song.id)
                        if (song.id in songs) return@on held
                        held.copy(places = it.places + (list to songs + song.id))
                    }
                }

                7 -> if (list.isNotEmpty()) {
                    on("delete ${list.takeLast(4)}", { library.deletePlaylist(list) }) {
                        it.copy(names = it.names - list, places = it.places - list)
                    }
                }

                8 -> on("play", { library.recordPlay(song, 1, at) }) {
                    it.copy(plays = it.plays + (song.id to at), rows = it.rows + song.id)
                }

                9 -> on("clear the history", { library.clearHistory() }) {
                    it.copy(plays = emptyList())
                }

                10 -> if (account.isNotBlank()) {
                    on("download ${song.id}", {
                        val _ = phone.app.downloads.list.add(listOf(Download(song)))
                    }) {
                        if (song.id in it.downloads) return@on it
                        it.copy(downloads = it.downloads + song.id)
                    }
                }

                else -> if (account.isNotBlank()) {
                    on("a list and a change of $account", {
                        library.atomically {
                            library.cache(account, "albums", "[]")
                            library.save(song)
                            library.queueFavorite(account, song.id, true)
                        }
                    }) {
                        it.copy(
                            answers = it.answers + account,
                            changes = it.changes + "$account ${song.id}",
                            rows = it.rows + song.id
                        )
                    }
                }
            }
        }

        private fun newList() {
            val title = "List ${++lists}"
            var id = ""
            on(title, { id = library.createPlaylist(title).id }) {
                it.copy(names = it.names + (id to title))
            }
        }

        private fun on(what: String, change: () -> Unit, changed: (Model) -> Model) {
            val done = try {
                change()
                true
            } catch (_: SQLiteException) {
                false
            }
            events += if (done) what else "$what fails"
            noticeRepair()
            if (done) {
                assertFalse("A library that waits was changed", library.waits)
                model = changed(model)
            }
        }

        private fun damage() {
            val table = (TABLES + "plays_time" + "sqlite_master").any()
            library.close()
            // Work in the background can still hold the file, and its journal hides the damage.
            if (File(phone.path.path + "-wal").length() > 0) return
            // Without the list of the tables there is nothing left to damage.
            if (runCatching { DamagedLibraries.damageClosed(phone.path, table) }.isFailure) return
            events += "damage $table"
            damaged += table
        }

        private fun error() {
            val table = (TABLES + "sqlite_master").any()
            val stays = random.nextBoolean()
            val until = if (stays) Long.MAX_VALUE else storage.time + random.nextInt(PASSES)
            closed = table to until
            events += "an error at $table " + if (stays) "stays" else "passes"
            storage.refuses = { query ->
                closed?.let { (name, end) -> "FROM $name " in query && storage.time < end } == true
            }
        }

        private fun restart() {
            // A start of the phone puts its time back.
            if (random.nextBoolean()) {
                closed = closed?.let { (name, end) ->
                    name to if (end == Long.MAX_VALUE) end else end - storage.time
                }
                storage.time = 0
            }
            events += "restart"
            started()
        }

        private fun started() {
            if (storage.refused.isNotEmpty()) refusedStarts++
            storage.refused.clear()
            phone.restart()
            noticeRepair()
            val account = phone.account
            if (account.isNotBlank() && !library.waits) model = model.copy(listener = account)
        }

        private fun endInARepair() {
            storage.steps = 0
            storage.endsAt = random.nextInt(STEPS)
            val ended = runCatching {
                // The first read can find the damage, and the second one repairs it.
                repeat(2) { runCatching { read() }.onFailure { if (it is AppEnded) throw it } }
            }.isFailure
            storage.endsAt = -1
            if (!ended) return noticeRepair()
            events += "the end in a repair"
            if (!phone.path.exists()) noticeCopy()
            started()
        }

        private fun signOut() {
            compare()
            leaves = phone.account
            events += "sign-out of $leaves"
            phone.signOut()
            noticeRepair()
            leave()
        }

        private fun signIn() {
            compare()
            val account = listOf("1", "2").any()
            val done = phone.signIn(account)
            events += "sign-in of $account" + if (done) "" else " fails"
            assertEquals("A sign-in while the library waits", !library.waits, done)
            // The listener is back, and keeps what is theirs.
            if (done && leaves == account) leaves = null
            noticeRepair()
            leave()
            if (done) model = model.signedIn(account)
        }

        /** A sign-out reaches the library as soon as it is in use. */
        private fun leave() {
            if (library.waits) return
            phone.settle()
            leaves?.let { model = model.signedOut(it) }
            leaves = null
        }

        /** What was damaged when the rows were copied is gone. */
        private fun noticeCopy() {
            val (table, end) = closed ?: return
            // Without the list of the tables no table is read.
            if (storage.time >= end || table in damaged || "sqlite_master" in damaged) return
            val since = storage.time - (storage.refused.firstOrNull() ?: storage.time)
            assertTrue(
                "Gave up on $table after $refusedStarts other starts and $since ms",
                refusedStarts > 0 && since >= REPAIR_PATIENCE_MS
            )
            damaged += table
        }

        private fun noticeRepair() {
            if (phone.repairs == repairs) return
            repairs = phone.repairs
            noticeCopy()
            val name = phone.app.getString(R.string.type_playlist)
            // A list without a name is made again only for a place that can be read.
            damaged.sortedBy { it == "playlists" }.forEach { model = model.without(it, name) }
            damaged.clear()
            refusedStarts = 0
            storage.refused.clear()
            leave()
        }

        private fun read(): Model = library.readableDatabase.run {
            fun <T> all(query: String, row: (android.database.Cursor) -> T) =
                rawQuery(query, null).use { buildList { while (it.moveToNext()) add(row(it)) } }
            Model(
                hearts = all("SELECT id FROM tracks WHERE +favorite=1") { it.getString(0) }.toSet(),
                names = all("SELECT id, title FROM playlists") {
                    it.getString(0) to it.getString(1)
                }.toMap(),
                places = all(
                    "SELECT playlist_id, track_id FROM playlist_tracks ORDER BY +position"
                ) { it.getString(0) to it.getString(1) }.groupBy({ it.first }, { it.second }),
                plays = all("SELECT track_id, played_at FROM plays ORDER BY id") {
                    it.getString(0) to it.getLong(1)
                },
                downloads = all("SELECT track_id, position, payload FROM download_queue") {
                    it.getString(0)
                },
                answers = all("SELECT account, payload FROM cloud_cache WHERE account<>'shared'") {
                    it.getString(0)
                }.toSet(),
                changes = all("SELECT account, track_id, favorite FROM pending_favorites") {
                    "${it.getString(0)} ${it.getString(1)}"
                }.toSet()
            )
        }

        private fun compare() {
            val before = repairs
            // The first read can find the damage. A library that waits gives nothing.
            var found = (1..2).firstNotNullOfOrNull { runCatching(::read).getOrNull() }
            if (found == null && storage.room == null && !closedNow()) {
                storage.time += REPAIR_PAUSE_MS
                found = read()
            }
            noticeRepair()
            assertEquals("A library that waits is read", found == null, library.waits)
            if (found == null) return
            // A repair lets a sign-out that waited go on, which changes the library again.
            val now = if (repairs == before) found else read()
            assertEquals(
                model.copy(listener = null, places = model.places.shown(), rows = emptySet()),
                now.copy(places = now.places.shown())
            )
        }

        private fun closedNow() = closed?.let { storage.time < it.second } == true

        private fun Map<String, List<String>>.shown() = filterValues { it.isNotEmpty() }
    }

    private companion object {
        val SEEDS = if (System.getenv("FAULT_SWEEP") == "full") 300L else 40L
        const val EVENTS = 25
        const val FAULTS = 3
        const val SONGS = 4

        /** More steps than the repair of a small library has. */
        const val STEPS = 40

        /** An error that passes is over in less time than a repair takes to give up. */
        const val PASSES = 40_000
        val TABLES = listOf(
            "tracks",
            "playlists",
            "playlist_tracks",
            "plays",
            "download_queue",
            "cloud_cache",
            "pending_favorites"
        )
    }
}

@UnstableApi
class DamagedLibraryFaultsTest : DamagedLibraryFaults(0)

/** The other half of the orders, which runs in the second process of the unit tests. */
@UnstableApi
class DamagedLibrarySecondFaultsTest : DamagedLibraryFaults(1)
