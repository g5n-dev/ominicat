package io.ominicat.providers;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** Shared connection pool, finite response budget and body deadline for compatible HTTP APIs. */
final class CompatibleClient {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    final String model;
    final int maxBytes;
    private final URI base;
    private final String key;
    private final Duration timeout;
    private final int bodyIdleTimeoutMillis;

    CompatibleClient(Map<String, String> options) {
        String address = options.getOrDefault("baseUrl", "https://api.openai.com/v1").replaceAll("/+$", "");
        base = URI.create(address);
        if (base.getHost() == null || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null) {
            throw new IllegalArgumentException("baseUrl must be an HTTP(S) URL without userinfo, query or fragment");
        }
        boolean local = Set.of("localhost", "127.0.0.1", "[::1]", "::1").contains(base.getHost());
        if (!"https".equals(base.getScheme()) && !(local && "http".equals(base.getScheme()))) {
            throw new IllegalArgumentException("baseUrl requires HTTPS (HTTP is allowed only on loopback)");
        }
        model = options.get("model");
        if (model == null || model.isBlank()) throw new IllegalArgumentException("model is required");
        String env = options.getOrDefault("apiKeyEnv", "OPENAI_API_KEY");
        key = env.isBlank() ? "" : System.getenv(env);
        if ((key == null || key.isBlank()) && !(local && env.isBlank())) {
            throw new IllegalArgumentException("missing provider credential environment variable: " + env);
        }
        timeout = Duration.ofSeconds(Options.integer(options, "timeoutSeconds", 30, 1, 300));
        bodyIdleTimeoutMillis = Options.integer(options, "bodyIdleTimeoutMillis", 0, 0, 300_000);
        maxBytes = Options.integer(options, "maxResponseBytes", 8 * 1024 * 1024, 1024, 64 * 1024 * 1024);
    }

    Response post(String path, Object json) throws IOException, InterruptedException {
        return post(path, json, 0);
    }

    Response post(String path, Object json, int progressMillis) throws IOException, InterruptedException {
        var body = HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(json));
        return post(path, body, "application/json", progressMillis);
    }

    Response post(String path, byte[] body, String contentType) throws IOException, InterruptedException {
        return post(path, HttpRequest.BodyPublishers.ofByteArray(body), contentType);
    }

    Response post(String path, HttpRequest.BodyPublisher body, String contentType) throws IOException, InterruptedException {
        return post(path, body, contentType, 0);
    }

    Response post(String path, HttpRequest.BodyPublisher body, String contentType, int progressMillis)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
                .header("Content-Type", contentType).POST(body);
        if (key != null && !key.isBlank()) request.header("Authorization", "Bearer " + key);
        HttpResponse<Flow.Publisher<List<ByteBuffer>>> response;
        try {
            response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofPublisher());
        } catch (HttpTimeoutException failure) {
            throw ProviderTimeout.request(failure);
        }
        var budget = new BodyDeadline(timeout, progressMillis);
        PublisherInputStream stream = new PublisherInputStream(bodyIdleTimeoutMillis, budget);
        try { response.body().subscribe(stream); }
        catch (RuntimeException | Error failure) {
            try { stream.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            stream.close();
            throw new ProviderException("provider returned HTTP " + response.statusCode(), response.statusCode());
        }
        // The scheduled close also releases the HTTP exchange while downstream
        // is busy. Readers enforce the same clock even if this task runs late.
        ScheduledFuture<?> deadline = ProviderTimers.schedule(() -> {
            try { stream.expire(); } catch (IOException ignored) { /* best effort deadline */ }
        }, budget.hardRemaining(System.nanoTime()));
        return new Response(stream, deadline, maxBytes, budget, lengthHint(response));
    }

    private int lengthHint(HttpResponse<?> response) {
        try {
            long length = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            return length > 0 && length <= maxBytes ? (int) length : -1;
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    record Response(InputStream stream, ScheduledFuture<?> deadline, int maxBytes, ResponseBudget budget,
                    int lengthHint) implements AutoCloseable {
        Response { stream = new BudgetedInputStream(stream, maxBytes); }
        Response(InputStream stream, ScheduledFuture<?> deadline, int maxBytes, AtomicBoolean expired, int lengthHint) {
            this(stream, deadline, maxBytes, expired::get, lengthHint);
        }
        Response(InputStream stream, ScheduledFuture<?> deadline, int maxBytes, AtomicBoolean expired) {
            this(stream, deadline, maxBytes, expired, -1);
        }
        Response(InputStream stream, ScheduledFuture<?> deadline, int maxBytes) {
            this(stream, deadline, maxBytes, () -> false, -1);
        }
        boolean timedOut() { return budget.timedOut(); }

        // Recheck after parsing or snapshotting. A successful read only covers
        // the bytes and cannot authorize delivery of a result that is now late.
        void checkActive() throws IOException {
            PublisherInputStream.checkInterrupted();
            if (timedOut()) throw budget.timeoutFailure();
        }

        byte[] bytes() throws IOException {
            // A length hint limits reallocations, never the required reads. Avoid reserving
            // a multi-megabyte response on headers alone, and always verify actual EOF.
            int initial = lengthHint > 0 ? Math.min(65_536, lengthHint) : 512;
            byte[] body = new byte[Math.min(initial, maxBytes)];
            int size = 0;
            while (true) {
                PublisherInputStream.checkInterrupted();
                if (size == body.length) {
                    int extra = stream.read();
                    if (extra < 0) break;
                    int capacity = size + Math.min(size, maxBytes - size);
                    if (lengthHint > size) capacity = Math.min(capacity, lengthHint);
                    body = Arrays.copyOf(body, capacity);
                    body[size++] = (byte) extra;
                } else {
                    int count = stream.read(body, size, body.length - size);
                    if (count < 0) break;
                    size += count;
                }
            }
            checkActive();
            return size == body.length ? body : Arrays.copyOf(body, size);
        }
        @Override public void close() throws IOException { deadline.cancel(false); stream.close(); }
    }

    /** Counts raw bytes before UTF-8 decoding, including ignored SSE fields and carriage returns. */
    private static final class BudgetedInputStream extends FilterInputStream {
        private final int limit;
        private long consumed;
        private BudgetedInputStream(InputStream source, int limit) { super(source); this.limit = limit; }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value != -1 && ++consumed > limit) throw new IOException("provider response exceeded byte budget");
            return value;
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) return 0;
            int permitted = (int) Math.min(length, Math.max(1, limit - consumed + 1));
            int count = in.read(bytes, offset, permitted);
            if (count > 0 && (consumed += count) > limit) throw new IOException("provider response exceeded byte budget");
            return count;
        }
    }
}
