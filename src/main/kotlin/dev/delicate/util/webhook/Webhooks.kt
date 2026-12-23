package dev.delicate.util.webhook

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.time.Instant

/** One alert as it goes out: a title line, a body, an accent colour and a footer naming account and server. */
class Alert(
    val title: String,
    val body: String,
    /** 0xRRGGBB, the stripe down a Discord embed. */
    val color: Int,
    val footer: String = "",
    val time: Instant = Instant.now(),
)

/** Where alerts go. [key] tells two destinations apart without being shown anywhere. */
sealed class Destination {
    abstract val key: String

    /** Shown in chat when this destination refuses or fails. */
    abstract val label: String

    abstract fun url(): String

    abstract fun payload(alerts: List<Alert>): String

    class Discord(
        private val address: String,
    ) : Destination() {
        override val key get() = "discord:$address"
        override val label get() = "Discord"

        override fun url() = address

        override fun payload(alerts: List<Alert>) = Webhooks.discordPayload(alerts)
    }

    class Telegram(
        private val token: String,
        private val chat: String,
    ) : Destination() {
        override val key get() = "telegram:$token:$chat"
        override val label get() = "Telegram"

        override fun url() = "https://api.telegram.org/bot$token/sendMessage"

        override fun payload(alerts: List<Alert>) = Webhooks.telegramPayload(chat, alerts)
    }
}

/**
 * What a webhook address or bot token must look like, and the JSON each service takes. Only Discord's own hosts and
 * Telegram's API are ever sent to.
 */
object Webhooks {
    /** Most alerts one message carries: Discord's limit on embeds, kept for Telegram so the two batch alike. */
    const val MAX_BATCH = 10

    private const val TITLE_MAX = 256
    private const val BODY_MAX = 1024
    private const val FOOTER_MAX = 256
    private const val TELEGRAM_MAX = 4000
    private const val RGB = 0xFFFFFF

    private val DISCORD = Regex("^https://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/api(?:/v\\d{1,2})?/webhooks/\\d{5,25}/[A-Za-z0-9_-]{20,100}(?:\\?thread_id=\\d{5,25})?$")
    private val TELEGRAM_TOKEN = Regex("^\\d{5,15}:[A-Za-z0-9_-]{30,64}$")
    private val TELEGRAM_CHAT = Regex("^(?:-?\\d{1,20}|@[A-Za-z][A-Za-z0-9_]{4,31})$")

    /** Why [address] is no Discord webhook, or null when it is one. */
    fun discordProblem(address: String): String? = when {
        address.isBlank() -> "no Discord URL is set"
        !DISCORD.matches(address.trim()) -> "the Discord URL is not a webhook address (https://discord.com/api/webhooks/...)"
        else -> null
    }

    /** Why [token] and [chat] can't reach a Telegram chat, or null when they look right. */
    fun telegramProblem(
        token: String,
        chat: String,
    ): String? = when {
        token.isBlank() -> "no Telegram token is set"
        !TELEGRAM_TOKEN.matches(token.trim()) -> "the Telegram token is not a bot token (123456789:ABC...)"
        chat.isBlank() -> "no Telegram chat is set"
        !TELEGRAM_CHAT.matches(chat.trim()) -> "the Telegram chat is not a chat number or @channel"
        else -> null
    }

    /** A webhook message holding up to [MAX_BATCH] alerts as embeds. Mentions are switched off, whatever a name holds. */
    fun discordPayload(alerts: List<Alert>): String {
        val embeds = JsonArray()
        for (alert in alerts.take(MAX_BATCH)) {
            embeds.add(
                JsonObject().apply {
                    addProperty("title", alert.title.take(TITLE_MAX))
                    addProperty("description", alert.body.take(BODY_MAX))
                    addProperty("color", alert.color and RGB)
                    addProperty("timestamp", alert.time.toString())
                    if (alert.footer.isNotEmpty()) add("footer", JsonObject().apply { addProperty("text", alert.footer.take(FOOTER_MAX)) })
                },
            )
        }
        return JsonObject()
            .apply {
                addProperty("username", "Delicate")
                add("embeds", embeds)
                add("allowed_mentions", JsonObject().apply { add("parse", JsonArray()) })
            }.toString()
    }

    /** A bot message holding up to [MAX_BATCH] alerts as plain text, a blank line apart. */
    fun telegramPayload(
        chat: String,
        alerts: List<Alert>,
    ): String {
        val text =
            alerts.take(MAX_BATCH).joinToString("\n\n") { alert ->
                buildString {
                    append(alert.title)
                    if (alert.body.isNotEmpty()) append('\n').append(alert.body)
                    if (alert.footer.isNotEmpty()) append('\n').append(alert.footer)
                }
            }
        return JsonObject()
            .apply {
                addProperty("chat_id", chat.trim())
                addProperty("text", text.take(TELEGRAM_MAX))
                addProperty("disable_web_page_preview", true)
            }.toString()
    }
}
