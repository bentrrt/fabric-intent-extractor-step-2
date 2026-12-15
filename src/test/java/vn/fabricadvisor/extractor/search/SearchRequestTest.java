package vn.fabricadvisor.extractor.search;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchRequestTest {
    @Test
    void sortsEachTagIntoRequiredPreferredOrExcluded() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"intent": {"garment_types": ["shirt"], "occasions": ["office"]},
                 "preferences": {"characteristics": ["soft"], "fabric_types": ["cotton"]},
                 "constraints": {"seasons": ["summer"], "required_characteristics": ["breathable"],
                                 "excluded_fabric_types": ["polyester"], "excluded_characteristics": ["itchy"]}}"""));

        assertEquals(List.of(new Tag("characteristics", "breathable"), new Tag("seasons", "summer")),
                request.required());
        assertEquals(List.of(new Tag("fabric_types", "cotton"), new Tag("characteristics", "soft"),
                new Tag("garment_types", "shirt"), new Tag("occasions", "office")), request.preferred());
        assertEquals(Set.of(new Tag("fabric_types", "polyester"), new Tag("characteristics", "itchy")),
                request.excluded());
    }

    @Test
    void anExcludedTagIsNeverRequestedAndARequiredTagIsNotAlsoPreferred() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"preferences": {"characteristics": ["soft", "warm"]},
                 "constraints": {"required_characteristics": ["soft"], "excluded_characteristics": ["warm"]}}"""));

        assertEquals(List.of(new Tag("characteristics", "soft")), request.required());
        assertTrue(request.preferred().isEmpty(), request.preferred().toString());
        assertEquals(Set.of(new Tag("characteristics", "warm")), request.excluded());
    }

    @Test
    void readsABudgetInVndPerMeter() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"constraints": {"budget": {"currency": "VND", "basis": "unspecified",
                   "lower": {"amount": 100000, "inclusive": true}, "upper": {"amount": 200000, "inclusive": false}}}}"""));

        assertEquals(new SearchRequest.Bound(new BigDecimal("100000"), true), request.lower());
        assertEquals(new SearchRequest.Bound(new BigDecimal("200000"), false), request.upper());
        assertTrue(request.notes().isEmpty());
    }

    @Test
    void skipsAPriceItCannotCompareAndSaysSo() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"preferences": {"target_price": {"amount": 20, "currency": "USD", "basis": "per_meter"}},
                 "constraints": {"budget": {"currency": "VND", "basis": "total",
                   "lower": null, "upper": {"amount": 500000, "inclusive": true}}}}"""));

        assertNull(request.upper());
        assertNull(request.targetPrice());
        assertEquals(2, request.notes().size(), request.notes().toString());
    }

    @Test
    void readsTargetPriceAndPriceLevel() throws IOException {
        var request = SearchRequest.from(SearchTestData.result("""
                {"preferences": {"price_level": "economy",
                   "target_price": {"amount": 120000, "currency": "VND", "basis": "per_meter"}}}"""));

        assertEquals(new BigDecimal("120000"), request.targetPrice());
        assertEquals("economy", request.priceLevel());
    }
}
