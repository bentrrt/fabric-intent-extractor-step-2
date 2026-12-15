package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
  * Rules that validate and normalize the assembled result. Each rule either fixes what Java already knows for certain
  * (negation, duplicates, sewing-purchase intent) or throws IOException to send the result back to the AI for correction.
 */
final class ResultRules {
    private static final System.Logger LOG = System.getLogger(ResultRules.class.getName());

    /** "Tôi cần vải ... để may ..." (I need fabric ... to sew ...): a request to buy fabric for sewing; the material named is only a suggestion. */
    private static final Pattern SEWING_REQUEST = Pattern.compile(
            "(?iU)\\b(?:cần|muốn|tìm|chọn|kiếm)\\s+(?:(?:mua|tìm|chọn|loại|một|ít|vài|thêm|các|những"
                    + "|[0-9]+\\s*(?:mét|m))\\s+)*vải\\b"
                    + "[^.!?;\\r\\n]*\\b(?:để|đặt|cho\\s+việc)\\s+may\\b");

    /** Words showing a material has a special role (required, excluded, comparison, information question). */
    private static final Pattern FABRIC_QUALIFIER = Pattern.compile(
            "(?iU)%|\\b(?:chỉ|phải|bắt buộc|không|tránh|đừng|trừ|loại bỏ|hoặc|hay|thuần|nguyên chất"
                    + "|yêu cầu|duy nhất|thay vì|so sánh|so với|khác nhau|thông tin|đặc điểm|ưu nhược điểm|là gì)\\b");

    /** A sentence ending with "chỉ dùng cotton" (only use cotton): that material is required. */
    private static final Pattern FINAL_FABRIC_REQUIREMENT = Pattern.compile(
            "(?iU)\\b(?:chỉ\\s+(?:dùng|lấy|chọn)|(?:bắt buộc|phải)\\s+dùng)\\s+(.+?)\\s*$");

    /** Every field holding a catalog code in the result: (section, field name, keyword group of the code). */
    private static final List<KeywordField> KEYWORD_FIELDS = List.of(
            new KeywordField("intent", "fabric_types", "fabric_types"),
            new KeywordField("intent", "garment_types", "garment_types"),
            new KeywordField("intent", "occasions", "occasions"),
            new KeywordField("intent", "asked_characteristics", "characteristics"),
            new KeywordField("preferences", "fabric_types", "fabric_types"),
            new KeywordField("preferences", "characteristics", "characteristics"),
            new KeywordField("constraints", "seasons", "seasons"),
            new KeywordField("constraints", "required_fabric_types", "fabric_types"),
            new KeywordField("constraints", "excluded_fabric_types", "fabric_types"),
            new KeywordField("constraints", "required_characteristics", "characteristics"),
            new KeywordField("constraints", "excluded_characteristics", "characteristics")
    );

    private static final Set<String> NON_SEARCH_INTENTS = Set.of("other", "unclear");

    private final ObjectMapper mapper;
    private final KeywordCatalog catalog;

    ResultRules(ObjectMapper mapper, KeywordCatalog catalog) {
        this.mapper = mapper;
        this.catalog = catalog;
    }

    /** All rules except price. Throws IOException when the AI needs to correct the result. */
    void apply(ObjectNode result, String query, Map<String, Map<String, List<String>>> aliasMatches)
            throws IOException {
        ObjectNode constraints = result.withObject("/constraints");
        rejectConflictingConstraints(constraints, "fabric_types");
        rejectConflictingConstraints(constraints, "characteristics");

        normalizeSewingRequest(result, query, aliasMatches);
        clearNonSearchIntent(result);
        moveAskedCharacteristics(result);
        removeRepeatedClassifications(result);
        correctFabricPolarity(result, query);
        validateFabricsKept(result, aliasMatches);
        validateIntentShape(result);
        removeRepresentedUnmappedTerms(result);
    }

    /** Checks the budget and matches the price against the original sentence. An error here only needs the AI to fix the price part. */
    void checkPrice(ObjectNode result, String query) throws IOException {
        normalizeAndValidateBudget(result.withObject("/constraints"));
        PriceEvidence.validate(result, query);
    }

