package org.example.lb;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A minimal, just-enough HTTP/1.1 request parser.
 *
 * <p>This is deliberately small: a load balancer is mostly a byte pump, so we
 * only parse what we need to (a) log the request line and (b) read exactly the
 * right number of body bytes before forwarding. Everything else is preserved
 * verbatim as raw header lines.
 *
 * <p>Supported body framing: {@code Content-Length}. Chunked transfer encoding
 * on the request side is out of scope for the challenge; the common case
 * (GET/HEAD and Content-Length POSTs) is covered.
 */
public final class HttpRequest {

    private final String method;
    private final String target;
    private final String version;
    private final List<String> headerLines;
    private final byte[] body;

    private HttpRequest(String method, String target, String version,
                        List<String> headerLines, byte[] body) {
        this.method = method;
        this.target = target;
        this.version = version;
        this.headerLines = headerLines;
        this.body = body;
    }

    /**
     * Reads one full HTTP request from the stream, or returns {@code null} if
     * the client closed the connection before sending a request line.
     */
    public static HttpRequest read(InputStream in) throws IOException {
        String requestLine = readLine(in);
        if (requestLine == null || requestLine.isEmpty()) {
            return null;
        }

        String[] parts = requestLine.split(" ", 3);
        if (parts.length < 3) {
            throw new IOException("Malformed request line: " + requestLine);
        }
        String method = parts[0];
        String target = parts[1];
        String version = parts[2];

        List<String> headers = new ArrayList<>();
        int contentLength = 0;
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            headers.add(line);
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
                contentLength = Integer.parseInt(line.substring(colon + 1).trim());
            }
        }

        byte[] body = contentLength > 0 ? readFully(in, contentLength) : new byte[0];
        return new HttpRequest(method, target, version, headers, body);
    }

    /**
     * Serialises this request for forwarding to {@code backend}: the request
     * line is preserved, the {@code Host} header is rewritten to point at the
     * backend, and {@code Connection}/{@code Proxy-Connection} headers are
     * dropped and replaced with {@code Connection: close} (we do not keep
     * backend connections alive — one request, one connection).
     */
    public byte[] toBytesFor(Backend backend) {
        StringBuilder head = new StringBuilder();
        head.append(method).append(' ').append(target).append(' ').append(version).append("\r\n");

        for (String header : headerLines) {
            String name = headerName(header);
            if (name.equalsIgnoreCase("Host")
                    || name.equalsIgnoreCase("Connection")
                    || name.equalsIgnoreCase("Proxy-Connection")) {
                continue;
            }
            head.append(header).append("\r\n");
        }

        head.append("Host: ").append(backend.host()).append(':').append(backend.port()).append("\r\n");
        head.append("Connection: close\r\n");
        head.append("\r\n");

        byte[] headBytes = head.toString().getBytes(StandardCharsets.ISO_8859_1);
        if (body.length == 0) {
            return headBytes;
        }
        byte[] out = new byte[headBytes.length + body.length];
        System.arraycopy(headBytes, 0, out, 0, headBytes.length);
        System.arraycopy(body, 0, out, headBytes.length, body.length);
        return out;
    }

    public String method() {
        return method;
    }

    public String target() {
        return target;
    }

    public String version() {
        return version;
    }

    private static String headerName(String headerLine) {
        int colon = headerLine.indexOf(':');
        return colon > 0 ? headerLine.substring(0, colon).trim() : headerLine.trim();
    }

    /**
     * Reads a single CRLF-terminated line. Returns {@code null} at end of
     * stream. A bare LF is also accepted as a terminator for robustness.
     */
    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(64);
        int b;
        boolean sawAny = false;
        while ((b = in.read()) != -1) {
            sawAny = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                buffer.write(b);
            }
        }
        if (!sawAny && b == -1) {
            return null;
        }
        return buffer.toString(StandardCharsets.ISO_8859_1);
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(data, read, length - read);
            if (n == -1) {
                throw new IOException("Unexpected EOF: wanted " + length + " body bytes, got " + read);
            }
            read += n;
        }
        return data;
    }
}
