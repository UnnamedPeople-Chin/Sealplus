package com.junkfood.seal.download

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray

private val json = Json { ignoreUnknownKeys = true }

/**
 * Serializes the download queue as a flat JSON array (`task, state, task, state, ...`). Each pair
 * is encoded and decoded independently so a single malformed entry never drops the whole queue.
 */
internal fun encodeTaskList(map: Map<Task, Task.State>): String =
    buildJsonArray {
            map.forEach { (task, state) ->
                runCatching { json.encodeToJsonElement(task) to json.encodeToJsonElement(state) }
                    .onSuccess { (key, value) ->
                        add(key)
                        add(value)
                    }
                    .onFailure { it.printStackTrace() }
            }
        }
        .toString()

internal fun decodeTaskList(text: String): Map<Task, Task.State> {
    val pairs =
        runCatching { json.parseToJsonElement(text).jsonArray.chunked(2) }
            .onFailure { it.printStackTrace() }
            .getOrDefault(emptyList())
    return pairs
        .mapNotNull { pair ->
            if (pair.size < 2) return@mapNotNull null
            runCatching {
                    json.decodeFromJsonElement<Task>(pair[0]) to
                        json.decodeFromJsonElement<Task.State>(pair[1])
                }
                .onFailure { it.printStackTrace() }
                .getOrNull()
        }
        .toMap()
}
