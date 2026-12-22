package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareLinkTest {
    @Test fun aTrackIsSharedWithTheLinkThatOpensOnOtherServices() {
        assertEquals("https://tidal.com/track/112706877/u", ShareLink.track("112706877"))
    }
}
