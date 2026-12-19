package io.github.yyan115.opentune

import io.github.yyan115.opentune.playback.NotificationNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationNumberTest {
    @Test fun aNumberComesBackOnlyAfterAHundredNotifications() {
        val number = NotificationNumber()
        val given = (1..250).map { number.current.also { number.next() } }
        given.windowed(100).forEach { assertEquals(100, it.toSet().size) }
        assertEquals(NotificationNumber.FIRST, given.first())
        assertEquals(given[0], given[100])
    }

    @Test fun theNumbersStayClearOfTheNotificationOfTheDownloads() {
        assertTrue(2100 !in NotificationNumber.FIRST..NotificationNumber.LAST)
    }
}
