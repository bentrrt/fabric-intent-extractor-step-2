package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
  * The result of layer 1 as data, so later layers can handle it by status instead of catching exceptions.
 *
 * <ul>
  *   <li>OK: the result passed all checks and is usable for the SQL query.</li>
  *   <li>NEEDS_CLARIFICATION: the sentence is incomplete (unclear) or written without diacritics. Ask the customer again.</li>
  *   <li>OUT_OF_SCOPE: the sentence is unrelated to fabric advice.</li>
  *   <li>FAILED: the AI returned an invalid result after the fix attempt. {@code message} also includes the first error.</li>
 * </ul>
 */
public record ExtractionOutcome(Status status, JsonNode result, String message, List<Mapping> mappings) {
    public static final int SCHEMA_VERSION = 1;

    public enum Status {
        OK, NEEDS_CLARIFICATION, OUT_OF_SCOPE, FAILED
    }

    static ExtractionOutcome ok(JsonNode result, List<Mapping> mappings) {
        String advice = result.at("/intent/advice_type").asText();
        return switch (advice) {
            case "unclear" -> new ExtractionOutcome(Status.NEEDS_CLARIFICATION, result,
                    "Yêu cầu chưa đủ rõ để tìm vải.", mappings);
            case "other" -> new ExtractionOutcome(Status.OUT_OF_SCOPE, result,
                    "Yêu cầu không thuộc phạm vi tư vấn vải.", mappings);
            default -> new ExtractionOutcome(Status.OK, result, null, mappings);
        };
    }

    static ExtractionOutcome needsClarification(String message) {
        return new ExtractionOutcome(Status.NEEDS_CLARIFICATION, null, message, List.of());
    }

    static ExtractionOutcome failed(String message) {
        return new ExtractionOutcome(Status.FAILED, null, message, List.of());
    }

    /** Bundles schema version, request id, status, result and message. */
    public ObjectNode toEnvelope(ObjectMapper mapper) {
        ObjectNode envelope = mapper.createObjectNode();
        envelope.put("schema_version", SCHEMA_VERSION);
        envelope.put("request_id", UUID.randomUUID().toString());
        envelope.put("status", status.name().toLowerCase(Locale.ROOT));
        envelope.set("result", result == null ? mapper.nullNode() : result);
        if (message == null) {
            envelope.putNull("message");
        } else {
            envelope.put("message", message);
        }
        // Evidence for each code: original phrase, role and source (alias, model or none).
        var evidence = envelope.putArray("mappings");
        for (Mapping mapping : mappings) {
            var item = evidence.addObject();
            item.put("phrase", mapping.phrase());
            item.put("group", mapping.group());
            item.put("role", mapping.role());
            if (mapping.id() == null) {
                item.putNull("id");
            } else {
                item.put("id", mapping.id());
            }
            item.put("source", mapping.source());
        }
        return envelope;
    }
}
