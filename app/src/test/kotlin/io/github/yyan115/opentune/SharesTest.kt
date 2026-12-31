package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Test

/** No order of events and no seed is lost between the classes that share a walk. */
@UnstableApi
class SharesTest {
    @Test fun everyPlaceIsTakenByOneClassInOnePart() {
        for (parts in 1..5) {
            for (place in 0..200) {
                val takers = (0 until SHARES).flatMap { share ->
                    (1..parts).filter { takesPlace(place, share, it, parts) }.map { share to it }
                }
                assertEquals("Place $place in $parts parts: $takers", 1, takers.size)
            }
        }
    }

    @Test fun theSharesOfAListAreTheWholeList() {
        val seeds = 0L until 100
        assertEquals(seeds.toList(), (0 until SHARES).flatMap { seeds.ofShare(it) }.sorted())
    }

    @Test fun aSeedAloneRunsInTheClassThatHasItInTheWholeRun() {
        val seeds = 0L until 100
        for (seed in seeds) {
            val takers = (0 until SHARES).filter { listOf(seed).ofShare(it).isNotEmpty() }
            val expected = (0 until SHARES).filter { seed in seeds.ofShare(it) }
            assertEquals("Seed $seed", expected, takers)
        }
    }

    @Test fun theClassesOfEveryWalkHaveAllShares() {
        val walks = listOf(
            listOf(PlayerWalkTest().share, PlayerWalkSecondTest().share),
            listOf(OutputWalkTest().share, OutputWalkSecondTest().share),
            listOf(ConnectionWalkTest().share, ConnectionWalkSecondTest().share),
            listOf(PlayerRandomRunsTest().share, PlayerRandomRunsSecondTest().share),
            listOf(DamagedLibraryFaultsTest().share, DamagedLibrarySecondFaultsTest().share),
            listOf(HealthyLibraryOrdersTest().share, HealthyLibrarySecondOrdersTest().share)
        )
        for (shares in walks) assertEquals((0 until SHARES).toList(), shares)
    }
}
