package org.example.lb;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpRequestTest {

    private static HttpRequest read(String raw) throws IOException {
        return HttpRequest.read(new ByteArrayInputStream(raw.getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test
    @DisplayName("read parses the request line of a simple GET")
    void read_simpleGet() throws IOException {
        HttpRequest request = read("GET /index.html HTTP/1.1\r\nHost: example.com\r\n\r\n");

        assertEquals("GET", request.method());
        assertEquals("/index.html", request.target());
        assertEquals("HTTP/1.1", request.version());
    }

    @Test
    @DisplayName("read consumes the body indicated by Content-Length")
    void read_postWithBody() throws IOException {
        String raw = "POST /submit HTTP/1.1\r\n"
                + "Host: example.com\r\n"
                + "Content-Length: 5\r\n"
                + "\r\n"
                + "hello";

        HttpRequest request = read(raw);

        assertEquals("POST", request.method());
        // The forwarded bytes must still carry the 5-byte body.
        String forwarded = new String(request.toBytesFor(new Backend("localhost", 8081)),
                StandardCharsets.ISO_8859_1);
        assertTrue(forwarded.endsWith("hello"));
    }

    @Test
    @DisplayName("read returns null when the client sends nothing")
    void read_emptyStream() throws IOException {
        assertNull(read(""));
    }

    @Test
    @DisplayName("toBytesFor rewrites Host to the backend and forces Connection: close")
    void toBytesFor_rewritesHostAndConnection() throws IOException {
        HttpRequest request = read(
                "GET / HTTP/1.1\r\nHost: front.example\r\nConnection: keep-alive\r\nX-Trace: abc\r\n\r\n");

        String forwarded = new String(request.toBytesFor(new Backend("10.0.0.5", 9000)),
                StandardCharsets.ISO_8859_1);

        assertTrue(forwarded.startsWith("GET / HTTP/1.1\r\n"));
        assertTrue(forwarded.contains("Host: 10.0.0.5:9000\r\n"), "Host must point at the backend");
        assertTrue(forwarded.contains("Connection: close\r\n"), "Connection must be forced to close");
        assertTrue(forwarded.contains("X-Trace: abc\r\n"), "other headers must be preserved");
        assertFalse(forwarded.contains("keep-alive"), "original keep-alive must be dropped");
    }
}
