package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.CutFileRecord
import io.github.yyan115.opentune.data.CutFileRecord.Entry
import io.github.yyan115.opentune.data.CutFileRecord.Whole
import io.github.yyan115.opentune.data.FolderScanner
import io.github.yyan115.opentune.data.TreeEntry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CutFileRecordTest {
    @get:Rule val folder = TemporaryFolder()
    private val tree = "content://com.example.documents/tree/music"

    private fun record(): CutFileRecord = CutFileRecord(File(folder.root, "cut.txt"))

    // Fixes: Cut song file left in a picked folder after an interrupted download
    @Test fun aNameOnRecordIsFoundAgainAfterTheAppWasStopped() {
        val entry = Entry(tree, CutFileRecord.temporaryName())
        record().add(entry)
        assertEquals(listOf(entry), record().entries())
    }

    @Test fun aNameThatWasRemovedIsGone() {
        val kept = Entry(tree, CutFileRecord.temporaryName())
        val removed = Entry(tree, CutFileRecord.temporaryName())
        record().apply {
            add(kept)
            add(removed)
            remove(removed)
        }
        assertEquals(listOf(kept), record().entries())
    }

    @Test fun aNameIsOnRecordOnce() {
        val entry = Entry(tree, CutFileRecord.temporaryName())
        record().apply {
            add(entry)
            add(entry)
        }
        assertEquals(listOf(entry), record().entries())
    }

    @Test fun whatTellsAWholeFileIsKeptInThePlaceOfTheFirstEntry() {
        val cut = Entry(tree, CutFileRecord.temporaryName())
        val whole = cut.copy(whole = Whole("Artist - Song (Live).flac", 4_000, 1_700_000_000_000))
        record().apply {
            add(cut)
            add(whole)
        }
        assertEquals(listOf(whole), record().entries())
        record().remove(cut)
        assertEquals(emptyList<Entry>(), record().entries())
    }

    @Test fun onlyTheFileWithTheNameTheLengthAndTheTimeIsTheWholeFile() {
        val whole = Whole("Artist - Song.flac", 4_000, 77)
        for (name in listOf("Artist - Song.flac", "Artist - Song (1).flac")) {
            assertTrue(name, whole.isFile(name, 4_000, 77))
            assertFalse("$name of another length", whole.isFile(name, 4_001, 77))
            assertFalse("$name of another time", whole.isFile(name, 4_000, 78))
        }
        for (name in listOf("Artist - Other.flac", "Artist - Song.m4a", "Song.flac")) {
            assertFalse(name, whole.isFile(name, 4_000, 77))
        }
        val empty = Whole("Artist - Song.flac", 0, 0)
        assertTrue("An empty file has any time", empty.isFile("Artist - Song.flac", 0, 77))
        assertFalse("A file with audio", empty.isFile("Artist - Song.flac", 1, 0))
    }

    @Test fun aLineThatIsNoEntryIsLeftOut() {
        val file = File(folder.root, "cut.txt")
        val name = CutFileRecord.temporaryName()
        file.writeText("$tree\t$name\nno entry\n$tree\t$name\tSong.flac\t12\n")
        assertEquals(listOf(Entry(tree, name)), record().entries())
    }

    @Test fun theRecordKeepsTheLatestHundredNames() {
        val all = List(105) { Entry(tree, CutFileRecord.temporaryName()) }
        record().apply { all.forEach(::add) }
        assertEquals(all.takeLast(100), record().entries())
    }

    @Test fun aRecordThatWasNeverWrittenIsEmpty() {
        assertTrue(record().entries().isEmpty())
    }

    @Test fun everyTemporaryNameIsNewAndHidden() {
        val first = CutFileRecord.temporaryName()
        val second = CutFileRecord.temporaryName()
        assertNotEquals(first, second)
        assertTrue(first.startsWith("."))
    }

    @Test fun aFileWithATemporaryNameIsNoSongForAScan() {
        val entry =
            TreeEntry("id", CutFileRecord.temporaryName(), "application/octet-stream", false)
        assertFalse(FolderScanner.isAudio(entry))
    }
}
