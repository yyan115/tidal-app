package io.github.yyan115.opentune

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.yyan115.opentune.core.SearchWords
import io.github.yyan115.opentune.core.Track
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A key in a search of the songs on the phone takes no longer than a comparison of the names as
 * they are, without their accents taken apart, for the names of every script.
 */
@RunWith(AndroidJUnit4::class)
class SearchSpeedTest {
    private val scripts = mapOf(
        "English" to listOf("Night walk", "The Harbour Lights", "Second Hand"),
        "French" to listOf("Étoile du soir", "Les Années folles", "Déjà l'été"),
        "Russian" to listOf("Ночная прогулка", "Группа крови", "Звезда по имени"),
        "Japanese" to listOf("夜の散歩", "ひこうき雲", "青いベンチ"),
        "Greek" to listOf("Νυχτερινός περίπατος", "Το τραγούδι", "Άστρο")
    )

    private fun library(words: List<String>) = List(10_000) {
        Track("song$it", "${words[0]} $it", "${words[1]} ${it % 500}", "${words[2]} ${it % 900}")
    }

    /** The shortest of several looks, which other work of the phone lengthens the least. */
    private fun fastest(look: () -> Int): Pair<Long, Int> {
        var best = Long.MAX_VALUE
        var found = 0
        repeat(ROUNDS) {
            val start = SystemClock.elapsedRealtimeNanos()
            found = look()
            best = minOf(best, SystemClock.elapsedRealtimeNanos() - start)
        }
        return best to found
    }

    @Test fun aKeyIsAsQuickAsAPlainComparisonForEveryScript() {
        val slower = mutableListOf<String>()
        scripts.forEach { (script, words) ->
            val songs = library(words)
            // A song number that few names hold, so that almost every name is compared.
            val query = "${words[0].take(4)} 9999"
            // The screens make the names ready before the listener types.
            val _ = songs.count { SearchWords(query).matches(it.searchText) }
            val (now, found) = fastest {
                val wanted = SearchWords(query)
                songs.count { wanted.matches(it.searchText) }
            }
            val (plain, expected) = fastest {
                songs.count {
                    it.title.contains(query, true) || it.artist.contains(query, true) ||
                        it.album.contains(query, true)
                }
            }
            assertEquals(script, expected, found)
            val line = "$script: ${now / 1_000_000.0} ms, plain ${plain / 1_000_000.0} ms"
            Log.i("SearchSpeed", line)
            if (now > plain) slower += line
        }
        assertEquals(emptyList<String>(), slower)
    }

    private companion object {
        const val ROUNDS = 15
    }
}
