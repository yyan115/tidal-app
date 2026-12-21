package io.github.yyan115.opentune

import io.github.yyan115.opentune.data.LIBRARY_VERSION
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rules for the database files of the releases, which the device test UpgradeFromReleasesTest
 * upgrades. A release that changes the version of the library database brings its file along.
 */
class UpgradeFilesRulesTest {
    private val folder = File("src/androidTest/assets/upgrade")
    private val name = Regex("""library-v(\d+)\.db""")

    private val versions = folder.listFiles().orEmpty()
        .mapNotNull { file -> name.matchEntire(file.name)?.groupValues?.get(1)?.toInt() }
        .sorted()

    @Test fun theNewestFileIsOfTheCurrentVersionOfTheDatabase() {
        assertTrue("No database files are found from ${folder.absolutePath}", versions.isNotEmpty())
        assertTrue(
            "The library database is at version $LIBRARY_VERSION and the newest file is of " +
                "version ${versions.last()}. Make the file of the new version with " +
                "scripts/upgrade_database.sh and add it to the README next to it.",
            versions.last() >= LIBRARY_VERSION
        )
    }

    @Test fun everyVersionFromTheFirstReleaseOnHasAFile() {
        assertEquals((2..versions.last()).toList(), versions)
    }

    @Test fun theReadmeSaysHowEachFileWasMade() {
        val readme = File(folder, "README.txt").readText()
        for (version in versions) {
            assertTrue(
                "README.txt does not describe library-v$version.db",
                "library-v$version.db" in readme
            )
        }
    }
}
