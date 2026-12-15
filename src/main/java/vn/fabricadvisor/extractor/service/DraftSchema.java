package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
  * Schema for step 1: the AI only lists the customer's verbatim phrases with their group and role, without choosing codes.
  * The price part is taken verbatim from the result schema so the two schemas do not drift apart.
 */
final class DraftSchema {
    static final int MAX_MENTIONS = 20;
    static final int MAX_PHRASE_LENGTH = 60;
    static final String OTHER = "other";

    private DraftSchema() {
    }

    static ObjectNode from(ObjectMapper mapper, JsonNode resultSchema, Iterable<String> groups) {
        ObjectNode draft = mapper.createObjectNode();
        draft.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        draft.put("title", "FabricIntentDraft").put("type", "object").put("additionalProperties", false);
        draft.putArray("required").add("intent").add("mentions").add("preferences").add("constraints");
        ObjectNode properties = draft.putObject("properties");

        ObjectNode intent = properties.putObject("intent");
        intent.put("type", "object").put("additionalProperties", false);
        intent.putArray("required").add("advice_type");
        intent.putObject("properties").set("advice_type", resultSchema.at("/properties/intent/properties/advice_type").deepCopy());

        ObjectNode mentions = properties.putObject("mentions");
        mentions.put("type", "array").put("maxItems", MAX_MENTIONS);
        ObjectNode item = mentions.putObject("items");
        item.put("type", "object").put("additionalProperties", false);
        item.putArray("required").add("phrase").add("group").add("role");
        ObjectNode itemProperties = item.putObject("properties");
        itemProperties.putObject("phrase").put("type", "string").put("minLength", 1)
                .put("maxLength", MAX_PHRASE_LENGTH).put("pattern", "\\S");
        var groupEnum = itemProperties.putObject("group").put("type", "string").putArray("enum");
        groups.forEach(groupEnum::add);
        groupEnum.add(OTHER);
        var roleEnum = itemProperties.putObject("role").put("type", "string").putArray("enum");
        for (String role : new String[] {"required", "excluded", "preferred", "asked", "subject"}) {
            roleEnum.add(role);
        }

        ObjectNode preferences = properties.putObject("preferences");
        preferences.put("type", "object").put("additionalProperties", false);
        preferences.putArray("required").add("price_level").add("target_price");
        ObjectNode preferenceFields = preferences.putObject("properties");
        preferenceFields.set("price_level", resultSchema.at("/properties/preferences/properties/price_level").deepCopy());
        preferenceFields.set("target_price", resultSchema.at("/properties/preferences/properties/target_price").deepCopy());

        ObjectNode constraints = properties.putObject("constraints");
        constraints.put("type", "object").put("additionalProperties", false);
        constraints.putArray("required").add("budget");
        constraints.putObject("properties").set("budget", resultSchema.at("/properties/constraints/properties/budget").deepCopy());

        draft.set("$defs", resultSchema.get("$defs").deepCopy());
        return draft;
    }

    /** llama.cpp ignores unanchored patterns. Java still validates with the full schema. */
    static ObjectNode forModel(ObjectNode draft) {
        ObjectNode copy = draft.deepCopy();
        ((ObjectNode) copy.at("/properties/mentions/items/properties/phrase")).remove("pattern");
        return copy;
    }
}
