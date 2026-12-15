package vn.fabricadvisor.extractor.dataset;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import org.junit.jupiter.api.Test;
import vn.fabricadvisor.extractor.ai.LanguageModel;
import vn.fabricadvisor.extractor.service.IntentExtractor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GoldenEvaluatorTest {
    private static final String GOOD_SENTENCE = "Cần vải thoáng mát.";
    private static final String BAD_SENTENCE = "Cần vải mặc không hầm, màu be.";

    private final JsonMapper mapper = new JsonMapper();

    private static final String CASES = """
            # dòng chú thích bị bỏ qua
            {"sentence":"Cần vải thoáng mát.","expect":{"/intent/advice_type":"find_fabric","/preferences/characteristics":["breathable"],"/constraints/budget":null}}

            {"sentence":"Cần vải mặc không hầm, màu be.","note":"ghi chú thử","expect":{"/preferences/characteristics":["breathable"],"/constraints/budget/upper/amount":100}}
            """;

    /** Fake AI: each sentence has one fixed draft. Every translation of an unknown phrase returns "none". */
    private IntentExtractor extractor(List<String> modelCalls) throws IOException {
        Map<String, String> drafts = Map.of(
                GOOD_SENTENCE, draft("thoáng mát", "characteristics"),
                BAD_SENTENCE, draft("mặc không hầm", "characteristics"));
        LanguageModel model = (instructions, query, schema) -> {
            modelCalls.add(schema.path("title").asText());
            if ("PhraseTranslations".equals(schema.path("title").asText())) {
                return "{\"p1\":\"none\"}";
            }
            return drafts.get(query);
        };
        return new IntentExtractor(mapper, model);
    }

    private static String draft(String phrase, String group) {
        return "{\"intent\":{\"advice_type\":\"find_fabric\"},\"mentions\":[{\"phrase\":\"" + phrase
                + "\",\"group\":\"" + group + "\",\"role\":\"preferred\"}],"
                + "\"preferences\":{\"price_level\":null,\"target_price\":null},\"constraints\":{\"budget\":null}}";
    }

    private List<GoldenCase> cases() throws IOException {
        return GoldenCase.read(mapper, new ByteArrayInputStream(CASES.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void readsCasesSkippingCommentsAndBlankLines() throws Exception {
        var cases = cases();

        assertEquals(2, cases.size());
        assertEquals("ok", cases.get(0).status());
        assertEquals("ghi chú thử", cases.get(1).note());
        assertTrue(cases.get(0).expect().get("/constraints/budget").isNull());
    }

    @Test
    void reportsPassesFieldAccuracyAndWhereTheMismatchCameFrom() throws Exception {
        var progress = new ArrayList<String>();
        var report = new GoldenEvaluator(extractor(new ArrayList<>()), progress::add).run(cases());

        assertFalse(report.allPassed());
        assertEquals(1L, report.passedCount());
        assertEquals(2, progress.size());

        String text = report.format();
        assertTrue(text.contains("2 câu, đạt 1, lệch 1"), text);
        assertTrue(text.contains("/preferences/characteristics"), text);
        assertTrue(text.contains(" 1/2"), text);
        assertTrue(text.contains("/constraints/budget/upper/amount: mong đợi 100, thực tế (không có)"), text);
        assertTrue(text.contains("\"mặc không hầm\" → không dịch được (none)"), text);
        assertTrue(text.contains("ghi chú: ghi chú thử"), text);
        assertTrue(text.contains("Thời gian: trung bình"), text);
    }

    @Test
    void comparesListsAsSetsAndNumbersByValue() throws Exception {
        var mapperNodes = mapper;
        assertTrue(GoldenEvaluator.same(mapperNodes.readTree("[\"b\",\"a\"]"), mapperNodes.readTree("[\"a\",\"b\"]")));
        assertFalse(GoldenEvaluator.same(mapperNodes.readTree("[\"a\"]"), mapperNodes.readTree("[\"a\",\"b\"]")));
        assertTrue(GoldenEvaluator.same(mapperNodes.readTree("200000"), mapperNodes.readTree("200000.0")));
        assertTrue(GoldenEvaluator.same(mapperNodes.readTree("null"),
                MissingNode.getInstance()));
        assertFalse(GoldenEvaluator.same(mapperNodes.readTree("\"x\""), mapperNodes.readTree("\"y\"")));
    }

    @Test
    void anInvalidLineNamesItsLineNumber() {
        var failure = assertThrows(IOException.class, () -> GoldenCase.read(mapper,
                new ByteArrayInputStream("{\"sentence\":\"a\",\"expect\":{}}\n{\"expect\":{}}\n"
                        .getBytes(StandardCharsets.UTF_8))));

        assertTrue(failure.getMessage().contains("Dòng 2"));
    }

    @Test
    void anExpectedKeyThatIsNotAPointerIsRejected() {
        assertThrows(IOException.class, () -> GoldenCase.read(mapper, new ByteArrayInputStream(
                "{\"sentence\":\"a\",\"expect\":{\"intent\":1}}".getBytes(StandardCharsets.UTF_8))));
    }
}
