package flight.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static flight.client.Jsons.*;

final class Connection implements AutoCloseable {
    private static final int FRAME_LIMIT = 16384;
    private final Object state = new Object();
    private final Object opening = new Object();
    private final Map<String, CompletableFuture<JsonObject>> pending = new HashMap<>();
    private final ScheduledExecutorService maintenance = Executors.newSingleThreadScheduledExecutor(task -> daemon(task, "flight-keepalive"));
    private final String host;
    private final int port;
    private static final long KEEPALIVE_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final long RECONNECT_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(2);
    private Link link;
    private String session;
    private long processed;
    private long lastPing;
    private long lastAttempt;
    private boolean closed;
    private volatile Consumer<JsonObject> events = event -> {};
    private volatile Runnable sessionLost = () -> {};
    private volatile Consumer<Boolean> connectionStatus = connected -> {};

    Connection() {
        var settings = readSettings();
        host = setting(settings, "FLIGHT_HOST", "127.0.0.1");
        port = Integer.parseInt(setting(settings, "FLIGHT_PORT", "4700"));
        if (host.isBlank() || port < 1 || port > 65535) throw new IllegalArgumentException("Invalid client host or port");
        maintenance.scheduleWithFixedDelay(this::maintain, 1, 1, TimeUnit.SECONDS);
    }

