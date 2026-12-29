package com.iamfaizankhalid.mithaq.sdk

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class MithaqHttpWireTest {
    private val limits = HttpLimits(
        maxHeaderBytes = 1024,
        maxHeaderCount = 16,
        maxBodyBytes = 1024,
    )

    @Test
    fun urlPreservesDeviceIdCaseAndDefaultsToPort80() {
        val url = MithaqHttpUrl.parse("mithaq://ARTXKAIUIHNI43GE35L34HKLFE/messages?limit=50")
        assertEquals("ARTXKAIUIHNI43GE35L34HKLFE", url.deviceId)
        assertEquals(80, url.port)
        assertEquals("/messages", url.path)
        assertEquals("limit=50", url.query)
        assertEquals("/messages?limit=50", url.target)
        assertEquals("mithaq://ARTXKAIUIHNI43GE35L34HKLFE/messages?limit=50", url.toString())

        val builder = MithaqHttpUrl.parse("MITHAQ://DeviceCase:8080")
        assertEquals("DeviceCase", builder.deviceId)
        assertEquals(8080, builder.port)
        assertEquals("/", builder.path)
        assertNull(builder.query)
        assertEquals("mithaq://DeviceCase:8080/", builder.toString())

        assertEquals("/", MithaqHttpUrl.parse("mithaq://Host?x=1").path)
        assertEquals("x=1", MithaqHttpUrl.parse("mithaq://Host?x=1").query)
    }

    @Test
    fun urlRejectsUnsupportedOrAmbiguousForms() {
        for (bad in listOf(
            "http://HOST/",
            "mithaq://",
            "mithaq://HOST:0/",
            "mithaq://HOST:65536/",
            "mithaq://HOST:/",
            "mithaq://HOST:abc/",
            "mithaq://HOST:1:2/",
            "mithaq://[::1]:80/",
            "mithaq://user@HOST/",
            "mithaq://HOST/path#fragment",
            "mithaq://HOST/with space",
            "mithaq://HOST\\path",
        )) {
            assertTrue("expected rejection for $bad", runCatching { MithaqHttpUrl.parse(bad) }.isFailure)
        }
    }

    @Test
    fun requestWithContentLengthRoundTrips() {
        val output = ByteArrayOutputStream()
        val body = "{\"hello\":\"world\"}".toByteArray()
        HttpWire.writeRequest(
            output,
            "POST",
            "/messages?limit=5",
            listOf(
                MithaqHttpHeader("Host", "DEVICE"),
                MithaqHttpHeader("Content-Type", "application/json"),
                MithaqHttpHeader("Content-Length", body.size.toString()),
                MithaqHttpHeader("Connection", "close"),
            ),
            body,
        )
        val request = HttpWire.readRequest(ByteArrayInputStream(output.toByteArray()), limits)
        assertEquals("POST", request.method)
        assertEquals("/messages?limit=5", request.target)
        assertEquals("HTTP/1.1", request.version)
        assertEquals("application/json", request.headers.first { it.name == "Content-Type" }.value)
        assertArrayEquals(body, request.body)
    }

    @Test
    fun requestDecodesChunkedBodyAndTrailers() {
        val raw = (
            "PUT /x HTTP/1.1\r\n" +
                "Host: DEVICE\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "\r\n" +
                "4\r\nWiki\r\n" +
                "5;ext=1\r\npedia\r\n" +
                "0\r\n" +
                "X-Trailer: yes\r\n" +
                "\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val request = HttpWire.readRequest(ByteArrayInputStream(raw), limits)
        assertEquals("PUT", request.method)
        assertEquals("Wikipedia", String(request.body))
    }

    @Test
    fun requestRejectsMalformedFramingAndLimits() {
        fun read(raw: String): HttpWireException =
            runCatching {
                HttpWire.readRequest(
                    ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)),
                    limits,
                )
            }.exceptionOrNull() as? HttpWireException
                ?: throw AssertionError("expected HttpWireException for $raw")

        assertEquals(400, read("GET / HTTP/1.1\r\n\r\n").statusCode) // missing Host
        assertEquals(505, read("GET / HTTP/2.0\r\nHost: D\r\n\r\n").statusCode)
        assertEquals(400, read("GET / HTTP/1.1\nHost: D\n\n").statusCode) // bare LF
        assertEquals(431, read("GET / HTTP/1.1\r\nHost: D\r\nX: " + "a".repeat(2000) + "\r\n\r\n").statusCode)
        assertEquals(
            400,
            read(
                "POST / HTTP/1.1\r\nHost: D\r\nContent-Length: 5\r\n" +
                    "Transfer-Encoding: chunked\r\n\r\n0\r\n\r\n",
            ).statusCode,
        )
        assertEquals(
            400,
            read("POST / HTTP/1.1\r\nHost: D\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nx").statusCode,
        )
        assertEquals(
            413,
            read("POST / HTTP/1.1\r\nHost: D\r\nContent-Length: 1025\r\n\r\n").statusCode,
        )
        assertEquals(
            501,
            read("POST / HTTP/1.1\r\nHost: D\r\nTransfer-Encoding: gzip\r\n\r\n").statusCode,
        )
    }

    @Test
    fun responseRoundTripsAndHeadKeepsContentLength() {
        val output = ByteArrayOutputStream()
        HttpWire.writeResponse(
            output,
            "GET",
            MithaqHttpResponse(201, "Made")
                .header("Content-Type", "text/plain")
                .header("Content-Length", "999") // reserved, must be replaced
                .header("X-Test", "one")
                .header("X-Test", "two")
                .body("hello"),
        )
        val response = HttpWire.readResponse(ByteArrayInputStream(output.toByteArray()), "GET", limits)
        assertEquals(201, response.statusCode)
        assertEquals("Made", response.reasonPhrase)
        assertEquals("hello", response.bodyText())
        assertEquals("text/plain", response.header("content-type"))
        assertEquals(listOf("one", "two"), response.headers("x-test"))
        assertEquals("5", response.header("Content-Length"))
        assertEquals("close", response.header("Connection"))

        val headOutput = ByteArrayOutputStream()
        HttpWire.writeResponse(headOutput, "HEAD", MithaqHttpResponse(200).body("abcdef"))
        val headResponse = HttpWire.readResponse(
            ByteArrayInputStream(headOutput.toByteArray()),
            "HEAD",
            limits,
        )
        assertEquals("6", headResponse.header("Content-Length"))
        assertEquals(0, headResponse.bodyBytes().size)
        assertEquals(0, headResponse.bodyLength)

        val noContent = ByteArrayOutputStream()
        HttpWire.writeResponse(
            noContent,
            "GET",
            MithaqHttpResponse(205).body("must not be sent"),
        )
        assertFalse(String(noContent.toByteArray(), Charsets.ISO_8859_1).contains("Content-Length"))
        assertFalse(String(noContent.toByteArray(), Charsets.ISO_8859_1).contains("must not be sent"))
        val reset = HttpWire.readResponse(
            ByteArrayInputStream(noContent.toByteArray()),
            "GET",
            limits,
        )
        assertEquals(205, reset.statusCode)
        assertEquals(0, reset.bodyBytes().size)
    }

    @Test
    fun responseReadsChunkedCloseDelimitedAndInformational() {
        val chunked = (
            "HTTP/1.1 100 Continue\r\n\r\n" +
                "HTTP/1.1 200 OK\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n" +
                "3\r\nabc\r\n" +
                "2\r\nde\r\n" +
                "0\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val parsed = HttpWire.readResponse(ByteArrayInputStream(chunked), "GET", limits)
        assertEquals(200, parsed.statusCode)
        assertEquals("abcde", parsed.bodyText())

        val closeDelimited = "HTTP/1.0 200 OK\r\nX-A: b\r\n\r\nuntil-close"
            .toByteArray(Charsets.ISO_8859_1)
        assertEquals(
            "until-close",
            HttpWire.readResponse(ByteArrayInputStream(closeDelimited), "GET", limits).bodyText(),
        )
    }

    @Test
    fun responseRejectsUnsupportedOrOversizedFraming() {
        fun read(raw: String): HttpWireException =
            runCatching {
                HttpWire.readResponse(
                    ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)),
                    "GET",
                    limits,
                )
            }.exceptionOrNull() as? HttpWireException
                ?: throw AssertionError("expected HttpWireException for $raw")

        assertEquals(400, read("HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nx").statusCode)
        assertEquals(501, read("HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip\r\n\r\n").statusCode)
        assertEquals(413, read("HTTP/1.1 200 OK\r\nContent-Length: 1025\r\n\r\n").statusCode)
        assertEquals(413, read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n401\r\n").statusCode)
        assertEquals(
            400,
            read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n1\r\nxX\r\n0\r\n\r\n").statusCode,
        )
        assertEquals(400, read("HTTP/1.1 101 Switching Protocols\r\n\r\n").statusCode)
        assertEquals(400, read("HTTP/1.1 200 OK\r\nConnection: close\n\n").statusCode)
        assertTrue(runCatching { HttpWire.readResponse(ByteArrayInputStream(ByteArray(0)), "GET", limits) }.exceptionOrNull() is IOException)
    }

    @Test
    fun responseBuilderValidatesHeaderAndStatusInput() {
        assertFalse(runCatching { MithaqHttpResponse(99) }.isSuccess)
        assertFalse(runCatching { MithaqHttpResponse(600) }.isSuccess)
        assertFalse(runCatching { MithaqHttpResponse(200).header("Bad Name", "x") }.isSuccess)
        assertFalse(runCatching { MithaqHttpResponse(200).header("X", "a\r\nb") }.isSuccess)
        assertTrue(runCatching { MithaqHttpResponse(200).header("X-Empty", "") }.isSuccess)
    }
}
