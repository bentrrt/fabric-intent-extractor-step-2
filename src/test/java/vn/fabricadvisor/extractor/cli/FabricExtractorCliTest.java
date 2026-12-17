package vn.fabricadvisor.extractor.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricExtractorCliTest {
    private record Run(int status, String out, String err) {
    }

    private Run run(String input, Map<String, String> env, String... args) throws Exception {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int status = FabricExtractorCli.run(args,
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), env);
        return new Run(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void demoModePrintsAnOkEnvelope() throws Exception {
        var result = run("", Map.of(), "--demo");

        assertEquals(0, result.status());
        var envelope = new ObjectMapper().readTree(result.out());
        assertEquals("ok", envelope.path("status").asText());
        assertEquals(1, envelope.path("schema_version").asInt());
        assertEquals("find_fabric", envelope.at("/result/intent/advice_type").asText());
        assertEquals(4, envelope.path("mappings").size());
        assertEquals("alias", envelope.at("/mappings/0/source").asText());
    }

    @Test
    void rejectsUnknownArguments() throws Exception {
        assertEquals(2, run("", Map.of(), "--bogus").status());
        assertEquals(2, run("", Map.of(), "--demo", "extra").status());
    }

    @Test
    void emptyInputIsAUsageError() throws Exception {
        var result = run("", Map.of());

        assertEquals(2, result.status());
        assertTrue(result.err().contains("Hãy nhập"));
    }

    @Test
    void fabricNameAloneNeedsNoModel() throws Exception {
        var result = run("cotton\n", Map.of("LLAMA_BASE_URL", "http://127.0.0.1:1"));

        assertEquals(0, result.status());
        assertEquals("ask_fabric_details",
                new ObjectMapper().readTree(result.out()).at("/result/intent/advice_type").asText());
    }

    @Test
    void unaccentedInputIsAnswerableWithoutTheModelAndIsNotAnError() throws Exception {
        var result = run("can vai de may ao khoac\n", Map.of("LLAMA_BASE_URL", "http://127.0.0.1:1"));

        assertEquals(0, result.status());
        assertEquals("needs_clarification", new ObjectMapper().readTree(result.out()).path("status").asText());
    }

    @Test
    void rejectsAnInvalidModelTimeout() throws Exception {
        var result = run("cotton\n", Map.of("LLAMA_TIMEOUT_SECONDS", "abc"));

        assertEquals(2, result.status());
        assertTrue(result.err().contains("LLAMA_TIMEOUT_SECONDS"), result.err());
    }

    @Test
    void unreachableServerIsAnErrorWithAReadableMessage() throws Exception {
        var result = run("Tìm vải cotton cho mùa hè.\n", Map.of("LLAMA_BASE_URL", "http://127.0.0.1:1"));

        assertEquals(1, result.status());
        assertTrue(result.err().contains("llama-server"));
    }

    @Test
    void multiLineInputIsKeptAsOneRequest() throws Exception {
        var result = run("cotton\nvà linen\n", Map.of("LLAMA_BASE_URL", "http://127.0.0.1:1"));

        // Two lines make one sentence longer than a fabric name, so it is no longer a single material lookup.
        assertEquals(1, result.status());
    }

    @Test
    void evalRunsACaseFileAndExitsWithOneWhenACaseDiffers() throws Exception {
        var file = Files.createTempFile("golden", ".jsonl");
        try {
            Files.writeString(file,
                    "{\"sentence\":\"cotton\",\"expect\":{\"/intent/fabric_types\":[\"cotton\"]}}\n"
                            + "{\"sentence\":\"linen\",\"expect\":{\"/intent/fabric_types\":[\"cotton\"]}}\n",
                    StandardCharsets.UTF_8);

            var result = run("", Map.of("LLAMA_BASE_URL", "http://127.0.0.1:1"), "--eval", file.toString());

            assertEquals(1, result.status());
            assertTrue(result.out().contains("2 câu, đạt 1, lệch 1"), result.out());
            assertTrue(result.out().contains("mong đợi [cotton], thực tế [linen]"), result.out());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void evalAndReviewRejectExtraArguments() throws Exception {
        assertEquals(2, run("", Map.of(), "--eval", "a", "b").status());
        assertEquals(2, run("", Map.of(), "--review", "a", "b").status());
    }

    @Test
    void reviewSummarizesTheMappingLogAndReportsAMissingFile() throws Exception {
        var file = Files.createTempFile("pending", ".jsonl");
        try {
            Files.writeString(file, "{\"sentence\":\"Cần vải mặc không hầm\",\"phrase\":\"mặc không hầm\","
                    + "\"group\":\"characteristics\",\"role\":\"preferred\",\"id\":\"breathable\","
                    + "\"source\":\"model\"}\n", StandardCharsets.UTF_8);

            var result = run("", Map.of("MAPPING_LOG", file.toString()), "--review");

            assertEquals(0, result.status());
            assertTrue(result.out().contains("characteristics / breathable: \"mặc không hầm\""), result.out());
        } finally {
            Files.deleteIfExists(file);
        }
        var missing = run("", Map.of("MAPPING_LOG", file.toString()), "--review");
        assertEquals(1, missing.status());
        assertTrue(missing.err().contains("Chưa có file"));
    }

    @Test
    void searchDemoAnalyzePrintsTopFiveAndAnalysisWithoutAModel() throws Exception {
        var result = run("", Map.of("LLAMA_BASE_URL", "http://127.0.0.1:1"),
                "--search", "--demo", "--analyze");

        assertEquals(0, result.status(), result.err());
        var json = new ObjectMapper().readTree(result.out());
        assertEquals("ok", json.at("/search/status").asText());
        assertEquals(5, json.at("/search/matches").size());
        assertTrue(json.at("/search/notes").toString().contains("Showing top 5 of"), result.out());
        assertFalse(json.path("analysis").asText().isBlank());
        assertTrue(result.err().contains("#5 "), result.err());
        assertFalse(result.err().contains("#6 "), result.err());
        assertTrue(result.err().contains(json.path("analysis").asText()), result.err());
        assertTrue(result.err().contains("[Stage 3]"), result.err());
    }

    @Test
    void searchDemoWithoutAnalyzeKeepsTheOldJsonShape() throws Exception {
        var result = run("", Map.of("LLAMA_BASE_URL", "http://127.0.0.1:1"), "--search", "--demo");

        assertEquals(0, result.status(), result.err());
        var json = new ObjectMapper().readTree(result.out());
        assertEquals(5, json.at("/search/matches").size());
        assertFalse(json.has("analysis"), result.out());
    }

    @Test
    void searchRejectsUnknownOrRepeatedFlags() throws Exception {
        assertEquals(2, run("", Map.of(), "--search", "--bogus").status());
        assertEquals(2, run("", Map.of(), "--search", "--demo", "--analyze", "--extra").status());
        assertEquals(2, run("", Map.of(), "--search", "--demo", "--demo").status());
    }

    @Test
    void deepSeekProviderRequiresAnApiKey() throws Exception {
        var result = run("Tìm vải cotton cho mùa hè.\n",
                Map.of("LLM_PROVIDER", "deepseek", "LLAMA_BASE_URL", "http://127.0.0.1:1"));

        assertEquals(2, result.status(), result.err());
        assertTrue(result.err().contains("DEEPSEEK_API_KEY"), result.err());
    }

    @Test
    void rejectsUnknownLlmProvider() throws Exception {
        var result = run("Tìm vải cotton cho mùa hè.\n", Map.of("LLM_PROVIDER", "bogus"));

        assertEquals(2, result.status(), result.err());
        assertTrue(result.err().contains("LLM_PROVIDER"), result.err());
    }

    @Test
    void deepSeekFlagOverridesEnvironmentAndIsStrippedFromModeParsing() throws Exception {
        var result = run("Tìm vải cotton cho mùa hè.\n",
                Map.of("LLM_PROVIDER", "llama", "LLAMA_BASE_URL", "http://127.0.0.1:1"), "--deepseek");

        assertEquals(2, result.status(), result.err());
        assertTrue(result.err().contains("DEEPSEEK_API_KEY"), result.err());

        var demo = run("", Map.of(), "--search", "--demo", "--analyze", "--deepseek");
        assertEquals(0, demo.status(), demo.err());
        var json = new ObjectMapper().readTree(demo.out());
        assertEquals(5, json.at("/search/matches").size());
        assertFalse(json.path("analysis").asText().isBlank());
    }
}