    private static void normalizeSewingRequest(
            ObjectNode result, String query, Map<String, Map<String, List<String>>> matches) {
        var fabrics = matches.getOrDefault("fabric_types", Map.of());
        var garments = matches.getOrDefault("garment_types", Map.of()).keySet();
        var constraints = result.withObject("/constraints");

        if (fabrics.size() != 1 || garments.size() != 1
                || !SEWING_REQUEST.matcher(query).find()
                || !constraints.path("excluded_fabric_types").isEmpty()) {
            return;
        }

        String fabric = fabrics.keySet().iterator().next();
        var requirement = FINAL_FABRIC_REQUIREMENT.matcher(query);
        boolean required = requirement.find()
                && KeywordCatalog.isExactAlias(requirement.group(1), fabrics.get(fabric));
        String context = required ? query.substring(0, requirement.start()) : query;
        if (FABRIC_QUALIFIER.matcher(context).find()) {
            return;
        }

        // Use the material role in the original sentence and the code looked up from the catalog.
        var intent = result.withObject("/intent");
        intent.put("advice_type", "find_fabric");
        intent.putArray("fabric_types");
        intent.putArray("garment_types").add(garments.iterator().next());
        var requiredFabrics = constraints.putArray("required_fabric_types");
        var preferredFabrics = result.withObject("/preferences").putArray("fabric_types");
        (required ? requiredFabrics : preferredFabrics).add(fabric);
    }

    private static void removeRepeatedClassifications(JsonNode result) throws IOException {
        // A code already in the required or excluded list is not repeated in preferences.
        var fabrics = classified(result, "required_fabric_types", "excluded_fabric_types");
        var characteristics = classified(result, "required_characteristics", "excluded_characteristics");
        var preferredFabrics = (ArrayNode) result.at("/preferences/fabric_types");
        removeMatches(preferredFabrics, fabrics);
        removeMatches((ArrayNode) result.at("/preferences/characteristics"), characteristics);

        // Keep the fabric type that is asked about or compared in the intent for those advice modes.
        if ("find_fabric".equals(result.at("/intent/advice_type").asText())) {
            preferredFabrics.forEach(fabrics::add);
            var searchFabrics = (ArrayNode) result.at("/intent/fabric_types");
            removeMatches(searchFabrics, fabrics);
            // A material that has not been classified would be ignored by the query layer.
            if (!searchFabrics.isEmpty()) {
                throw new IOException(
                        "AI chưa phân loại chất liệu cần tìm vào sở thích hoặc ràng buộc.");
            }
        }
    }

    private static Set<JsonNode> classified(JsonNode result, String required, String excluded) {
        var values = new HashSet<JsonNode>();
        result.at("/constraints/" + required).forEach(values::add);
        result.at("/constraints/" + excluded).forEach(values::add);
        return values;
    }

    private static void removeMatches(ArrayNode values, Set<JsonNode> matches) {
        for (int index = values.size() - 1; index >= 0; index--) {
            if (matches.contains(values.get(index))) {
                values.remove(index);
            }
        }
    }

    /** A sentence that is out of scope or unclear carries no search conditions, so the SQL layer does not filter wrongly. */
    private static void clearNonSearchIntent(ObjectNode result) {
        if (!NON_SEARCH_INTENTS.contains(result.at("/intent/advice_type").asText())) {
            return;
        }
        for (KeywordField field : KEYWORD_FIELDS) {
            result.withObject("/" + field.section()).putArray(field.name());
        }
        result.withObject("/preferences").putNull("price_level").putNull("target_price");
        result.withObject("/constraints").putNull("budget");
    }

    /** asked_characteristics is only meaningful for information questions or comparison. In find_fabric it is a preference. */
    private static void moveAskedCharacteristics(ObjectNode result) {
        String advice = result.at("/intent/advice_type").asText();
        var asked = (ArrayNode) result.at("/intent/asked_characteristics");
        if (asked.isEmpty() || "ask_fabric_details".equals(advice) || "compare_fabrics".equals(advice)) {
            return;
        }
        if ("find_fabric".equals(advice)) {
            var preferred = (ArrayNode) result.at("/preferences/characteristics");
            for (JsonNode characteristic : asked) {
                boolean present = false;
                for (JsonNode existing : preferred) {
                    present |= existing.equals(characteristic);
                }
                if (!present) {
                    preferred.add(characteristic);
                }
            }
        }
        result.withObject("/intent").putArray("asked_characteristics");
    }

    /**
     * A material negated in the original sentence ("không lấy polyester", do not take polyester) is always an exclusion. Java already knows the answer, so it
     * fixes it itself instead of sending it back to the AI: removes it from required or preferred and adds it to excluded_fabric_types.
     */
    private void correctFabricPolarity(ObjectNode result, String query) {
        boolean search = "find_fabric".equals(result.at("/intent/advice_type").asText());
        var excluded = (ArrayNode) result.at("/constraints/excluded_fabric_types");

        for (String id : catalog.negatedFabricIds(query)) {
            JsonNode node = mapper.getNodeFactory().textNode(id);
            boolean changed = removeValue((ArrayNode) result.at("/constraints/required_fabric_types"), node);
            changed |= removeValue((ArrayNode) result.at("/preferences/fabric_types"), node);
            if (search) {
                changed |= removeValue((ArrayNode) result.at("/intent/fabric_types"), node);
                boolean present = false;
                for (JsonNode existing : excluded) {
                    present |= existing.equals(node);
                }
                if (!present) {
                    excluded.add(node);
                    changed = true;
                }
            }
            if (changed) {
                LOG.log(System.Logger.Level.WARNING,
                        "Đã sửa chất liệu bị phủ định trong câu gốc thành loại trừ: {0} | câu: {1}", id, query);
            }
        }
    }

