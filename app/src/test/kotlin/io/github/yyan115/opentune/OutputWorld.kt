package io.github.yyan115.opentune

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import io.github.yyan115.opentune.playback.OutputPolicyState
import io.github.yyan115.opentune.playback.OutputSink
import java.lang.reflect.Field
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The events that the player, the outputs and the phone send to the output of the player. */
enum class SinkEvent(val label: String, val tabled: Boolean = true) {
    /** A stream of 16 bits, with no float samples asked from the decoder. */
    CFG16("cfg16"),

    /** A stream of float samples, as the decoder returns them for a song of more than 16 bits. */
    CFG_FLOAT("cfgF"),

    /** A stream of 24-bit whole numbers that no decoder produced, such as a WAV file. */
    CFG24("cfg24"),
    PLAY("play"),
    PAUSE("pause"),

    /** A stream of 16 bits for which the decoder was asked for float samples. */
    CFG_LIE("cfgLie", false),

    /** A stream of 24-bit songs that the phone returns with 16 bits, as a marked phone does. */
    REDUCED("cfg16of24", false),

    /** A valid buffer, which the output takes. */
    DATA("data"),

    /** A valid buffer while the output takes nothing. */
    DATA_FULL("dataFull"),

    /** A buffer with half the bytes of a buffer of float samples, as a stream of 16 bits has. */
    HALF("half", false),

    /** A buffer of float samples that cannot be valid. */
    BAD("bad"),
    FLUSH("flush"),

    /** The player says that the time jumps before the next buffer. */
    JUMP("jump"),

    /** The player hands over the last buffer of the stream. */
    END("end"),
    RESET("reset"),

    /** The player does its work and has no buffer to hand over. */
    PASS("pass"),

    /** The check of the phone fails for another reason, so the phone is marked for 16 bits. */
    BLOCK("block"),

    /** Every output has played what it took. */
    DRAIN("drain");

    companion object {
        fun of(label: String) = entries.first { it.label == label }
    }
}

/**
 * An audio output that writes down what it is told. It takes a buffer unless [refuse] is set, and
 * with [retain] it keeps what it took as unplayed data until [drain].
 */
@UnstableApi
class FakeOutput(
    val name: String,
    private val retain: Boolean,
    private val blocked: () -> Boolean,
    private val reduced: (name: String, encoding: Int) -> Boolean,
    private val opened: () -> Unit,
    private val delivered: (String, Int) -> Unit
) : ForwardingAudioSink(NOTHING) {
    var told = false
        private set
    var refuse = false
    var failToOpen = false
    private var pending = 0L
    private var ended = false
    private var configured = false

    /** What is wrong with the way that the output was used, one text for each fault. */
    val faults = mutableListOf<String>()
    val encodings = mutableListOf<Int>()

    fun drain() {
        pending = 0
    }

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        if (failToOpen) throw AudioSink.ConfigurationException("no output", audioSinkConfig.format)
        opened()
        val encoding = audioSinkConfig.format.pcmEncoding
        encodings += encoding
        configured = true
        ended = false
        if (name == "integer" && encoding != C.ENCODING_PCM_16BIT && !blocked()) {
            faults += "A stream of more than 16 bits reached the integer output"
        }
        if (reduced(name, encoding)) {
            faults += "A song of more than 16 bits reached the $name output with 16 bits"
        }
    }

    override fun play() {
        if (told) faults += "The $name output was told to play twice"
        told = true
    }

    override fun pause() {
        told = false
    }

    override fun flush() {
        pending = 0
        ended = false
    }

    override fun reset() {
        flush()
        told = false
        configured = false
    }

    override fun handleDiscontinuity() {}

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (!configured) faults += "The $name output got a buffer before it was configured"
        if (refuse) return false
        val id = (presentationTimeUs / SinkWorld.STEP_US).toInt()
        val first = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).float
        if (first != SinkWorld.marker(id) && !first.isNaN()) {
            faults += "The $name output got the wrong samples for buffer $id"
        }
        delivered(name, id)
        if (retain) pending += buffer.remaining()
        buffer.position(buffer.limit())
        return true
    }

    override fun playToEndOfStream() {
        ended = true
    }

    override fun hasPendingData() = pending > 0

    override fun isEnded() = ended && pending == 0L

    private companion object {
        val NOTHING = Proxy.newProxyInstance(
            AudioSink::class.java.classLoader,
            arrayOf(AudioSink::class.java)
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                else -> null
            }
        } as AudioSink
    }
}

