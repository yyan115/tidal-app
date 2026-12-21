package io.github.yyan115.opentune.pictures

/**
 * The screens that the picture tests do not draw, each with the reason. The device tests draw
 * them. The list may only shrink: PictureTestsRulesTest fails for a screen that is not in the
 * registry and for a list that grows.
 */
object PictureGaps {
    private const val TEXT_FIELD =
        "A dialog with a text field never comes to rest on Robolectric: " +
            "its window is measured and not laid out, so every wait for an idle screen runs out."

    val screens = mapOf(
        "NameDialog" to TEXT_FIELD,
        "NewPlaylistDialog" to TEXT_FIELD,
        "ScrobbleDialog" to TEXT_FIELD
    )
}