    private static boolean removeValue(ArrayNode values, JsonNode value) {
        int before = values.size();
        removeMatches(values, Set.of(value));
        return values.size() != before;
    }

    /** Every material that can be looked up from the original sentence must appear in some field. If the AI misses one, a condition is lost. */
    private static void validateFabricsKept(
            JsonNode result, Map<String, Map<String, List<String>>> matches) throws IOException {
        if (NON_SEARCH_INTENTS.contains(result.at("/intent/advice_type").asText())) {
            return;
        }
        var used = new HashSet<String>();
        for (String path : List.of("/intent/fabric_types", "/preferences/fabric_types",
                "/constraints/required_fabric_types", "/constraints/excluded_fabric_types")) {
            result.at(path).forEach(id -> used.add(id.asText()));
        }
        for (String id : matches.getOrDefault("fabric_types", Map.of()).keySet()) {
            if (!used.contains(id)) {
                throw new IOException("AI bỏ sót chất liệu có trong câu gốc: " + id + ".");
            }
        }
    }

    /** Checks the minimum number of materials for each advice type. */
    private static void validateIntentShape(JsonNode result) throws IOException {
        int fabrics = result.at("/intent/fabric_types").size();
        switch (result.at("/intent/advice_type").asText()) {
            case "compare_fabrics" -> {
                if (fabrics < 2) {
                    throw new IOException("compare_fabrics cần ít nhất hai chất liệu trong intent.fabric_types.");
                }
            }
            case "ask_fabric_details" -> {
                if (fabrics < 1) {
                    throw new IOException("ask_fabric_details cần một chất liệu trong intent.fabric_types.");
                }
            }
            default -> {
            }
        }
    }

    private static void rejectConflictingConstraints(JsonNode constraints, String group)
            throws IOException {
        var required = new HashSet<JsonNode>();
        constraints.path("required_" + group).forEach(required::add);

        // The same code in two lists would create contradictory SQL conditions.
        for (JsonNode excluded : constraints.path("excluded_" + group)) {
            if (required.contains(excluded)) {
                throw new IOException(
                        "Ràng buộc bắt buộc và loại trừ mâu thuẫn ở nhóm " + group + ".");
            }
        }
    }

    private static void normalizeAndValidateBudget(ObjectNode constraints) throws IOException {
        JsonNode budget = constraints.path("budget");
        if (budget.isNull()) {
            return;
        }
        JsonNode lower = budget.path("lower");
        JsonNode upper = budget.path("upper");

        if (lower.isNull() && upper.isNull()) {
            // PriceEvidence matches against the original sentence after the empty budget is normalized.
            constraints.putNull("budget");
            return;
        }
        if (!lower.isNull() && !upper.isNull()) {
            int comparison = lower.path("amount").decimalValue()
                    .compareTo(upper.path("amount").decimalValue());

            if (comparison > 0 || (comparison == 0
                    && !(lower.path("inclusive").booleanValue() && upper.path("inclusive").booleanValue()))) {
                throw new IOException("Hai cận ngân sách tạo thành một khoảng giá rỗng.");
            }
        }
    }

    /** Drops an "untranslated" phrase that actually already has a corresponding code in the result. */
    private void removeRepresentedUnmappedTerms(JsonNode result) {
        var terms = (ArrayNode) result.path("unmapped_terms");
        for (int index = terms.size() - 1; index >= 0; index--) {
            if (isRepresentedAlias(result, terms.get(index).asText())) {
                terms.remove(index);
            }
        }
    }

    private boolean isRepresentedAlias(JsonNode result, String term) {
        for (KeywordField field : KEYWORD_FIELDS) {
            for (JsonNode id : result.path(field.section()).path(field.name())) {
                var aliases = catalog.aliasesOf(field.group(), id.asText());
                if (KeywordCatalog.isExactAlias(term, aliases)) {
                    return true;
                }

                // Drop the phrase "để may" (to sew) when the garment name already has a code in the result.
                if ("garment_types".equals(field.group()) && KeywordCatalog.isExactAlias(
                        term, aliases.stream().map(alias -> "để may " + alias).toList())) {
                    return true;
                }
            }
        }
        return false;
    }

    private record KeywordField(String section, String name, String group) {
    }
}
