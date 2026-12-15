package vn.fabricadvisor.extractor.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;
import java.util.Map;

/**
  * Replaces every {"$ref": "#/$defs/..."} with the referenced content. llama.cpp converts the schema into a GBNF
  * grammar and its handling of nested $ref is unverified, so the schema sent contains no $ref.
 */
final class SchemaRefs {
    private static final int MAX_DEPTH = 32;
    private static final String LOCAL_PREFIX = "#/";

    private SchemaRefs() {
    }

    /** Returns a copy with $ref replaced and {@code $defs} removed. The original schema is not modified. */
    static JsonNode inline(JsonNode schema) {
        JsonNode copy = resolve(schema, schema, 0);
        if (copy instanceof ObjectNode root) {
            root.remove("$defs");
            root.remove("definitions");
        }
        return copy;
    }

    private static JsonNode resolve(JsonNode node, JsonNode root, int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("Schema có $ref vòng hoặc lồng quá sâu.");
        }
        if (node instanceof ArrayNode array) {
            ArrayNode result = array.arrayNode();
            array.forEach(item -> result.add(resolve(item, root, depth + 1)));
            return result;
        }
        if (!(node instanceof ObjectNode object)) {
            return node.deepCopy();
        }

        ObjectNode result = object.objectNode();
        if (object.has("$ref")) {
            // Keywords written alongside the $ref (if any) are kept and override the referenced part.
            JsonNode target = resolve(lookUp(root, object.path("$ref").asText()), root, depth + 1);
            if (target instanceof ObjectNode targetObject) {
                result.setAll(targetObject);
            }
        }
        for (Iterator<Map.Entry<String, JsonNode>> fields = object.fields(); fields.hasNext(); ) {
            var field = fields.next();
            if (!field.getKey().equals("$ref")) {
                result.set(field.getKey(), resolve(field.getValue(), root, depth + 1));
            }
        }
        return result;
    }

    private static JsonNode lookUp(JsonNode root, String reference) {
        if (!reference.startsWith(LOCAL_PREFIX)) {
            throw new IllegalArgumentException("Chỉ hỗ trợ $ref nội bộ dạng #/...: " + reference);
        }
        JsonNode target = root.at(reference.substring(1));
        if (target.isMissingNode()) {
            throw new IllegalArgumentException("Không tìm thấy $ref: " + reference);
        }
        return target;
    }
}
