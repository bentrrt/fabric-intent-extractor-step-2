package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DraftSchemaTest {
    private final JsonMapper mapper = new JsonMapper();

    @Test
    void buildsTheDraftSchemaFromTheResultSchema() throws Exception {
        try (var file = getClass().getResourceAsStream("/schema/extraction-result.schema.json")) {
            var result = mapper.readTree(file);
            var draft = DraftSchema.from(mapper, result, List.of("fabric_types", "seasons"));

            assertEquals(result.at("/properties/preferences/properties/target_price"),
                    draft.at("/properties/preferences/properties/target_price"));
            assertEquals(result.at("/properties/constraints/properties/budget"),
                    draft.at("/properties/constraints/properties/budget"));
            assertEquals(3, draft.at("/properties/mentions/items/properties/group/enum").size());
            assertEquals("other", draft.at("/properties/mentions/items/properties/group/enum/2").asText());
            assertEquals(5, draft.at("/properties/mentions/items/properties/role/enum").size());
            assertTrue(draft.at("/properties/mentions/items/required").toString().contains("role"));
            assertFalse(draft.at("/properties/mentions/items/properties/phrase/pattern").isMissingNode());

            var forModel = DraftSchema.forModel(draft);
            assertTrue(forModel.at("/properties/mentions/items/properties/phrase/pattern").isMissingNode());
            // The original, used to check that the response is not modified.
            assertFalse(draft.at("/properties/mentions/items/properties/phrase/pattern").isMissingNode());
        }
    }
}