/**
 * The state of an [OutputSink] as the tables name it: the output of the stream (i for the 16-bit
 * output, f for the float output), then the phase, and a "!" for a phone that is marked for 16
 * bits. The phases are:
 * - none: no stream was configured since the start or the last reset.
 * - open: a stream plays and nothing is held back.
 * - full: the output did not take a buffer, which is held.
 * - c1, c2, c3: the check of the decoder needs this many more buffers before it decides.
 * - drop: the check failed, and what the decoder returns is dropped.
 * - w16, wF, w24: the next stream waits for the held buffers, with the kind of the next stream.
 * - v16, vF, v24: the next stream waits, and nothing is held.
 */
@UnstableApi
class SinkProbe(private val sink: OutputSink, private val float: FakeOutput) {
    val route get() = if (current.of(sink) === float) 'f' else 'i'
    val dropping get() = droppingField.of(sink)
    val held get() = heldField.of(sink)
    val waiting get() = waitingField.of(sink)

    /** The numbers of the buffers that the output holds. */
    fun heldNumbers(): List<Int> = held.map {
        (presentationUs.of(it!!) / SinkWorld.STEP_US).toInt()
    }

    private fun need(): Int {
        val check = guard.of(sink)!!
        return (2 - good.of(check)) + if (lastBytes.of(check) < 0) 1 else 0
    }

    private fun target(): String {
        val next = waiting!!
        val encoding = config.of(next).format.pcmEncoding
        return when {
            floatExpected.of(next) -> "F"
            encoding == C.ENCODING_PCM_16BIT -> "16"
            else -> "24"
        }
    }

    fun phase(configured: Boolean): String = when {
        waiting != null -> (if (held.isEmpty()) "v" else "w") + target()
        dropping -> "drop"
        guard.of(sink) != null && verdict.of(sink).toString() == "Pending" -> "c" + need()
        held.isNotEmpty() -> "full"
        !configured -> "none"
        else -> "open"
    }

    /**
     * A private field of a class of the output. The walks read it millions of times, so it is
     * looked up once.
     */
    private class Hidden<T>(private val name: String) {
        private var field: Field? = null

        @Suppress("UNCHECKED_CAST")
        fun of(owner: Any): T {
            val known = field ?: owner.javaClass.getDeclaredField(name).also {
                it.isAccessible = true
                field = it
            }
            return known.get(owner) as T
        }
    }

    private companion object {
        val current = Hidden<Any>("current")
        val droppingField = Hidden<Boolean>("dropping")
        val heldField = Hidden<ArrayDeque<*>>("held")
        val waitingField = Hidden<Any?>("waiting")
        val guard = Hidden<Any?>("guard")
        val verdict = Hidden<Any>("verdict")
        val presentationUs = Hidden<Long>("presentationUs")
        val good = Hidden<Int>("good")
        val lastBytes = Hidden<Int>("lastBytes")
        val config = Hidden<AudioSink.AudioSinkConfig>("config")
        val floatExpected = Hidden<Boolean>("floatExpected")
    }
}

/**
 * An [OutputSink] with two [FakeOutput]s, driven by [SinkEvent]s, and the rules that hold after
 * every one of them.
 */
@UnstableApi
class SinkWorld(private val retain: Boolean = false, private val refuseReduced: Boolean = false) {
    val policy = OutputPolicyState()
    private val deliveries = mutableListOf<Pair<String, Int>>()
    private val faultsFound = mutableListOf<String>()
    private var latestBits = 16
    private val reduced = { name: String, encoding: Int ->
        refuseReduced && latestBits > 16 && (name == "integer" || encoding == C.ENCODING_PCM_16BIT)
    }
    val float =
        FakeOutput("float", retain, { !policy.floatAllowed }, reduced, ::opened, ::delivered)
    val integer =
        FakeOutput("integer", retain, { !policy.floatAllowed }, reduced, ::opened, ::delivered)

