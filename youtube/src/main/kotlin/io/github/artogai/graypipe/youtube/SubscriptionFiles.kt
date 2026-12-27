package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.Channel
import kotlinx.serialization.json.*

object SubscriptionFiles {
    fun encode(channels: List<Channel>): String = buildJsonObject {
        putJsonArray("subscriptions") {
            for (channel in channels) addJsonObject {
                put("service_id", 0)
                put("url", "https://www.youtube.com/channel/${channel.id}")
                put("name", channel.title)
            }
        }
    }.toString()

    // Names on YouTube are shorter. A longer one from a broken file would stall the list of channels.
    private const val MAX_NAME = 200
    private val link = Regex("""https?://(?:www\.|m\.)?youtube\.com/channel/(UC[A-Za-z0-9_-]{22})/?""")

    fun decode(input: String): List<Channel> {
        val text = input.removePrefix("\uFEFF").trim()
        val channels = if (text.startsWith('{')) {
            Json.parseToJsonElement(text).jsonObject.getValue("subscriptions").jsonArray.mapNotNull { item ->
                val row = item as? JsonObject ?: return@mapNotNull null
                if (row["service_id"]?.jsonPrimitive?.intOrNull != 0) return@mapNotNull null
                val url = row["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val id = link.matchEntire(url)?.groupValues?.get(1) ?: return@mapNotNull null
                Channel(id, row["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.take(MAX_NAME) ?: id)
            }
        } else {
            // Takeout localizes headers. Channel ID and URL precede the possibly quoted title.
            text.lineSequence().mapNotNull { line ->
                val fields = line.split(',', limit = 3)
                if (fields.size < 3) return@mapNotNull null
                val id = fields[0].trim().trim('"')
                if (!youtubeChannelId.matches(id)) return@mapNotNull null
                val title = fields[2].trim().removeSurrounding("\"").replace("\"\"", "\"")
                Channel(id, title.ifBlank { id }.take(MAX_NAME))
            }.toList()
        }
        return channels.distinctBy { it.id }.also { require(it.isNotEmpty()) }
    }
}
