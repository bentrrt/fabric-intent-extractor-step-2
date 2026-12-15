package vn.fabricadvisor.extractor.search;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricRankerTest {
    @Test
    void ranksTheSummerOfficeShirtRequestAndShowsEveryRequirementAsARow() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"intent": {"garment_types": ["shirt"], "occasions": ["office"]},
                 "preferences": {"characteristics": ["breathable"]},
                 "constraints": {"seasons": ["summer"]}}"""));

        var matches = FabricRanker.rank(request, SearchTestData.allDemoCandidates());
        var first = matches.get(0);

        // Four fabrics earn the full 10 + 3 + 3 + 3; the cheaper one comes first.
        assertEquals(List.of("viscose_drape", "cotton_poplin", "linen_cotton", "linen_pure"),
                matches.subList(0, 4).stream().map(Match::fabricId).toList());
        assertEquals(19.0, first.total());
        assertEquals(19.0, first.max());
        assertEquals(4, first.rows().size());
        assertEquals(Match.Kind.REQUIRED, first.rows().get(0).kind());
        assertEquals("summer", first.rows().get(0).tag());
        assertEquals(10.0, first.rows().get(0).points());
    }

    @Test
    void aMissingRequirementStaysInTheTableWithZeroPoints() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"constraints": {"seasons": ["winter"]}, "preferences": {"characteristics": ["breathable"]}}"""));

        var poplin = FabricRanker.rank(request, SearchTestData.allDemoCandidates()).stream()
                .filter(m -> m.fabricId().equals("cotton_poplin")).findFirst().orElseThrow();

        assertEquals(3.0, poplin.total());
        assertEquals(13.0, poplin.max());
        assertFalse(poplin.rows().get(0).matched());
        assertEquals(0.0, poplin.rows().get(0).points());
    }

    @Test
    void neverReturnsAFabricWithAnExcludedTagEvenIfTheStoreSentIt() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"preferences": {"characteristics": ["warm"]},
                 "constraints": {"excluded_fabric_types": ["wool"], "excluded_characteristics": ["itchy", "thick"]}}"""));

        var matches = FabricRanker.rank(request, SearchTestData.allDemoCandidates());

        assertFalse(matches.isEmpty());
        for (Match match : matches) {
            var candidate = SearchTestData.allDemoCandidates().stream()
                    .filter(c -> c.id().equals(match.fabricId())).findFirst().orElseThrow();
            assertFalse(candidate.tags().contains(new Tag("fabric_types", "wool")), match.fabricId());
            assertFalse(candidate.tags().contains(new Tag("characteristics", "itchy")), match.fabricId());
            assertFalse(candidate.tags().contains(new Tag("characteristics", "thick")), match.fabricId());
            // Excluded tags are not rows either.
            assertTrue(match.rows().stream().noneMatch(r -> r.tag().equals("itchy") || r.tag().equals("wool")));
        }
    }

    @Test
    void targetPriceEarnsPartialPointsAndPriceLevelUsesTheBands() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"preferences": {"price_level": "economy",
                   "target_price": {"amount": 100000, "currency": "VND", "basis": "per_meter"}}}"""));
        var candidate = new Candidate("a", "A", 80000, Set.of());

        var match = FabricRanker.rank(request, List.of(candidate)).get(0);

        assertEquals(2, match.rows().size());
        assertEquals(4.0, match.rows().get(0).points());      // 5 * (1 - 20000 / 100000)
        assertEquals(3.0, match.rows().get(1).points());      // 80000 is below the economy limit
        assertEquals(7.0, match.total());
        assertEquals(8.0, match.max());
    }

    @Test
    void priceLevelBands() {
        assertEquals("economy", FabricRanker.levelOf(99_999));
        assertEquals("mid_range", FabricRanker.levelOf(100_000));
        assertEquals("mid_range", FabricRanker.levelOf(249_999));
        assertEquals("premium", FabricRanker.levelOf(250_000));
    }
}
