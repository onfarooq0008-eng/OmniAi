package app.omniagent.core.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Thin helpers over kotlinx.serialization's JSON tree. Provider payloads, tool schemas and tool
 * arguments are dynamic, so the core works with [JsonElement] trees and never uses reflection.
 */
object Jx {
    private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }
    private val prettyPrinter = Json { prettyPrint = true }

    fun parse(text: String): JsonElement = lenient.parseToJsonElement(text)

    fun parseOrNull(text: String?): JsonElement? =
        if (text.isNullOrBlank()) null else try { parse(text) } catch (_: Exception) { null }

    fun parseObject(text: String?): JsonObject? = parseOrNull(text) as? JsonObject

    fun pretty(element: JsonElement): String = prettyPrinter.encodeToString(JsonElement.serializer(), element)

    /** Converts plain Kotlin values (Map, Iterable, String, Number, Boolean, null, JsonElement) into JSON. */
    fun from(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to from(it.value) })
        is Iterable<*> -> JsonArray(value.map { from(it) })
        is Array<*> -> JsonArray(value.map { from(it) })
        else -> JsonPrimitive(value.toString())
    }

    /** Builds an object; entries whose value is null are omitted. */
    fun obj(vararg pairs: Pair<String, Any?>): JsonObject =
        JsonObject(pairs.filter { it.second != null }.associate { it.first to from(it.second) })

    fun arr(vararg items: Any?): JsonArray = JsonArray(items.map { from(it) })
}

val JsonElement?.asObject: JsonObject? get() = this as? JsonObject
val JsonElement?.asArray: JsonArray? get() = this as? JsonArray
val JsonElement?.asString: String? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
val JsonElement?.asInt: Int? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull
val JsonElement?.asLong: Long? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull
val JsonElement?.asDouble: Double? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
val JsonElement?.asBool: Boolean? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull

fun JsonObject.getString(key: String): String? = this[key].asString
fun JsonObject.getObject(key: String): JsonObject? = this[key].asObject
fun JsonObject.getArray(key: String): JsonArray? = this[key].asArray
fun JsonObject.getInt(key: String): Int? = this[key].asInt
fun JsonObject.getLong(key: String): Long? = this[key].asLong
fun JsonObject.getDouble(key: String): Double? = this[key].asDouble
fun JsonObject.getBool(key: String): Boolean? = this[key].asBool

/** Follows a path of object keys (String) and array indexes (Int). */
fun JsonElement.getPath(vararg keys: Any): JsonElement? {
    var cur: JsonElement? = this
    for (k in keys) {
        cur = when (k) {
            is String -> (cur as? JsonObject)?.get(k)
            is Int -> (cur as? JsonArray)?.getOrNull(k)
            else -> null
        }
        if (cur == null) return null
    }
    return cur
}

operator fun JsonObject.plus(other: JsonObject): JsonObject = JsonObject(this.toMap() + other.toMap())
