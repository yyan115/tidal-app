package io.github.yyan115.opentune.data

import io.github.yyan115.opentune.core.Session
import io.github.yyan115.opentune.core.SessionStore

/**
 * The account session of the app. It is read from [storage] once and then kept in memory. The
 * client of the service uses it on its threads and the screens sign in and out, so every call is
 * one step under one lock: the storage and the memory always hold the same session, and a session
 * that was cleared does not come back at the next start.
 */
internal class CachedSession(private val storage: Storage) : SessionStore {
    /** Where the session outlives the process. */
    interface Storage {
        /** What is stored, or null after a failure that can pass, when that is not known. */
        fun load(): Stored?
        fun save(session: Session)
        fun remove()
    }

    /** What the storage holds: a [session], or none. */
    class Stored(val session: Session?)

    private var loaded = false
    private var session: Session? = null

    @Synchronized
    override fun read(): Session? {
        if (!loaded) {
            // Without an answer of the storage the next call reads it again.
            session = (storage.load() ?: return null).session
            loaded = true
        }
        return session
    }

    @Synchronized
    override fun write(session: Session) {
        storage.save(session)
        this.session = session
        loaded = true
    }

    @Synchronized
    override fun clear() {
        storage.remove()
        session = null
        loaded = true
    }
}
