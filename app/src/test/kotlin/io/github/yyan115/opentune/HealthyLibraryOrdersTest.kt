package io.github.yyan115.opentune

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.core.Release
import io.github.yyan115.opentune.core.Track
import io.github.yyan115.opentune.core.isDeviceId
import io.github.yyan115.opentune.ui.deviceRelease
import java.io.File
import java.util.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Random orders of what a listener with a healthy library and an account does, made by a seeded
 * [Random]: hearts and playlists on the phone and at TIDAL, plays, a backup and its restore, a
 * connection that goes and comes, changes that TIDAL refuses, whose answers are lost or come late
 * and in another order, the end of the app, sign-outs and another account, and the same step twice.
 *
 * After each order what the listener did last holds on the phone and at TIDAL, TIDAL was asked for
 * it once, nothing that was taken away is back, nothing of one account shows for the other or is
 * sent for it, and playlists keep their songs in their order.
 *
 * A fault names the seed and the steps. The environment variable HEALTHY_SEED runs the seeds that
 * it lists, HEALTHY_SEEDS their number and HEALTHY_STEPS the length of each order.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
abstract class HealthyLibraryOrders(val share: Int) {
    @get:Rule internal val nothingThrown = NothingThrown()

    // SharesTest makes the classes without a phone to run on.
    private val phone by lazy { HealthyPhone() }

    @Before fun open() = phone.open()

    @After fun close() = phone.close()

    @Test fun whatTheListenerDidLastHoldsAfterEveryOrder() {
        val seeds = System.getenv("HEALTHY_SEED")?.split(',')?.map(String::toLong)
            ?: (0L until (System.getenv("HEALTHY_SEEDS")?.toLongOrNull() ?: SEEDS)).toList()
        val began = System.nanoTime()
        val faults = seeds.ofShare(share).asSequence().mapNotNull { Order(it).fault() }.take(FAULTS)
        val found = faults.joinToString("\n\n")
        println("Orders of a healthy library: ${(System.nanoTime() - began) / 1_000_000} ms")
        assertEquals("The first faults", "", found)
    }

    private data class Want(val on: Boolean, val mark: Int, val asked: Int)

    private class Backup(
        val file: File,
        val lists: Map<String, List<String>>,
        val hearted: Set<String>,
        val plays: List<Pair<String, Long>>
    )

