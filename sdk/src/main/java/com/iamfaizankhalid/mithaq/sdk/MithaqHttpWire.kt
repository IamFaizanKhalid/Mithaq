package com.iamfaizankhalid.mithaq.sdk

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Wire-level HTTP/1.1 limits. Header bytes cover the start line, every header
 * line and their CRLF terminators, but never body bytes.
 */
internal data class HttpLimits(
    val maxHeaderBytes: Int,
    val maxHeaderCount: Int,
    val maxBodyBytes: Long,
)

/** A malformed, oversized or unsupported HTTP message. */
internal class HttpWireException(
    val statusCode: Int,
    message: String,
) : IOException(message)

internal data class WireRequest(
    val method: String,
    val target: String,
    val version: String,
    val headers: List<MithaqHttpHeader>,
    val body: ByteArray,
)

internal object HttpWire {
    private const val MAX_CHUNK_LINE_BYTES = 4 * 1024
    private const val MAX_INFORMATIONAL_RESPONSES = 5

    private val TOKEN_EXTRA = "!#$%&'*+-.^_`|~".toSet()

    fun isToken(value: String): Boolean =
        value.isNotEmpty() && value.all { c ->
            c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z' || c in TOKEN_EXTRA
        }

    fun isValidHeaderName(value: String): Boolean = isToken(value)

    fun isValidHeaderValue(value: String): Boolean =
        value.all { c ->
            c == '\t' || c in ' '..'~' || c.code in 0x80..0xff
        }

    fun isValidReasonPhrase(value: String): Boolean =
        value.all { c ->
            c == '\t' || c in ' '..'~' || c.code in 0x80..0xff
        }

    fun isValidRequestTarget(value: String): Boolean =
        value.isNotEmpty() && value.all { c -> c.code > 0x20 && c.code < 0x7f }

    fun defaultReason(statusCode: Int): String = when (statusCode) {
        100 -> "Continue"
        101 -> "Switching Protocols"
        102 -> "Processing"
        103 -> "Early Hints"
        200 -> "OK"
        201 -> "Created"
        202 -> "Accepted"
        203 -> "Non-Authoritative Information"
        204 -> "No Content"
        205 -> "Reset Content"
        206 -> "Partial Content"
        300 -> "Multiple Choices"
        301 -> "Moved Permanently"
        302 -> "Found"
        303 -> "See Other"
        304 -> "Not Modified"
        307 -> "Temporary Redirect"
        308 -> "Permanent Redirect"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        402 -> "Payment Required"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        406 -> "Not Acceptable"
        407 -> "Proxy Authentication Required"
        408 -> "Request Timeout"
        409 -> "Conflict"
        410 -> "Gone"
        411 -> "Length Required"
        412 -> "Precondition Failed"
        413 -> "Payload Too Large"
        414 -> "URI Too Long"
        415 -> "Unsupported Media Type"
        416 -> "Range Not Satisfiable"
        417 -> "Expectation Failed"
        418 -> "I'm a Teapot"
        421 -> "Misdirected Request"
        422 -> "Unprocessable Content"
        425 -> "Too Early"
        426 -> "Upgrade Required"
        428 -> "Precondition Required"
        429 -> "Too Many Requests"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        505 -> "HTTP Version Not Supported"
        else -> "Status"
    }

