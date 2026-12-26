package io.github.yyan115.opentune.core

/** Sends the changes of saved tracks that wait for the service. */
object FavoriteSync {
    /**
     * Sends each of [changes], a track id with whether the track is saved, while [active] holds.
     * [sent] runs after the service accepted a change, and [rejected] after it refused one for
     * good, with the answer of the service. A refused change does not stop the changes after it.
     * Any other failure, such as a lost connection, ends the upload with that failure, and the
     * changes that are left wait for the next upload.
     *
     * A change whose answer was lost waits too and is sent again, although the service may have
     * made it. That is no second change, because a track is saved or it is not. A track that the
     * service does not find was removed by the earlier try, so its removal counts as made.
     */
    suspend fun upload(
        changes: Map<String, Boolean>,
        active: () -> Boolean = { true },
        send: suspend (id: String, favorite: Boolean) -> Unit,
        sent: suspend (id: String, favorite: Boolean) -> Unit,
        rejected: suspend (id: String, favorite: Boolean, answer: ServiceException) -> Unit
    ) {
        for ((id, favorite) in changes) {
            if (!active()) return
            try {
                send(id, favorite)
            } catch (error: ServiceException) {
                //noinspection SilentCatch: a refusal goes to rejected with the answer of the service, and the app writes it to its log
                if (!error.refused) throw error
                if (favorite || error.status != 404) {
                    rejected(id, favorite, error)
                    continue
                }
            }
            sent(id, favorite)
        }
    }
}
