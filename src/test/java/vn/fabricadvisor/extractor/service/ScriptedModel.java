package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import vn.fabricadvisor.extractor.ai.LanguageModel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
  * Fake model for tests. Step 1 calls receive the drafts in order (the last draft is repeated);
  * phrase-translation calls receive codes from a table and default to "none".
 */
final class ScriptedModel implements LanguageModel {
    private static final Pattern PHRASE_LINE = Pattern.compile("(?m)^(p\\d+): (.*) \\(group: ([a-z_]+)\\)$");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    record Call(String instructions, String message, JsonNode schema) {
        boolean isTranslation() {
            return "PhraseTranslations".equals(schema.path("title").asText());
        }
    }

    private final List<Call> calls = new ArrayList<>();
    private final List<String> drafts = new ArrayList<>();
    private final Map<String, String> translations = new HashMap<>();
    private String wholeTranslationReply;
    private IOException translationFailure;
    private int nextDraft;

    ScriptedModel drafts(Object... replies) {
        for (Object reply : replies) {
            drafts.add(reply.toString());
        }
        return this;
    }

    /** When translating this phrase, return the given code. Undeclared phrases get "none". */
    ScriptedModel translates(String phrase, String id) {
        translations.put(phrase, id);
        return this;
    }

    /** Return this string verbatim for the translation call, ignoring the phrase table. */
    ScriptedModel translationReply(String rawReply) {
        wholeTranslationReply = rawReply;
        return this;
    }

    ScriptedModel failsTranslationWith(IOException failure) {
        translationFailure = failure;
        return this;
    }

    List<Call> calls() {
        return calls;
    }

    List<Call> draftCalls() {
        return calls.stream().filter(call -> !call.isTranslation()).toList();
    }

    List<Call> translationCalls() {
        return calls.stream().filter(Call::isTranslation).toList();
    }

    @Override
    public String complete(String instructions, String query, JsonNode schema) throws IOException {
        var call = new Call(instructions, query, schema);
        calls.add(call);
        if (call.isTranslation()) {
            if (translationFailure != null) {
                throw translationFailure;
            }
            if (wholeTranslationReply != null) {
                return wholeTranslationReply;
            }
            var reply = MAPPER.createObjectNode();
            var lines = PHRASE_LINE.matcher(query);
            while (lines.find()) {
                reply.put(lines.group(1), translations.getOrDefault(lines.group(2), "none"));
            }
            return reply.toString();
        }
        if (drafts.isEmpty()) {
            throw new AssertionError("Model call was unexpected.");
        }
        return drafts.get(Math.min(nextDraft++, drafts.size() - 1));
    }
}
