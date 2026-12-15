package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class ExtractionResultNormalizer {
    private ExtractionResultNormalizer() {
    }

    /** Fills defaults for optional draft fields. advice_type is still determined by the AI. */
    static void normalizeDraft(ObjectNode draft) {
        fillArrays(draft, "mentions");
        if (optionalObject(draft, "preferences") instanceof ObjectNode preferences) {
            fillNulls(preferences, "price_level", "target_price");
        }
        if (optionalObject(draft, "constraints") instanceof ObjectNode constraints) {
            fillNulls(constraints, "budget");

            if (constraints.path("budget") instanceof ObjectNode budget) {
                // One bound may be absent. A budget must still have at least one valid bound.
                fillNulls(budget, "lower", "upper");
            }
        }
    }

    private static JsonNode optionalObject(ObjectNode parent, String field) {
        var value = parent.path(field);
        return isBlank(value) ? parent.putObject(field) : value;
    }

    private static void fillArrays(ObjectNode parent, String... fields) {
        for (String field : fields) {
            if (isBlank(parent.path(field))) {
                parent.putArray(field);
            }
        }
    }

    private static void fillNulls(ObjectNode parent, String... fields) {
        for (String field : fields) {
            if (isBlank(parent.path(field))) {
                parent.putNull(field);
            }
        }
    }

    private static boolean isBlank(JsonNode value) {
        return value.isMissingNode() || value.isNull()
                || (value.isTextual() && value.textValue().isBlank());
    }
}
