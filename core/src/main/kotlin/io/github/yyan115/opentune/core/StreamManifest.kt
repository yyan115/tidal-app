package io.github.yyan115.opentune.core

import java.io.StringReader
import java.net.URI
import java.util.Base64
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.xml.sax.InputSource

object StreamManifest {
    fun parse(response: JSONObject): StreamInfo {
        if (response.optString("assetPresentation", "FULL") != "FULL") {
            throw ServiceException(
                403,
                "TIDAL returned a preview instead of a full track. Check this client's account access.",
                Problem.PREVIEW_ONLY
            )
        }
        val bytes = try {
            Base64.getDecoder().decode(response.getString("manifest"))
        } catch (error: IllegalArgumentException) {
            throw ServiceException(
                502,
                "The stream manifest is invalid.",
                Problem.STREAM_INVALID,
                error
            )
        }
        val manifest = bytes.toString(Charsets.UTF_8)
        if (manifest.length > 2_000_000 || holdsDeclaration(manifest)) {
            throw ServiceException(
                502,
                "The stream manifest contains unsupported XML declarations.",
                Problem.STREAM_INVALID
            )
        }
        val quality = response.optString("audioQuality")
        val bitDepth = response.optInt("bitDepth")
        val sampleRate = response.optInt("sampleRate")
        fun gain(name: String) = response.optDouble(name, Double.NaN).takeIf { !it.isNaN() }
        val trackGain = gain("trackReplayGain")
        val trackPeak = gain("trackPeakAmplitude")
        val albumGain = gain("albumReplayGain")
        val albumPeak = gain("albumPeakAmplitude")
        return when (response.getString("manifestMimeType")) {
            "application/vnd.tidal.bts" -> {
                val data = OutsideJson.jsonObject(manifest)
                if (data.optString("encryptionType", "NONE") != "NONE" ||
                    data.optString("keyId").isNotBlank()
                ) {
                    throw ProtectedStreamException()
                }
                val urls = data.optJSONArray("urls")
                val url = urls?.optString(0)?.takeIf(String::isNotBlank)
                    ?: throw ServiceException(
                        502,
                        "No audio URL was returned.",
                        Problem.STREAM_INVALID
                    )
                requireHttps(url)
                StreamInfo(
                    uri = url, mimeType = data.optString("mimeType", "audio/mp4"),
                    codec = data.optString("codecs", "unknown"), quality = quality,
                    bitDepth = bitDepth, sampleRate = sampleRate,
                    trackGain = trackGain, trackPeak = trackPeak,
                    albumGain = albumGain, albumPeak = albumPeak
                )
            }

            "application/dash+xml" -> {
                val factory = DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = true
                    // A parser without one of these features still never reads a declaration: a
                    // manifest with one is refused above, and the resolver below refuses every
                    // external entity.
                    for ((feature, on) in listOf(
                        "http://apache.org/xml/features/disallow-doctype-decl" to true,
                        "http://xml.org/sax/features/external-general-entities" to false,
                        "http://xml.org/sax/features/external-parameter-entities" to false
                    )) {
                        try {
                            setFeature(feature, on)
                        } catch (unsupported: javax.xml.parsers.ParserConfigurationException) {
                            //noinspection SilentCatch: the manifest check and the entity resolver hold without the feature, see above
                        }
                    }
                }
                val builder = factory.newDocumentBuilder().apply {
                    setEntityResolver { _, _ ->
                        throw org.xml.sax.SAXException("External XML entities are not supported.")
                    }
                }
                // The parser of Android answers some damaged texts with a RuntimeException in place
                // of a SAXException.
                val document = try {
                    OutsideXml.requireShallow(manifest)
                    builder.parse(InputSource(StringReader(manifest)))
                } catch (error: Exception) {
                    throw ServiceException(
                        502,
                        "The stream manifest is invalid.",
                        Problem.STREAM_INVALID,
                        error
                    )
                }
                if (document.getElementsByTagNameNS("*", "ContentProtection").length > 0) {
                    throw ProtectedStreamException()
                }
                val nodes = document.getElementsByTagNameNS("*", "Representation")
                val representation = nodes.item(0) as? org.w3c.dom.Element
                val adaptations = document.getElementsByTagNameNS("*", "AdaptationSet")
                val adaptation = adaptations.item(0) as? org.w3c.dom.Element
                val codec = representation?.getAttribute("codecs").orEmpty().ifBlank {
                    adaptation?.getAttribute("codecs").orEmpty()
                }
                StreamInfo(
                    dashManifest = manifest, mimeType = "application/dash+xml",
                    codec = codec.ifBlank { "unknown" },
                    quality = quality, bitDepth = bitDepth,
                    sampleRate = sampleRate.takeIf { it > 0 }
                        ?: representation?.getAttribute("audioSamplingRate")?.toIntOrNull()
                        ?: 0,
                    trackGain = trackGain, trackPeak = trackPeak,
                    albumGain = albumGain, albumPeak = albumPeak
                )
            }

            else -> throw ServiceException(
                502,
                "This stream format is not supported.",
                Problem.STREAM_UNSUPPORTED,
                IllegalStateException("Manifest type ${response.getString("manifestMimeType")}")
            )
        }
    }

    /**
     * Whether [manifest] declares a document type or an entity, in letters of any case. Each
     * declaration starts with "<!", which is looked for first. A search for the whole words in any
     * case compares letter by letter at every place of the text.
     */
    private fun holdsDeclaration(manifest: String): Boolean {
        var at = manifest.indexOf("<!")
        while (at >= 0) {
            if (manifest.startsWith("<!DOCTYPE", at, ignoreCase = true) ||
                manifest.startsWith("<!ENTITY", at, ignoreCase = true)
            ) {
                return true
            }
            at = manifest.indexOf("<!", at + 1)
        }
        return false
    }

    /** Reads the HLS address from a music video manifest. */
    fun parseVideo(response: JSONObject): String {
        if (response.optString("assetPresentation", "FULL") != "FULL") {
            throw ServiceException(
                403,
                "TIDAL returned a preview instead of the full video.",
                Problem.PREVIEW_ONLY
            )
        }
        val bytes = try {
            Base64.getDecoder().decode(response.getString("manifest"))
        } catch (error: Exception) {
            throw ServiceException(
                502,
                "The video manifest is invalid.",
                Problem.STREAM_INVALID,
                error
            )
        }
        val data = try {
            OutsideJson.jsonObject(bytes.toString(Charsets.UTF_8))
        } catch (error: Exception) {
            throw ServiceException(
                502,
                "The video manifest is invalid.",
                Problem.STREAM_INVALID,
                error
            )
        }
        if (data.optString("encryptionType", "NONE") != "NONE") throw ProtectedStreamException()
        val url = data.optJSONArray("urls")?.optString(0)?.takeIf(String::isNotBlank)
            ?: throw ServiceException(502, "No video URL was returned.", Problem.STREAM_INVALID)
        requireHttps(url)
        return url
    }

    fun requireHttps(value: String) {
        val uri = try {
            URI(value)
        } catch (error: java.net.URISyntaxException) {
            throw ServiceException(
                502,
                "The service returned an unreadable audio URL.",
                Problem.STREAM_INVALID,
                error
            )
        }
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) {
            throw ServiceException(
                502,
                "The service returned an unsafe audio URL.",
                Problem.STREAM_INVALID
            )
        }
    }
}
