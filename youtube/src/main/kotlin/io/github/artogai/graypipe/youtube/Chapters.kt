package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.Chapter
import kotlinx.serialization.json.*

private fun JsonElement?.path(vararg keys: String): JsonElement? =
    keys.fold(this) { node, key -> (node as? JsonObject)?.get(key) }

private fun JsonElement?.items() = (this as? JsonArray).orEmpty()
private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull

private fun JsonElement?.label() = path("simpleText").text()
    ?: path("runs").items().joinToString("") { it.path("text").text().orEmpty() }

internal fun parseChapters(body: String) = parseChapters(Json.parseToJsonElement(body))

internal fun parseChapters(root: JsonElement): List<Chapter> {
    val panels = root.path("engagementPanels").items()
    val manual = panels.mapNotNull { it.path("engagementPanelSectionListRenderer") }
        .firstOrNull { it.path("panelIdentifier").text() == "engagement-panel-macro-markers-description-chapters" }
        .path("content", "macroMarkersListRenderer", "contents").items().mapNotNull {
            val item = it.path("macroMarkersListItemRenderer")
            val seconds = item.path("onTap", "watchEndpoint", "startTimeSeconds").text()?.toIntOrNull()
                ?: return@mapNotNull null
            Chapter(seconds * 1000L, item.path("title").label().trim())
        }
    val markers = root.path("playerOverlays", "playerOverlayRenderer", "decoratedPlayerBarRenderer",
        "decoratedPlayerBarRenderer", "playerBar", "multiMarkersPlayerBarRenderer", "markersMap").items()
    val groups = listOf("DESCRIPTION_CHAPTERS", "AUTO_CHAPTERS").map { key ->
        markers.firstOrNull { it.path("key").text() == key }.path("value", "chapters").items().mapNotNull {
            val chapter = it.path("chapterRenderer")
            val ms = chapter.path("timeRangeStartMillis").text()?.toLongOrNull() ?: return@mapNotNull null
            Chapter(ms, chapter.path("title").label().trim())
        }
    }
    return (listOf(manual) + groups).firstNotNullOfOrNull { group ->
        group.filter { it.startMs >= 0 && it.title.isNotBlank() }
            .distinctBy { it.startMs }.sortedBy { it.startMs }.takeIf { it.isNotEmpty() }
    }.orEmpty()
}
