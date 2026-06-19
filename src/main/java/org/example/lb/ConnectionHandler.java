package org.example.lb;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/**
 * Handles a single accepted client connection: read the request, pick a healthy
 * backend, forward the request, and stream the backend's response back to the
 * client. One instance per connection; run on a worker thread.
 *
 * <p>The flow is intentionally one request -&gt; one connection (no keep-alive),
 * which keeps response framing trivial: we tell the backend
 * {@code Connection: close} and copy bytes until it closes the socket.
 */
public final class ConnectionHandler implements Runnable {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Socket client;
    private final BackendPool pool;
    private final int connectTimeoutMs;

    public ConnectionHandler(Socket client, BackendPool pool, int connectTimeoutMs) {
        this.client = client;
        this.pool = pool;
        this.connectTimeoutMs = connectTimeoutMs;
    }

    @Override
    public void run() {
        String clientAddr = client.getRemoteSocketAddress() == null
                ? "unknown"
                : client.getRemoteSocketAddress().toString();
        try (Socket socket = this.client) {
            InputStream clientIn = socket.getInputStream();
            OutputStream clientOut = socket.getOutputStream();

            HttpRequest request = HttpRequest.read(clientIn);
            if (request == null) {
                return; // client connected then closed without sending anything
            }
            log(clientAddr + " -> " + request.method() + " " + request.target() + " " + request.version());

            Optional<Backend> target = pool.next();
            if (target.isEmpty()) {
                log("No healthy backends available; returning 503 to " + clientAddr);
                writeError(clientOut, 503, "Service Unavailable", "No healthy backend servers available.");
                return;
            }

            forward(request, target.get(), clientOut, clientAddr);
        } catch (IOException e) {
            log("Error handling connection from " + clientAddr + ": " + e.getMessage());
        }
    }

    private void forward(HttpRequest request, Backend backend, OutputStream clientOut, String clientAddr) {
        try (Socket upstream = new Socket()) {
            upstream.connect(new InetSocketAddress(backend.host(), backend.port()), connectTimeoutMs);

            OutputStream upstreamOut = upstream.getOutputStream();
            upstreamOut.write(request.toBytesFor(backend));
            upstreamOut.flush();

            // Stream the response straight through. Because we asked the
            // backend to close the connection, "until EOF" == "whole response".
            long bytes = copy(upstream.getInputStream(), clientOut);
            clientOut.flush();
            log(clientAddr + " <- " + backend + " (" + bytes + " bytes)");
        } catch (IOException e) {
            log("Backend " + backend + " failed: " + e.getMessage() + "; returning 502 to " + clientAddr);
            tryWriteError(clientOut, 502, "Bad Gateway", "Backend server " + backend + " is unreachable.");
        }
    }

    private static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            out.write(buffer, 0, n);
            total += n;
        }
        return total;
    }

    private static void writeError(OutputStream out, int code, String reason, String message) throws IOException {
        byte[] body = (message + "\n").getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n"
                + "\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static void tryWriteError(OutputStream out, int code, String reason, String message) {
        try {
            writeError(out, code, reason, message);
        } catch (IOException ignored) {
            // Client may already be gone; nothing more we can do.
        }
    }

    private static void log(String message) {
        System.out.println("[" + LocalDateTime.now().format(TS) + "] " + message);
    }
}