    fun writeRequest(
        output: OutputStream,
        method: String,
        target: String,
        headers: List<MithaqHttpHeader>,
        body: ByteArray?,
    ) {
        require(isToken(method)) { "invalid HTTP method" }
        require(isValidRequestTarget(target)) { "invalid HTTP request target" }
        val head = StringBuilder()
        head.append(method).append(' ').append(target).append(" HTTP/1.1\r\n")
        for (header in headers) {
            require(isValidHeaderName(header.name)) { "invalid header name: ${header.name}" }
            require(isValidHeaderValue(header.value)) { "invalid header value for ${header.name}" }
            head.append(header.name).append(": ").append(header.value).append("\r\n")
        }
        head.append("\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        if (body != null && body.isNotEmpty()) output.write(body)
        output.flush()
    }

    fun writeResponse(
        output: OutputStream,
        requestMethod: String,
        response: MithaqHttpResponse,
    ) {
        val status = response.statusCode
        require(status in 200..599) { "final response status must be in 200..599" }
        val reason = response.reasonPhrase.ifEmpty { defaultReason(status) }
        require(isValidReasonPhrase(reason)) { "invalid HTTP reason phrase" }
        val body = response.rawBody() ?: ByteArray(0)
        val statusForbidsBody = status in 200..299 && (status == 204 || status == 205) ||
            status == 304
        val writeBody = !statusForbidsBody && requestMethod != "HEAD"

        val head = StringBuilder()
        head.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        for (header in response.headers) {
            if (isReservedResponseHeader(header.name)) continue
            require(isValidHeaderName(header.name)) { "invalid header name: ${header.name}" }
            require(isValidHeaderValue(header.value)) { "invalid header value for ${header.name}" }
            head.append(header.name).append(": ").append(header.value).append("\r\n")
        }
        if (!statusForbidsBody) {
            // HEAD keeps the length the GET body would have had, but no bytes follow.
            head.append("Content-Length: ").append(body.size).append("\r\n")
        }
        head.append("Connection: close\r\n\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        if (writeBody && body.isNotEmpty()) output.write(body)
        output.flush()
    }

    fun readRequest(input: InputStream, limits: HttpLimits): WireRequest {
        val budget = HeaderBudget(limits.maxHeaderBytes, 431)
        val requestLine = readLine(input, limits.maxHeaderBytes, budget)
            ?: throw HttpWireException(400, "empty request")
        val parts = requestLine.split(' ')
        if (parts.size != 3) throw HttpWireException(400, "malformed request line")
        val method = parts[0]
        val target = parts[1]
        val version = parts[2]
        if (!isToken(method)) throw HttpWireException(400, "invalid method")
        if (!isValidRequestTarget(target)) throw HttpWireException(400, "invalid request target")
        if (version != "HTTP/1.1" && version != "HTTP/1.0") {
            throw HttpWireException(505, "unsupported HTTP version")
        }
        val headers = readHeaders(input, budget, limits.maxHeaderCount, 431)
        if (version == "HTTP/1.1" && headers.count { it.name.equals("Host", ignoreCase = true) } != 1) {
            throw HttpWireException(400, "HTTP/1.1 requires exactly one Host header")
        }
        if (headers.any { it.name.equals("Expect", ignoreCase = true) }) {
            throw HttpWireException(417, "Expect is not supported")
        }
        val chunked = transferEncoding(headers)
        val length = contentLength(headers, limits.maxBodyBytes)
        if (chunked && length != null) {
            throw HttpWireException(400, "both Transfer-Encoding and Content-Length")
        }
        val body = when {
            chunked -> readChunked(input, limits, maxBytes = limits.maxBodyBytes)
            length != null -> readFixed(input, length.toInt(), 400)
            else -> ByteArray(0)
        }
        return WireRequest(method, target, version, headers, body)
    }

    fun readResponse(
        input: InputStream,
        requestMethod: String,
        limits: HttpLimits,
    ): MithaqHttpResponse {
        var informational = 0
        while (true) {
            val budget = HeaderBudget(limits.maxHeaderBytes, 400)
            val statusLine = readLine(input, limits.maxHeaderBytes, budget)
                ?: throw HttpWireException(400, "empty response")
            val parts = statusLine.split(' ', limit = 3)
            if (parts.size < 2) throw HttpWireException(400, "malformed status line")
            val version = parts[0]
            if (version != "HTTP/1.1" && version != "HTTP/1.0") {
                throw HttpWireException(400, "unsupported response version")
            }
            val statusText = parts[1]
            if (statusText.length != 3 || !statusText.all { it in '0'..'9' }) {
                throw HttpWireException(400, "malformed status code")
            }
            val status = statusText.toInt()
            if (status !in 100..599) throw HttpWireException(400, "status code out of range")
            val reason = if (parts.size == 3) parts[2] else ""
            if (!isValidReasonPhrase(reason)) throw HttpWireException(400, "malformed reason phrase")
            val headers = readHeaders(input, budget, limits.maxHeaderCount, 400)

            if (status in 100..199) {
                if (status == 101) throw HttpWireException(400, "protocol upgrade is not supported")
                if (++informational > MAX_INFORMATIONAL_RESPONSES) {
                    throw HttpWireException(400, "too many informational responses")
                }
                continue
            }

            val chunked = transferEncoding(headers)
            val length = contentLength(headers, limits.maxBodyBytes)
            if (chunked && length != null) {
                throw HttpWireException(400, "both Transfer-Encoding and Content-Length")
            }
            val response = MithaqHttpResponse(status, reason.ifEmpty { defaultReason(status) })
            headers.forEach { response.header(it.name, it.value) }
            val bodyAllowed = requestMethod != "HEAD" &&
                status != 204 && status != 205 && status != 304
            val body = when {
                !bodyAllowed -> ByteArray(0)
                chunked -> readChunked(input, limits, maxBytes = limits.maxBodyBytes)
                length != null -> readFixed(input, length.toInt(), 400)
                else -> readToEnd(input, limits.maxBodyBytes)
            }
            if (body.isNotEmpty() || bodyAllowed) response.body(body)
            return response
        }
    }

    private fun readHeaders(
        input: InputStream,
        budget: HeaderBudget,
        maxCount: Int,
        tooLargeStatus: Int,
    ): List<MithaqHttpHeader> {
        val headers = ArrayList<MithaqHttpHeader>()
        while (true) {
            val line = readLine(input, budget.maxBytes, budget)
                ?: throw HttpWireException(400, "unexpected end of headers")
            if (line.isEmpty()) return headers
            if (headers.size >= maxCount) {
                throw HttpWireException(tooLargeStatus, "too many headers")
            }
            if (line[0] == ' ' || line[0] == '\t') {
                throw HttpWireException(400, "obsolete header folding is not supported")
            }
            val colon = line.indexOf(':')
            if (colon <= 0) throw HttpWireException(400, "malformed header line")
            val name = line.substring(0, colon)
            if (!isValidHeaderName(name)) throw HttpWireException(400, "invalid header name")
            val value = line.substring(colon + 1).trim(' ', '\t')
            if (!isValidHeaderValue(value)) throw HttpWireException(400, "invalid header value")
            headers += MithaqHttpHeader(name, value)
        }
    }

    private fun transferEncoding(headers: List<MithaqHttpHeader>): Boolean {
        val fields = headers.filter { it.name.equals("Transfer-Encoding", ignoreCase = true) }
        if (fields.isEmpty()) return false
        val codings = ArrayList<String>()
        for (field in fields) {
            if (field.value.isBlank()) throw HttpWireException(400, "empty Transfer-Encoding")
            for (part in field.value.split(',')) {
                val coding = part.trim().lowercase()
                if (coding.isEmpty()) throw HttpWireException(400, "malformed Transfer-Encoding")
                codings += coding
            }
        }
        if (codings != listOf("chunked")) {
            throw HttpWireException(501, "unsupported Transfer-Encoding")
        }
        return true
    }

    private fun contentLength(headers: List<MithaqHttpHeader>, maxBodyBytes: Long): Long? {
        var result: Long? = null
        for (header in headers) {
            if (!header.name.equals("Content-Length", ignoreCase = true)) continue
            if (header.value.isEmpty()) throw HttpWireException(400, "empty Content-Length")
            for (raw in header.value.split(',')) {
                val token = raw.trim()
                if (token.isEmpty() || !token.all { it in '0'..'9' }) {
                    throw HttpWireException(400, "invalid Content-Length")
                }
                var value = 0L
                for (c in token) {
                    val digit = (c - '0').toLong()
                    if (value > (Long.MAX_VALUE - digit) / 10) {
                        throw HttpWireException(413, "body too large")
                    }
                    value = value * 10 + digit
                    if (value > maxBodyBytes) throw HttpWireException(413, "body too large")
                }
                if (result != null && result != value) {
                    throw HttpWireException(400, "conflicting Content-Length")
                }
                result = value
            }
        }
        return result
    }

    private fun readChunked(input: InputStream, limits: HttpLimits, maxBytes: Long): ByteArray {
        val output = ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val sizeLineBudget = HeaderBudget(MAX_CHUNK_LINE_BYTES, 400)
            val sizeLine = readLine(input, MAX_CHUNK_LINE_BYTES, sizeLineBudget)
                ?: throw HttpWireException(400, "missing chunk size")
            val sizeText = sizeLine.substringBefore(';').trim()
            if (sizeText.isEmpty() || !sizeText.all { isHexDigit(it) }) {
                throw HttpWireException(400, "invalid chunk size")
            }
            val size = sizeText.toLongOrNull(16)
                ?: throw HttpWireException(400, "invalid chunk size")
            if (size < 0L) throw HttpWireException(400, "invalid chunk size")
            if (size == 0L) {
                val trailerBudget = HeaderBudget(limits.maxHeaderBytes, 400)
                var trailers = 0
                while (true) {
                    val line = readLine(input, limits.maxHeaderBytes, trailerBudget)
                        ?: throw HttpWireException(400, "unexpected end of trailers")
                    if (line.isEmpty()) break
                    if (++trailers > limits.maxHeaderCount) {
                        throw HttpWireException(400, "too many trailers")
                    }
                    validateHeaderLine(line)
                }
                return output.toByteArray()
            }
            if (size > maxBytes - total) throw HttpWireException(413, "body too large")
            copyExactly(input, output, size)
            total += size
            if (input.read() != '\r'.code || input.read() != '\n'.code) {
                throw HttpWireException(400, "missing chunk terminator")
            }
        }
    }

    private fun validateHeaderLine(line: String) {
        if (line[0] == ' ' || line[0] == '\t') {
            throw HttpWireException(400, "obsolete header folding is not supported")
        }
        val colon = line.indexOf(':')
        if (colon <= 0) throw HttpWireException(400, "malformed trailer line")
        val name = line.substring(0, colon)
        if (!isValidHeaderName(name)) throw HttpWireException(400, "invalid trailer name")
        val value = line.substring(colon + 1).trim(' ', '\t')
        if (!isValidHeaderValue(value)) throw HttpWireException(400, "invalid trailer value")
    }

    private fun readFixed(input: InputStream, length: Int, errorStatus: Int): ByteArray {
        val target = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(target, offset, length - offset)
            if (count < 0) throw HttpWireException(errorStatus, "truncated body")
            if (count == 0) continue
            offset += count
        }
        return target
    }

