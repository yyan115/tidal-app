package io.github.yyan115.opentune.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareLinkTest {
    @Test fun aTrackIsSharedWithTheLinkThatOpensOnOtherServices() {
        assertEquals("https://tidal.com/track/3029402/u", ShareLink.track("3029402"))
    }
}
