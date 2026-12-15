package vn.fabricadvisor.extractor.search;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CandidateQueryTest {
    @Test
    void withoutFiltersItSelectsEverything() throws IOException {
        var query = CandidateQuery.of(SearchRequest.from(SearchTestData.result("{}")));

        assertEquals("SELECT f.id, f.name, f.price_per_meter FROM fabric f WHERE 1 = 1 ORDER BY f.id", query.sql());
        assertTrue(query.parameters().isEmpty());
    }

    @Test
    void excludedTagsAndBudgetBecomeBoundParameters() throws IOException {
        var query = CandidateQuery.of(SearchRequest.from(SearchTestData.result("""
                {"constraints": {"excluded_characteristics": ["itchy"],
                   "budget": {"currency": "VND", "basis": "per_meter",
                     "lower": {"amount": 50000, "inclusive": true}, "upper": {"amount": 200000, "inclusive": false}}}}""")));

        assertTrue(query.sql().contains("NOT EXISTS"), query.sql());
        assertTrue(query.sql().contains("f.price_per_meter >= ?"), query.sql());
        assertTrue(query.sql().contains("f.price_per_meter < ?"), query.sql());
        assertEquals(List.<Object>of("characteristics", "itchy", 50000.0, 200000.0), query.parameters());
        assertFalse(query.sql().contains("itchy"), "values must never be pasted into the SQL text");
    }
}
