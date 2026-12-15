package vn.fabricadvisor.extractor.catalog;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeywordDescriptionsTest {
    private final JsonMapper mapper = new JsonMapper();

    private KeywordCatalog catalog() throws IOException {
        try (var file = getClass().getResourceAsStream("/catalog/fabric-keywords.json")) {
            return new KeywordCatalog(mapper, file);
        }
    }

    private KeywordDescriptions load(String json) throws IOException {
        return new KeywordDescriptions(mapper, new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), catalog());
    }

    @Test
    void everyCatalogIdHasADescription() throws Exception {
        var catalog = catalog();
        try (var file = getClass().getResourceAsStream("/catalog/keyword-descriptions.json")) {
            var descriptions = new KeywordDescriptions(mapper, file, catalog);
            for (String group : catalog.groups()) {
                for (String id : catalog.ids(group)) {
                    assertFalse(descriptions.describe(group, id).isBlank(), group + "/" + id);
                }
            }
        }
    }

    @Test
    void rejectsADescriptionFileThatDriftedFromTheCatalog() throws Exception {
        var failure = assertThrows(IOException.class, () -> load("{\"fabric_types\":{}}"));
        assertTrue(failure.getMessage().contains("nhóm"));
    }

    @Test
    void reportsMissingAndExtraIds() throws Exception {
        var catalog = catalog();
        var tree = mapper.createObjectNode();
        for (String group : catalog.groups()) {
            var byId = tree.putObject(group);
            catalog.ids(group).forEach(id -> byId.put(id, "mô tả"));
        }
        tree.withObject("/fabric_types").remove("cotton");
        tree.withObject("/fabric_types").put("bamboo", "mô tả");

        var failure = assertThrows(IOException.class, () -> load(tree.toString()));

        assertTrue(failure.getMessage().contains("Thiếu: [cotton]"));
        assertTrue(failure.getMessage().contains("Thừa: [bamboo]"));
    }

    @Test
    void rejectsBlankDescriptions() throws Exception {
        var catalog = catalog();
        var tree = mapper.createObjectNode();
        for (String group : catalog.groups()) {
            var byId = tree.putObject(group);
            catalog.ids(group).forEach(id -> byId.put(id, "mô tả"));
        }
        tree.withObject("/seasons").put("winter", "  ");

        assertThrows(IOException.class, () -> load(tree.toString()));
    }
}
