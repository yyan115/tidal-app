package io.github.yyan115.opentune.ui

/** How the message of the state is shown, and which one comes after it. */
data class MessageOrder(
    /** Whether the message waits until the listener can see the place where messages show. */
    val waits: Boolean = false,
    /** A message that waited when a newer one came, which is shown after that one. */
    val next: String? = null
)

/**
 * The state with [message] to show. A message that waits for the listener is not lost to the next
 * one: it is shown after it.
 */
internal fun AppState.saying(message: String, waits: Boolean = false) = when (message) {
    // It is there already, behind a newer one.
    order.next -> this

    else -> {
        val replaced = this.message.takeIf { order.waits && it != message }
        copy(message = message, order = MessageOrder(waits, next = replaced ?: order.next))
    }
}

/** The state after the message was shown. One that was put behind it comes next. */
internal fun AppState.said() =
    copy(message = order.next, order = MessageOrder(waits = order.next != null))
