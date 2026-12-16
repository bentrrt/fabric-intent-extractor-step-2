package vn.fabricadvisor.extractor.service;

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

    private static Match match(String id, String name) {
        var row = new Match.Row(Match.Kind.REQUIRED, "seasons", "summer", true, 10, 10, null);
        return new Match(id, name, 80_000, List.of(row), 10, 10);
    }

    private List<Match> sixMatches() {
        var matches = new ArrayList<Match>();
        for (int i = 1; i <= 6; i++) {
            matches.add(match("f" + i, "Fabric " + i));
        }
        return matches;
    }

    @Test
    void sendsOnlyTopFiveAsPlainTextRequest() throws Exception {
        var instructions = new AtomicReference<String>();
        var query = new AtomicReference<String>();
        var schema = new AtomicReference<com.fasterxml.jackson.databind.JsonNode>();
        LanguageModel model = (i, q, s) -> {
            instructions.set(i);
            query.set(q);
            schema.set(s);
            return "  Phân tích mẫu.  ";
        };
        var analyzer = new RankingAnalyzer(mapper, model);

        String text = analyzer.analyze(
                new SearchResult("ok", sixMatches(), request, List.of()), "cần vải cotton");

        assertEquals("Phân tích mẫu.", text);
        assertNull(schema.get());
        assertTrue(instructions.get().contains("Vietnamese"));
        assertTrue(query.get().contains("cần vải cotton"));
        assertTrue(query.get().contains("Fabric 1"));
        assertTrue(query.get().contains("Fabric 5"));
        assertFalse(query.get().contains("Fabric 6"), query.get());
        assertTrue(query.get().contains("Showing top 5 of 6 matches."), query.get());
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
    void blankModelReplyFallsBackToAFixedMessage() throws Exception {
        var analyzer = new RankingAnalyzer(mapper, (i, q, s) -> "   ");

        String text = analyzer.analyze(
                new SearchResult("ok", List.of(match("f1", "Fabric 1")), request, List.of()), "câu");

        assertFalse(text.isBlank());
        assertEquals("Chưa có phân tích cho kết quả này.", text);
    }
}
