package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The output of the player holds one output for float samples and one for whole numbers of 16 bits,
 * and picks one for each stream. The rows are every combination of whether the phone passed the
 * check of the float output, whether the decoder was asked for float samples, and the encoding that
 * the stream has. The column is the output that gets the stream.
 */
@UnstableApi
@RunWith(Parameterized::class)
class OutputChoiceTest(private val row: String) {
    private class Calls : InvocationHandler {
        val names = mutableListOf<String>()
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            names += method.name
            return when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                else -> null
            }
        }
    }

    private val encodings = mapOf(
        "8-bit" to C.ENCODING_PCM_8BIT,
        "16-bit" to C.ENCODING_PCM_16BIT,
        "16-bit big-endian" to C.ENCODING_PCM_16BIT_BIG_ENDIAN,
        "24-bit" to C.ENCODING_PCM_24BIT,
        "24-bit big-endian" to C.ENCODING_PCM_24BIT_BIG_ENDIAN,
        "32-bit" to C.ENCODING_PCM_32BIT,
        "32-bit big-endian" to C.ENCODING_PCM_32BIT_BIG_ENDIAN,
        "float" to C.ENCODING_PCM_FLOAT
    )

    private fun sink(calls: Calls) = Proxy.newProxyInstance(
        AudioSink::class.java.classLoader,
        arrayOf(AudioSink::class.java),
        calls
    ) as AudioSink

    @Test fun theStreamGoesToTheOutputThatTheTableNames() {
        val (inputs, expected) = row.split("|").map(String::trim)
        val (policyName, expectFloat, encoding) = inputs.split(", ")
        val policy = OutputPolicyState().also { if (policyName == "blocked") it.block("size") }
        val float = Calls()
        val integer = Calls()
        val output = OutputSink(sink(float), sink(integer), policy)
        output.expectFloat(expectFloat == "yes")
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(encodings.getValue(encoding)).setChannelCount(2).setSampleRate(96_000)
            .build()
        output.configure(AudioSink.AudioSinkConfig.Builder(format).build())
        val chosen = when {
            "configure" in float.names -> "float"
            "configure" in integer.names -> "integer"
            else -> "none"
        }
        assertEquals(row, expected, chosen)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun rows(): List<Array<Any>> = listOf(
            // The check of the phone, a decoder asked for float, the encoding of the stream.
            "allowed, yes, 8-bit | float",
            "allowed, yes, 16-bit | float",
            "allowed, yes, 16-bit big-endian | float",
            "allowed, yes, 24-bit | float",
            "allowed, yes, 24-bit big-endian | float",
            "allowed, yes, 32-bit | float",
            "allowed, yes, 32-bit big-endian | float",
            "allowed, yes, float | float",
            "allowed, no, 8-bit | integer",
            "allowed, no, 16-bit | integer",
            "allowed, no, 16-bit big-endian | integer",
            "allowed, no, 24-bit | float",
            "allowed, no, 24-bit big-endian | float",
            "allowed, no, 32-bit | float",
            "allowed, no, 32-bit big-endian | float",
            "allowed, no, float | float",
            "blocked, yes, 8-bit | integer",
            "blocked, yes, 16-bit | integer",
            "blocked, yes, 16-bit big-endian | integer",
            "blocked, yes, 24-bit | integer",
            "blocked, yes, 24-bit big-endian | integer",
            "blocked, yes, 32-bit | integer",
            "blocked, yes, 32-bit big-endian | integer",
            "blocked, yes, float | integer",
            "blocked, no, 8-bit | integer",
            "blocked, no, 16-bit | integer",
            "blocked, no, 16-bit big-endian | integer",
            "blocked, no, 24-bit | integer",
            "blocked, no, 24-bit big-endian | integer",
            "blocked, no, 32-bit | integer",
            "blocked, no, 32-bit big-endian | integer",
            "blocked, no, float | integer"
        ).map { arrayOf<Any>(it) }
    }
}