    private inner class Order(private val seed: Long) {
        private val random = Random(seed)
        private val steps = mutableListOf<String>()
        private var account: String? = null
        private var signedInLast: String? = null

        /** What the listener last chose for a saved song of an account. */
        private val wants = HashMap<Pair<String, String>, Want>()
        private val sends = HashMap<Pair<String, String>, Int>()

        /**
         * The saved songs whose change may be sent again: its answer was lost, or it was still
         * waiting when the app, the session or the account went.
         */
        private val excused = HashSet<Pair<String, String>>()

        /** What still waits for TIDAL can be on its way, so it may be sent once more. */
        private fun excuse() = wants.keys.toList().forEach { (number, song) ->
            if (song in library.pendingFavorites(number)) excused += number to song
        }

        /** The changes of playlists at TIDAL that were asked for and are not made yet. */
        private val intents = mutableListOf<HealthyTidal.Change>()
        private var looked = 0
        private var refused = 0

        private val lists = HashMap<String, MutableList<String>>()
        private val hearted = HashSet<String>()
        private var plays = mutableListOf<Pair<String, Long>>()
        private var backup: Backup? = null
        private var names = 0
        private var time = 1_000L
        private var last: (() -> Unit)? = null

        private val tidal get() = phone.tidal
        private val library get() = phone.app.library
        private val state get() = phone.model.state.value

        fun fault(): String? = try {
            phone.startOver()
            // The files of the listener are in the library before the first step.
            phone.aside { (1..FILES).forEach { library.save(track("local:$it")) } }
            signIn("1")
            phone.rest()
            val length = System.getenv("HEALTHY_STEPS")?.toInt() ?: STEPS
            repeat(length) {
                step()
                check()
            }
            atRest()
            null
        } catch (fault: AssertionError) {
            told(fault.message)
        } catch (fault: Exception) {
            told(fault.stackTraceToString())
        } finally {
            tidal.release()
        }

        /** The last steps of the order, and what was wrong after them. */
        private fun told(fault: String?) = "Seed $seed, ${steps.size} steps, the last ones:\n  " +
            steps.takeLast(SHOWN).joinToString("\n  ") + "\n$fault"

        private fun <T> List<T>.any() = this[random.nextInt(size)]

        private fun note(text: String) {
            steps += text
        }

        private fun catchUp() = if (tidal.holding) phone.settle() else phone.rest()

        private fun step() {
            phone.model.messageShown()
            val before = intents.size
            // A read that TIDAL refuses can be the one that a change needs first.
            val clean = !tidal.down && !tidal.holding && tidal.refusals.get() == 0 &&
                tidal.refusedReads.get() == 0
            when (random.nextInt(100)) {
                in 0..17 -> heart()

                in 18..25 -> heartAtTidal()

                in 26..39 -> phonePlaylist()

                in 40..55 -> tidalPlaylist()

                in 56..61 -> playlistAtTidal()

                in 62..65 -> play()

                in 66..70 -> connection()

                in 97..98 -> betweenTheParts()

                in 71..73 -> {
                    note("TIDAL refuses the next change")
                    tidal.refusals.incrementAndGet()
                }

                in 74..76 -> {
                    note("the next answer to a change is lost")
                    tidal.losses.incrementAndGet()
                }

                in 77..81 -> hold()

                in 82..83 -> endTheApp()

                in 84..86 -> signOut()

                in 87..89 -> signIn(listOf("1", "2").any())

                in 90..91 -> backUp()

                in 92..93 -> restore()

                in 94..96 -> {
                    if (random.nextInt(4) == 0) {
                        note("TIDAL refuses the next read")
                        tidal.refusedReads.incrementAndGet()
                    }
                    note("the lists are loaded")
                    phone.model.sync()
                }

                else -> last?.let {
                    note("the same step again")
                    it()
                }
            }
            catchUp()
            // A change that was asked for on a good connection is made, or the listener is told.
            if (!tidal.holding) {
                matchChanges()
                if (intents.size > before && clean) {
                    fail("Not made: ${intents.drop(before)}, message: ${state.message}")
                }
                if (intents.size > before && state.message == null) {
                    fail("Not made and nothing said: ${intents.drop(before)}")
                }
                intents.clear()
            }
        }

        private fun fail(text: String): Nothing = throw AssertionError(text)

        private fun require(holds: Boolean, text: () -> String) {
            if (!holds) fail(text())
        }

        // The listener.

        private fun songsOf(number: String) = tidal.accounts.getValue(number).songs()

        private fun track(id: String) = if (isDeviceId(id)) {
            Track(
                id,
                "File ${id.substringAfter(':')}",
                "Me",
                localUri = "content://media/external/audio/media/${id.substringAfter(':')}",
                durationMs = 200_000
            )
        } else {
            Track(id, "Song $id", "Artist", durationMs = 200_000)
        }

        private fun anySong(): String = (
            (1..FILES).map { "local:$it" } + account?.let(::songsOf).orEmpty()
            ).any()

        private fun heart() {
            // Signed out, the songs of TIDAL that a phone playlist holds can be saved too, and
            // the change waits for the listener who signed in last.
            // Each account of the stand-in has songs of its own, so these are those of that one.
            val held = lists.values.flatten()
                .filter { !isDeviceId(it) && it.startsWith(signedInLast.orEmpty()) }.sorted()
            val song = if (account != null && random.nextInt(8) == 0) {
                // One of the many that were saved before.
                "${account}${1000 + 1 + random.nextInt(HealthyTidal.FILLERS)}"
            } else if (account == null && held.isNotEmpty() && random.nextBoolean()) {
                held.any()
            } else {
                anySong()
            }
            val owner = account
            val tap = tap@{
                // A step that is made again finds the song only where it was.
                if (!isDeviceId(song) && account != owner) return@tap
                val on = state.favorites.none { it.id == song }
                note("heart $song ${if (on) "on" else "off"}")
                val listener = account ?: signedInLast
                if (isDeviceId(song)) {
                    if (on) hearted += song else hearted -= song
                } else if (listener != null) {
                    wants[listener to song] = Want(on, tidal.changes.size, tidal.asked.get())
                    sends.remove(listener to song)
                }
                phone.jobs += phone.model.favorite(track(song))
                // The screen follows the tap before the next step, as before the next tap.
                phone.until("the heart of $song on the screen") {
                    state.favorites.any { it.id == song } == on
                }
                Unit
            }
            last = tap
            tap()
        }

        private fun heartAtTidal() {
            val number = listOf(account ?: "1", account ?: "1", "2").any()
            val song = songsOf(number).any()
            val server = tidal.accounts.getValue(number)
            val on = song !in server.saved
            note("at TIDAL: heart $song of account $number ${if (on) "on" else "off"}")
            matchChanges()
            val key = number to song
            val want = wants[key]
            if (want != null) {
                val waits = song in library.pendingFavorites(number)
                if (!waits) {
                    require((song in server.saved) == want.on) {
                        "The heart of $song was to be ${want.on}, and it never reached TIDAL"
                    }
                }
                // A change that the phone still has to send goes out after this one.
                // The change at TIDAL is the later of the two. A change that still waits can go out
                // after it, and the phone and TIDAL then agree on either.
                wants.remove(key)
                // What was sent and not confirmed yet can be sent once more.
                if (waits) excused += key
            }
            synchronized(tidal) { server.save(song, on) }
        }

        private fun matchChanges() {
            excused += tidal.lost
            while (refused < tidal.refused.size) {
                val (change, asked) = tidal.refused[refused++]
                val key = change.account to change.what
                // The refusal of an earlier change says nothing of what the listener chose since.
                val want = wants[key]
                if (want?.on == (change.kind == "save")) {
                    wants.remove(key)
                    // One that arrived before the listener chose the same again leaves that choice
                    // to the phone, which can send it.
                    if (asked <= want.asked) excused += key
                }
            }
            while (looked < tidal.changes.size) {
                val index = looked
                val change = tidal.changes[looked++]
                if (change.kind == "save" || change.kind == "unsave") {
                    val key = change.account to change.what
                    val want = wants[key]
                    require(want != null || key in excused) {
                        "TIDAL got $change, which nobody asked for"
                    }
                    if (want != null && index >= want.mark && want.on == (change.kind == "save")) {
                        val count = (sends[key] ?: 0) + 1
                        sends[key] = count
                        require(count == 1 || key in excused) {
                            "TIDAL was asked twice for $change"
                        }
                    }
                } else {
                    val asked = if (change.kind == "create") change.copy(what = "") else change
                    require(intents.remove(asked)) { "TIDAL got $change, which nobody asked for" }
                }
            }
        }

        private fun open(release: Release): List<Track> {
            if (state.opened.of(release.id) == null) phone.model.open(release)
            var turns = 0
            while (state.opened.of(release.id)?.loading != false && !tidal.holding) {
                phone.turn()
                require(++turns < MOST_TURNS) { "The page of ${release.title} does not load" }
            }
            catchUp()
            return state.opened.of(release.id)?.tracks.orEmpty()
        }

        private fun phonePlaylist() {
            val titles = lists.keys.sorted()
            val kind = if (titles.isEmpty()) 0 else random.nextInt(8)
            if (kind == 0) return createOnThePhone()
            val title = titles.any()
            val release = deviceRelease(library.playlists().first { it.title == title })
            val songs = lists.getValue(title)
            when (kind) {
                1 -> {
                    val new = "P${++names}"
                    note("phone: rename $title to $new")
                    lists[new] = lists.remove(title)!!
                    phone.finish(phone.model.renamePlaylist(release, new))
                }

                2 -> {
                    note("phone: delete $title")
                    lists.remove(title)
                    phone.finish(phone.model.deletePlaylist(release))
                }

                3 -> if (songs.isNotEmpty()) {
                    val place = random.nextInt(songs.size)
                    val shown = open(release)
                    note("phone: remove ${songs[place]} from $title")
                    require(shown.map(Track::id) == songs) { "$title shows $shown for $songs" }
                    songs.removeAt(place)
                    phone.finish(phone.model.removeFromPlaylist(release, shown[place], place))
                }

                4 -> if (songs.size > 1) {
                    val place = random.nextInt(songs.size)
                    val to = if (place == 0) 1 else place - 1
                    val shown = open(release)
                    note("phone: move ${songs[place]} of $title to $to")
                    require(shown.map(Track::id) == songs) { "$title shows $shown for $songs" }
                    songs.add(to, songs.removeAt(place))
                    phone.finish(phone.model.moveInPlaylist(release, place, to - place))
                }

                else -> {
                    val song = anySong()
                    val add = {
                        note("phone: add $song to $title")
                        lists[title]?.let { if (song !in it) it += song }
                        phone.finish(phone.model.addToPlaylist(release, track(song)))
                        Unit
                    }
                    last = add
                    add()
                }
            }
        }

        private fun createOnThePhone() {
            val title = "P${++names}"
            val song = if (random.nextBoolean()) anySong() else null
            note("phone: create $title with $song")
            lists[title] = listOfNotNull(song).toMutableList()
            phone.finish(phone.model.createPlaylist(title, song?.let(::track)))
        }

        private fun ofTheAccount(number: String) =
            state.playlists.filter { it.ownerId == number }.sortedBy { it.id }

        private fun tidalPlaylist() {
            val number = account ?: return
            val releases = ofTheAccount(number)
            val kind = if (releases.isEmpty()) 0 else random.nextInt(8)
            if (kind == 0) {
                val title = "T${++names}"
                note("phone: create $title at TIDAL")
                intents += HealthyTidal.Change(number, "create", "", title)
                phone.jobs += phone.model.createCloudPlaylist(title)
                return
            }
            val release = releases.any()
            fun intent(what: String, value: String = "") {
                intents += HealthyTidal.Change(number, what, release.id, value)
            }
            fun server() = tidal.accounts.getValue(number).playlists[release.id]?.songs
            when (kind) {
                1 -> {
                    val title = "T${++names}"
                    note("phone: rename ${release.title} at TIDAL to $title")
                    if (server() != null) intent("rename", title)
                    phone.jobs += phone.model.renamePlaylist(release, title)
                }

                2 -> {
                    note("phone: delete ${release.title} at TIDAL")
                    if (server() != null) intent("delete")
                    phone.jobs += phone.model.deletePlaylist(release)
                }

                3, 4 -> {
                    val shown = open(release)
                    if (shown.isEmpty()) return
                    val place = random.nextInt(shown.size)
                    val song = shown[place].id
                    if (kind == 3 || shown.size < 2) {
                        note("phone: remove $song at place $place of ${release.title} at TIDAL")
                        if (server()?.getOrNull(place) == song) intent("remove", song)
                        phone.jobs += phone.model.removeFromPlaylist(release, shown[place], place)
                    } else {
                        val to = if (place == 0) 1 else place - 1
                        note("phone: move $song of ${release.title} at TIDAL to $to")
                        if (server()?.getOrNull(place) == song) intent("move", "$song $to")
                        phone.jobs += phone.model.moveInPlaylist(release, place, to - place)
                    }
                }

                else -> {
                    val song = songsOf(number).any()
                    val add = {
                        if (account == number) {
                            note("phone: add $song to ${release.title} at TIDAL")
                            if (server() != null) intent("add", song)
                            phone.jobs += phone.model.addToPlaylist(release, track(song))
                        }
                    }
                    last = add
                    add()
                }
            }
        }

        private fun playlistAtTidal() {
            val number = account ?: "1"
            val server = tidal.accounts.getValue(number)
            synchronized(tidal) {
                val ids = server.playlists.keys.toList()
                val kind = if (ids.isEmpty()) 0 else random.nextInt(5)
                if (kind == 0) {
                    val id = server.add("W${++names}", listOf(songsOf(number).any()))
                    note("at TIDAL: playlist $id of account $number made")
                    return
                }
                val id = ids.any()
                val list = server.playlists.getValue(id)
                list.version++
                when (kind) {
                    1 -> {
                        list.title = "W${++names}"
                        note("at TIDAL: $id renamed to ${list.title}")
                    }

                    2 -> {
                        server.playlists.remove(id)
                        note("at TIDAL: $id deleted")
                    }

                    3 -> if (list.songs.isNotEmpty()) {
                        note(
                            "at TIDAL: ${list.songs.removeAt(random.nextInt(list.songs.size))} " +
                                "removed from $id"
                        )
                    }

                    else -> {
                        val song = songsOf(number).any()
                        if (song !in list.songs) list.songs.add(0, song)
                        note("at TIDAL: $song put first in $id")
                    }
                }
            }
        }

        private fun play() {
            val song = anySong()
            val at = ++time
            note("play of $song")
            plays += song to at
            phone.aside {
                library.played(track(song))
                library.recordPlay(track(song), 30_000, at)
            }
        }

        private fun connection() {
            tidal.down = !tidal.down
            note(if (tidal.down) "the connection goes" else "the connection comes back")
        }

        /** Something happens after the first part of the saved songs, before the next one. */
        private fun betweenTheParts() {
            val number = account ?: return
            if (random.nextBoolean()) {
                note("the connection goes after the next part of the saved songs")
                tidal.afterPart = { tidal.down = true }
            } else {
                // A song of the first part goes, so the ones behind it move up by one place.
                val server = tidal.accounts.getValue(number)
                val song = server.saved.take(PART).filter { number to it !in wants }.ifEmpty {
                    return
                }.any()
                note("after the next part of the saved songs, TIDAL loses $song")
                tidal.afterPart = { synchronized(tidal) { server.save(song, false) } }
            }
            phone.model.sync()
        }

        private fun hold() {
            if (tidal.holding) {
                note("the answers arrive, the last one first")
                tidal.release()
            } else {
                note("the answers are late from here on")
                tidal.holding = true
            }
        }

        private fun endTheApp() {
            note("the app ends and starts again")
            excuse()
            phone.startAgain()
            tidal.release()
            phone.rest()
        }

        private fun signOut() {
            if (account == null) return signIn(listOf("1", "2").any())
            note("sign out")
            excuse()
            account = null
            val before = phone.app.account.forgotten.value
            phone.model.signOut()
            var turns = 0
            while (phone.app.account.forgotten.value == before) {
                phone.turn()
                require(++turns < MOST_TURNS) { "The sign-out does not end" }
            }
        }

        private fun signIn(number: String) {
            note("sign in with account $number")
            if (account != null && account != number) excuse()
            val done = phone.aside { runCatching { tidal.signIn(number) }.isSuccess }
            if (done) {
                account = number
                signedInLast = number
                phone.model.sync()
            } else {
                note("  which failed")
                if (!tidal.client.signedIn) account = null
            }
        }

        private fun backUp() {
            val file = File(phone.app.cacheDir, "backup-${++names}.json")
            note("backup to ${file.name}")
            phone.finish(phone.model.exportBackup(Uri.fromFile(file)))
            catchUp()
            require(file.length() > 0) { "No backup: ${state.message}" }
            backup = Backup(
                file,
                lists.mapValues { it.value.toList() },
                hearted.toSet(),
                plays.toList()
            )
        }

        private fun restore() {
            val saved = backup ?: return backUp()
            note("restore of ${saved.file.name}")
            phone.finish(phone.model.importBackup(Uri.fromFile(saved.file)))
            saved.lists.forEach { (title, songs) ->
                val list = lists.getOrPut(title) { mutableListOf() }
                list += songs.filterNot { it in list }
            }
            hearted += saved.hearted
            plays = (plays + saved.plays).distinct().toMutableList()
        }

        // What holds.

        private fun check() {
            require(tidal.mixed.isEmpty()) { "Sent for the wrong account: ${tidal.mixed}" }
            val number = account
            if (number != null) {
                val other = if (number == "1") "2" else "1"
                val shown = state.favorites.map(Track::id) + state.playlists.map { it.id }
                require(shown.none { it.startsWith(other) || it.startsWith("p$other-") }) {
                    "Account $number sees ${shown.filter { it.startsWith(other) }}"
                }
            }
            if (tidal.holding) return
            if (number != null) shows(number)
            val phoneLists = library.playlists().associate { it.title to it.trackIds }
            require(phoneLists == lists) { "The phone has $phoneLists for $lists" }
            val files = library.favorites().filter(Track::isFile).map(Track::id).toSet()
            require(files == hearted) { "Saved files $files for $hearted" }
            val played = library.exportPlays().map {
                it.track.id to it.playedAt
            }.sortedBy { it.second }
            require(played == plays.sortedBy { it.second }) { "Plays $played for $plays" }
        }

        /** What the listener chose last shows on the phone, also before TIDAL has it. */
        private fun shows(number: String) {
            val shown = state.favorites.mapTo(HashSet(), Track::id)
            val waiting = library.pendingFavorites(number)
            val saved = tidal.accounts.getValue(number).saved
            wants.filterKeys { it.first == number }.forEach { (key, want) ->
                val song = key.second
                // A list that did not load says nothing about what TIDAL has.
                val loaded = state.library.error == null
                if (want.on && (waiting[song] == true || (loaded && song in saved))) {
                    require(song in shown) {
                        "The listener saved $song, and the phone does not show it"
                    }
                }
                if (!want.on && waiting[song] == false) {
                    require(song !in shown) { "The listener removed $song, and the phone shows it" }
                }
            }
        }

        /** The connection is good, and each listener signs in once more. */
        private fun atRest() {
            tidal.release()
            tidal.down = false
            tidal.refusals.set(0)
            tidal.losses.set(0)
            tidal.refusedReads.set(0)
            tidal.afterPart = null
            phone.rest()
            matchChanges()
            val first = account ?: "1"
            for (number in listOf(first, if (first == "1") "2" else "1")) {
                if (account != number) {
                    if (account != null) signOut()
                    signIn(number)
                }
                phone.rest()
                phone.model.sync()
                phone.rest()
                matchChanges()
                check()
                settled(number)
            }
        }

        private fun settled(number: String) {
            val server = tidal.accounts.getValue(number)
            require(library.pendingFavorites(number).isEmpty()) {
                "Still waiting: ${library.pendingFavorites(number)}"
            }
            wants.filterKeys { it.first == number }.forEach { (key, want) ->
                require((key.second in server.saved) == want.on) {
                    "The listener left ${key.second} ${if (want.on) "saved" else "not saved"}, " +
                        "and TIDAL has it the other way"
                }
            }
            val shown = state.favorites.filterNot(Track::isFile).map(Track::id).toSet()
            val saved = server.saved.toSet()
            require(shown == saved) {
                "Saved on the phone only ${shown - saved}, at TIDAL only ${saved - shown}"
            }
            val titles = ofTheAccount(number).associate { it.id to it.title }
            val theirs = server.playlists.mapValues { it.value.title }
            require(titles == theirs) { "The phone lists $titles, TIDAL $theirs" }
            phone.model.closeAll()
            for (release in ofTheAccount(number)) {
                val songs = open(release).map(Track::id)
                val there = server.playlists.getValue(release.id).songs
                require(songs == there) { "${release.title} shows $songs, TIDAL has $there" }
                phone.model.closeAll()
            }
        }
    }

    private companion object {
        /** The seeds of the orders. They are fixed, so that an order can be repeated. */
        const val SEEDS = 6L
        const val STEPS = 30
        const val FAULTS = 4
        const val FILES = 3
        const val PART = 100
        const val SHOWN = 16
        const val MOST_TURNS = 600
    }
}

@UnstableApi
class HealthyLibraryOrdersTest : HealthyLibraryOrders(0)

/** The other half of the orders, which runs in the second process of the unit tests. */
@UnstableApi
class HealthyLibrarySecondOrdersTest : HealthyLibraryOrders(1)
