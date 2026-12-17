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

class DeepSeekLanguageModelTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final JsonNode schema = mapper.createObjectNode().put("type", "object");

    private record Reply(int status, String body) {
    }

    private HttpServer server(String path, Reply reply, AtomicReference<String> requestBody,
                              AtomicReference<String> auth) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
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

    private String call(String path, Reply reply, String apiKey, JsonNode outputSchema,
                        AtomicReference<String> requestBody, AtomicReference<String> auth) throws Exception {
        var server = server(path, reply, requestBody, auth);
        try {
            var model = new DeepSeekLanguageModel(mapper,
                    "http://127.0.0.1:" + server.getAddress().getPort(), "deepseek-flash", apiKey);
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
    void sendsJsonModeSchemaAndKeyToDeepSeekEndpoint() throws Exception {
        var body = new AtomicReference<String>();
        var auth = new AtomicReference<String>();

        String content = call("/chat/completions", new Reply(200, completion("stop", "{}")),
                "secret-key", schema, body, auth);

        assertEquals("{}", content);
        assertEquals("Bearer secret-key", auth.get());
        JsonNode sent = mapper.readTree(body.get());
        assertEquals("deepseek-flash", sent.path("model").asText());
        assertEquals("json_object", sent.at("/response_format/type").asText());
        assertEquals("disabled", sent.at("/thinking/type").asText());
        assertTrue(sent.at("/messages/0/content").asText().contains("json"));
        assertTrue(sent.at("/messages/0/content").asText().contains("\"type\":\"object\""));
        assertEquals("câu hỏi", sent.at("/messages/1/content").asText());
    }

    @Test
    void plainTextRequestOmitsJsonModeAndSchema() throws Exception {
        var body = new AtomicReference<String>();

        String content = call("/chat/completions", new Reply(200, completion("stop", "Phân tích ngắn.")),
                "key", null, body, new AtomicReference<>());

        assertEquals("Phân tích ngắn.", content);
        JsonNode sent = mapper.readTree(body.get());
        assertFalse(sent.has("response_format"), sent.toString());
        assertEquals("hướng dẫn", sent.at("/messages/0/content").asText());
    }

    @Test
    void supportsBaseUrlWithV1Path() throws Exception {
        var server = server("/v1/chat/completions", new Reply(200, completion("stop", "ok")),
                new AtomicReference<>(), new AtomicReference<>());
        try {
            var model = new DeepSeekLanguageModel(mapper,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "deepseek-flash", "key");
            assertEquals("ok", model.complete("i", "q", null));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsRejectedApiKeyAndTruncatedOrBlankAnswers() {
        var failure = assertThrows(IOException.class, () -> call("/chat/completions",
                new Reply(401, "{\"error\":{\"message\":\"Invalid API key\"}}"), "sai", schema,
                new AtomicReference<>(), new AtomicReference<>()));
        assertTrue(failure.getMessage().contains("DEEPSEEK_API_KEY"));

        var truncated = assertThrows(IOException.class, () -> call("/chat/completions",
                new Reply(200, completion("length", "{")), "key", schema,
                new AtomicReference<>(), new AtomicReference<>()));
        assertTrue(truncated.getMessage().contains("bị cắt"));

        var blank = assertThrows(IOException.class, () -> call("/chat/completions",
                new Reply(200, completion("stop", "   ")), "key", schema,
                new AtomicReference<>(), new AtomicReference<>()));
        assertTrue(blank.getMessage().contains("không trả về nội dung"));
    }

    @Test
    void reportsParametersTokenUsageTimeAndThroughput() throws Exception {
        var statsRef = new AtomicReference<ModelCallStats>();
        var reply = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"ok\"}}],"
                + "\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20,\"total_tokens\":120,"
                + "\"prompt_cache_hit_tokens\":30,\"prompt_cache_miss_tokens\":70}}";
        var server = server("/chat/completions", new Reply(200, reply),
                new AtomicReference<>(), new AtomicReference<>());
        try {
            var model = new DeepSeekLanguageModel(mapper,
                    "http://127.0.0.1:" + server.getAddress().getPort(), "deepseek-flash", "key",
                    java.time.Duration.ofSeconds(10), statsRef::set);
            assertEquals("ok", model.complete("i", "q", schema));
        } finally {
            server.stop(0);
        }

        ModelCallStats stats = statsRef.get();
        assertEquals("deepseek", stats.provider());
        assertEquals("deepseek-flash", stats.model());
        assertEquals(4096, stats.maxTokens());
        assertEquals(0.0, stats.temperature());
        assertEquals("disabled", stats.thinking());
        assertEquals(100, stats.promptTokens());
        assertEquals(20, stats.completionTokens());
        assertEquals(120, stats.totalTokens());
        assertEquals(30, stats.cacheHitTokens());
        assertEquals(70, stats.cacheMissTokens());
        assertTrue(stats.tokensPerSecond() > 0);
        String line = stats.format();
        assertTrue(line.contains("provider=deepseek"));
        assertTrue(line.contains("model=deepseek-flash"));
        assertTrue(line.contains("thinking=disabled"));
        assertTrue(line.contains("prompt_tokens=100"));
        assertTrue(line.contains("completion_tokens=20"));
        assertTrue(line.contains("tokens/s="));
    }

    @Test
    void rejectsMissingApiKeyAndBadBaseUrl() {
        assertThrows(IllegalArgumentException.class,
                () -> new DeepSeekLanguageModel(mapper, "https://api.deepseek.com", null, " "));
        assertThrows(IllegalArgumentException.class,
                () -> new DeepSeekLanguageModel(mapper, "ftp://host", null, "key"));
    }
}
