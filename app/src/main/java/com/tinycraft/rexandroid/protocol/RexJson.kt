package com.tinycraft.rexandroid.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

val RexJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
}

fun JsonElement?.obj(): JsonObject? = this as? JsonObject
fun JsonElement?.arr(): JsonArray? = this as? JsonArray

fun JsonObject?.str(key: String): String? = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
fun JsonObject?.int(key: String): Int? = (this?.get(key) as? JsonPrimitive)?.intOrNull
fun JsonObject?.long(key: String): Long? = (this?.get(key) as? JsonPrimitive)?.longOrNull
fun JsonObject?.bool(key: String): Boolean? = (this?.get(key) as? JsonPrimitive)?.booleanOrNull
fun JsonObject?.double(key: String): Double? = (this?.get(key) as? JsonPrimitive)?.doubleOrNull
fun JsonObject?.objAt(key: String): JsonObject? = this?.get(key) as? JsonObject
fun JsonObject?.arrAt(key: String): List<JsonElement> = (this?.get(key) as? JsonArray) ?: emptyList()

fun jsonOf(block: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)

fun JsonObjectBuilder.putIf(key: String, value: String?) {
    if (value != null) put(key, JsonPrimitive(value))
}

fun strings(list: List<String>): JsonArray = JsonArray(list.map { JsonPrimitive(it) })

val JsonNullElement: JsonElement = JsonNull

/** An error answer from the server, or a local failure to get one. */
class RexException(val code: String, message: String, val status: Int = 0) : Exception(message) {
    companion object {
        fun connectionLost() = RexException("connection_lost", "The connection to the server dropped.")
        fun timeout(method: String) = RexException("timeout", "$method didn't answer in time.")
    }
}
