package vn.fabricadvisor.extractor.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;

public final class LlamaCppLanguageModel implements LanguageModel {
    public static final String DEFAULT_BASE_URL = "http://127.0.0.1:8080";
    /** Maximum number of tokens for one answer. Step 1 has up to 20 phrases, so it needs more room than a small answer. */
    public static final int MAX_OUTPUT_TOKENS = 1536;
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofMinutes(3);
    private static final int MAX_ERROR_BODY = 300;

    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private final URI endpoint;
    private final String model;
    private final String apiKey;
    private final Duration requestTimeout;
    private final Consumer<ModelCallStats> statsListener;

    public LlamaCppLanguageModel(ObjectMapper mapper, String baseUrl, String model) {
        this(mapper, baseUrl, model, null);
    }

    /** apiKey may be null. When llama-server runs with --api-key, pass the key via the LLAMA_API_KEY environment variable. */
    public LlamaCppLanguageModel(ObjectMapper mapper, String baseUrl, String model, String apiKey) {
        this(mapper, baseUrl, model, apiKey, DEFAULT_REQUEST_TIMEOUT, stats -> { });
    }

    /** requestTimeout controls how long one model call may take. */
    public LlamaCppLanguageModel(ObjectMapper mapper, String baseUrl, String model, String apiKey,
                                 Duration requestTimeout) {
        this(mapper, baseUrl, model, apiKey, requestTimeout, stats -> { });
    }

    public LlamaCppLanguageModel(ObjectMapper mapper, String baseUrl, String model, String apiKey,
                                 Duration requestTimeout, Consumer<ModelCallStats> statsListener) {
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("Thời gian chờ llama-server phải lớn hơn 0.");
        }
        this.mapper = mapper;
        this.endpoint = chatEndpoint(baseUrl);
        this.model = model == null ? "" : model.strip();
        this.apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey.strip();
        this.requestTimeout = requestTimeout;
        this.statsListener = statsListener == null ? stats -> { } : statsListener;
        // llama-server speaks HTTP/1.1. Pin the version so HttpClient does not try to upgrade to h2c.
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public String complete(String instructions, String query, JsonNode outputSchema)
            throws IOException, InterruptedException {
        ObjectNode requestBody = mapper.createObjectNode();

        // A server running a single model can use the loaded model when this field is omitted.
        if (!model.isEmpty()) {
            requestBody.put("model", model);
        }
        requestBody.put("stream", false);
        requestBody.put("max_tokens", MAX_OUTPUT_TOKENS);
        requestBody.put("temperature", 0.0);
        if (outputSchema != null) {
            requestBody.putObject("response_format")
                    .put("type", "json_schema")
                    .putObject("json_schema")
                    .put("name", "fabric_extraction")
                    .put("strict", true)
                    .set("schema", SchemaRefs.inline(outputSchema));
        }

        var messages = requestBody.putArray("messages");
        messages.addObject().put("role", "system").put("content", instructions);
        messages.addObject().put("role", "user").put("content", query);

        var builder = HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json");
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        HttpRequest request = builder
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(requestBody)))
                .build();

        long started = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException error) {
            throw new IOException("llama-server tại " + endpoint
                    + " không trả lời trong " + requestTimeout.toSeconds()
                    + " giây. Model có thể quá tải hoặc đang tải.", error);
        } catch (IOException error) {
            throw new IOException("Không thể gọi llama-server tại " + endpoint
                    + ". Kiểm tra dịch vụ llama-server và LLAMA_BASE_URL.", error);
        }

        if (response.statusCode() == 404) {
            throw new IOException(
                    "llama-server trả HTTP 404. Kiểm tra LLAMA_BASE_URL và LLAMA_MODEL." + detail(response));
        }
        if (response.statusCode() == 503) {
            throw new IOException(
                    "llama-server đang bận hoặc đang tải model (HTTP 503). Thử lại sau ít giây." + detail(response));
        }
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new IOException(
                    "llama-server từ chối khóa truy cập (HTTP " + response.statusCode()
                            + "). Kiểm tra LLAMA_API_KEY." + detail(response));
        }
        if (response.statusCode() != 200) {
            throw new IOException("llama-server trả HTTP " + response.statusCode() + "." + detail(response));
        }

        JsonNode payload;
        try {
            payload = mapper.readTree(response.body());
        } catch (IOException error) {
            throw new IOException("llama-server trả về phản hồi HTTP sai định dạng JSON.", error);
        }
        if (payload == null) {
            throw new IOException("llama-server trả phản hồi trống.");
        }

        JsonNode choice = payload.path("choices").path(0);
        String finishReason = choice.path("finish_reason").asText();
        if ("length".equals(finishReason)) {
            throw new IOException("Kết quả bị cắt vì hết giới hạn " + MAX_OUTPUT_TOKENS
                    + " token. Hãy rút ngắn câu nhập hoặc tăng --ctx-size của llama-server.");
        }
        if (!"stop".equals(finishReason)) {
            throw new IOException("llama-server chưa hoàn tất kết quả trích xuất (finish_reason="
                    + finishReason + ").");
        }

        JsonNode content = choice.path("message").path("content");
        if (!content.isTextual() || content.textValue().isBlank()) {
            throw new IOException("llama-server không trả về nội dung trích xuất.");
        }
        JsonNode usage = payload.path("usage");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
        statsListener.accept(new ModelCallStats(
                "llama", model.isEmpty() ? "(server default)" : model, endpoint.toString(),
                MAX_OUTPUT_TOKENS, 0.0, "n/a", elapsedMillis,
                intOrNull(usage, "prompt_tokens"),
                intOrNull(usage, "completion_tokens"),
                intOrNull(usage, "total_tokens"),
                null, null));
        return content.textValue();
    }

    private static Integer intOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asInt() : null;
    }

    /** The beginning of the llama-server error response body, to distinguish "context too long" from other errors. */
    private String detail(HttpResponse<String> response) {
        String body = response.body();
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode message = mapper.readTree(body).at("/error/message");
            if (message.isTextual()) {
                body = message.textValue();
            }
        } catch (IOException ignored) {
            // Keep the response body as plain text.
        }
        body = body.strip();
        return " Chi tiết: " + (body.length() > MAX_ERROR_BODY ? body.substring(0, MAX_ERROR_BODY) + "…" : body);
    }

    private static URI chatEndpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("LLAMA_BASE_URL không được để trống.");
        }
        URI base;
        try {
            base = URI.create(baseUrl.strip());
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(
                    "LLAMA_BASE_URL phải là một URL HTTP hoặc HTTPS hợp lệ.", error);
        }
        if (!("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
                || base.getHost() == null || base.getRawQuery() != null || base.getRawFragment() != null
                || base.getRawUserInfo() != null) {
            throw new IllegalArgumentException(
                    "LLAMA_BASE_URL phải là URL gốc HTTP hoặc HTTPS hợp lệ.");
        }

        String root = base.toString().replaceFirst("/+$", "");
        String path = base.getRawPath().replaceFirst("/+$", "");
        return URI.create(root + (path.endsWith("/v1") ? "/chat/completions" : "/v1/chat/completions"));
    }
}