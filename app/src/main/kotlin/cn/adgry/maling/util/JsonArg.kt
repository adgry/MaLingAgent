package cn.adgry.maling.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** 从工具调用参数 JSON 里安全取值（永不因 JsonObject/JsonArray/JsonNull 抛异常） */
object JsonArg {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(args: String): JsonElement? = runCatching { json.parseToJsonElement(args) }.getOrNull()

    fun string(args: String, key: String): String? {
        val v = (parse(args) as? JsonObject)?.get(key) ?: return null
        return when (v) {
            is JsonNull -> null
            is JsonPrimitive -> v.contentOrNull
            is JsonObject, is JsonArray -> v.toString()
        }
    }

    fun int(args: String, key: String): Int? {
        val v = (parse(args) as? JsonObject)?.get(key) as? JsonPrimitive ?: return null
        if (v is JsonNull) return null
        return v.intOrNull
    }

    fun long(args: String, key: String): Long? {
        val v = (parse(args) as? JsonObject)?.get(key) as? JsonPrimitive ?: return null
        if (v is JsonNull) return null
        return v.longOrNull ?: v.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
    }

    fun double(args: String, key: String): Double? {
        val v = (parse(args) as? JsonObject)?.get(key) as? JsonPrimitive ?: return null
        if (v is JsonNull) return null
        return v.doubleOrNull?.takeIf { it.isFinite() }
    }

    fun bool(args: String, key: String): Boolean? {
        val v = (parse(args) as? JsonObject)?.get(key) as? JsonPrimitive ?: return null
        if (v is JsonNull) return null
        return v.booleanOrNull
    }

    fun obj(args: String, key: String): JsonObject? =
        (parse(args) as? JsonObject)?.get(key) as? JsonObject

    fun array(args: String, key: String): JsonArray? =
        (parse(args) as? JsonObject)?.get(key) as? JsonArray
}