    // The service turns down a song of more than 16 bits that reaches a bit-perfect connection
    // with 16.
    val sink = OutputSink(float, integer, policy) { _, _ ->
        if (refuseReduced) IllegalStateException("reduced") else null
    }
    private val probe = SinkProbe(sink, float)

    /** Whether the player told the output to play, by the last of play, pause and reset. */
    var told = false
        private set
    private var configured = false
    private var nextBuffer = 0
    private var lastDelivered = -1

    /** Whether the check of the decoder failed for the stream that the output holds. */
    private var failed = false

    /** The buffers that the output took over and has not lost on purpose, with their output. */
    private val accepted = LinkedHashMap<Int, String>()
    private val delivered = HashSet<Int>()
    val trace = mutableListOf<String>()

    /** The error that the last event ended with. */
    var thrown: Exception? = null
        private set
    private var broken = false

    /**
     * An output opens for a new stream. A stream that waits for the end of the one before it opens
     * later than the player configured it, and until then a failed check belongs to the one before.
     */
    private fun opened() {
        failed = false
    }

    private fun delivered(output: String, number: Int) {
        if (number <= lastDelivered) {
            faultsFound += "Order of buffers: buffer $number came after buffer $lastDelivered"
        }
        lastDelivered = number
        if (failed) {
            faultsFound += "Failed stream: buffer $number of a stream that failed the check " +
                "reached $output"
        }
        val expected = accepted[number]
        if (expected != null && expected != output) {
            faultsFound += "Route of a buffer: buffer $number went to $output, not $expected"
        }
        delivered += number
    }

    /** The state of the output as the tables name it. */
    fun state(): String {
        val phase = probe.phase(configured)
        val blocked = !policy.floatAllowed && phase != "drop"
        return "${probe.route}.$phase" + if (blocked) "!" else ""
    }

    /** Whether the caller can send [event] in this state. */
    fun sendable(event: SinkEvent): Boolean = when {
        // The player stops at an error of the output, and only flushes and resets it after that.
        broken -> event == SinkEvent.FLUSH || event == SinkEvent.RESET || event == SinkEvent.PAUSE

        else -> sendableAfterStart(event)
    }

    private fun sendableAfterStart(event: SinkEvent): Boolean = when (event) {
        SinkEvent.PLAY -> !told
        SinkEvent.DATA, SinkEvent.DATA_FULL, SinkEvent.BAD, SinkEvent.HALF -> configured
        else -> true
    }

    /** Whether [event] changes anything, so that an order leaves out the events that do not. */
    fun useful(event: SinkEvent): Boolean = when (event) {
        SinkEvent.DRAIN -> float.hasPendingData() || integer.hasPendingData()
        SinkEvent.BLOCK -> policy.floatAllowed
        SinkEvent.PASS -> probe.held.isNotEmpty()
        else -> true
    }

