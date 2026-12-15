package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashSet;
import java.util.List;

/** Builds the result in the final schema from the AI draft and the translated codes. Performs no further validation. */
final class ResultAssembler {
    private static final int MAX_UNMAPPED_TERMS = 8;
    private static final List<String> CONSTRAINT_LISTS = List.of("seasons", "required_fabric_types",
            "excluded_fabric_types", "required_characteristics", "excluded_characteristics");

    private final ObjectMapper mapper;

    ResultAssembler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * Each code goes into the field matching the phrase's group and role. The price comes from the draft. A phrase without a code
     * becomes {@code unmapped_terms}.
     */
    ObjectNode fromDraft(JsonNode draft, List<Mapping> mappings) {
        ObjectNode result = emptyResult(draft.at("/intent/advice_type").asText());
        result.withObject("/preferences").set("price_level", draft.at("/preferences/price_level"));
        result.withObject("/preferences").set("target_price", draft.at("/preferences/target_price"));
        result.withObject("/constraints").set("budget", draft.at("/constraints/budget"));

        String advice = result.at("/intent/advice_type").asText();
        var unmapped = new LinkedHashSet<String>();
        for (Mapping mapping : mappings) {
            if (mapping.id() == null) {
                unmapped.add(mapping.phrase());
            } else {
                addOnce(targetList(result, mapping.group(), effectiveRole(advice, mapping)), mapping.id());
            }
        }
        unmapped.stream().limit(MAX_UNMAPPED_TERMS).forEach(((ArrayNode) result.path("unmapped_terms"))::add);
        return result;
    }

    /** A sentence with only a fabric name: look up that material's information, with no other conditions. */
    ObjectNode fabricLookup(String fabricId) {
        ObjectNode result = emptyResult("ask_fabric_details");
        ((ArrayNode) result.at("/intent/fabric_types")).add(fabricId);
        return result;
    }

    private ObjectNode emptyResult(String adviceType) {
        ObjectNode result = mapper.createObjectNode();
        var intent = result.putObject("intent");
        intent.put("advice_type", adviceType);
        for (String field : List.of("fabric_types", "garment_types", "occasions", "asked_characteristics")) {
            intent.putArray(field);
        }
        var preferences = result.putObject("preferences");
        preferences.putArray("fabric_types");
        preferences.putArray("characteristics");
        preferences.putNull("price_level");
        preferences.putNull("target_price");
        var constraints = result.putObject("constraints");
        CONSTRAINT_LISTS.forEach(constraints::putArray);
        constraints.putNull("budget");
        result.putArray("unmapped_terms");
        return result;
    }

    /**
     * The role assigned by the AI may not fit the advice type. Java picks a valid role instead of rejecting: materials and
     * characteristics that are not required/excluded are "preferred" when finding fabric, and are the asked-about subject when asking or comparing.
     */
    private static String effectiveRole(String advice, Mapping mapping) {
        String role = mapping.role();
        boolean fabric = "fabric_types".equals(mapping.group());
        boolean characteristic = "characteristics".equals(mapping.group());
        if (!(fabric || characteristic) || "required".equals(role) || "excluded".equals(role)) {
            return role;
        }
        return switch (advice) {
            case "find_fabric" -> "preferred";
            case "ask_fabric_details", "compare_fabrics" -> fabric ? "subject" : "asked";
            default -> role;
        };
    }

    private static ArrayNode targetList(ObjectNode result, String group, String role) {
        String path = switch (group) {
            case "fabric_types" -> switch (role) {
                case "required" -> "/constraints/required_fabric_types";
                case "excluded" -> "/constraints/excluded_fabric_types";
                case "preferred" -> "/preferences/fabric_types";
                default -> "/intent/fabric_types";
            };
            case "characteristics" -> switch (role) {
                case "required" -> "/constraints/required_characteristics";
                case "excluded" -> "/constraints/excluded_characteristics";
                case "asked" -> "/intent/asked_characteristics";
                default -> "/preferences/characteristics";
            };
            case "garment_types" -> "/intent/garment_types";
            case "occasions" -> "/intent/occasions";
            default -> "/constraints/seasons";
        };
        return (ArrayNode) result.at(path);
    }

    private static void addOnce(ArrayNode values, String id) {
        for (JsonNode existing : values) {
            if (existing.textValue().equals(id)) {
                return;
            }
        }
        values.add(id);
    }
}
