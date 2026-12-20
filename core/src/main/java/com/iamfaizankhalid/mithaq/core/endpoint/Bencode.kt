package com.iamfaizankhalid.mithaq.core.endpoint

import java.io.ByteArrayOutputStream

/**
 * Minimal canonical bencoder used by the public DHT client.
 *
 * Only the types a DHT message needs are supported: byte strings, integers,
 * lists and dictionaries with byte-string keys. Encoding sorts dictionary
 * keys bytewise, as BEP 3 and BEP 44 require.
 */
internal object Bencode {
    private const val MAX_DEPTH = 16
    private const val MAX_STRING = 64 * 1024

    fun encode(value: Any?): ByteArray {
        val out = ByteArrayOutputStream()
        write(out, value, 0)
        return out.toByteArray()
    }

    private fun write(out: ByteArrayOutputStream, value: Any?, depth: Int) {
        require(depth <= MAX_DEPTH) { "bencode nesting too deep" }
        when (value) {
            is ByteArray -> {
                out.write(value.size.toString().toByteArray(Charsets.US_ASCII))
                out.write(':'.code)
                out.write(value)
            }
            is String -> write(out, value.toByteArray(Charsets.UTF_8), depth)
            is Int -> write(out, value.toLong(), depth)
            is Long -> {
                out.write('i'.code)
                out.write(value.toString().toByteArray(Charsets.US_ASCII))
                out.write('e'.code)
            }
            is List<*> -> {
                out.write('l'.code)
                value.forEach { write(out, it, depth + 1) }
                out.write('e'.code)
            }
            is Map<*, *> -> {
                val entries = value.entries
                    .map { (key, item) ->
                        require(key is String) { "bencode dictionary keys must be strings" }
                        key.toByteArray(Charsets.UTF_8) to item
                    }
                    .sortedWith { a, b -> compareBytes(a.first, b.first) }
                out.write('d'.code)
                for ((key, item) in entries) {
                    write(out, key, depth + 1)
                    write(out, item, depth + 1)
                }
                out.write('e'.code)
            }
            else -> throw IllegalArgumentException(
                "unsupported bencode type: ${value?.javaClass?.name}",
            )
        }
    }

    fun decode(bytes: ByteArray): Any? = decode(bytes, 0)?.first

    fun decode(bytes: ByteArray, start: Int): Pair<Any?, Int>? {
        val cursor = Cursor(bytes, start)
        return runCatching {
            val value = cursor.read(0)
            value to cursor.position
        }.getOrNull()
    }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        val size = minOf(a.size, b.size)
        for (index in 0 until size) {
            val left = a[index].toInt() and 0xff
            val right = b[index].toInt() and 0xff
            if (left != right) return left - right
        }
        return a.size - b.size
    }

    private class Cursor(private val source: ByteArray, start: Int) {
        var position: Int = start

        fun read(depth: Int): Any? {
            require(depth <= MAX_DEPTH) { "bencode nesting too deep" }
            require(position < source.size) { "unexpected end of bencode" }
            return when (val marker = source[position].toInt() and 0xff) {
                'i'.code -> readInteger()
                'l'.code -> readList(depth)
                'd'.code -> readDictionary(depth)
                in '0'.code..'9'.code -> readBytes()
                else -> throw IllegalArgumentException("invalid bencode marker $marker")
            }
        }

        private fun readInteger(): Long {
            position++
            val end = indexOf('e'.code.toByte())
            require(end > position) { "empty bencode integer" }
            val text = String(source, position, end - position, Charsets.US_ASCII)
            require(text.matches(Regex("-?(0|[1-9][0-9]*)"))) { "invalid bencode integer" }
            position = end + 1
            return text.toLongOrNull() ?: throw IllegalArgumentException("bencode integer overflow")
        }

        private fun readBytes(): ByteArray {
            val colon = indexOf(':'.code.toByte())
            require(colon > position) { "invalid bencode string length" }
            val text = String(source, position, colon - position, Charsets.US_ASCII)
            require(text.matches(Regex("0|[1-9][0-9]*"))) { "invalid bencode string length" }
            val length = text.toIntOrNull() ?: throw IllegalArgumentException("bencode string too large")
            require(length in 0..MAX_STRING) { "bencode string too large" }
            val start = colon + 1
            require(start + length <= source.size) { "truncated bencode string" }
            position = start + length
            return source.copyOfRange(start, start + length)
        }

        private fun readList(depth: Int): List<Any?> {
            position++
            val items = ArrayList<Any?>()
            while (true) {
                require(position < source.size) { "unterminated bencode list" }
                if (source[position] == 'e'.code.toByte()) {
                    position++
                    return items
                }
                items += read(depth + 1)
            }
        }

        private fun readDictionary(depth: Int): Map<String, Any?> {
            position++
            val values = LinkedHashMap<String, Any?>()
            while (true) {
                require(position < source.size) { "unterminated bencode dictionary" }
                if (source[position] == 'e'.code.toByte()) {
                    position++
                    return values
                }
                val key = read(depth + 1)
                require(key is ByteArray) { "bencode dictionary key is not a string" }
                val value = read(depth + 1)
                values[String(key, Charsets.ISO_8859_1)] = value
            }
        }

        private fun indexOf(target: Byte): Int {
            var index = position
            while (index < source.size) {
                if (source[index] == target) return index
                index++
            }
            return -1
        }
    }
}

/** Typed accessors shared by the KRPC parser. */
internal fun Map<String, Any?>.bytes(key: String): ByteArray? = this[key] as? ByteArray

internal fun Map<String, Any?>.long(key: String): Long? = this[key] as? Long

internal fun Map<String, Any?>.dict(key: String): Map<String, Any?>? {
    @Suppress("UNCHECKED_CAST")
    return this[key] as? Map<String, Any?>
}

internal fun Map<String, Any?>.list(key: String): List<Any?>? = this[key] as? List<Any?>

internal fun Map<String, Any?>.text(key: String): String? =
    bytes(key)?.toString(Charsets.UTF_8)
