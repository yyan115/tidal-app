package io.github.yyan115.opentune

/**
 * The servers that the app may talk to. OpenTune promises that it has no tracking, no analytics
 * and no server of its own: it talks to TIDAL, to the scrobbling server that the listener chose and
 * to GitHub for the check for a new release. This list makes that promise a checked fact:
 * - NetworkRulesTest fails when a host in the code or the manifest of the app is not here, and when
 *   the privacy text of the README does not name the service that a host belongs to.
 * - A device test fails when the app reaches a server that is neither here nor the server of the
 *   test (see [SeenServers]).
 *
 * The list is test code and not part of the app, so it refuses no request of a listener. The hosts
 * of streams and pictures change by region, and the released app must never refuse one of TIDAL.
 * For pictures the app has a rule of its own, which takes every host of TIDAL (PictureAddress).
 */
object AllowedServers {
    /** How the host of an entry becomes known. */
    enum class Origin { FIXED, TIDAL_ANSWER, LISTENER }

    /**
     * What the app does with the host: it connects, it hands the address to a browser or another
     * app (or receives it), or the text is in the code and the app never opens it.
     */
    enum class Use { CONNECTS, LINK, NAME_ONLY }

    /** Whom a host belongs to, by the [title] that the privacy text gives it. */
    enum class Service(val title: String) {
        TIDAL("TIDAL"),
        SCROBBLING("ListenBrainz"),
        UPDATES("GitHub"),
        NONE("")
    }

    /**
     * One allowed host. [host] is a name such as `api.tidal.com`, or a pattern such as
     * `*.tidal.com`, which stands for every name below the domain and not for the domain itself.
     * An entry of the listener has no host, because the listener decides it.
     */
    class Entry(
        val host: String?,
        val origin: Origin,
        val use: Use,
        val service: Service,
        val reason: String
    )

    private fun fixed(host: String, use: Use, service: Service, reason: String) =
        Entry(host, Origin.FIXED, use, service, reason)

    val entries: List<Entry> = listOf(
        fixed(
            "api.tidal.com",
            Use.CONNECTS,
            Service.TIDAL,
            "Catalogue, library, lyrics, credits and playback of TIDAL"
        ),
        fixed(
            "auth.tidal.com",
            Use.CONNECTS,
            Service.TIDAL,
            "Token requests of the TIDAL sign-in"
        ),
        fixed(
            "resources.tidal.com",
            Use.CONNECTS,
            Service.TIDAL,
            "Covers of TIDAL, fetched by the image loader"
        ),
        Entry(
            "*.tidal.com",
            Origin.TIDAL_ANSWER,
            Use.CONNECTS,
            Service.TIDAL,
            "Streams, videos and pictures that an answer of TIDAL names. TIDAL picks the host " +
                "by region."
        ),
        Entry(
            null,
            Origin.LISTENER,
            Use.CONNECTS,
            Service.SCROBBLING,
            "The scrobbling server that the listener typed in the settings"
        ),
        fixed(
            "api.listenbrainz.org",
            Use.CONNECTS,
            Service.SCROBBLING,
            "Default scrobbling server, used when scrobbling is on"
        ),
        fixed(
            "api.github.com",
            Use.CONNECTS,
            Service.UPDATES,
            "The check for a new release"
        ),
        fixed(
            "login.tidal.com",
            Use.LINK,
            Service.TIDAL,
            "The TIDAL sign-in page, opened in the browser"
        ),
        fixed("tidal.com", Use.LINK, Service.TIDAL, "Links of TIDAL that the app opens, and Share"),
        fixed(
            "listen.tidal.com",
            Use.LINK,
            Service.TIDAL,
            "Links of the web player of TIDAL that the app opens"
        ),
        fixed(
            "github.com",
            Use.LINK,
            Service.UPDATES,
            "Source page and release page, opened in the browser"
        ),
        fixed(
            "openapi.tidal.com",
            Use.NAME_ONLY,
            Service.TIDAL,
            "Named in the request log, never requested"
        ),
        fixed(
            "callback.invalid",
            Use.NAME_ONLY,
            Service.NONE,
            "Base of the sign-in answer, never resolves"
        ),
        fixed(
            "apache.org",
            Use.NAME_ONLY,
            Service.NONE,
            "Name of an XML parser feature, switched off"
        ),
        fixed(
            "xml.org",
            Use.NAME_ONLY,
            Service.NONE,
            "Names of XML parser features, switched off"
        )
    )

    /** The name of [host] in the form that the entries use. */
    fun normalize(host: String): String =
        host.trim().trimEnd('.').removeSurrounding("[", "]").lowercase()

    /** Whether [host] is the host of [pattern], which is a name or `*.domain`. */
    fun matches(pattern: String, host: String): Boolean {
        val name = normalize(host)
        return if (pattern.startsWith("*.")) {
            name.endsWith(pattern.substring(1)) && name.length > pattern.length - 1
        } else {
            name == pattern
        }
    }

    private fun listed(host: String, uses: Set<Use>): Boolean =
        entries.any { it.use in uses && it.host != null && matches(it.host, host) }

    /** Whether the code or the manifest of the app may name [host] at all. */
    fun named(host: String): Boolean = listed(host, Use.entries.toSet())

    /**
     * Whether the app may open a connection to [host]. [listener] holds the host that the listener
     * typed as the scrobbling server, when there is one.
     */
    fun connects(host: String, listener: String? = null): Boolean =
        listener?.let { normalize(it) == normalize(host) } == true ||
            listed(host, setOf(Use.CONNECTS))

    /** Whether the app may hand a page of [host] to a browser or another app. */
    fun links(host: String): Boolean = listed(host, setOf(Use.LINK))

    private val loopback = Regex("127(\\.\\d{1,3}){3}")

    /** Whether [host] is the computer that the test runs on, where the fake servers are. */
    fun isTestServer(host: String): Boolean = normalize(host).let {
        it == "localhost" || it == "::1" || loopback.matches(it)
    }
}
