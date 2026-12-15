package vn.fabricadvisor.extractor.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaRefsTest {
    private final JsonMapper mapper = new JsonMapper();

    @Test
    void realResultSchemaHasNoRefsAfterInliningAndAcceptsTheSameDocuments() throws Exception {
        JsonNode original;
        try (var file = getClass().getResourceAsStream("/schema/extraction-result.schema.json")) {
            original = mapper.readTree(file);
        }
        JsonNode inlined = SchemaRefs.inline(original);

        assertFalse(inlined.toString().contains("$ref"));
        assertTrue(inlined.path("$defs").isMissingNode());
        // The original is not modified.
        assertTrue(original.toString().contains("$ref"));
        assertTrue(original.has("$defs"));

        var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        var before = registry.getSchema(original);
        var after = registry.getSchema(inlined);
        try (var demo = getClass().getResourceAsStream("/demo/draft-result.json")) {
            assertTrue(demo != null);
        }
        for (String document : documents()) {
            JsonNode tree = mapper.readTree(document);
            assertEquals(before.validate(tree).isEmpty(), after.validate(tree).isEmpty(), document);
        }
    }

    @Test
    void resolvesNestedRefsAndKeepsSiblingKeywords() throws Exception {
        var schema = mapper.readTree("""
                {"type":"object",
                 "properties":{"a":{"$ref":"#/$defs/outer","description":"mô tả"}},
                 "$defs":{"outer":{"type":"object","properties":{"b":{"$ref":"#/$defs/leaf"}}},
                          "leaf":{"type":"string","minLength":1}}}
                """);

        var inlined = SchemaRefs.inline(schema);

        assertEquals("string", inlined.at("/properties/a/properties/b/type").asText());
        assertEquals(1, inlined.at("/properties/a/properties/b/minLength").asInt());
        assertEquals("mô tả", inlined.at("/properties/a/description").asText());
    }

    @Test
    void rejectsExternalMissingAndCircularRefs() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> SchemaRefs.inline(mapper.readTree("{\"properties\":{\"a\":{\"$ref\":\"http://x/y\"}}}")));
        assertThrows(IllegalArgumentException.class,
                () -> SchemaRefs.inline(mapper.readTree("{\"properties\":{\"a\":{\"$ref\":\"#/$defs/none\"}}}")));
        assertThrows(IllegalArgumentException.class, () -> SchemaRefs.inline(mapper.readTree(
                "{\"properties\":{\"a\":{\"$ref\":\"#/$defs/x\"}},\"$defs\":{\"x\":{\"$ref\":\"#/$defs/x\"}}}")));
    }

    private List<String> documents() {
        String empty = "\"intent\":{\"advice_type\":\"find_fabric\",\"fabric_types\":[],\"garment_types\":[],"
                + "\"occasions\":[],\"asked_characteristics\":[]}";
        String prefs = "\"preferences\":{\"fabric_types\":[],\"characteristics\":[\"breathable\"],"
                + "\"price_level\":null,\"target_price\":null}";
        String constraints = "\"constraints\":{\"seasons\":[],\"required_fabric_types\":[],"
                + "\"excluded_fabric_types\":[],\"required_characteristics\":[],\"excluded_characteristics\":[],"
                + "\"budget\":%s}";
        String budget = "{\"currency\":\"VND\",\"basis\":\"unspecified\",\"lower\":null,"
                + "\"upper\":{\"amount\":200000,\"inclusive\":false}}";
        return List.of(
                "{" + empty + "," + prefs + "," + constraints.formatted("null") + ",\"unmapped_terms\":[]}",
                "{" + empty + "," + prefs + "," + constraints.formatted(budget) + ",\"unmapped_terms\":[]}",
                // invalid: code does not match the pattern, lowercase currency, missing field
                "{" + empty + "," + prefs.replace("breathable", "Bad Id") + "," + constraints.formatted("null")
                        + ",\"unmapped_terms\":[]}",
                "{" + empty + "," + prefs + "," + constraints.formatted(budget.replace("VND", "vnd"))
                        + ",\"unmapped_terms\":[]}",
                "{" + empty + "," + prefs + ",\"unmapped_terms\":[]}",
                "{" + empty + "," + prefs + "," + constraints.formatted(budget.replace("200000", "-5"))
                        + ",\"unmapped_terms\":[]}");
    }
}
