package org.bolusai.mealphoto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The plain HTTP codec of the compatible adapter on the local network (ADR 0062). */
class Http11Test {
    private val request = PhotoRequest(ProviderUrl("http", "mini-pc.lan", 11434, "/v1/chat/completions"),
        listOf("content-type" to "application/json"), "{\"a\":\"é\"}")

    @Test fun theRequestIsAPostWithHostLengthAndClose() {
        val text = Http11.encode(request).decodeToString()
        assertTrue(text.startsWith("POST /v1/chat/completions HTTP/1.1\r\nHost: mini-pc.lan:11434\r\n"))
        assertTrue(text.contains("content-type: application/json\r\n"))
        assertTrue(text.contains("Content-Length: 10\r\n"), "length counts bytes, not characters")
        assertTrue(text.endsWith("Connection: close\r\n\r\n{\"a\":\"é\"}"))
        assertFailsWith<IllegalArgumentException> {
            Http11.encode(PhotoRequest(request.url, listOf("x" to "a\r\nInjected: 1"), ""))
        }
    }

    @Test fun answersByLengthByChunksAndUntilCloseAreRead() {
        fun decode(text: String) = Http11.decode(text.encodeToByteArray())
        assertEquals(PhotoExchange.Answered(200, "{}"), decode("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}"))
        assertEquals(PhotoExchange.Answered(200, "hola mundo"),
            decode("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\nhola\r\n6;x=y\r\n mundo\r\n0\r\n\r\n"))
        assertEquals(PhotoExchange.Answered(500, "boom"), decode("HTTP/1.0 500 Internal\r\n\r\nboom"))
    }

    @Test fun brokenAnswersAreUnreachableWithAStableCause() {
        fun decode(text: String) = Http11.decode(text.encodeToByteArray())
        assertEquals(PhotoExchange.Unreachable("http.incomplete_head"), decode("HTTP/1.1 200 OK\r\n"))
        assertEquals(PhotoExchange.Unreachable("http.bad_status_line"), decode("SSH-2.0\r\n\r\n"))
        assertEquals(PhotoExchange.Unreachable("http.truncated_body"), decode("HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\n{}"))
        assertEquals(PhotoExchange.Unreachable("http.bad_chunks"), decode("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\n"))
    }
}
