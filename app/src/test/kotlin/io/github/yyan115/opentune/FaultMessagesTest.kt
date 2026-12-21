package io.github.yyan115.opentune

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.ServiceException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The text that the listener reads for each fault of the network. A lost connection, a busy
 * service, a limit of the rate and an answer that cannot be read each have a text of their own, and
 * none of them is the text for an error that nobody foresaw.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
class FaultMessagesTest {
    private val app get() = ApplicationProvider.getApplicationContext<OpenTuneApp>()
    private val lost = listOf(
        ConnectException("Connection refused"),
        IOException("unexpected end of stream"),
        java.net.ProtocolException("unexpected end of stream"),
        SocketTimeoutException("timeout")
    )

    @Test fun everyLostConnectionIsToldAsALostConnection() {
        for (error in lost) {
            assertEquals(app.getString(R.string.error_connection), app.problemText(error))
        }
    }

    @Test fun aStatusAndAnUnreadableAnswerHaveTextsOfTheirOwn() {
        val server = app.problemText(ServiceException(500, "x", Problem.HTTP_SERVER))
        val limit = app.problemText(ServiceException(429, "x", Problem.HTTP_RATE_LIMIT))
        val unreadable = app.problemText(ServiceException(502, "x", Problem.UNREADABLE_RESPONSE))
        val texts = setOf(server, limit, unreadable, app.getString(R.string.error_connection))
        assertEquals(4, texts.size)
        assertTrue(app.getString(R.string.error_generic) !in texts)
    }

    @Test fun aDownloadThatBrokeOffIsToldAsInterruptedAndNeverAsFailedToSave() {
        for (error in lost) {
            val text = app.downloadErrorText(downloadErrorCode(error))
            assertEquals(app.getString(R.string.download_error_interrupted), text)
            assertNotEquals(app.getString(R.string.download_error_save), text)
        }
    }
}
