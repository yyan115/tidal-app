package io.github.yyan115.opentune

import android.content.Context
import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.JsonCodec
import io.github.yyan115.opentune.core.Track
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The search for what the app holds of an account finds a mark in every kind of place, also in one
 * that no list of the search names.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class AccountSearchTest {
    private val app = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val first = MarkedAccount.first
    private val second = MarkedAccount.second

    private val song = JSONObject(
        """{"id":41,"title":"Song","duration":180,"artist":{"id":70001,"name":"Artist"},""" +
            """"album":{"id":80001,"title":"Album","cover":""" +
            """"00000000-0000-4000-8000-000000000001"}}"""
    )

    @Test fun everyPartOfAMarkedAnswerNamesItsAccountAndNoOtherOne() {
        val track = first.track(3, song)
        val parts = mapOf(
            "id" to track.id,
            "title" to track.title,
            "artist" to track.artist,
            "album" to track.album,
            "cover" to track.artwork.orEmpty(),
            "stored" to JsonCodec.storeTrack(track),
            "Base64" to
                Base64.getEncoder().encodeToString("manifest of ${first.word}".toByteArray())
        )
        for ((name, text) in parts) {
            assertNotNull("$name: $text", first.find(text))
            assertEquals("$name: $text", null, second.find(text))
        }
    }

    private class Holder(val inside: Any?)

    @Test fun aMarkInMemoryIsFoundBehindEveryKindOfObject() {
        val word = "text of ${first.word}"
        val bundle: Bundle = bundleOf("key" to word)
        val places = mapOf(
            "a text" to word,
            "a list" to listOf("other", word),
            "a map" to mapOf("key" to word),
            "the key of a map" to mapOf(word to 1),
            "an array" to arrayOf(word),
            "bytes" to word.toByteArray(),
            "a bundle" to bundle,
            "a reference" to AtomicReference(word),
            "a song" to Track("1", word, "Artist"),
            "a function" to { println(word) },
            "an object in an object" to Holder(Holder(listOf(Holder(word))))
        )
        for ((name, value) in places) {
            val found = HeldTexts().find(mapOf("root" to Holder(value)), first::find)
            assertEquals("$name: $found", 1, found.size)
            assertTrue("$name: $found", found.single().startsWith("root > Holder.inside"))
        }
    }

    @Test fun aMarkOnTheDeviceIsFoundInAPlaceThatNobodyNamed() {
        val word = first.word
        app.library.writableDatabase.execSQL("CREATE TABLE new_table (id INTEGER, words TEXT)")
        app.library.writableDatabase.execSQL("INSERT INTO new_table VALUES (1, 'x $word')")
        app.getSharedPreferences("new_file", Context.MODE_PRIVATE).edit().putString("a", word)
            .commit()
        File(app.filesDir, "new/deeper").mkdirs()
        File(app.filesDir, "new/deeper/one.bin").writeText("bytes $word")
        File(app.cacheDir, "$word.tmp").writeText("nothing")
        val found = KeptPlaces(app) { null }.all().filter { first.find(it.text) != null }
            .map { it.place }
        val places = listOf(
            "the table new_table of",
            "the preferences new_file",
            "the bytes of files/new/deeper/one.bin",
            "the name of cache/$word.tmp"
        )
        val missed = places.filter { place -> found.none { it.startsWith(place) } }
        assertEquals("Missed among $found", emptyList<String>(), missed)
    }

    @Test fun onlyWhatHasAReasonStays() {
        val kept = first.track(1, song)
        val stays = WhatStays(listOf(kept), another = true)
        fun row(table: String, vararg values: Pair<String, String>) =
            Kept("the table $table of library.db", values.toMap().toString(), values.toMap())
        val other = first.track(2, song)
        val rows = listOf(
            row("plays", "track_id" to kept.id) to true,
            row("plays", "track_id" to other.id) to false,
            row("tracks", "id" to other.id, "favorite" to "0") to true,
            row("tracks", "id" to other.id, "favorite" to "1") to false,
            row("cloud_cache", "account" to first.number, "kind" to "albums") to false,
            row("cloud_cache", "account" to "shared", "kind" to "lyrics:${other.id}") to true,
            row("download_queue", "track_id" to other.id) to false,
            row("pending_scrobbles", "payload" to first.word) to false
        )
        for ((place, allowed) in rows) {
            assertEquals(place.text, allowed, first.find(stays.rest(place)) == null)
        }
    }
}
