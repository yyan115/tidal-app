package io.github.yyan115.opentune

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.Request
import org.junit.runner.RunWith
import org.junit.runner.manipulation.Filter

/**
 * The parts of the device tests together run every test once. A test that runs in no part would
 * never be checked, and the checks of a pull request would still pass.
 */
@RunWith(AndroidJUnit4::class)
class DeviceTestPartsTest {
    // A parameterized class, whose tests carry the name of their parameter, and plain classes.
    private val classes = listOf(
        ScreenMatrixTest::class.java,
        WideScreenTest::class.java,
        FastScrollTest::class.java,
        HomeTopTest::class.java
    )

    private fun tests(description: Description): List<String> = if (description.isTest) {
        listOf(DeviceTestParts.nameOf(description)).filter { !it.startsWith("org.junit.") }
    } else {
        description.children.flatMap(::tests)
    }

    private fun tests(filter: Filter?): List<String> = classes.flatMap { type ->
        val request = Request.aClass(type).let { if (filter == null) it else it.filterWith(filter) }
        tests(request.runner.description)
    }

    private fun eachTestRunsOnce(known: Map<String, Int>) {
        val all = tests(null)
        assertTrue("the classes have tests", all.size > 10)
        val ran = (1..4).flatMap { part -> tests(DeviceTestParts(part, 4) { known }) }
        assertEquals("every test runs once over the four parts", all.sorted(), ran.sorted())
    }

    @Test fun eachTestRunsInOnePartWhenTheFileNamesIt() {
        val known = tests(null).withIndex().associate { (index, name) -> name to index % 4 + 1 }
        eachTestRunsOnce(known)
        known.forEach { (name, part) ->
            assertEquals(name, part, DeviceTestParts.partOf(name, 4, known))
        }
    }

    @Test fun eachTestRunsInOnePartWhenTheFileDoesNotNameIt() = eachTestRunsOnce(emptyMap())

    @Test fun aPartThatTheFileGivesOutsideTheNumberOfPartsIsPlacedByItsChecksum() {
        val name = "io.github.yyan115.opentune.Example#test"
        assertEquals(
            DeviceTestParts.partOf(name, 4, emptyMap()),
            DeviceTestParts.partOf(name, 4, mapOf(name to 7))
        )
    }

    @Test fun withoutAPartEveryTestRuns() = assertEquals(
        tests(null).sorted(),
        tests(DeviceTestParts(null, null) { emptyMap() }).sorted()
    )

    // A job whose emulator is lost runs the tests before the loss and the others after it.
    @Test fun theTestsWithAResultAndTheTestsThatAreLeftAreEveryTestOnce() {
        val all = tests(null)
        for (count in listOf(0, 1, all.size / 2, all.size - 1)) {
            val finished = all.take(count)
            val left = tests(FinishedTests(finished.toSet()))
            assertEquals("after $count tests", all.sorted(), (finished + left).sorted())
        }
    }

    @Test fun theFileOfTheRepositoryGivesEveryTestAPartOfItsNumber() {
        val json = InstrumentationRegistry.getInstrumentation().context.assets.open(
            DeviceTestParts.FILE
        ).bufferedReader().use { JSONObject(it.readText()) }
        val parts = json.getInt("parts")
        val versions = json.getJSONObject("versions")
        for (version in versions.keys()) {
            val tests = versions.getJSONObject(version)
            for (name in tests.keys()) {
                assertTrue("$name on Android $version", tests.getInt(name) in 1..parts)
            }
        }
    }
}
