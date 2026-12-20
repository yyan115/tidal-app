package io.github.yyan115.opentune.core

import io.github.yyan115.opentune.core.TidalLink.Type.ALBUM
import io.github.yyan115.opentune.core.TidalLink.Type.ARTIST
import io.github.yyan115.opentune.core.TidalLink.Type.MIX
import io.github.yyan115.opentune.core.TidalLink.Type.PLAYLIST
import io.github.yyan115.opentune.core.TidalLink.Type.TRACK
import io.github.yyan115.opentune.core.TidalLink.Type.VIDEO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TidalLinkTest {
    private val playlist = "36ea71a8-445e-41a4-82ab-6628c581535d"

    @Test fun readsEveryKindOfPage() {
        mapOf(
            "https://tidal.com/track/123/u" to TidalLink(TRACK, "123"),
            "https://tidal.com/browse/track/123" to TidalLink(TRACK, "123"),
            "https://tidal.com/track/123?u" to TidalLink(TRACK, "123"),
            "https://listen.tidal.com/album/55/track/123" to TidalLink(TRACK, "123"),
            "https://listen.tidal.com/album/55" to TidalLink(ALBUM, "55"),
            "https://tidal.com/browse/album/55/u" to TidalLink(ALBUM, "55"),
            "https://tidal.com/artist/77" to TidalLink(ARTIST, "77"),
            "https://tidal.com/browse/playlist/$playlist" to TidalLink(PLAYLIST, playlist),
            "https://listen.tidal.com/mix/00241a2b7c9e0d3f5a1b" to
                TidalLink(MIX, "00241a2b7c9e0d3f5a1b"),
            "https://tidal.com/video/900/u" to TidalLink(VIDEO, "900"),
            "https://www.tidal.com/track/123" to TidalLink(TRACK, "123"),
            "http://tidal.com/track/123" to TidalLink(TRACK, "123"),
            "  https://tidal.com/track/123  " to TidalLink(TRACK, "123")
        ).forEach { (address, link) -> assertEquals(address, link, TidalLink.parse(address)) }
    }

    @Test fun refusesEverythingElse() {
        listOf(
            "https://tidal.com/", "https://tidal.com/pricing", "https://tidal.com/track/",
            "https://tidal.com/track/abc", "https://tidal.com/playlist/123",
            "https://tidal.com.example.org/track/123", "https://example.org/track/123",
            "tidal://login/auth?code=1", "ftp://tidal.com/track/1",
            "https://tidal.com/track/1/2/3", "not a link", ""
        )
            .forEach { assertNull(it, TidalLink.parse(it)) }
    }
}
