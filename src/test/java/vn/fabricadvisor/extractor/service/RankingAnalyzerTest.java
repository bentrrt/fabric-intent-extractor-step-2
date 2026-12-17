package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import vn.fabricadvisor.extractor.ai.LanguageModel;
import vn.fabricadvisor.extractor.search.Match;
import vn.fabricadvisor.extractor.search.SearchRequest;
import vn.fabricadvisor.extractor.search.SearchResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RankingAnalyzerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final SearchRequest request = new SearchRequest(List.of(), List.of(), Set.of(),
            null, null, null, null, List.of());

    private static Match match(String id, String name, long price, double total, double max,
                               Match.Row... rows) {
        return new Match(id, name, price, List.of(rows), total, max);
    }

    private static Match.Row row(Match.Kind kind, String group, String tag, boolean matched, double max) {
        return new Match.Row(kind, group, tag, matched, matched ? max : 0, max, null);
    }

    private List<Match> sixMatches() {
        var matches = new ArrayList<Match>();
        for (int i = 1; i <= 6; i++) {
            matches.add(match("f" + i, "Fabric " + i, 80_000, 10, 10,
                    row(Match.Kind.REQUIRED, "seasons", "summer", true, 10)));
        }
        return matches;
    }

    private SearchResult richResult() {
        var matches = List.of(
                match("viscose", "Viscose (rayon)", 80_000, 19, 19,
                        row(Match.Kind.REQUIRED, "seasons", "summer", true, 10),
                        row(Match.Kind.PREFERRED, "characteristics", "breathable", true, 3),
                        row(Match.Kind.PREFERRED, "garment_types", "top", true, 3),
                        row(Match.Kind.PREFERRED, "occasions", "office", true, 3)),
                match("cotton", "Cotton poplin", 95_000, 19, 19,
                        row(Match.Kind.REQUIRED, "seasons", "summer", true, 10),
                        row(Match.Kind.PREFERRED, "characteristics", "breathable", true, 3),
                        row(Match.Kind.PREFERRED, "garment_types", "top", true, 3),
                        row(Match.Kind.PREFERRED, "occasions", "office", true, 3)),
                match("linen", "Linen pha cotton", 150_000, 19, 19,
                        row(Match.Kind.REQUIRED, "seasons", "summer", true, 10),
                        row(Match.Kind.PREFERRED, "characteristics", "breathable", true, 3),
                        row(Match.Kind.PREFERRED, "garment_types", "top", true, 3),
                        row(Match.Kind.PREFERRED, "occasions", "office", true, 3)),
                match("poly", "Polyester chống nhăn", 70_000, 16, 19,
                        row(Match.Kind.REQUIRED, "seasons", "summer", true, 10),
                        row(Match.Kind.PREFERRED, "characteristics", "breathable", false, 3),
                        row(Match.Kind.PREFERRED, "garment_types", "top", true, 3),
                        row(Match.Kind.PREFERRED, "occasions", "office", true, 3)),
                match("jersey", "Cotton thun co giãn (jersey)", 85_000, 16, 19,
                        row(Match.Kind.REQUIRED, "seasons", "summer", true, 10),
                        row(Match.Kind.PREFERRED, "characteristics", "breathable", true, 3),
                        row(Match.Kind.PREFERRED, "garment_types", "top", true, 3),
                        row(Match.Kind.PREFERRED, "occasions", "office", false, 3)),
                match("extra", "Extra fabric", 200_000, 10, 19,
                        row(Match.Kind.REQUIRED, "seasons", "summer", true, 10)));
        return new SearchResult("ok", matches, request, List.of());
    }

    @Test
    void sendsCompactTopFiveFactsAsPlainTextRequest() throws Exception {
        var instructions = new AtomicReference<String>();
        var query = new AtomicReference<String>();
        var schema = new AtomicReference<JsonNode>();
        LanguageModel model = (i, q, s) -> {
            instructions.set(i);
            query.set(q);
            schema.set(s);
            return "  Phân tích mẫu. Đây là top 5 trong tổng số 6 kết quả phù hợp.  ";
        };
        var logs = new ArrayList<String>();
        var analyzer = new RankingAnalyzer(mapper, model, logs::add);

        String text = analyzer.analyze(
                new SearchResult("ok", sixMatches(), request, List.of()), "cần vải cotton");

        assertEquals("Phân tích mẫu. Đây là top 5 trong tổng số 6 kết quả phù hợp.", text);
        assertTrue(logs.stream().anyMatch(line -> line.contains("dùng câu trả lời của AI")), logs.toString());
        assertNull(schema.get());
        assertTrue(instructions.get().contains("Vietnamese"));
        assertTrue(query.get().contains("cần vải cotton"));
        assertTrue(query.get().contains("Fabric 1"));
        assertTrue(query.get().contains("Fabric 5"));
        assertFalse(query.get().contains("Fabric 6"), query.get());
        assertTrue(query.get().contains("Showing top 5 of 6 matches."), query.get());
        assertFalse(query.get().contains("\"rows\""), query.get());
    }

    @Test
    void compactFactsIncludeNaturalLabelsTiesCheaperAlternativesAndTrimmedCount() throws Exception {
        var query = new AtomicReference<String>();
        var analyzer = new RankingAnalyzer(mapper, (i, q, s) -> {
            query.set(q);
            return "Viscose (rayon) giá 80.000 đồng/m. Đây là top 5 trong tổng số 6 kết quả phù hợp.";
        }, message -> { });

        analyzer.analyze(richResult(), "cần vải may áo đi làm mùa hè");

        assertTrue(query.get().contains("\"score_ties\""), query.get());
        assertTrue(query.get().contains("\"cheapest\" : \"Viscose (rayon)\""), query.get());
        assertTrue(query.get().contains("\"cheaper_alternatives\""), query.get());
        assertTrue(query.get().contains("Polyester chống nhăn"), query.get());
        assertTrue(query.get().contains("thoáng mát"), query.get());
        assertFalse(query.get().contains("characteristics/breathable"), query.get());
        assertTrue(query.get().contains("\"shown_matches\" : 5"), query.get());
        assertTrue(query.get().contains("\"total_matches\" : 6"), query.get());
    }

    @Test
    void unknownPriceFallsBackToDeterministicSummaryAndLogsReason() throws Exception {
        var logs = new ArrayList<String>();
        var analyzer = new RankingAnalyzer(mapper, (i, q, s) ->
                "Viscose (rayon) giá 120.000 đồng/m là lựa chọn tốt nhất.", logs::add);

        String text = analyzer.analyze(richResult(), "cần vải");

        assertFalse(text.contains("120.000"), text);
        assertTrue(text.contains("Viscose (rayon)"), text);
        assertTrue(text.contains("80.000"), text);
        assertTrue(text.contains("Cotton poplin"), text);
        assertTrue(text.contains("Polyester chống nhăn"), text);
        assertTrue(text.contains("70.000"), text);
        assertTrue(text.contains("không đạt thoáng mát"), text);
        assertFalse(text.contains("characteristics/breathable"), text);
        assertTrue(text.contains("top 5 trong tổng số 6"), text);
        assertTrue(logs.stream().anyMatch(line -> line.contains("dùng bản tóm tắt Java")), logs.toString());
        assertTrue(logs.stream().anyMatch(line -> line.contains("giá không có trong dữ liệu")), logs.toString());
        assertTrue(logs.stream().anyMatch(line -> line.contains("120.000")), logs.toString());
    }

    @Test
    void knownPriceAndCorrectTrimmedCountReplyIsAccepted() throws Exception {
        var logs = new ArrayList<String>();
        String reply = "Viscose (rayon) là lựa chọn tốt nhất với giá 80.000 đồng/m. "
                + "Đây là top 5 trong tổng số 6 kết quả phù hợp.";
        var analyzer = new RankingAnalyzer(mapper, (i, q, s) -> reply, logs::add);

        String text = analyzer.analyze(richResult(), "cần vải");

        assertEquals(reply, text);
        assertTrue(logs.stream().anyMatch(line -> line.contains("dùng câu trả lời của AI")), logs.toString());
    }

    @Test
    void wrongTrimmedCountFallsBackToDeterministicSummaryAndLogsExpectedVsActual() throws Exception {
        var logs = new ArrayList<String>();
        var analyzer = new RankingAnalyzer(mapper, (i, q, s) ->
                "Viscose (rayon) giá 80.000 đồng/m. Đây là top 2 trong tổng số 6 kết quả phù hợp.", logs::add);

        String text = analyzer.analyze(richResult(), "cần vải");

        assertTrue(text.contains("top 5 trong tổng số 6"), text);
        assertFalse(text.contains("top 2"), text);
        assertTrue(logs.stream().anyMatch(line -> line.contains("số kết quả hiển thị sai")), logs.toString());
        assertTrue(logs.stream().anyMatch(line -> line.contains("thấy 2 trong tổng số 6")), logs.toString());
        assertTrue(logs.stream().anyMatch(line -> line.contains("mong đợi 5 trong tổng số 6")), logs.toString());
    }

    @Test
    void missingTrimmedCountFallsBackAndLogsExpectedCounts() throws Exception {
        var logs = new ArrayList<String>();
        var analyzer = new RankingAnalyzer(mapper, (i, q, s) ->
                "Viscose (rayon) giá 80.000 đồng/m.", logs::add);

        String text = analyzer.analyze(richResult(), "cần vải");

        assertTrue(text.contains("top 5 trong tổng số 6"), text);
        assertTrue(logs.stream().anyMatch(line -> line.contains("thiếu số kết quả hiển thị")), logs.toString());
        assertTrue(logs.stream().anyMatch(line -> line.contains("mong đợi 5 trong tổng số 6")), logs.toString());
    }

    @Test
    void returnsFixedMessagesWithoutCallingTheModelForNonRankedStatuses() throws Exception {
        LanguageModel model = (i, q, s) -> {
            throw new AssertionError("Model must not be called");
        };
        var analyzer = new RankingAnalyzer(mapper, model);

        String noMatch = analyzer.analyze(
                new SearchResult("no_match", List.of(), request, List.of()), "câu");
        String unsupported = analyzer.analyze(
                new SearchResult("unsupported_advice_type", List.of(), request, List.of()), "câu");

        assertEquals(RankingAnalyzer.NO_MATCH_MESSAGE, noMatch);
        assertEquals(RankingAnalyzer.UNSUPPORTED_MESSAGE, unsupported);
    }

    @Test
    void blankModelReplyFallsBackToAFixedSummaryAndLogsReason() throws Exception {
        var logs = new ArrayList<String>();
        var analyzer = new RankingAnalyzer(mapper, (i, q, s) -> "   ", logs::add);

        String text = analyzer.analyze(
                new SearchResult("ok", List.of(match("f1", "Fabric 1", 80_000, 10, 10)), request, List.of()),
                "câu");

        assertFalse(text.isBlank());
        assertTrue(text.contains("Fabric 1"), text);
        assertTrue(text.contains("80.000"), text);
        assertTrue(logs.stream().anyMatch(line -> line.contains("câu trả lời AI rỗng")), logs.toString());
    }
}
