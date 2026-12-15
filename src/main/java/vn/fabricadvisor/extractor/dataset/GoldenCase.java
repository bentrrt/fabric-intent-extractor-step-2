package vn.fabricadvisor.extractor.dataset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
  * A golden-set sentence with expected answers. {@code expect} maps a JSON pointer in the result (for example
  * {@code /preferences/characteristics}) to the expected value. Only the listed fields are checked,
  * and lists are compared as sets. {@code offline} marks sentences Java can answer without the AI.
 */
public record GoldenCase(String sentence, String status, boolean offline, String note,
                         Map<String, JsonNode> expect) {

    /** One JSON object per line. Blank lines and lines starting with # are ignored. */
    public static List<GoldenCase> read(ObjectMapper mapper, InputStream input) throws IOException {
        var cases = new ArrayList<GoldenCase>();
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        int number = 0;
        for (String line = reader.readLine(); line != null; line = reader.readLine()) {
            number++;
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            try {
                cases.add(parse(mapper.readTree(line)));
            } catch (IOException | IllegalArgumentException error) {
                throw new IOException("Dòng " + number + " của bộ câu mẫu không hợp lệ: " + error.getMessage(),
                        error);
            }
        }
        return cases;
    }

    private static GoldenCase parse(JsonNode row) {
        String sentence = row.path("sentence").asText("");
        if (sentence.isBlank()) {
            throw new IllegalArgumentException("thiếu sentence");
        }
        var expect = new LinkedHashMap<String, JsonNode>();
        row.path("expect").fields().forEachRemaining(field -> {
            if (!field.getKey().startsWith("/")) {
                throw new IllegalArgumentException("khóa expect phải là con trỏ JSON: " + field.getKey());
            }
            expect.put(field.getKey(), field.getValue());
        });
        return new GoldenCase(sentence, row.path("status").asText("ok"), row.path("offline").asBoolean(false),
                row.hasNonNull("note") ? row.get("note").asText() : null, expect);
    }
}
