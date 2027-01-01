package io.github.gotchidock.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64

/** The peer broke the protocol. The session ends; the message is never shown as trusted text. */
class ProtocolException(message: String) : Exception(message)

const val PROTOCOL_VERSION = 1
const val DEFAULT_PORT = 47800

object Wire {
    const val MAX_LINE_UNTRUSTED = 4 * 1024
    const val MAX_LINE = 512 * 1024
    private const val MAX_DEPTH = 8

    fun decode(line: ByteArray): JsonObject {
        checkDepth(line)
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(line)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw ProtocolException("not UTF-8")
        }
        val value = try {
            Json.parseToJsonElement(text)
        } catch (_: IllegalArgumentException) {
            throw ProtocolException("not JSON")
        }
        if (value !is JsonObject || value.text("t") == null) throw ProtocolException("not a message")
        return value
    }

    fun encode(type: String, vararg fields: Pair<String, Any?>): ByteArray {
        val map = linkedMapOf<String, JsonElement>("t" to JsonPrimitive(type))
        for ((key, value) in fields) {
            map[key] = when (value) {
                null -> continue
                is String -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                is Boolean -> JsonPrimitive(value)
                else -> error("unsupported field $key")
            }
        }
        return (JsonObject(map).toString() + "\n").toByteArray()
    }

    /** The parser recurses, so depth is bounded before it runs. */
    private fun checkDepth(line: ByteArray) {
        var depth = 0
        var quoted = false
        var escaped = false
        for (b in line) {
            val c = b.toInt()
            when {
                escaped -> escaped = false
                quoted && c == '\\'.code -> escaped = true
                c == '"'.code -> quoted = !quoted
                quoted -> Unit
                c == '['.code || c == '{'.code -> if (++depth > MAX_DEPTH) throw ProtocolException("nested too deep")
                c == ']'.code || c == '}'.code -> depth--
            }
        }
    }
}

/** Reads `\n` terminated lines without ever buffering more than [limit] bytes. */
class LineReader(private val input: InputStream) {
    private val buffer = ByteArray(16 * 1024)
    private var start = 0
    private var end = 0
    private var line = ByteArray(1024)

    fun next(limit: Int): ByteArray? {
        var size = 0
        while (true) {
            if (start == end) {
                start = 0
                end = input.read(buffer)
                if (end <= 0) {
                    end = 0
                    return null
                }
            }
            var stop = start
            while (stop < end && buffer[stop] != '\n'.code.toByte()) stop++
            val count = stop - start
            if (size + count > limit) throw ProtocolException("message too long")
            if (size + count > line.size) line = line.copyOf(minOf(limit, maxOf(size + count, line.size * 2)))
            buffer.copyInto(line, size, start, stop)
            size += count
            start = stop
            if (stop < end) {
                start++
                val result = line.copyOf(size)
                if (line.size > 64 * 1024) line = ByteArray(1024)
                return result
            }
        }
    }
}

fun JsonObject.text(key: String, limit: Int = 1000): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { plain(it, limit) }

/** For values that are compared or decoded, not displayed. */
fun JsonObject.raw(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

fun JsonObject.number(key: String, range: ClosedFloatingPointRange<Double>): Double? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it in range }

fun JsonObject.integer(key: String, range: LongRange): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it in range }

fun JsonObject.flag(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true

fun JsonObject.objects(key: String, limit: Int): List<JsonObject> =
    (this[key] as? JsonArray)?.asSequence()?.take(limit)?.filterIsInstance<JsonObject>()?.toList().orEmpty()

fun JsonObject.ints(key: String, limit: Int, range: IntRange): List<Int> =
    (this[key] as? JsonArray)?.asSequence()?.take(limit)
        ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull?.takeIf { n -> n in range } }
        ?.toList().orEmpty()

fun JsonObject.texts(key: String, limit: Int): List<String> =
    (this[key] as? JsonArray)?.asSequence()?.take(limit)
        ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let { s -> plain(s, 1100) } }
        ?.toList().orEmpty()

fun JsonObject.bytes(key: String): ByteArray? = raw(key)?.let {
    try {
        Base64.getDecoder().decode(it)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private val ESCAPES = Regex("\u001b\\[[0-?]*[ -/]*[@-~]|\u001b\\][^\u0007\u001b]*(\u0007|\u001b\\\\)?|\u001b.?")

/** Drops terminal escapes, control characters and text direction overrides. */
fun plain(text: String, limit: Int = 1000): String {
    val head = if (text.length > limit * 4) text.substring(0, limit * 4) else text
    val out = StringBuilder(minOf(head.length, limit))
    for (c in if ('\u001b' in head) ESCAPES.replace(head, "") else head) {
        if (out.length >= limit) break
        when {
            c == '\n' || c == '\t' -> out.append(' ')
            c < ' ' || c in '\u007f'..'\u009f' -> Unit
            c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069' || c == '\u200e' || c == '\u200f' || c == '\u061c' -> Unit
            else -> out.append(c)
        }
    }
    if (out.isNotEmpty() && out.last().isHighSurrogate()) out.setLength(out.length - 1)
    return out.toString()
}
