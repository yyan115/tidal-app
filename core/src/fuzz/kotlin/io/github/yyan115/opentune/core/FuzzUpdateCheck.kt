package io.github.yyan115.opentune.core

import com.code_intelligence.jazzer.junit.FuzzTest
import org.json.JSONException

/**
 * The list of releases that GitHub returns. An answer that is no list throws a JSONException, so
 * that the check writes what GitHub answered.
 */
class FuzzUpdateCheck {
    @FuzzTest fun releases(json: ByteArray?) = Reader.readingText(json, JSONException::class) {
        UpdateCheck.newest(it)?.let { notice -> UpdateCheck.isNewer("0.8.4", notice.version) }
    }
}
