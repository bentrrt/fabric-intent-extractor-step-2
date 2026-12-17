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

/** Calls the DeepSeek chat completions API (OpenAI-compatible) instead of a local llama-server. */
public final class DeepSeekLanguageModel implements LanguageModel {
    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    public static final String DEFAULT_MODEL = "deepseek-flash";
    public static final int MAX_OUTPUT_TOKENS = 4096;
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofMinutes(3);
    private static final int MAX_ERROR_BODY = 300;
    private static final String THINKING_MODE = "disabled";

    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private final URI endpoint;
    private final String model;
    private final String apiKey;
    private final Duration requestTimeout;
    private final Consumer<ModelCallStats> statsListener;

    public DeepSeekLanguageModel(ObjectMapper mapper, String baseUrl, String model, String apiKey) {
        this(mapper, baseUrl, model, apiKey, DEFAULT_REQUEST_TIMEOUT, stats -> { });
    }

    public DeepSeekLanguageModel(ObjectMapper mapper, String baseUrl, String model, String apiKey,
                                 Duration requestTimeout) {
        this(mapper, baseUrl, model, apiKey, requestTimeout, stats -> { });
    }

    public DeepSeekLanguageModel(ObjectMapper mapper, String baseUrl, String model, String apiKey,
                                 Duration requestTimeout, Consumer<ModelCallStats> statsListener) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("DEEPSEEK_API_KEY không được để trống.");
        }
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("Thời gian chờ DeepSeek phải lớn hơn 0.");
        }
        this.mapper = mapper;
        this.endpoint = chatEndpoint(baseUrl);
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model.strip();
        this.apiKey = apiKey.strip();
        this.requestTimeout = requestTimeout;
        this.statsListener = statsListener == null ? stats -> { } : statsListener;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public String complete(String instructions, String query, JsonNode outputSchema)
            throws IOException, InterruptedException {
        ObjectNode requestBody = mapper.createObjectNode();
        requestBody.put("model", model);
        requestBody.put("stream", false);
        requestBody.put("max_tokens", MAX_OUTPUT_TOKENS);
        requestBody.put("temperature", 0.0);
        // DeepSeek enables thinking mode by default on newer models; extraction and analysis want speed.
        requestBody.putObject("thinking").put("type", THINKING_MODE);

        String system = instructions;
        if (outputSchema != null) {
            requestBody.putObject("response_format").put("type", "json_object");
            // JSON mode guarantees valid JSON but does not enforce fields; show the schema in the prompt.
            system += "\n\nReturn only a valid json object matching this JSON Schema, with no extra text:\n"
                    + mapper.writeValueAsString(SchemaRefs.inline(outputSchema));
        }

        var messages = requestBody.putArray("messages");
        messages.addObject().put("role", "system").put("content", system);
        messages.addObject().put("role", "user").put("content", query);

        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(requestBody)))
                .build();

        long started = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException error) {
            throw new IOException("DeepSeek API tại " + endpoint
                    + " không trả lời trong " + requestTimeout.toSeconds()
                    + " giây. Kiểm tra mạng hoặc tăng DEEPSEEK_TIMEOUT_SECONDS.", error);
        } catch (IOException error) {
            throw new IOException("Không thể gọi DeepSeek API tại " + endpoint
                    + ". Kiểm tra DEEPSEEK_BASE_URL và kết nối mạng.", error);
        }

        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new IOException("DeepSeek API từ chối khóa truy cập (HTTP " + response.statusCode()
                    + "). Kiểm tra DEEPSEEK_API_KEY." + detail(response));
        }
        if (response.statusCode() == 404) {
            throw new IOException("DeepSeek API trả HTTP 404. Kiểm tra DEEPSEEK_BASE_URL và DEEPSEEK_MODEL."
                    + detail(response));
        }
        if (response.statusCode() == 429) {
            throw new IOException("DeepSeek API giới hạn yêu cầu (HTTP 429). Thử lại sau." + detail(response));
        }
        if (response.statusCode() != 200) {
            throw new IOException("DeepSeek API trả HTTP " + response.statusCode() + "." + detail(response));
        }

        JsonNode payload;
        try {
            payload = mapper.readTree(response.body());
        } catch (IOException error) {
            throw new IOException("DeepSeek API trả về phản hồi HTTP sai định dạng JSON.", error);
        }
        if (payload == null) {
            throw new IOException("DeepSeek API trả phản hồi trống.");
        }

        JsonNode choice = payload.path("choices").path(0);
        String finishReason = choice.path("finish_reason").asText();
        if ("length".equals(finishReason)) {
            throw new IOException("Kết quả bị cắt vì hết giới hạn " + MAX_OUTPUT_TOKENS
                    + " token. Hãy rút ngắn câu nhập.");
        }
        if (!"stop".equals(finishReason)) {
            throw new IOException("DeepSeek API chưa hoàn tất kết quả (finish_reason=" + finishReason + ").");
        }

        JsonNode content = choice.path("message").path("content");
        if (!content.isTextual() || content.textValue().isBlank()) {
            throw new IOException("DeepSeek API không trả về nội dung.");
        }
        JsonNode usage = payload.path("usage");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
        statsListener.accept(new ModelCallStats(
                "deepseek", model, endpoint.toString(), MAX_OUTPUT_TOKENS, 0.0, THINKING_MODE,
                elapsedMillis,
                intOrNull(usage, "prompt_tokens"),
                intOrNull(usage, "completion_tokens"),
                intOrNull(usage, "total_tokens"),
                intOrNull(usage, "prompt_cache_hit_tokens"),
                intOrNull(usage, "prompt_cache_miss_tokens")));
        return content.textValue();
    }

    private static Integer intOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asInt() : null;
    }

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
            throw new IllegalArgumentException("DEEPSEEK_BASE_URL không được để trống.");
        }
        URI base;
        try {
            base = URI.create(baseUrl.strip());
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException(
                    "DEEPSEEK_BASE_URL phải là một URL HTTP hoặc HTTPS hợp lệ.", error);
        }
        if (!("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
                || base.getHost() == null || base.getRawQuery() != null || base.getRawFragment() != null
                || base.getRawUserInfo() != null) {
            throw new IllegalArgumentException("DEEPSEEK_BASE_URL phải là URL gốc HTTP hoặc HTTPS hợp lệ.");
        }
        String root = base.toString().replaceFirst("/+$", "");
        String path = base.getRawPath().replaceFirst("/+$", "");
        if (path.endsWith("/chat/completions")) {
            return URI.create(root);
        }
        return URI.create(root + "/chat/completions");
    }
}
