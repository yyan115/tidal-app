package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.CutFileRecord
import io.github.yyan115.opentune.data.CutFileRecord.Entry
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
