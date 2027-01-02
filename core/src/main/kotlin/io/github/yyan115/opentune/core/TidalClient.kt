package io.github.yyan115.opentune.core

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

interface SessionStore {
    fun read(): Session?
    fun write(session: Session)
    fun clear()
}

data class ClientIdentity(val id: String, val secret: String) {
    override fun toString() = "ClientIdentity(configured=${id.isNotBlank()})"
}

class TidalClient(
    private val identity: () -> ClientIdentity,
    private val sessions: SessionStore,
    private val http: OkHttpClient = AppHttp.builder().build(),
    private val apiBase: String = "https://api.tidal.com/v1/",
    private val authBase: String = "https://auth.tidal.com/v1/oauth2/",
    private val apiBaseV2: String = "https://api.tidal.com/v2/",
    /** The language and region for the text that TIDAL writes, such as `en_US`. */
    private val locale: () -> String = { "en_US" },
    /**
     * The time that a whole call may take, from its request to the last byte of its answer. The
     * timeout of a read counts each read alone, so that an answer that arrives a sign at a time
     * never ends without it. It belongs to the calls of this client, and the other users of [http]
     * keep theirs.
     */
    private val callTimeoutMillis: Long = CALL_TIMEOUT_MILLIS
) {
    private val refreshLock = Mutex()
    private val generation = AtomicLong()
    private val accountLock = Any()
    private val etags = ConcurrentHashMap<String, String>()

    /** The requests that wait for their answer, so that a sign-out can end them. */
    private val waiting = ConcurrentHashMap.newKeySet<Call>()
    val signedIn get() = sessions.read() != null
    val accountId get() = sessions.read()?.userId.orEmpty()

    /**
     * Called after a request of this client changed a list of the library, so that the app can tell
     * its own changes from changes made elsewhere.
     */
    @Volatile var onLibraryWritten: ((LibraryList) -> Unit)? = null

    /**
     * Called with the number of an account before its session is stored, so that the app can forget
     * what another listener left on the device.
     */
    @Volatile var beforeSignIn: (suspend (account: String) -> Unit)? = null

    /** Called once the session of a sign-in is stored, so that what waited for it can go on. */
    @Volatile var afterSignIn: (() -> Unit)? = null

    /** Told what kind of entry of a list is left out, because it has no number. */
    @Volatile var onLeftOut: ((kind: String) -> Unit)? = null

    private val expired = MutableStateFlow(false)

    /**
     * Whether TIDAL has ended the stored session, so that only a new sign-in brings it back.
     * The session stays stored, and with it everything of its account on the device.
     */
    val sessionExpired: StateFlow<Boolean> = expired

    /**
     * Called when a change was sent and nobody can say whether TIDAL made it: its answer was lost,
     * cannot be read or comes from a server that is down. The change is not sent again, so the app
     * looks at what TIDAL holds. It runs in the coroutine that made the change, before the failure
     * reaches that one.
     */
    @Volatile var onChangeUnconfirmed: (suspend () -> Unit)? = null

    fun beginPkce(): PkceLogin {
        fun random(size: Int): String =
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteArray(size).also { java.security.SecureRandom().nextBytes(it) }
            )
        val verifier = random(32)
        val state = random(24)
        val unique = random(16)
        val challenge = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            java.security.MessageDigest.getInstance(
                "SHA-256"
            ).digest(verifier.toByteArray(Charsets.US_ASCII))
        )
        val url = "https://login.tidal.com/authorize".toHttpUrl().newBuilder().apply {
            mapOf(
                "response_type" to "code", "redirect_uri" to PKCE_REDIRECT,
                "client_id" to identity().id,
                "lang" to "EN", "appMode" to "android", "client_unique_key" to unique,
                "code_challenge" to challenge, "code_challenge_method" to "S256",
                "restrict_signup" to "true",
                "scope" to "r_usr w_usr", "state" to state
            ).forEach { (k, v) ->
                addQueryParameter(k, v)
            }
        }.build()
        return PkceLogin(
            url.toString(),
            verifier,
            state,
            unique,
            System.currentTimeMillis() + 15 * 60_000
        )
    }

    suspend fun completePkce(login: PkceLogin, redirect: String) {
        if (System.currentTimeMillis() >= login.expiresAt) {
            throw ServiceException(
                401,
                "This sign-in expired. Start again.",
                Problem.SIGN_IN_EXPIRED
            )
        }
        val expectedRedirect = login.authorizationUrl.toHttpUrl().queryParameter(
            "redirect_uri"
        ).orEmpty()
        if (!SignInCallback.matches(redirect, expectedRedirect)) {
            throw ServiceException(
                400,
                "This is not a TIDAL sign-in callback.",
                Problem.SIGN_IN_WRONG_CALLBACK
            )
        }
        val parameters = SignInCallback.parameters(redirect)
        val returnedState = parameters["state"]?.singleOrNull().orEmpty()
        if (!java.security.MessageDigest.isEqual(
                login.state.toByteArray(),
                returnedState.toByteArray()
            )
        ) {
            throw ServiceException(
                400,
                "This response belongs to a different sign-in. Start again.",
                Problem.SIGN_IN_OTHER_ATTEMPT
            )
        }
        if (parameters.containsKey("error")) {
            throw ServiceException(
                401,
                "Sign-in was cancelled or declined on TIDAL. Start a new sign-in.",
                Problem.SIGN_IN_DECLINED
            )
        }
        val code = parameters["code"]?.singleOrNull()?.takeIf(String::isNotBlank)
            ?: throw ServiceException(
                400,
                "TIDAL did not return an authorization code.",
                Problem.SIGN_IN_NO_CODE
            )
        val expectedGeneration = generation.get()
        val response = try {
            withContext(Dispatchers.IO) {
                form(
                    "token",
                    mapOf(
                        "code" to code,
                        "client_id" to identity().id,
                        "grant_type" to "authorization_code",
                        "redirect_uri" to expectedRedirect,
                        "scope" to "r_usr w_usr",
                        "code_verifier" to login.verifier,
                        "client_unique_key" to login.uniqueKey
                    ),
                    expectedGeneration
                )
            }
        } catch (error: OAuthException) {
            when (error.code) {
                "invalid_grant", "expired_token" -> throw ServiceException(
                    401,
                    "This sign-in expired or was already used. Start a new sign-in.",
                    Problem.SIGN_IN_USED,
                    error
                )

                "invalid_client", "unauthorized_client" -> throw ServiceException(
                    401,
                    "TIDAL rejected this app's sign-in configuration. Update OpenTune and try again.",
                    Problem.SIGN_IN_CONFIG_REJECTED,
                    error
                )

                else -> throw ServiceException(
                    401,
                    "TIDAL could not finish sign-in. Start a new sign-in and try again.",
                    Problem.SIGN_IN_FAILED,
                    error
                )
            }
        }
        authenticate(response, expectedGeneration)
    }

    suspend fun search(query: String): SearchResult {
        if (query.isBlank()) return SearchResult()
        val data = request(
            "search",
            mapOf(
                "query" to query,
                "types" to "TRACKS,ALBUMS,ARTISTS,PLAYLISTS,VIDEOS",
                "limit" to "50"
            )
        )
        fun collection(key: String) = data.optJSONObject(key)?.let(JsonCodec::items).orEmpty()
        val top = data.optJSONObject("topHit")
        val topValue = top?.optJSONObject("value")
        val topType = top?.optString("type").orEmpty()
        return SearchResult(
            songs(collection("tracks")),
            releases(collection("albums"), ReleaseType.ALBUM),
            releases(collection("artists"), ReleaseType.ARTIST),
            releases(collection("playlists"), ReleaseType.PLAYLIST),
            releases(collection("videos"), ReleaseType.VIDEO),
            topRelease = when (topType) {
                "ARTISTS" -> topValue?.let { release(it, ReleaseType.ARTIST) }
                "ALBUMS" -> topValue?.let { release(it, ReleaseType.ALBUM) }
                "PLAYLISTS" -> topValue?.let { JsonCodec.release(it, ReleaseType.PLAYLIST) }
                "VIDEOS" -> topValue?.let { JsonCodec.release(it, ReleaseType.VIDEO) }
                else -> null
            }?.takeIf { it.id.isNotBlank() },
            topTrack = if (topType == "TRACKS") topValue?.let(::song) else null,
            query = query
        )
    }

    /**
     * One page of a list, with the number of items in the whole list, or -1 when the service does
     * not give it. [sent] counts the entries of the page, also those that are left out.
     */
    private class Page<T>(val items: List<T>, val total: Int, val sent: Int)

    private fun <T> page(value: JSONObject, read: (JSONObject) -> T?): Page<T & Any> = Page(
        JsonCodec.items(value).mapNotNull(read),
        value.optInt("totalNumberOfItems", -1),
        rows(value)
    )

    /** The entries of a folder that a row should come of: all but those of another kind. */
    private fun folderRows(value: JSONObject): Int {
        val array = value.optJSONArray("items") ?: return 0
        return (0 until array.length()).count { index ->
            val kind = array.optJSONObject(index)?.optString("itemType").orEmpty()
            kind.isEmpty() || kind == "FOLDER" || kind == "PLAYLIST"
        }
    }

    /** The entries that a page holds, also those that are no object. */
    private fun rows(value: JSONObject) = value.optJSONArray("items")?.length() ?: 0

    /**
     * The song of an entry of a list. An entry without its number is left out, because nothing can
     * be done with it, and the rest of the list stands.
     */
    private fun song(item: JSONObject): Track? = if (item.isNull("id")) {
        onLeftOut?.invoke("song")
        null
    } else {
        JsonCodec.track(item)
    }

    private fun songs(items: List<JSONObject>): List<Track> = items.mapNotNull(::song)

    /** The release of an entry of a list, or null for one without its number. */
    private fun release(item: JSONObject, type: ReleaseType): Release? =
        JsonCodec.release(item, type).takeIf { it.id.isNotBlank() }
            ?: null.also { onLeftOut?.invoke(type.name.lowercase()) }

    /** The releases of a result, each one once: a list on the screen is keyed by them. */
    private fun releases(items: List<JSONObject>, type: ReleaseType): List<Release> =
        items.mapNotNull { release(it, type) }.distinctBy(Release::id)

    // A saved track keeps the time it was saved, which names the parts of the list in the order of
    // that time.
    private suspend fun favoritesPage(offset: Int): Page<Track> {
        val value = request(
            "users/${userId()}/favorites/tracks",
            mapOf(
                "limit" to "100",
                "offset" to "$offset",
                "order" to "DATE",
                "orderDirection" to "DESC"
            )
        )
        val entries = JsonCodec.entries(value)
        return Page(
            entries.mapNotNull { (entry, item) ->
                song(item)?.copy(addedAt = JsonCodec.time(entry.optString("created")))
            },
            value.optInt("totalNumberOfItems", -1),
            rows(value)
        )
    }

    private suspend fun favoriteAlbumsPage(offset: Int) = page(
        request(
            "users/${userId()}/favorites/albums",
            mapOf("limit" to "100", "offset" to "$offset")
        )
    ) { release(it, ReleaseType.ALBUM) }

    private suspend fun playlistsPage(offset: Int) = page(
        request(
            "users/${userId()}/playlistsAndFavoritePlaylists",
            mapOf("limit" to "50", "offset" to "$offset")
        )
    ) {
        release(it.optJSONObject("playlist") ?: it, ReleaseType.PLAYLIST)
    }

    suspend fun favorites(offset: Int = 0): List<Track> = favoritesPage(offset).items
    suspend fun favoriteAlbums(offset: Int = 0): List<Release> = favoriteAlbumsPage(offset).items
    suspend fun playlists(offset: Int = 0): List<Release> = playlistsPage(offset).items

    suspend fun tracks(release: Release, offset: Int = 0): List<Track> =
        tracksPage(release, offset).items

    private suspend fun tracksPage(release: Release, offset: Int): Page<Track> {
        val path = when (release.type) {
            ReleaseType.ALBUM -> "albums/${release.id}/tracks"

            ReleaseType.PLAYLIST -> "playlists/${release.id}/items"

            ReleaseType.ARTIST -> "artists/${release.id}/toptracks"

            ReleaseType.MIX -> "mixes/${release.id}/items"

            ReleaseType.VIDEO, ReleaseType.FOLDER -> throw IllegalArgumentException(
                "This item has no track list."
            )
        }
        return page(request(path, mapOf("limit" to "100", "offset" to "$offset")), ::song)
    }

    suspend fun allTracks(release: Release, onGap: () -> Unit = {}): List<Track> =
        allPages(onGap = onGap) { tracksPage(release, it) }

    /**
     * One item of each list of the library, to see whether the library changed elsewhere. Each
     * answer is a few hundred bytes, and the lists are not loaded. The first playlist carries the
     * time of its last change, so that a rename or an edit of that playlist in another app counts
     * too. A change of another playlist shows when the number of playlists changes, or when the
     * listener refreshes the library by hand. [lists] limits the probe to some lists.
     */
    suspend fun probeLibrary(
        lists: Set<LibraryList> = LibraryList.entries.toSet()
    ): Map<LibraryList, ListProbe> {
        val user = userId()
        fun probe(value: JSONObject): ListProbe {
            val first = JsonCodec.items(value).firstOrNull()?.let {
                it.optJSONObject("playlist")
                    ?: it
            }
            val id = first?.let { it.optString("uuid").ifBlank { it.optString("id") } }.orEmpty()
            val changed = first?.optString("lastUpdated").orEmpty().let {
                if (it.isBlank()) "" else "@$it"
            }
            return ListProbe(value.optInt("totalNumberOfItems", -1), id + changed)
        }
        return LibraryList.entries.filter { it in lists }.associateWith { list ->
            when (list) {
                LibraryList.Favorites -> probe(
                    request(
                        "users/$user/favorites/tracks",
                        mapOf("limit" to "1", "order" to "DATE", "orderDirection" to "DESC")
                    )
                )

                LibraryList.Albums -> probe(
                    request("users/$user/favorites/albums", mapOf("limit" to "1"))
                )

                LibraryList.Artists -> probe(
                    request("users/$user/favorites/artists", mapOf("limit" to "1"))
                )

                LibraryList.Playlists -> probe(
                    request("users/$user/playlistsAndFavoritePlaylists", mapOf("limit" to "1"))
                )
            }
        }
    }

    // Each of these calls onGap when an entry is left out, so that nobody takes the list as whole.
    suspend fun allFavorites(onGap: () -> Unit = {}): List<Track> =
        allPages(key = Track::id, onGap = onGap, page = ::favoritesPage)
    suspend fun allFavoriteAlbums(onGap: () -> Unit = {}): List<Release> =
        allPages(key = Release::id, onGap = onGap, page = ::favoriteAlbumsPage)
    suspend fun allPlaylists(onGap: () -> Unit = {}): List<Release> =
        allPages(50, Release::id, onGap, ::playlistsPage)

    /**
     * Reads a list page after page. A page can hold fewer items than were asked for, because the
     * service leaves out items that are not available. The end of the list is therefore told by the
     * count that the service gives. Without a count, a page that is not full is the last one. An
     * item that is added to the list while it loads moves every later item down by one, so the last
     * item of a page comes again on the next page. [key] names an item, and an item that came
     * before is left out, because a list on the screen is keyed by it and a repeat would stop the
     * app. A playlist may hold the same track twice, so the lists of tracks of a release are loaded
     * without a key.
     */
    private suspend fun <T> allPages(
        pageSize: Int = 100,
        key: ((T) -> Any)? = null,
        onGap: () -> Unit = {},
        page: suspend (Int) -> Page<T>
    ): List<T> {
        val result = mutableListOf<T>()
        val seen = HashSet<Any>()
        var empty = 0
        var total = -1
        // A wrong count would ask for pages without end. No list of TIDAL has more pages than this,
        // and a long row of pages with nothing new ends the list as well.
        for (number in 0 until MAX_PAGES) {
            currentCoroutineContext().ensureActive()
            val offset = number * pageSize
            val next = page(offset)
            if (next.sent > next.items.size) onGap()
            // A list whose number of items changed between two parts moved them, and an item at
            // the end of a part can have been passed over.
            if (total >= 0 && next.total >= 0 && next.total != total) onGap()
            if (next.total >= 0) total = next.total
            val before = result.size
            next.items.filterTo(result) { key == null || seen.add(key(it)) }
            empty = if (result.size == before) empty + 1 else 0
            val last = if (next.total >= 0) {
                next.total - offset <= pageSize
            } else {
                next.sent < pageSize
            }
            if (last || empty == MAX_EMPTY_PAGES) break
        }
        return result
    }

    suspend fun artistAlbums(id: String): List<Release> = allPages(key = Release::id) { offset ->
        page(request("artists/$id/albums", mapOf("limit" to "100", "offset" to "$offset"))) {
            release(it, ReleaseType.ALBUM)
        }
    }

    suspend fun stream(id: String, quality: AudioQuality): StreamInfo {
        val stream = StreamManifest.parse(
            request(
                "tracks/$id/playbackinfopostpaywall",
                mapOf(
                    "audioquality" to quality.name,
                    "playbackmode" to "STREAM",
                    "assetpresentation" to "FULL"
                )
            )
        )
        // Lossy audio in answer to a lossless request means a wrong sign-in, when the song offers
        // lossless. A song that is not offered in lossless quality, such as an uploaded one, has
        // only lossy audio to play, and that is what it gets.
        if (quality in setOf(AudioQuality.LOSSLESS, AudioQuality.HI_RES_LOSSLESS) &&
            !stream.codec.equals("flac", ignoreCase = true) &&
            !stream.codec.equals("alac", ignoreCase = true)
        ) {
            // When the answer about the song cannot be read, the song counts as offered, and the
            // failure of that answer goes with the message.
            val offered = try {
                offersLossless(id)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                throw lossy(error)
            }
            if (offered) throw lossy(null)
        }
        return stream
    }

    private fun lossy(cause: Throwable?) = ServiceException(
        406,
        "TIDAL returned lossy audio instead of lossless. Sign in again using Sign in to TIDAL, or choose High quality to allow AAC.",
        Problem.LOSSY_AUDIO,
        cause
    )

    /**
     * Whether TIDAL offers the song in lossless quality, by the best quality that it names and by
     * its quality tags. An answer that says nothing about quality counts as offered, so that a
     * lossy answer is never played without a reason that can be shown.
     */
    private suspend fun offersLossless(id: String): Boolean {
        val song = request("tracks/$id")
        val best = if (song.isNull("audioQuality")) "" else song.optString("audioQuality")
        val tags = JsonCodec.tags(song)
        return when {
            best in LOSSLESS_QUALITIES || tags.any { it in LOSSLESS_TAGS } -> true
            best.isBlank() && tags.isEmpty() -> true
            else -> false
        }
    }

    suspend fun setFavorite(id: String, favorite: Boolean) {
        if (favorite) {
            request(
                "users/${userId()}/favorites/tracks",
                method = "POST",
                form = mapOf("trackIds" to id)
            )
        } else {
            request("users/${userId()}/favorites/tracks/$id", method = "DELETE")
        }
    }

    suspend fun createPlaylist(title: String): Release = JsonCodec.release(
        request(
            "users/${userId()}/playlists",
            method = "POST",
            form = mapOf("title" to title, "description" to ""),
            needsBody = true
        ),
        ReleaseType.PLAYLIST
    ).copy(ownerId = userId())

    suspend fun addToPlaylist(playlistId: String, trackId: String) =
        addToPlaylist(playlistId, listOf(trackId))

    /**
     * Adds tracks to the end of a playlist. A track that the playlist holds already is skipped, and
     * so is a track that is no longer available.
     */
    suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) {
        require(trackIds.none(::isDeviceId)) {
            "Local files cannot be uploaded to TIDAL playlists."
        }
        if (trackIds.isEmpty()) return
        val metadata = request("playlists/$playlistId")
        val etag = etags["playlists/$playlistId"]
            ?: throw ServiceException(
                409,
                "Refresh this playlist before editing it.",
                Problem.REFRESH_PLAYLIST
            )
        request(
            "playlists/$playlistId/items",
            method = "POST",
            form = mapOf(
                "trackIds" to trackIds.joinToString(","),
                "toIndex" to metadata.optInt("numberOfTracks").toString(),
                "onDupes" to "SKIP",
                "onArtifactNotFound" to if (trackIds.size == 1) "FAIL" else "SKIP"
            ),
            match = etag
        )
    }

    suspend fun removeFromPlaylist(playlistId: String, index: Int, expectedTrackId: String) {
        request("playlists/$playlistId")
        val etag = etags["playlists/$playlistId"]
            ?: throw ServiceException(
                409,
                "Refresh this playlist before editing it.",
                Problem.REFRESH_PLAYLIST
            )
        val item = JsonCodec.items(
            request("playlists/$playlistId/items", mapOf("limit" to "1", "offset" to "$index"))
        ).singleOrNull()
        if (item == null || JsonCodec.track(item).id != expectedTrackId) {
            throw ServiceException(
                409,
                "This playlist changed elsewhere. Refresh it before editing again.",
                Problem.PLAYLIST_CHANGED
            )
        }
        request("playlists/$playlistId/items/$index", method = "DELETE", match = etag)
    }

    /**
     * Moves the track at [from] to position [to]. The track is checked first so a playlist that
     * changed elsewhere is not edited by mistake.
     */
    suspend fun moveInPlaylist(playlistId: String, from: Int, to: Int, expectedTrackId: String) {
        request("playlists/$playlistId")
        val etag = etags["playlists/$playlistId"]
            ?: throw ServiceException(
                409,
                "Refresh this playlist before editing it.",
                Problem.REFRESH_PLAYLIST
            )
        val item = JsonCodec.items(
            request("playlists/$playlistId/items", mapOf("limit" to "1", "offset" to "$from"))
        ).singleOrNull()
        if (item == null || JsonCodec.track(item).id != expectedTrackId) {
            throw ServiceException(
                409,
                "This playlist changed elsewhere. Refresh it before editing again.",
                Problem.PLAYLIST_CHANGED
            )
        }
        request(
            "playlists/$playlistId/items/$from",
            method = "POST",
            form = mapOf("toIndex" to "$to"),
            match = etag
        )
    }

    /** The folders and playlists inside a playlist folder. The top level is the folder "root". */
    suspend fun playlistFolder(
        folderId: String = ROOT_FOLDER,
        onGap: () -> Unit = {}
    ): List<Release> {
        val result = mutableListOf<Release>()
        var cursor: String? = null
        // The mark of a page that came before would ask for the same pages again.
        val cursors = HashSet<String>()
        for (number in 1..MAX_PAGES) {
            val page = request(
                "my-collection/playlists/folders",
                buildMap {
                    put("folderId", folderId)
                    put("limit", "50")
                    put("order", "NAME")
                    put("orderDirection", "ASC")
                    put("includeOnly", "")
                    cursor?.let { put("cursor", it) }
                },
                base = apiBaseV2
            )
            val entries = JsonCodec.folderEntries(page)
            if (entries.size < folderRows(page)) onGap()
            // A list on the screen is keyed by its entries, and a repeat would stop the app.
            result += entries.filterNot { entry ->
                result.any { it.type == entry.type && it.id == entry.id }
            }
            cursor = page.optString("cursor").takeIf { it.isNotBlank() && it != "null" }
            if (cursor == null || !cursors.add(cursor)) break
        }
        return result
    }

    suspend fun createFolder(name: String, parentId: String = ROOT_FOLDER): Release =
        JsonCodec.folderEntries(
            JSONObject().put(
                "items",
                org.json.JSONArray().put(
                    request(
                        "my-collection/playlists/folders/create-folder",
                        mapOf("name" to name.trim(), "folderId" to parentId),
                        method = "PUT",
                        base = apiBaseV2,
                        needsBody = true
                    )
                )
            )
        ).single()

    suspend fun renameFolder(folderId: String, name: String) {
        request(
            "my-collection/playlists/folders/rename",
            mapOf("trn" to "trn:folder:$folderId", "name" to name.trim()),
            method = "PUT",
            base = apiBaseV2
        )
    }

    suspend fun removeFolder(folderId: String) {
        request(
            "my-collection/playlists/folders/remove",
            mapOf("trns" to "trn:folder:$folderId"),
            method = "PUT",
            base = apiBaseV2
        )
    }

    /** Moves a playlist into a folder, or back to the top level with [ROOT_FOLDER]. */
    suspend fun moveToFolder(playlistId: String, folderId: String) {
        request(
            "my-collection/playlists/folders/move",
            mapOf("folderId" to folderId, "trns" to "trn:playlist:$playlistId"),
            method = "PUT",
            base = apiBaseV2
        )
    }

    suspend fun renamePlaylist(id: String, title: String) {
        request("playlists/$id", method = "POST", form = mapOf("title" to title))
    }
    suspend fun deletePlaylist(id: String) {
        request("playlists/$id", method = "DELETE")
    }

    /**
     * Saves or removes a playlist that someone else made, such as an editorial playlist. Playlists
     * of the listener need no saving.
     */
    suspend fun setPlaylistFavorite(id: String, favorite: Boolean) {
        if (favorite) {
            request(
                "users/${userId()}/favorites/playlists",
                method = "POST",
                form = mapOf("uuids" to id)
            )
        } else {
            request("users/${userId()}/favorites/playlists/$id", method = "DELETE")
        }
    }

    suspend fun setAlbumFavorite(id: String, favorite: Boolean) {
        if (favorite) {
            request(
                "users/${userId()}/favorites/albums",
                method = "POST",
                form = mapOf("albumIds" to id)
            )
        } else {
            request("users/${userId()}/favorites/albums/$id", method = "DELETE")
        }
    }

    /** Lyrics with line timing when the provider has it, or null when the track has no lyrics. */
    suspend fun track(id: String): Track = JsonCodec.track(request("tracks/$id"))

    /** The album, artist, playlist or video of this number, such as the one that a link names. */
    suspend fun release(type: ReleaseType, id: String): Release {
        val path = when (type) {
            ReleaseType.ALBUM -> "albums/$id"

            ReleaseType.ARTIST -> "artists/$id"

            ReleaseType.PLAYLIST -> "playlists/$id"

            ReleaseType.VIDEO -> "videos/$id"

            ReleaseType.MIX, ReleaseType.FOLDER -> throw IllegalArgumentException(
                "This item is not read by its number."
            )
        }
        return JsonCodec.release(request(path), type)
    }

    suspend fun lyrics(id: String): Lyrics? = try {
        LyricsParser.parse(request("tracks/$id/lyrics", pageParameters)).takeIf { !it.isEmpty }
    } catch (error: ServiceException) {
        //noinspection SilentCatch: TIDAL answers 404 for a song without lyrics, which is the answer and no failure
        if (error.status == 404) null else throw error
    }

    suspend fun credits(kind: String, id: String): List<Credit> =
        CreditsParser.parse(request("${if (kind == "album") "albums" else "tracks"}/$id/credits"))

    suspend fun pageJson(path: String, query: Map<String, String> = emptyMap()): JSONObject =
        request(path, pageParameters + query)

    suspend fun page(path: String, query: Map<String, String> = emptyMap()): PageData =
        PageCodec.parse(pageJson(path, query))

    /** Fetches more items of a paged module through the `dataApiPath` of the module. */
    suspend fun moduleItems(dataPath: String, offset: Int, limit: Int = 50): JSONObject =
        request(dataPath, pageParameters + mapOf("offset" to "$offset", "limit" to "$limit"))

    suspend fun trackRadio(id: String): List<Track> =
        songs(JsonCodec.items(request("tracks/$id/radio", mapOf("limit" to "100"))))

    suspend fun artistRadio(id: String): List<Track> =
        songs(JsonCodec.items(request("artists/$id/radio", mapOf("limit" to "100"))))

    suspend fun mixTracks(mixId: String): List<Track> =
        songs(JsonCodec.items(request("mixes/$mixId/items", mapOf("limit" to "100"))))

    suspend fun artistTopTracks(id: String): List<Track> =
        songs(JsonCodec.items(request("artists/$id/toptracks", mapOf("limit" to "100"))))

    suspend fun followedArtists(onGap: () -> Unit = {}): List<Release> = allPages(
        key = Release::id,
        onGap = onGap
    ) { offset ->
        page(
            request(
                "users/${userId()}/favorites/artists",
                mapOf("limit" to "100", "offset" to "$offset")
            )
        ) { release(it, ReleaseType.ARTIST) }
    }

    suspend fun setArtistFollowed(id: String, follow: Boolean) {
        if (follow) {
            request(
                "users/${userId()}/favorites/artists",
                method = "POST",
                form = mapOf("artistIds" to id)
            )
        } else {
            request("users/${userId()}/favorites/artists/$id", method = "DELETE")
        }
    }

    suspend fun videoUrl(id: String): String = StreamManifest.parseVideo(
        request(
            "videos/$id/playbackinfopostpaywall",
            mapOf(
                "videoquality" to "HIGH",
                "playbackmode" to "STREAM",
                "assetpresentation" to "FULL"
            )
        )
    )

    /**
     * Forgets the session. The requests that wait for their answer end, because the answer is for
     * the account that is gone.
     */
    fun signOut() {
        val _ = endSession()
    }

    /** Ends the session and its requests, and gives the number of the account that follows. */
    private fun endSession(): Long {
        val next = synchronized(accountLock) {
            sessions.clear()
            expired.value = false
            etags.clear()
            generation.incrementAndGet()
        }
        waiting.forEach(Call::cancel)
        return next
    }

    /**
     * The number of the account [user] that signs in. When another account is still there, or when
     * its session was lost, its requests end first, so that none of them goes on with the new
     * session.
     */
    private fun numberOf(user: String, expectedGeneration: Long): Long = synchronized(accountLock) {
        stayWith(expectedGeneration)
        if (sessions.read()?.userId == user) expectedGeneration else endSession()
    }

    // Saved songs that follow each other share a connection. It is theirs alone and closes soon,
    // so that none is sent on one that the server or the network dropped while it waited.
    internal val heartConnections =
        ConnectionPool(1, HEART_CONNECTION_SECONDS, TimeUnit.SECONDS)
    private val hearts by lazy { http.newBuilder().connectionPool(heartConnections).build() }

    private fun newCall(request: Request) =
        (if (ChangesOnce.savesASong(request)) hearts else http).newCall(request, callTimeoutMillis)

    /**
     * Sends [call] for the account that had the number [account], and gives what [read] makes of
     * the answer. A sign-out either comes before the check, and the request is not sent, or it
     * finds the request among the ones that wait.
     */
    private fun <T> send(call: Call, account: Long, read: (Response) -> T): T {
        waiting += call
        try {
            stayWith(account)
            return call.execute().use(read)
        } catch (error: IOException) {
            // The end of a request by a sign-out is no failure of the connection.
            stayWith(account, error)
            throw error
        } finally {
            waiting -= call
        }
    }

    /** Ends the work for the account with the number [account] once that account is gone. */
    private fun stayWith(account: Long, cause: Throwable? = null) {
        if (generation.get() != account) throw CancellationException("Account changed", cause)
    }

    private fun saveSession(session: Session, expectedGeneration: Long) =
        synchronized(accountLock) {
            stayWith(expectedGeneration)
            sessions.write(session)
            expired.value = false
        }

    private suspend fun authenticate(response: JSONObject, expectedGeneration: Long) {
        val pending = tokenSession(response)
        val profile = withContext(Dispatchers.IO) {
            val request = Request.Builder().url(apiBase + "sessions")
                .tag(SignInRequest::class.java, SignInRequest)
                .header("Authorization", "Bearer ${pending.accessToken}").build()
            send(newCall(request), expectedGeneration) { result ->
                if (!result.isSuccessful) {
                    throw ServiceException(result.code, errorMessage(result.code))
                }
                // A body that breaks off is a lost connection, so its IOException is not caught
                // below.
                val text = result.body.string()
                try {
                    OutsideJson.jsonObject(text)
                } catch (error: Exception) {
                    throw ServiceException(
                        502,
                        "TIDAL returned an unreadable account response.",
                        Problem.UNREADABLE_RESPONSE,
                        error
                    )
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val user = profile.get("userId").toString()
        val account = numberOf(user, expectedGeneration)
        beforeSignIn?.invoke(user)
        saveSession(
            pending.copy(
                userId = user,
                country = profile.optString("countryCode", "US")
            ),
            account
        )
        afterSignIn?.invoke()
    }

    private fun userId() = sessions.read()?.userId?.takeIf(String::isNotBlank)
        ?: throw ServiceException(
            401,
            "Sign in to access your TIDAL collection.",
            Problem.SIGN_IN_REQUIRED
        )

    /**
     * The token of the account with the number [account]. A request can wait here until another one
     * has renewed the token, and the account can be gone by then. The token of the next account is
     * not given to it.
     */
    private suspend fun accessToken(account: Long, force: Boolean): String = refreshLock.withLock {
        val session = synchronized(accountLock) {
            stayWith(account)
            sessions.read()
                ?: throw ServiceException(
                    401,
                    "Sign in to TIDAL to continue.",
                    Problem.SIGN_IN_REQUIRED
                )
        }
        if (!force && !session.needsRefresh()) return@withLock session.accessToken
        val client = identity()
        val response = try {
            withContext(Dispatchers.IO) {
                form(
                    "token",
                    mapOf(
                        "client_id" to client.id,
                        "client_secret" to client.secret,
                        "grant_type" to "refresh_token",
                        "refresh_token" to session.refreshToken
                    ),
                    account
                )
            }
        } catch (error: OAuthException) {
            // A sign-in can have stored another session while this one was renewed. The refusal is
            // about the old one, and the request goes on with the new one.
            synchronized(accountLock) {
                stayWith(account, error)
                sessions.read()?.takeIf { it.refreshToken != session.refreshToken }
            }?.let { return@withLock it.accessToken }
            val refused = renewalRefused(error)
            if (refused.problem == Problem.SESSION_EXPIRED) expired.value = true
            throw refused
        }
        tokenSession(response, session).also { saveSession(it, account) }.accessToken
    }

    /**
     * What the listener is told when the token address did not renew the session. Only an error
     * that says that the grant is gone, `invalid_grant` of RFC 6749 section 5.2 or one of
     * [SESSION_ENDED], tells the listener to sign in again. When TIDAL refuses the app and not the
     * session, the listener stays signed in, so that a new version can restore access. Every other
     * answer leaves the session as it is and is told as what it is: a server that is down or busy,
     * or an answer that OpenTune cannot read or does not know. The status of the last is 502,
     * because a status of 400 to 499 would count as a refusal of the request that needed the
     * renewal, and that request would not be sent again.
     */
    private fun renewalRefused(error: OAuthException): ServiceException = when {
        error.status == 429 || error.status >= 500 ->
            ServiceException(error.status, errorMessage(error.status), cause = error)

        error.code in APP_REFUSED -> ServiceException(
            401,
            "TIDAL no longer accepts this version of OpenTune. Update the app and try again.",
            Problem.SIGN_IN_CONFIG_REJECTED,
            error,
            needsSignIn = true
        )

        error.code == "invalid_grant" || error.status to error.code in SESSION_ENDED ->
            ServiceException(
                401,
                "Your TIDAL session expired. Sign in again.",
                Problem.SESSION_EXPIRED,
                error,
                needsSignIn = true
            )

        else -> ServiceException(
            502,
            "TIDAL returned an unreadable response.",
            Problem.UNREADABLE_RESPONSE,
            error
        )
    }

    /**
     * Asks TIDAL and returns the answer. An answer that is not a success is thrown, so a call that
     * changes something may leave the answer unread. [needsBody] says whether the caller uses the
     * answer to a change beyond its status.
     */
    @IgnorableReturnValue
    private suspend fun request(
        path: String,
        parameters: Map<String, String> = emptyMap(),
        method: String = "GET",
        form: Map<String, String>? = null,
        match: String? = null,
        base: String = apiBase,
        needsBody: Boolean = method == "GET"
    ): JSONObject {
        val account = generation.get()
        for (attempt in 0..1) {
            currentCoroutineContext().ensureActive()
            val token = accessToken(account, force = attempt == 1)
            val country = sessions.read()?.country ?: "US"
            val url = (base + path).toHttpUrl().newBuilder().addQueryParameter(
                "countryCode",
                country
            ).apply {
                parameters.forEach { (key, value) -> addQueryParameter(key, value) }
            }.build()
            val request = asking(url, token, method, form, match)
            val call = newCall(request)
            val answer = {
                send(call, account) { Answer(it.code, body(it, needsBody), it.headers) }
            }
            // A change runs to its answer, which says whether TIDAL made it.
            val result = if (method == "GET") endedWithCaller(call, answer) else asked(answer)
            currentCoroutineContext().ensureActive()
            stayWith(account)
            // A track that was removed answers with 401 and a sub status that says so. A new
            // sign-in does not bring it back.
            if (result.status == 401 && unavailableAsset(result.text)) {
                throw ServiceException(
                    404,
                    "This track is not available.",
                    Problem.TRACK_UNAVAILABLE
                )
            }
            if (result.status == 401 && attempt == 0) continue
            if (result.status !in 200..299) {
                // A server in front of TIDAL answers so when TIDAL did not answer it in time.
                if (method != "GET" && result.status >= 500) onChangeUnconfirmed?.invoke()
                throw refused(result)
            }
            result.headers["ETag"]?.let { etags[path] = it }
            if (method != "GET") {
                sessions.read()?.userId?.let {
                    LibraryFreshness.listChangedBy(path, it)
                }?.let { onLibraryWritten?.invoke(it) }
            }
            return if (result.text.isBlank()) {
                JSONObject()
            } else {
                try {
                    if (result.text.trimStart().startsWith("[")) {
                        JSONObject().put("items", OutsideJson.jsonArray(result.text))
                    } else {
                        OutsideJson.jsonObject(result.text)
                    }
                } catch (error: Exception) {
                    if (method != "GET") onChangeUnconfirmed?.invoke()
                    throw ServiceException(
                        502,
                        "TIDAL returned an unreadable response.",
                        Problem.UNREADABLE_RESPONSE,
                        error
                    )
                }
            }
        }
        throw ServiceException(
            401,
            "Your session could not be renewed.",
            Problem.SESSION_NOT_RENEWED
        )
    }

    /** The request to [url] with the [token] of the session. */
    private fun asking(
        url: HttpUrl,
        token: String,
        method: String,
        form: Map<String, String>?,
        match: String?
    ): Request {
        val body = form?.let { values ->
            FormBody.Builder().apply { values.forEach { (k, v) -> add(k, v) } }.build()
        }
        return Request.Builder().url(url).header("Authorization", "Bearer $token")
            .header("Accept", "application/json").apply {
                if (match != null) {
                    header("If-None-Match", match)
                }
            }.method(
                method,
                body
                    ?: if (method in setOf("POST", "PUT")) {
                        ByteArray(0).toRequestBody(null)
                    } else {
                        null
                    }
            ).build()
    }

    private class Answer(val status: Int, val text: String, val headers: Headers)

    private fun refused(answer: Answer) = ServiceException(
        answer.status,
        errorMessage(answer.status),
        askedWaitMs = RetryAfter.millis(answer.headers)
    )

    /**
     * Reads off the main thread. A caller that gives up, as a search does when the listener types
     * on, ends the request, so that what comes next does not wait for its answer.
     */
    private suspend fun <T> endedWithCaller(call: Call, read: () -> T): T =
        suspendCancellableCoroutine { caller ->
            caller.invokeOnCancellation { call.cancel() }
            //noinspection SilentRunCatching: the failure goes to the caller, which handles it
            Dispatchers.IO.dispatch(caller.context) { caller.resumeWith(runCatching(read)) }
        }

    /** Runs a request off the main thread, and reports a change whose answer was lost. */
    private suspend fun <T> asked(work: () -> T): T = try {
        withContext(Dispatchers.IO) { work() }
    } catch (error: IOException) {
        if (AnswerLostException.isIn(error)) onChangeUnconfirmed?.invoke()
        throw error
    }

    /**
     * The body of an answer. The status of the answer to a change says whether the change was made,
     * so a body that breaks off after it is missed only by a caller that [needsBody].
     */
    private fun body(response: Response, needsBody: Boolean): String = try {
        response.body.string()
    } catch (error: IOException) {
        //noinspection SilentCatch: the status is the whole answer to a change whose body nobody reads, and every other failure is thrown
        when {
            response.request.method == "GET" -> throw error
            needsBody && response.isSuccessful -> throw AnswerLostException(error)
            else -> ""
        }
    }

    private fun form(path: String, values: Map<String, String>, account: Long): JSONObject {
        val body = FormBody.Builder().apply { values.forEach { (k, v) -> add(k, v) } }.build()
        // A renewal is the work of the app. Every other request for a token is a sign-in.
        val asked = values["grant_type"] != "refresh_token"
        val request = Request.Builder().url(authBase + path).post(body)
            .apply { if (asked) tag(SignInRequest::class.java, SignInRequest) }.build()
        return send(newCall(request), account) { response ->
            // A server that is busy or down says nothing about the grant, whatever its page holds.
            if (response.code == 429 || response.code >= 500) {
                throw OAuthException(
                    response.code,
                    null,
                    askedWaitMs = RetryAfter.millis(response.headers)
                )
            }
            // A body that breaks off is a lost connection, so its IOException is not caught here.
            val text = response.body.string()
            val json = try {
                OutsideJson.jsonObject(text)
            } catch (error: Exception) {
                // The message of a JSON failure can quote the answer, which can hold sign-in
                // values, so the cause names only the kind of the failure.
                throw OAuthException(
                    response.code,
                    null,
                    IllegalStateException(
                        "The sign-in answer is no JSON: ${error.javaClass.simpleName}"
                    )
                )
            }
            if (!response.isSuccessful) throw OAuthException(response.code, errorName(json))
            json
        }
    }

    // A name that is not made of the signs of an error name of OAuth is not copied into a log.
    private fun errorName(json: JSONObject): String =
        json.optString("error").takeIf { OAUTH_ERROR.matches(it) } ?: "unknown"

    private fun tokenSession(response: JSONObject, previous: Session? = null) = Session(
        // The token goes into the header of each request, which holds printable signs only.
        accessToken = response.getString("access_token").also { token ->
            if (token.isEmpty() || token.any { it !in '!'..'~' }) {
                throw ServiceException(
                    502,
                    "TIDAL returned an unreadable account response.",
                    Problem.UNREADABLE_RESPONSE
                )
            }
        },
        refreshToken = response.optString("refresh_token").ifBlank {
            previous?.refreshToken.orEmpty()
        },
        expiresAt = System.currentTimeMillis() + response.optLong("expires_in", 3600) * 1000,
        userId = previous?.userId.orEmpty(),
        country = previous?.country ?: "US"
    )

    /**
     * The sub statuses 4004 and 4005 of TIDAL mean that the asset of a track is missing or not
     * ready.
     */
    //noinspection SilentRunCatching: an answer that is no JSON has no sub status, and the 401 that holds it is passed on as it is
    private fun unavailableAsset(body: String): Boolean = runCatching {
        OutsideJson.jsonObject(body).optInt("subStatus") in
            setOf(4004, 4005)
    }.getOrDefault(false)

    // The code of TIDAL, such as invalid_grant, is no secret and names why a sign-in failed. It is
    // null when the answer has none: a server that is busy or down, or an answer that is no JSON.
    private class OAuthException(
        val status: Int,
        val code: String?,
        cause: Throwable? = null,
        override val askedWaitMs: Long? = null
    ) : Exception(
        code?.let { "TIDAL refused the sign-in with $it" }
            ?: "TIDAL gave no usable answer to the sign-in request (status $status)",
        cause
    ),
        AskedWait
    private fun errorMessage(status: Int) = when (status) {
        401 -> "Your TIDAL session expired. Sign in again."

        403 ->
            "TIDAL did not grant access. Check your subscription, region, and client configuration."

        404 -> "This item is no longer available in your region."

        429 -> "TIDAL is limiting requests. Wait a moment and try again."

        409, 412 -> "This playlist changed elsewhere. Refresh it before editing again."

        in 500..599 -> "TIDAL is temporarily unavailable. Try again shortly."

        else -> "The request could not be completed (HTTP $status)."
    }

    companion object {
        const val PKCE_REDIRECT = SignInCallback.NATIVE
        const val ROOT_FOLDER = "root"

        /**
         * The time that a call to TIDAL may take in all. The largest answer that was recorded, an
         * artist page, holds 61 KB, which a connection of 9 kbit/s brings in this time.
         */
        const val CALL_TIMEOUT_MILLIS = 60_000L

        /** How long the connection of a saved song stays open for the next one. */
        const val HEART_CONNECTION_SECONDS = 5L
        private const val MAX_EMPTY_PAGES = 20

        /** The errors of the token address that refuse the app and not the grant. */
        private val APP_REFUSED = setOf("invalid_client", "unauthorized_client")

        /**
         * More answers to a renewal that end the session, by their status and their error, as the
         * description of TIDAL's own SDK lists them (Auth.md of tidal-music/tidal-sdk).
         */
        private val SESSION_ENDED = setOf(400 to "invalid_request", 401 to "access_denied")
        private val OAUTH_ERROR = Regex("[A-Za-z0-9_.-]{1,64}")

        /** A list of TIDAL holds 10,000 items at most. */
        private const val MAX_PAGES = 500
    }

    private val pageParameters get() = mapOf("locale" to locale(), "deviceType" to "PHONE")
}

private val LOSSLESS_QUALITIES = setOf("LOSSLESS", "HI_RES_LOSSLESS", "HI_RES")
private val LOSSLESS_TAGS = setOf("LOSSLESS", "HIRES_LOSSLESS")
