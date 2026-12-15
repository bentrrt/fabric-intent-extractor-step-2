package vn.fabricadvisor.extractor.dataset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;
import vn.fabricadvisor.extractor.service.IntentExtractor;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GoldenSetTest {
    private static final Set<String> STATUSES = Set.of("ok", "needs_clarification", "out_of_scope", "failed");
    private static final Set<String> ADVICE = Set.of(
            "find_fabric", "compare_fabrics", "ask_fabric_details", "unclear", "other");

    private final JsonMapper mapper = new JsonMapper();

    private List<GoldenCase> bundledCases() throws Exception {
        try (var file = getClass().getResourceAsStream("/eval/golden-set.jsonl")) {
            return GoldenCase.read(mapper, file);
        }
    }

    @Test
    void theBundledSetIsConsistentWithTheCatalog() throws Exception {
        KeywordCatalog catalog;
        try (var file = getClass().getResourceAsStream("/catalog/fabric-keywords.json")) {
            catalog = new KeywordCatalog(mapper, file);
        }
        var allIds = new HashSet<String>();
        catalog.groups().forEach(group -> allIds.addAll(catalog.ids(group)));

        var cases = bundledCases();
        assertTrue(cases.size() >= 30, "bộ câu mẫu quá ít: " + cases.size());
        assertEquals((long) cases.size(), cases.stream().map(GoldenCase::sentence).distinct().count());
        for (GoldenCase goldenCase : cases) {
            String where = goldenCase.sentence();
            assertTrue(STATUSES.contains(goldenCase.status()), where);
            goldenCase.expect().forEach((pointer, value) -> {
                if (pointer.equals("/intent/advice_type")) {
                    assertTrue(ADVICE.contains(value.asText()), where + " " + pointer);
                } else if (value.isArray() && !pointer.equals("/unmapped_terms")) {
                    for (JsonNode id : value) {
                        assertTrue(allIds.contains(id.asText()), where + " " + pointer + " mã lạ: " + id);
                    }
                }
            });
        }
    }

    @Test
    void casesMarkedOfflineAreAnsweredByJavaAloneAndMatchTheirExpectations() throws Exception {
        var offline = bundledCases().stream().filter(GoldenCase::offline).toList();
        assertTrue(offline.size() >= 3);
        var extractor = new IntentExtractor(mapper, (instructions, query, schema) -> {
            throw new AssertionError("Câu offline không được gọi AI: " + query);
        });

        var report = new GoldenEvaluator(extractor, line -> { }).run(offline);

        assertTrue(report.allPassed(), report.format());
    }
}
