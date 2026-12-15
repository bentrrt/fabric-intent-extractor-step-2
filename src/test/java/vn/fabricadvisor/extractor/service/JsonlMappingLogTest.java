package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonlMappingLogTest {
    private final JsonMapper mapper = new JsonMapper();

    @Test
    void appendsOneJsonLinePerMapping() throws Exception {
        Path file = Files.createTempFile("mappings", ".jsonl");
        Files.delete(file);
        try {
            var log = new JsonlMappingLog(mapper, file);
            log.accept(new Mapping("mặc không hầm", "characteristics", "preferred", "breathable", Mapping.MODEL),
                    "Cần vải mặc không hầm.");
            log.accept(new Mapping("màu be", "other", "preferred", null, Mapping.NONE), "Vải màu be");

            var lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            assertEquals(2, lines.size());
            var first = mapper.readTree(lines.get(0));
            assertEquals("mặc không hầm", first.path("phrase").asText());
            assertEquals("breathable", first.path("id").asText());
            assertEquals("model", first.path("source").asText());
            assertEquals("Cần vải mặc không hầm.", first.path("sentence").asText());
            assertTrue(first.has("time"));
            var second = mapper.readTree(lines.get(1));
            assertTrue(second.path("id").isNull());
            assertEquals("none", second.path("source").asText());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void aWriteFailureDoesNotBreakTheRequest() {
        // A directory that cannot be written like a file: the error is only written to the log.
        var log = new JsonlMappingLog(mapper, Path.of(System.getProperty("java.io.tmpdir")));

        log.accept(new Mapping("x", "other", "preferred", null, Mapping.NONE), "x");
    }
}
