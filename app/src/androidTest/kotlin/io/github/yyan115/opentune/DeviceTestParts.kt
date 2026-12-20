package io.github.yyan115.opentune

import androidx.test.platform.app.InstrumentationRegistry
import java.util.zip.CRC32
import org.json.JSONObject
import org.junit.runner.Description
import org.junit.runner.manipulation.Filter

/**
 * Selects the tests of one part of the device tests. The checks of a pull request run each Android
 * version in parts of about the same time.
 *
 * The file device-test-parts.json, written by scripts/split_device_tests.py from the times of an
 * earlier run, gives the part of each test that it names. A test that it does not name, such as a
 * new test, goes to a part by a checksum of its name. So each test belongs to exactly one part, and
 * the parts together run every test.
 *
 * The runner arguments testPart (1 to testParts), testParts and testVersion, such as 36 or 37.0,
 * select the part. Without them every test runs.
 */
class DeviceTestParts internal constructor(
    private val part: Int?,
    private val parts: Int?,
    known: () -> Map<String, Int>
) : Filter() {
    constructor() : this(
        InstrumentationRegistry.getArguments().getString("testPart")?.toInt(),
        InstrumentationRegistry.getArguments().getString("testParts")?.toInt(),
        {
            read(
                InstrumentationRegistry.getArguments().getString("testVersion"),
                InstrumentationRegistry.getArguments().getString("testParts")?.toInt()
            )
        }
    )

    private val known by lazy(known)

    init {
        require((part == null) == (parts == null)) { "testPart and testParts are given together" }
        require(part == null || parts == null || part in 1..parts) {
            "testPart $part is not one of the $parts parts"
        }
    }

    override fun shouldRun(description: Description): Boolean {
        if (part == null || parts == null) return true
        // A class or a group of a parameterized class runs when one of its tests runs.
        if (!description.isTest) return description.children.any(::shouldRun)
        return partOf(nameOf(description), parts, known) == part
    }

    override fun describe() = if (part == null) "all tests" else "part $part of $parts"

    companion object {
        const val FILE = "device-test-parts.json"

        /**
         * The name of a test as the result files give it: the class, then the method with the
         * parameter of a parameterized class.
         */
        fun nameOf(description: Description) = "${description.className}#${description.methodName}"

        /** The part of a test, numbered from 1. */
        fun partOf(name: String, parts: Int, known: Map<String, Int>): Int =
            known[name]?.takeIf { it in 1..parts }
                ?: (CRC32().apply { update(name.toByteArray()) }.value % parts).toInt() + 1

        /**
         * The parts that the file gives for one Android version. A file made for another number of
         * parts gives none, and each test is then placed by its checksum.
         */
        private fun read(version: String?, parts: Int?): Map<String, Int> {
            if (version == null || parts == null) return emptyMap()
            val json = InstrumentationRegistry.getInstrumentation().context.assets.open(
                FILE
            ).bufferedReader().use { JSONObject(it.readText()) }
            if (json.getInt("parts") != parts) return emptyMap()
            val tests = json.getJSONObject("versions").optJSONObject(version) ?: return emptyMap()
            return tests.keys().asSequence().associateWith { tests.getInt(it) }
        }
    }
}
