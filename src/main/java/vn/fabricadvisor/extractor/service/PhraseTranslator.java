package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import vn.fabricadvisor.extractor.ai.LanguageModel;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;
import vn.fabricadvisor.extractor.catalog.KeywordDescriptions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
  * Translates customer phrases to catalog codes. Order: match existing catalog phrases (certain, also applied
  * to phrases the AI put in the "other" group), then all remaining phrases are asked of the AI in exactly ONE call, each phrase
  * may only pick a code from its own group or "none". AI results are remembered for the duration of one request so the fix attempt
  * does not call the AI again for the same phrase.
 */
final class PhraseTranslator {
    private static final System.Logger LOG = System.getLogger(PhraseTranslator.class.getName());

    /** A phrase the AI listed in step 1. */
    record Mention(String phrase, String group, String role) {
    }

    private final ObjectMapper mapper;
    private final ModelJsonParser parser;
    private final LanguageModel model;
    private final KeywordCatalog catalog;
    private final KeywordDescriptions descriptions;
    private final String prompt;
    private final Map<String, String> remembered = new HashMap<>();

    PhraseTranslator(ObjectMapper mapper, LanguageModel model, KeywordCatalog catalog,
                     KeywordDescriptions descriptions, String prompt) {
        this.mapper = mapper;
        this.parser = new ModelJsonParser(mapper);
        this.model = model;
        this.catalog = catalog;
        this.descriptions = descriptions;
        this.prompt = prompt;
    }

    /** Translates one phrase. Used when there is only one phrase. */
    List<Mapping> translate(String phrase, String group, String role, String sentence)
            throws IOException, InterruptedException {
        return translateAll(List.of(new Mention(phrase, group, role)), sentence).getFirst();
    }

    /**
     * Translates all phrases. The result is in the same order as the input. One phrase can yield several codes when it contains several
     * existing phrases, for example "cotton và linen" (cotton and linen). Phrases not in the catalog (except the "other" group) are gathered into one
     * AI call.
     */
    List<List<Mapping>> translateAll(List<Mention> mentions, String sentence)
            throws IOException, InterruptedException {
        var results = new ArrayList<List<Mapping>>();
        var pending = new LinkedHashMap<String, Mention>();
        for (Mention mention : mentions) {
            var found = fromCatalog(mention);
            results.add(found.isEmpty() ? null : found);
            String key = key(mention);
            if (found.isEmpty() && !DraftSchema.OTHER.equals(mention.group()) && !remembered.containsKey(key)) {
                pending.putIfAbsent(key, mention);
            }
        }
        if (!pending.isEmpty()) {
            askModel(pending.values(), sentence);
        }

        for (int index = 0; index < mentions.size(); index++) {
            if (results.get(index) != null) {
                continue;
            }
            Mention mention = mentions.get(index);
            String id = remembered.getOrDefault(key(mention), Mapping.NONE);
            results.set(index, List.of(Mapping.NONE.equals(id)
                    ? new Mapping(mention.phrase(), mention.group(), mention.role(), null, Mapping.NONE)
                    : new Mapping(mention.phrase(), mention.group(), mention.role(), id, Mapping.MODEL)));
        }
        return results;
    }

    private List<Mapping> fromCatalog(Mention mention) {
        var found = new ArrayList<Mapping>();
        catalog.retrieve(mention.phrase()).forEach((foundGroup, ids) -> ids.keySet().forEach(id ->
                found.add(new Mapping(mention.phrase(), foundGroup, mention.role(), id, Mapping.ALIAS))));
        return found;
    }

    private static String key(Mention mention) {
        return mention.group() + '\u0000' + mention.phrase().strip().toLowerCase(Locale.ROOT);
    }

    /** One call for all unknown phrases. Each phrase has a key p1, p2, ... with the code list of its own group. */
    private void askModel(Collection<Mention> items, String sentence) throws IOException, InterruptedException {
        ObjectNode schema = mapper.createObjectNode();
        schema.put("title", "PhraseTranslations").put("type", "object").put("additionalProperties", false);
        var required = schema.putArray("required");
        var properties = schema.putObject("properties");

        var keys = new LinkedHashMap<String, Mention>();
        var groups = new LinkedHashSet<String>();
        var list = new StringBuilder();
        for (Mention item : items) {
            String field = "p" + (keys.size() + 1);
            keys.put(field, item);
            groups.add(item.group());
            required.add(field);
            var choices = properties.putObject(field).put("type", "string").putArray("enum");
            catalog.ids(item.group()).forEach(choices::add);
            choices.add(Mapping.NONE);
            list.append(field).append(": ").append(item.phrase().replaceAll("\\s+", " "))
                    .append(" (group: ").append(item.group()).append(")\n");
        }

        var catalogText = new StringBuilder();
        for (String group : groups) {
            catalogText.append("\nGroup ").append(group).append(":\n");
            catalog.ids(group).forEach(id -> catalogText.append("- ").append(id).append(": ")
                    .append(descriptions.describe(group, id)).append('\n'));
        }
        String instructions = prompt + "\nCatalog ids by group:" + catalogText;
        String message = "Customer message: " + sentence + "\nPhrases to translate:\n" + list;
        String raw = model.complete(instructions, message, schema);

        JsonNode answer;
        try {
            answer = parser.parse(raw);
        } catch (IOException error) {
            LOG.log(System.Logger.Level.WARNING, "Phản hồi dịch cụm từ không hợp lệ: {0} | phản hồi: {1}",
                    error.getMessage(), raw);
            answer = mapper.createObjectNode();
        }
        for (var entry : keys.entrySet()) {
            String id = answer.path(entry.getKey()).asText(Mapping.NONE);
            Mention item = entry.getValue();
            // A code outside the phrase's group, or a missing key, is treated as no matching code.
            remembered.put(key(item), catalog.ids(item.group()).contains(id) ? id : Mapping.NONE);
        }
    }
}
