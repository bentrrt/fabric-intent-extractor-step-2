package vn.fabricadvisor.extractor.search;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchResultTest {

    @Test
    void limitedToReturnsOnlyTopFiveAndKeepsOrder() throws IOException {
        SearchResult result = fullResult();

        SearchResult limited = result.limitedTo(SearchResult.ANALYSIS_LIMIT);

        assertEquals(5, limited.matches().size());
        assertEquals(result.matches().subList(0, 5).stream().map(Match::fabricId).toList(),
                limited.matches().stream().map(Match::fabricId).toList());
        assertEquals(result.status(), limited.status());
        assertEquals(result.request(), limited.request());
        assertTrue(limited.notes().contains("Showing top 5 of " + result.matches().size() + " matches."));
    }

    @Test
    void limitedToLeavesSmallResultUntouched() throws IOException {
        SearchResult result = fullResult();
        SearchResult small = new SearchResult(result.status(), result.matches().subList(0, 3), result.request(),
                result.notes());

        SearchResult limited = small.limitedTo(SearchResult.ANALYSIS_LIMIT);

        assertSame(small, limited);
        assertEquals(3, limited.matches().size());
        assertTrue(limited.notes().stream().noneMatch(note -> note.contains("Showing top")));
    }

    @Test
    void limitedToDoesNotMutateOriginalResult() throws IOException {
        SearchResult result = fullResult();
        int originalSize = result.matches().size();
        List<String> originalNotes = result.notes();

        SearchResult limited = result.limitedTo(SearchResult.ANALYSIS_LIMIT);

        assertNotSame(result, limited);
        assertEquals(originalSize, result.matches().size());
        assertEquals(originalNotes, result.notes());
        assertTrue(result.notes().stream().noneMatch(note -> note.contains("Showing top")));
    }

    private static SearchResult fullResult() throws IOException {
        JsonNode result = SearchTestData.result("""
                {"preferences": {"characteristics": ["breathable"]}, "constraints": {"seasons": ["summer"],
                  "excluded_characteristics": ["itchy"]}}""");
        SearchRequest request = SearchRequest.from(result);
        List<Match> matches = FabricRanker.rank(request, SearchTestData.allDemoCandidates());
        return new SearchResult("ok", matches, request, request.notes());
    }
}
