package vn.fabricadvisor.extractor.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import vn.fabricadvisor.extractor.Resources;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;

/** Shared test helpers: the real catalog, the demo fabrics, and small stage 1 results. */
final class SearchTestData {
    static final ObjectMapper MAPPER = new ObjectMapper();

    private SearchTestData() {
    }

    static KeywordCatalog catalog() throws IOException {
        try (var input = Resources.open("/catalog/fabric-keywords.json")) {
            return new KeywordCatalog(MAPPER, input);
        }
    }

    static List<FabricRow> demoFabrics() throws IOException {
        try (var input = Resources.open("/search/fabrics.csv")) {
            return FabricCsv.read(input, catalog());
        }
    }

    /** What the database would hand to the ranker when it applies no filter. */
    static List<Candidate> allDemoCandidates() throws IOException {
        return demoFabrics().stream()
                .map(row -> new Candidate(row.id(), row.name(), row.pricePerMeter(), new HashSet<>(row.tags())))
                .toList();
    }

    /** A stage 1 result from a JSON fragment. Missing sections are filled with empty values. */
    static JsonNode result(String json) throws IOException {
        var node = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(json);
        var base = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree("""
                {"intent": {"advice_type": "find_fabric", "fabric_types": [], "garment_types": [],
                            "occasions": [], "asked_characteristics": []},
                 "preferences": {"fabric_types": [], "characteristics": [], "price_level": null, "target_price": null},
                 "constraints": {"seasons": [], "required_fabric_types": [], "excluded_fabric_types": [],
                                 "required_characteristics": [], "excluded_characteristics": [], "budget": null},
                 "unmapped_terms": []}""");
        node.fields().forEachRemaining(section -> {
            if (section.getValue().isObject() && base.has(section.getKey())) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) base.get(section.getKey()))
                        .setAll((com.fasterxml.jackson.databind.node.ObjectNode) section.getValue());
            } else {
                base.set(section.getKey(), section.getValue());
            }
        });
        return base;
    }
}
