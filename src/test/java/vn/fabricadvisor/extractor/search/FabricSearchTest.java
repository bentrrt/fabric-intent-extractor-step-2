package vn.fabricadvisor.extractor.search;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricSearchTest {
    private static FabricStore storeOf(List<Candidate> candidates) {
        return request -> candidates;
    }

    @Test
    void returnsRankedMatchesAsATableInJson() throws IOException, SQLException {
        var search = new FabricSearch(storeOf(SearchTestData.allDemoCandidates()));

        var result = search.search(SearchTestData.result("""
                {"preferences": {"characteristics": ["breathable"]}, "constraints": {"seasons": ["summer"],
                  "excluded_characteristics": ["itchy"]}}"""));
        var json = result.toJson(SearchTestData.MAPPER);

        assertEquals("ok", json.path("status").asText());
        assertEquals(5, json.path("matches").size());
        var first = json.path("matches").get(0);
        assertEquals(1, first.path("rank").asInt());
        assertEquals(13.0, first.path("total_points").asDouble());
        assertEquals("seasons", first.path("rows").get(0).path("group").asText());
        assertTrue(first.path("rows").get(0).path("matched").asBoolean());
        assertEquals("itchy", json.at("/applied_filters/excluded/0/tag").asText());
        assertTrue(result.format().contains("#1 "), result.format());
        assertTrue(result.format().contains("#5 "), result.format());
        assertFalse(result.format().contains("#6 "), result.format());
        assertTrue(result.notes().stream().anyMatch(note -> note.startsWith("Showing top 5 of ")));
    }

    @Test
    void reportsNoMatchWhenTheStoreFiltersEverythingOut() throws IOException, SQLException {
        var result = new FabricSearch(storeOf(List.of())).search(SearchTestData.result("{}"));

        assertEquals("no_match", result.status());
        assertTrue(result.matches().isEmpty());
    }

    @Test
    void onlyFindFabricIsRankedForNow() throws IOException, SQLException {
        var result = new FabricSearch(storeOf(SearchTestData.allDemoCandidates()))
                .search(SearchTestData.result("{\"intent\": {\"advice_type\": \"compare_fabrics\"}}"));

        assertEquals("unsupported_advice_type", result.status());
        assertTrue(result.matches().isEmpty());
    }
}
