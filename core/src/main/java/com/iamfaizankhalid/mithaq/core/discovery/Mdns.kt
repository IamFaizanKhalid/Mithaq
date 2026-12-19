package com.iamfaizankhalid.mithaq.core.discovery

import com.iamfaizankhalid.mithaq.core.identity.ContactId
import java.io.ByteArrayOutputStream

/**
 * A deliberately small mDNS codec for Mithaq peer discovery.
 *
 * Some access points block broadcast probes but pass multicast, which is the
 * one case ordinary UDP broadcast cannot cover. The records are standard DNS-SD
 * (a PTR plus a TXT record), so a normal mDNS browser lists the device too, but
 * the parser only reads the TXT fields Mithaq needs.
 */
internal object Mdns {
    const val SERVICE = "_mithaq._tcp.local"
    const val GROUP_V4 = "224.0.0.251"
    const val GROUP_V6 = "ff02::fb"
    const val PORT = 5353

    data class Peer(
        val contactId: String,
        val displayName: String,
        val port: Int,
        val deviceKind: String,
        val publicKeyBase64: String,
        val signingKeyBase64: String = "",
    )

    fun query(): ByteArray {
        val out = ByteArrayOutputStream()
        writeHeader(out, answerCount = 0)
        writeName(out, SERVICE)
        writeU16(out, TYPE_PTR)
        writeU16(out, CLASS_IN)
        return out.toByteArray()
    }

    fun answer(instance: String, txt: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        writeHeader(out, answerCount = 2)
        // PTR: service -> instance
        writeName(out, SERVICE)
        writeU16(out, TYPE_PTR)
        writeU16(out, CLASS_IN)
        writeU32(out, TTL_SECONDS)
        val target = ByteArrayOutputStream().also { writeName(it, instance) }.toByteArray()
        writeU16(out, target.size)
        out.write(target)
        // TXT: instance -> key=value pairs
        writeName(out, instance)
        writeU16(out, TYPE_TXT)
        writeU16(out, CLASS_IN or 0x8000)
        writeU32(out, TTL_SECONDS)
        val text = ByteArrayOutputStream()
        txt.forEach { (key, value) ->
            val entry = "$key=$value".toByteArray(Charsets.UTF_8).take(255).toByteArray()
            text.write(entry.size)
            text.write(entry)
        }
        val textBytes = text.toByteArray()
        writeU16(out, textBytes.size)
        out.write(textBytes)
        return out.toByteArray()
    }

    /**
     * Returns the identity fields when the packet contains a Mithaq TXT record.
     * Compressed names, extra records and unknown record types are skipped.
     */
    fun parse(data: ByteArray, length: Int): Peer? {
        if (length < 12) return null
        val questions = u16(data, 4)
        val records = u16(data, 6) + u16(data, 8) + u16(data, 10)
        var offset = 12
        repeat(questions.coerceAtMost(64)) {
            offset = skipName(data, offset, length) ?: return null
            offset += 4
            if (offset > length) return null
        }
        var fields: Map<String, String>? = null
        var type: Int
        var rdLength: Int
        var rdStart: Int
        repeat(records.coerceAtMost(128)) {
            offset = skipName(data, offset, length) ?: return fields?.toPeer()
            if (offset + 10 > length) return fields?.toPeer()
            type = u16(data, offset)
            rdLength = u16(data, offset + 8)
            rdStart = offset + 10
            val end = rdStart + rdLength
            if (end > length) return fields?.toPeer()
            if (type == TYPE_TXT) {
                readTxt(data, rdStart, end)?.let { parsed ->
                    if (parsed["id"] != null) fields = parsed
                }
            }
            offset = end
        }
        return fields?.toPeer()
    }

    private fun Map<String, String>.toPeer(): Peer? {
        val id = this["id"]?.takeIf { ContactId.isWellFormed(it) } ?: return null
        val port = this["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val key = this["pk"]?.takeIf { it.isNotBlank() } ?: return null
        return Peer(
            contactId = id,
            displayName = this["name"]?.takeIf { it.isNotBlank() } ?: id,
            port = port,
            deviceKind = this["kind"].orEmpty(),
            publicKeyBase64 = key,
            signingKeyBase64 = this["sign"].orEmpty(),
        )
    }

    private fun readTxt(data: ByteArray, start: Int, end: Int): Map<String, String>? {
        val fields = LinkedHashMap<String, String>()
        var index = start
        while (index < end) {
            val size = data[index].toInt() and 0xff
            index++
            if (size == 0 || index + size > end) break
            val entry = String(data, index, size, Charsets.UTF_8)
            index += size
            val separator = entry.indexOf('=')
            if (separator <= 0) continue
            fields[entry.substring(0, separator)] = entry.substring(separator + 1)
        }
        return fields.takeIf { it.isNotEmpty() }
    }

    /** Skips a possibly compressed name and returns the offset just past it. */
    private fun skipName(data: ByteArray, start: Int, length: Int): Int? {
        var offset = start
        var jumps = 0
        while (offset < length) {
            val size = data[offset].toInt() and 0xff
            if (size == 0) return offset + 1
            if (size and 0xc0 == 0xc0) return offset + 2
            offset += size + 1
            if (++jumps > 64) return null
        }
        return null
    }

    private fun writeHeader(out: ByteArrayOutputStream, answerCount: Int) {
        writeU16(out, 0) // no id for mDNS
        writeU16(out, 0x8400) // response, authoritative
        writeU16(out, 0) // questions
        writeU16(out, answerCount)
        writeU16(out, 0) // authority
        writeU16(out, 0) // additional
    }

    private fun writeName(out: ByteArrayOutputStream, name: String) {
        val labels = name.trimEnd('.').split('.')
        labels.forEach { label ->
            val bytes = label.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > 63) return@forEach
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xff)
        out.write(value and 0xff)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xff).toInt())
        out.write(((value ushr 16) and 0xff).toInt())
        out.write(((value ushr 8) and 0xff).toInt())
        out.write((value and 0xff).toInt())
    }

    private fun u16(data: ByteArray, index: Int): Int =
        ((data[index].toInt() and 0xff) shl 8) or (data[index + 1].toInt() and 0xff)

    private const val TYPE_PTR = 12
    private const val TYPE_TXT = 16
    private const val CLASS_IN = 1
    private const val TTL_SECONDS = 120L
}