    private static JsonObject readSettings() {
        Path path;
        try {
            var location = Path.of(Connection.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            path = (Files.isDirectory(location) ? location : location.getParent()).resolve("client.config.json");
        } catch (URISyntaxException error) {
            throw new IllegalStateException("Cannot locate client executable", error);
        }
        if (Files.notExists(path)) return new JsonObject();
        try (var input = Files.newBufferedReader(path)) {
            var value = JsonParser.parseReader(input);
            if (value.isJsonObject()) return value.getAsJsonObject();
        } catch (IOException | com.google.gson.JsonParseException ignored) {
            // Report the file name without echoing its content.
        }
        throw new IllegalArgumentException("Cannot read JSON config: " + path);
    }

    private static String setting(JsonObject settings, String key, String fallback) {
        var override = System.getenv(key);
        if (override != null && !override.isEmpty()) return override;
        var value = settings.get(key);
        if (value == null || value.isJsonNull()) return fallback;
        if (!value.isJsonPrimitive()) throw new IllegalArgumentException("Invalid client setting " + key);
        return value.getAsString();
    }

    void onEvent(Consumer<JsonObject> callback) { events = callback; }
    void onSessionLost(Runnable callback) { sessionLost = callback; }
    void onConnectionStatus(Consumer<Boolean> callback) { connectionStatus = callback; }

    boolean isConnected() {
        synchronized (state) { return !closed && link != null; }
    }

    String endpoint() { return host + ":" + port; }

    private void notifyStatus(boolean connected) {
        try { connectionStatus.accept(connected); }
        catch (RuntimeException ignored) {}
    }

    void open() throws IOException {
        synchronized (opening) {
            String resume;
            long cursor;
            synchronized (state) {
                if (closed) throw new IOException("Connection closed");
                if (link != null) return;
                resume = session;
                cursor = processed;
            }
            var socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(host, port), 3000);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(5000);
                var next = new Link(socket);
                var request = obj("handler", "CONNECT", "requestId", id(), "lastProcessedSeq", cursor);
                if (resume != null) request.addProperty("sessionId", resume);
                write(next, request);
                var response = read(next);
                if (!"RESPONSE".equals(str(response, "handler")) || !str(request, "requestId").equals(str(response, "requestId")))
                    throw new IOException("Invalid connection response");
                try {
                    checked(response);
                } catch (ProtocolError error) {
                    if (resume != null && ("E_SESSION_INVALID".equals(error.code) || "E_INVALID_RESUME".equals(error.code))) {
                        reset();
                        sessionLost.run();
                        throw new ProtocolError("E_SESSION_INVALID", "");
                    }
                    throw error;
                }
                String accepted = str(response, "sessionId");
                if (accepted.isEmpty() || (resume != null && !accepted.equals(resume)))
                    throw new IOException("Invalid session");
                socket.setSoTimeout(0);
                synchronized (state) {
                    if (closed) throw new IOException("Connection closed");
                    session = accepted;
                    link = next;
                    lastPing = System.nanoTime();
                }
                notifyStatus(true);
                daemon(() -> receive(next), "flight-reader").start();
            } catch (IOException | RuntimeException error) {
                close(socket);
                notifyStatus(false);
                throw error;
            }
        }
    }

    JsonObject call(String type, JsonObject fields) throws Exception {
        var request = fields.deepCopy();
        request.addProperty("handler", type);
        String requestId = id();
        request.addProperty("requestId", requestId);
        var answer = new CompletableFuture<JsonObject>();
        open();
        Link initial;
        synchronized (state) {
            pending.put(requestId, answer);
            initial = link;
        }
        try {
            try {
                Link sent = transmit(request);
                return checked(await(answer, sent));
            } catch (TimeoutException | Disconnected error) {
                boolean reconnect;
                synchronized (state) { reconnect = link == null || link != initial; }
                if (!reconnect && !(error instanceof Disconnected)) throw new IOException("Request timed out");
                open();
                try {
                    return checked(answer.get(900, TimeUnit.MILLISECONDS));
                } catch (TimeoutException unsettled) {
                    if (!retryable(type, request)) throw new IOException("Connection interrupted");
                    return retry(request, answer);
                }
            }
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        } finally {
            synchronized (state) { pending.remove(requestId); }
        }
    }

    private JsonObject retry(JsonObject request, CompletableFuture<JsonObject> answer) throws Exception {
        String retryId = id();
        synchronized (state) { pending.put(retryId, answer); }
        try {
            request.addProperty("requestId", retryId);
            transmit(request);
            return checked(answer.get(20, TimeUnit.SECONDS));
        } catch (TimeoutException error) {
            throw new IOException("Request timed out");
        } finally {
            synchronized (state) { pending.remove(retryId); }
        }
    }

    private static boolean retryable(String type, JsonObject request) {
        return request.has("idempotencyKey") || type.startsWith("GET_")
            || type.startsWith("LIST_") || type.equals("SEARCH_FLIGHTS");
    }

    private void maintain() {
        boolean needOpen;
        long now = System.nanoTime();
        synchronized (state) {
            if (closed) return;
            if (link != null) {
                if (now - lastPing < KEEPALIVE_INTERVAL_NANOS) return;
                needOpen = false;
            } else {
                if (now - lastAttempt < RECONNECT_INTERVAL_NANOS) return;
                lastAttempt = now;
                needOpen = true;
            }
        }
        try {
            if (needOpen) open();
            transmit(obj("handler", "KEEPALIVE", "requestId", id()));
            synchronized (state) { lastPing = System.nanoTime(); }
            notifyStatus(true);
        } catch (IOException | RuntimeException ignored) {
            boolean alive;
            synchronized (state) { alive = !closed && link != null; }
            notifyStatus(alive);
        }
    }

    private JsonObject await(CompletableFuture<JsonObject> answer, Link source) throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        synchronized (state) {
            while (!answer.isDone() && link == source) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new TimeoutException();
                TimeUnit.NANOSECONDS.timedWait(state, remaining);
            }
            if (!answer.isDone()) throw new Disconnected();
            return answer.get();
        }
    }

    private Link transmit(JsonObject request) throws IOException {
        Link current;
        boolean dropped = false;
        synchronized (state) {
            if (link == null) throw new Disconnected();
            current = link;
            request.addProperty("lastProcessedSeq", processed);
            try {
                write(current, request);
                return current;
            } catch (Disconnected error) {
                dropped = drop(current);
                if (!dropped) throw error;
            }
        }
        if (dropped) notifyStatus(false);
        throw new Disconnected();
    }

    private void receive(Link source) {
        try {
            for (;;) {
                var frame = read(source);
                synchronized (state) {
                    if (link != source) return;
                    long sequence = num(frame, "seq");
                    if (sequence < 1 || !session.equals(str(frame, "sessionId"))) break;
                    if (sequence <= processed) continue;
                    if (sequence != processed + 1) break;
                    String handler = str(frame, "handler");
                    if ("NOTIFICATION".equals(handler)) events.accept(frame);
                    else if ("RESPONSE".equals(handler)) {
                        var reply = pending.get(str(frame, "requestId"));
                        if (reply != null) reply.complete(frame);
                    } else break;
                    processed = sequence;
                    state.notifyAll();
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Resume uses the highest sequence consumed by the reader.
        } finally {
            boolean dropped;
            synchronized (state) { dropped = drop(source); }
            if (dropped) notifyStatus(false);
        }
    }

    void reset() {
        boolean dropped;
        synchronized (opening) {
            synchronized (state) {
                dropped = drop(link);
                session = null;
                processed = 0;
                var error = new ProtocolError("E_SESSION_INVALID", "");
                pending.values().forEach(future -> future.completeExceptionally(error));
                pending.clear();
                state.notifyAll();
            }
        }
        if (dropped) notifyStatus(false);
    }

    @Override public void close() {
        synchronized (state) { closed = true; }
        maintenance.shutdownNow();
        reset();
    }

    static Thread daemon(Runnable task, String name) {
        var thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private boolean drop(Link source) {
        if (source != null && link == source) {
            link = null;
            close(source.socket);
            state.notifyAll();
            return true;
        }
        return false;
    }

    private static void close(Socket socket) {
        try { socket.close(); } catch (IOException ignored) {}
    }

    private static String id() { return UUID.randomUUID().toString(); }

    private static JsonObject checked(JsonObject response) throws ProtocolError {
        if (num(response, "code") != 200)
            throw new ProtocolError(str(response, "error"), str(response, "field"));
        return response;
    }

    private static JsonObject read(Link link) throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (int i = 0; i < FRAME_LIMIT; ++i) {
            int next = link.input.read();
            if (next == -1) throw new EOFException();
            if (next == '\n') {
                try {
                    return JsonParser.parseString(bytes.toString(StandardCharsets.UTF_8)).getAsJsonObject();
                } catch (RuntimeException error) {
                    throw new IOException("Invalid server response", error);
                }
            }
            bytes.write(next);
        }
        throw new IOException("Server response exceeds the frame limit");
    }

    private static void write(Link link, JsonObject request) throws IOException {
        var bytes = (encode(request) + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > FRAME_LIMIT) throw new IOException("Request exceeds the frame limit");
        try {
            link.output.write(bytes);
            link.output.flush();
        } catch (IOException error) {
            throw new Disconnected();
        }
    }

    private static final class Link {
        final Socket socket;
        final BufferedInputStream input;
        final OutputStream output;

        Link(Socket socket) throws IOException {
            this.socket = socket;
            input = new BufferedInputStream(socket.getInputStream());
            output = socket.getOutputStream();
        }
    }

    static final class ProtocolError extends IOException {
        final String code;
        final String field;

        ProtocolError(String code, String field) {
            super(code);
            this.code = code;
            this.field = field;
        }
    }

    private static final class Disconnected extends IOException {
        Disconnected() { super("Connection interrupted"); }
    }
}
