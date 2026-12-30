package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentKeyPathTest {
    @Test fun theRelativePathAndTheNameMakeTheLocationOfAFile() {
        val location = DocumentKey.fromPath("primary", "Music/OpenTune/", "Song.flac")
        assertEquals("primary", location.volume)
        assertEquals(listOf("Music", "OpenTune"), location.folders)
        assertEquals("Song.flac", location.fileName)
    }

    @Test fun aFileAtTheTopOfTheVolumeHasNoFolders() {
        val location = DocumentKey.fromPath("primary", "", "Song.flac")
        assertEquals(emptyList<String>(), location.folders)
        assertEquals("Song.flac", location.fileName)
    }

    @Test fun onlyTheStorageOfThePhoneNamesAFileByItsPath() {
        val path = "content://com.android.externalstorage.documents/" +
            "document/primary%3AMusic%2Fa.flac"
        assertEquals("a.flac", DocumentKey.location(path)?.fileName)
        val number = "content://com.android.providers.media.documents/document/audio%3A1234"
        assertNull(DocumentKey.location(number))
    }

    @Test fun slashesAtBothEndsAndDoubledSlashesAreIgnored() {
        assertEquals(
            listOf("Music", "Lossless", "Song.flac"),
            DocumentKey.fromPath("primary", "/Music//Lossless/", "Song.flac").segments
        )
    }
}
