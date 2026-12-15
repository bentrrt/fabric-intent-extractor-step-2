package vn.fabricadvisor.extractor.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeywordCatalogTest {
    @Test
    void retrievesTheMostSpecificGarmentAtEachOccurrence() throws IOException {
        var catalog = catalog();

        assertEquals(Map.of("jacket", List.of("áo khoác")),
                catalog.retrieve("Vải để may áo khoác").get("garment_types"));
        assertEquals(Map.of("skirt", List.of("chân váy")),
                catalog.retrieve("Vải để may chân váy").get("garment_types"));
    }

    @Test
    void preservesSeparateMentionsOfGenericGarments() throws IOException {
        assertEquals(Map.of("top", List.of("áo"), "jacket", List.of("áo khoác")),
                catalog().retrieve("Vải để may áo và áo khoác").get("garment_types"));
    }

    @Test
    void detectsFabricsThatTheCustomerRejects() throws IOException {
        var catalog = catalog();

        assertEquals(Set.of("polyester"), catalog.negatedFabricIds("Không lấy vải polyester."));
        assertEquals(Set.of("polyester"), catalog.negatedFabricIds("Không phải polyester nhé."));
        assertEquals(Set.of("nylon"), catalog.negatedFabricIds("Tìm vải mùa hè, tránh nylon."));
        assertEquals(Set.of("wool"), catalog.negatedFabricIds("Trừ len ra thì loại nào cũng được."));
    }

    @Test
    void doesNotTreatNotNecessaryAsRejection() throws IOException {
        var catalog = catalog();

        assertTrue(catalog.negatedFabricIds("Tôi không cần cotton, linen cũng được.").isEmpty());
        assertTrue(catalog.negatedFabricIds("Tìm vải cotton, không cần quá dày.").isEmpty());
    }

    @Test
    void detectsTextWrittenWithoutDiacritics() throws IOException {
        var catalog = catalog();

        assertTrue(catalog.looksUnaccented("can vai de may ao khoac"));
        assertFalse(catalog.looksUnaccented("Cần vải để may áo khoác"));
        assertFalse(catalog.looksUnaccented("cotton"));
    }

    @Test
    void rejectsAnAliasSharedByTwoIds() {
        var failure = assertThrows(IOException.class, () -> load(json("\"cotton\": [\"bông\"], \"linen\": [\"Bông\"]")));

        assertTrue(failure.getMessage().contains("bị trùng"));
    }

    @Test
    void rejectsAnAliasRepeatedInsideOneId() {
        var failure = assertThrows(IOException.class, () -> load(json("\"cotton\": [\"bông\", \"bông\"]")));

        assertTrue(failure.getMessage().contains("lặp lại"));
    }

    @Test
    void rejectsAliasesThatOnlyDifferInDiacriticsAcrossIds() {
        var failure = assertThrows(IOException.class,
                () -> load(json("\"linen\": [\"vải lanh\"], \"wool\": [\"vải lạnh\"]")));

        assertTrue(failure.getMessage().contains("chỉ khác dấu"));
    }

    @Test
    void recognizesFabricNameWithLeadingFabricWord() throws IOException {
        assertEquals("cotton", catalog().findStandaloneFabric("vải cotton").orElseThrow());
        assertEquals("denim", catalog().findStandaloneFabric("vải bò").orElseThrow());
        assertTrue(catalog().findStandaloneFabric("vải cotton mùa hè").isEmpty());
    }

    private static String json(String fabricTypes) {
        return "{\"fabric_types\": {" + fabricTypes + "},"
                + "\"characteristics\": {\"soft\": [\"mềm\"]},"
                + "\"garment_types\": {\"top\": [\"áo\"]},"
                + "\"occasions\": {\"office\": [\"văn phòng\"]},"
                + "\"seasons\": {\"summer\": [\"mùa hè\"]}}";
    }

    private static KeywordCatalog load(String json) throws IOException {
        return new KeywordCatalog(new ObjectMapper(),
                new java.io.ByteArrayInputStream(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private KeywordCatalog catalog() throws IOException {
        try (var input = getClass().getResourceAsStream("/catalog/fabric-keywords.json")) {
            return new KeywordCatalog(new ObjectMapper(), input);
        }
    }
}
