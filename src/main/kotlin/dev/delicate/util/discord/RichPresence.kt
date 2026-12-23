package dev.delicate.util.discord

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** One Discord Rich Presence activity. */
data class RichPresence(
    val details: String? = null,
    val state: String? = null,
    /** Unix seconds the elapsed timer counts from. */
    val startSeconds: Long? = null,
    val largeImage: String? = null,
    val largeText: String? = null,
    val smallImage: String? = null,
    val smallText: String? = null,
    val buttons: List<Button> = emptyList(),
    /** Which field the member list shows next to your name. */
    val statusDisplay: StatusDisplay = StatusDisplay.NAME,
) {
    data class Button(
        val label: String,
        val url: String,
    )

    /** Discord's `status_display_type`: the app name, the state line or the details line. */
    enum class StatusDisplay { NAME, STATE, DETAILS }

    fun toJson(): JsonObject {
        val activity = JsonObject()
        activity.addProperty("type", ACTIVITY_PLAYING)
        activity.addProperty("status_display_type", statusDisplay.ordinal)

        text(details)?.let { activity.addProperty("details", it) }
        text(state)?.let { activity.addProperty("state", it) }

        startSeconds?.let { start ->
            activity.add("timestamps", JsonObject().apply { addProperty("start", start) })
        }

        val assets = JsonObject()
        image(largeImage)?.let { assets.addProperty("large_image", it) }
        text(largeText)?.let { assets.addProperty("large_text", it) }
        image(smallImage)?.let { assets.addProperty("small_image", it) }
        text(smallText)?.let { assets.addProperty("small_text", it) }
        if (assets.size() > 0) activity.add("assets", assets)

        val validButtons =
            buttons
                .mapNotNull { button ->
                    val label = button.label.trim().take(MAX_LABEL)
                    val url = button.url.trim()
                    val isWeb = url.startsWith("https://") || url.startsWith("http://")
                    if (label.isEmpty() || !isWeb || url.length > MAX_URL) null else Button(label, url)
                }.take(MAX_BUTTONS)
        if (validButtons.isNotEmpty()) {
            val array = JsonArray()
            for (button in validButtons) {
                array.add(
                    JsonObject().apply {
                        addProperty("label", button.label)
                        addProperty("url", button.url)
                    },
                )
            }
            activity.add("buttons", array)
        }

        return activity
    }

    private companion object {
        const val ACTIVITY_PLAYING = 0
        const val MIN_TEXT = 2
        const val MAX_TEXT = 128
        const val MAX_IMAGE = 256
        const val MAX_LABEL = 32
        const val MAX_URL = 512
        const val MAX_BUTTONS = 2

        /** Braille blank: invisible, and unlike a space Discord does not trim it away. */
        const val FILLER = '⠀'

        fun text(value: String?): String? {
            val trimmed = value?.trim()?.replace('\n', ' ') ?: return null
            if (trimmed.isEmpty()) return null
            val padded = trimmed.padEnd(MIN_TEXT, FILLER)
            return if (padded.length <= MAX_TEXT) padded else padded.take(MAX_TEXT - 1) + "…"
        }

        fun image(value: String?): String? {
            val trimmed = value?.trim() ?: return null
            return trimmed.takeIf { it.isNotEmpty() && it.length <= MAX_IMAGE }
        }
    }
}
