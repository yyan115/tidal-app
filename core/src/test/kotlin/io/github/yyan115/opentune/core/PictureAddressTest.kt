package io.github.yyan115.opentune.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureAddressTest {
    @Test fun thePicturesOfTidalAndTheFilesOfThePhoneAreAllowed() {
        listOf(
            "https://resources.tidal.com/images/a/b/640x640.jpg",
            "https://images.tidal.com/im/example.jpg",
            "https://tidal.com/cover.jpg",
            "HTTPS://RESOURCES.TIDAL.COM/images/a.jpg",
            "file:///data/user/0/app/files/artwork/cover.jpg",
            "content://media/external/audio/albumart/1",
            "android.resource://io.github.yyan115.opentune/drawable/cover"
        ).forEach { assertTrue(it, PictureAddress.allowed(it)) }
    }

    @Test fun everyOtherAddressIsRefused() {
        listOf(
            "",
            "not an address",
            "https://example.com/x.jpg",
            "http://resources.tidal.com/images/a.jpg",
            "https://resources.tidal.com.example.com/a.jpg",
            "https://eviltidal.com/a.jpg",
            "https://resources.tidal.com@example.com/a.jpg",
            "https://example.com/resources.tidal.com/a.jpg",
            "https://example.com\\@resources.tidal.com@example.com/a.jpg",
            "ftp://resources.tidal.com/a.jpg",
            "//example.com/a.jpg",
            "data:image/png;base64,AAAA",
            "https://127.0.0.1/a.jpg"
        ).forEach { assertFalse(it, PictureAddress.allowed(it)) }
    }

    @Test fun thePhoneItselfIsToldFromEveryOtherServer() {
        listOf("http://localhost:8080/a.png", "http://127.0.0.1:5/a.png", "http://[::1]:5/a.png")
            .forEach { assertTrue(it, PictureAddress.ofThisPhone(it)) }
        listOf("https://example.com/a.png", "http://127.0.0.1.example.com/a.png", "localhost")
            .forEach { assertFalse(it, PictureAddress.ofThisPhone(it)) }
    }
}