    private fun buffer(number: Int, valid: Boolean, bytes: Int): ByteBuffer {
        val data = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until bytes / 4) {
            data.putFloat(
                if (!valid) {
                    Float.NaN
                } else if (i == 0) {
                    marker(number)
                } else {
                    0.25f
                }
            )
        }
        data.flip()
        return data
    }

    private fun configure(encoding: Int, floatSamples: Boolean, bits: Int = 24) {
        configured = true
        latestBits = bits
        sink.expectSourceBits(bits)
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(encoding).setChannelCount(2).setSampleRate(RATE).build()
        sink.expectFloat(floatSamples)
        sink.configure(AudioSink.AudioSinkConfig.Builder(format).build())
    }

    private fun offer(valid: Boolean, refuse: Boolean, bytes: Int = BYTES) {
        val number = nextBuffer
        float.refuse = refuse
        integer.refuse = refuse
        val taken = sink.handleBuffer(buffer(number, valid, bytes), number * STEP_US, 1)
        float.refuse = false
        integer.refuse = false
        if (!taken) return
        nextBuffer++
        // A buffer that the check of the decoder dropped is not lost.
        if (probe.dropping) {
            accepted.clear()
            failed = true
        } else {
            accepted[number] = if (probe.route == 'f') "float" else "integer"
        }
    }

    private fun apply(event: SinkEvent) {
        when (event) {
            SinkEvent.CFG16 -> configure(C.ENCODING_PCM_16BIT, false, bits = 16)

            SinkEvent.REDUCED -> configure(C.ENCODING_PCM_16BIT, false)

            SinkEvent.CFG_FLOAT -> configure(C.ENCODING_PCM_FLOAT, true)

            SinkEvent.CFG24 -> configure(C.ENCODING_PCM_24BIT, false)

            SinkEvent.CFG_LIE -> configure(C.ENCODING_PCM_16BIT, true)

            SinkEvent.HALF -> offer(valid = true, refuse = false, bytes = BYTES / 2)

            SinkEvent.PLAY -> {
                told = true
                sink.play()
            }

            SinkEvent.PAUSE -> {
                told = false
                sink.pause()
            }

            SinkEvent.DATA -> offer(valid = true, refuse = false)

            SinkEvent.DATA_FULL -> offer(valid = true, refuse = true)

            SinkEvent.BAD -> offer(valid = false, refuse = false)

            SinkEvent.FLUSH -> {
                sink.flush()
                accepted.clear()
            }

            SinkEvent.JUMP -> sink.handleDiscontinuity()

            SinkEvent.END -> sink.playToEndOfStream()

            SinkEvent.RESET -> {
                sink.reset()
                told = false
                configured = false
                failed = false
                accepted.clear()
            }

            SinkEvent.PASS -> sink.deliverWaiting()

            SinkEvent.BLOCK -> policy.block("test")

            SinkEvent.DRAIN -> {
                float.drain()
                integer.drain()
            }
        }
    }

    /** Sends [event], and returns what is wrong afterwards, one text for each fault. */
    fun step(event: SinkEvent): List<String> {
        trace += event.label
        thrown = null
        if (event == SinkEvent.RESET) broken = false
        try {
            apply(event)
        } catch (error: AudioSink.WriteException) {
            //noinspection SilentCatch: the test reads the error in thrown
            thrown = error
        } catch (error: AudioSink.InitializationException) {
            //noinspection SilentCatch: the test reads the error in thrown
            thrown = error
        } catch (error: AudioSink.ConfigurationException) {
            //noinspection SilentCatch: the test reads the error in thrown
            thrown = error
        }
        broken = broken || thrown != null
        return faults()
    }

    private fun faults(): List<String> {
        val found = faultsFound + float.faults + integer.faults
        val current = if (probe.route == 'f') float else integer
        val more = when {
            float.told && integer.told ->
                "More than one output plays: the float output and the integer output"

            told && !current.told ->
                "The player plays, and the ${current.name} output of the stream does not"

            !told && (float.told || integer.told) -> "An output plays while the player is paused"

            else -> null
        }
        val undelivered = accepted.keys.count { it !in delivered }
        val loss = if (undelivered == 0 && probe.held.isEmpty()) {
            null
        } else {
            val lost = accepted.keys.filter { it !in delivered }.toSet()
            val held = probe.heldNumbers().toSet()
            if (lost == held) {
                null
            } else {
                "Lost buffers: not delivered ${lost.sorted()}, held ${held.sorted()}"
            }
        }
        return if (found.isEmpty() && more == null && loss == null) {
            emptyList()
        } else {
            found + listOfNotNull(more, loss)
        }
    }

    companion object {
        const val STEP_US = 4_000L
        const val RATE = 16_000
        private const val BYTES = 512

        /** The first sample of a buffer, which tells the buffer. */
        fun marker(number: Int) = 0.01f * (number % 100)
    }
}
