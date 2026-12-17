package vn.fabricadvisor.extractor.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs against a fake llama-server built on the JDK HttpServer; needs no network or model. */
class LlamaCppLanguageModelTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final JsonNode schema = mapper.createObjectNode().put("type", "object");

    private record Reply(int status, String body) {
    }

    private HttpServer server(Reply reply, AtomicReference<String> requestBody, AtomicReference<String> auth)
            throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return server;
    }

    private String call(Reply reply, String apiKey, AtomicReference<String> requestBody,
                        AtomicReference<String> auth) throws Exception {
        return call(reply, apiKey, requestBody, auth, schema);
    }

    private String call(Reply reply, String apiKey, AtomicReference<String> requestBody,
                        AtomicReference<String> auth, JsonNode outputSchema) throws Exception {
        var server = server(reply, requestBody, auth);
        try {
            var model = new LlamaCppLanguageModel(mapper, "http://127.0.0.1:" + server.getAddress().getPort(),
                    "demo", apiKey);
            return model.complete("hướng dẫn", "câu hỏi", outputSchema);
        } finally {
            server.stop(0);
        }
    }

    private static String completion(String finishReason, String content) {
        return "{\"choices\":[{\"finish_reason\":\"" + finishReason
                + "\",\"message\":{\"content\":\"" + content + "\"}}]}";
    }

    @Test
    void sendsSchemaAndApiKeyAndReturnsTheContent() throws Exception {
        var body = new AtomicReference<String>();
        var auth = new AtomicReference<String>();

        String content = call(new Reply(200, completion("stop", "{}")), "secret-key", body, auth);

        assertEquals("{}", content);
        assertEquals("Bearer secret-key", auth.get());
        JsonNode sent = mapper.readTree(body.get());
        assertEquals("json_schema", sent.at("/response_format/type").asText());
        assertEquals("object", sent.at("/response_format/json_schema/schema/type").asText());
        assertEquals("demo", sent.path("model").asText());
        assertEquals(0.0, sent.path("temperature").asDouble());
        assertEquals("câu hỏi", sent.at("/messages/1/content").asText());
    }

    @Test
    void sendsNoAuthorizationHeaderWithoutAKey() throws Exception {
        var auth = new AtomicReference<String>();

        call(new Reply(200, completion("stop", "{}")), null, new AtomicReference<>(), auth);

        assertEquals(null, auth.get());
    }

    @Test
    void reportsLocalModelParametersAndUsage() throws Exception {
        var statsRef = new java.util.concurrent.atomic.AtomicReference<ModelCallStats>();
        var reply = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"ok\"}}],"
                + "\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":10,\"total_tokens\":60}}";
        var server = server(new Reply(200, reply), new AtomicReference<>(), new AtomicReference<>());
        try {
            var model = new LlamaCppLanguageModel(mapper,
                    "http://127.0.0.1:" + server.getAddress().getPort(), null, null,
                    java.time.Duration.ofSeconds(10), statsRef::set);
            assertEquals("ok", model.complete("i", "q", schema));
        } finally {
            server.stop(0);
        }

        ModelCallStats stats = statsRef.get();
        assertEquals("llama", stats.provider());
        assertEquals("(server default)", stats.model());
        assertEquals(1536, stats.maxTokens());
        assertEquals(50, stats.promptTokens());
        assertEquals(10, stats.completionTokens());
        assertEquals(60, stats.totalTokens());
        assertTrue(stats.tokensPerSecond() > 0);
        assertTrue(stats.format().contains("provider=llama"));
        assertTrue(stats.format().contains("prompt_tokens=50"));
    }

    @Test
    void omitsTheResponseFormatWhenAskingForPlainText() throws Exception {
        var body = new AtomicReference<String>();

        String content = call(new Reply(200, completion("stop", "Phân tích ngắn.")),
                null, body, new AtomicReference<>(), null);

        assertEquals("Phân tích ngắn.", content);
        JsonNode sent = mapper.readTree(body.get());
        assertFalse(sent.has("response_format"), sent.toString());
    }

    @Test
    void explainsATruncatedAnswer() {
        var failure = assertThrows(IOException.class, () -> call(
                new Reply(200, completion("length", "{")), null, new AtomicReference<>(), new AtomicReference<>()));

        assertTrue(failure.getMessage().contains("bị cắt"));
    }

    @Test
    void reportsBusyServerAndKeepsTheErrorBody() {
        var failure = assertThrows(IOException.class, () -> call(
                new Reply(503, "{\"error\":{\"message\":\"Loading model\"}}"),
                null, new AtomicReference<>(), new AtomicReference<>()));

        assertTrue(failure.getMessage().contains("503"));
        assertTrue(failure.getMessage().contains("Loading model"));
    }

    @Test
    void reportsRejectedApiKey() {
        var failure = assertThrows(IOException.class, () -> call(
                new Reply(401, "{\"error\":{\"message\":\"Invalid API Key\"}}"),
                "sai", new AtomicReference<>(), new AtomicReference<>()));

        assertTrue(failure.getMessage().contains("LLAMA_API_KEY"));
    }

    @Test
    void reportsContextOverflowFromTheErrorBody() {
        var failure = assertThrows(IOException.class, () -> call(
                new Reply(400, "{\"error\":{\"message\":\"exceeds the available context size\"}}"),
                null, new AtomicReference<>(), new AtomicReference<>()));

        assertTrue(failure.getMessage().contains("context size"));
    }

    @Test
    void rejectsMissingOrMalformedBaseUrl() {
        assertThrows(IllegalArgumentException.class, () -> new LlamaCppLanguageModel(mapper, null, null));
        assertThrows(IllegalArgumentException.class, () -> new LlamaCppLanguageModel(mapper, "  ", null));
        assertThrows(IllegalArgumentException.class, () -> new LlamaCppLanguageModel(mapper, "ftp://host", null));
    }
}