    private fun copyExactly(input: InputStream, output: OutputStream, length: Long) {
        val buffer = ByteArray(8 * 1024)
        var remaining = length
        while (remaining > 0L) {
            val want = minOf(remaining, buffer.size.toLong()).toInt()
            val count = input.read(buffer, 0, want)
            if (count < 0) throw HttpWireException(400, "truncated chunk")
            if (count == 0) continue
            output.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun readToEnd(input: InputStream, maxBytes: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            if (count == 0) continue
            total += count
            if (total > maxBytes) throw HttpWireException(413, "body too large")
            output.write(buffer, 0, count)
        }
    }

    private fun readLine(
        input: InputStream,
        maxBytes: Int,
        budget: HeaderBudget?,
    ): String? {
        val output = ByteArrayOutputStream(minOf(maxBytes, 256).coerceAtLeast(16))
        var any = false
        while (true) {
            val value = input.read()
            if (value < 0) {
                if (!any) return null
                throw HttpWireException(400, "unexpected end of line")
            }
            any = true
            if (budget != null) {
                budget.add(1)
            } else if (output.size() + 1 > maxBytes) {
                throw HttpWireException(400, "line too long")
            }
            if (value == '\n'.code) {
                val bytes = output.toByteArray()
                if (bytes.isEmpty() || bytes[bytes.size - 1] != '\r'.code.toByte()) {
                    throw HttpWireException(400, "line must end with CRLF")
                }
                for (i in 0 until bytes.size - 1) {
                    if (bytes[i] == '\r'.code.toByte() || bytes[i] == '\n'.code.toByte()) {
                        throw HttpWireException(400, "bare CR or LF in line")
                    }
                }
                return String(bytes, 0, bytes.size - 1, Charsets.ISO_8859_1)
            }
            if (output.size() >= maxBytes) {
                if (budget != null) budget.add(1)
                throw HttpWireException(400, "line too long")
            }
            output.write(value)
        }
    }

    private fun isHexDigit(c: Char): Boolean =
        c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun isReservedResponseHeader(name: String): Boolean =
        name.equals("Connection", ignoreCase = true) ||
            name.equals("Content-Length", ignoreCase = true) ||
            name.equals("Transfer-Encoding", ignoreCase = true)

    private class HeaderBudget(val maxBytes: Int, private val tooLargeStatus: Int) {
        private var used = 0

        fun add(count: Int) {
            if (count > maxBytes - used) {
                throw HttpWireException(tooLargeStatus, "header block exceeds $maxBytes bytes")
            }
            used += count
        }
    }
}

/** Reads an InputStream completely, refusing to allocate past [maxBytes]. */
internal fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return output.toByteArray()
        if (count == 0) continue
        total += count
        if (total > maxBytes) throw IOException("body exceeds $maxBytes bytes")
        output.write(buffer, 0, count)
    }
}
