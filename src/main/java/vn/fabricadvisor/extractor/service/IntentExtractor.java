package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import vn.fabricadvisor.extractor.Resources;
import vn.fabricadvisor.extractor.ai.LanguageModel;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;
import vn.fabricadvisor.extractor.catalog.KeywordDescriptions;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
  * Layer 1: turns one customer sentence into a structured result.
 *
 * <ol>
  *   <li>The AI lists the customer's verbatim phrases with group and role. It is not limited by the catalog, so it understands
  *       uncommon wording.</li>
  *   <li>{@link PhraseTranslator} translates each phrase to a catalog code.</li>
  *   <li>{@link ResultAssembler} builds the result, {@link ResultRules} validates it and fixes what is already known for certain.
  *       An invalid result is sent back to the AI exactly once.</li>
 * </ol>
 */
public final class IntentExtractor {
    private static final System.Logger LOG = System.getLogger(IntentExtractor.class.getName());
    private static final int LOG_TEXT_LIMIT = 2_000;
    private static final int MAX_QUERY_LENGTH = 4_000;

    private final ObjectMapper mapper;
    private final LanguageModel model;
    private final MappingListener listener;
    private final ModelJsonParser jsonParser;
    private final KeywordCatalog catalog;
    private final KeywordDescriptions descriptions;
    private final ResultAssembler assembler;
    private final ResultRules rules;
    private final String extractPrompt;
    private final String translatePrompt;
    private final ObjectNode draftSchema;
    private final Schema draftValidator;
    private final Schema resultValidator;

    public IntentExtractor(ObjectMapper mapper, LanguageModel model) throws IOException {
        this(mapper, model, MappingListener.NONE);
    }

    /** {@code listener} receives phrases the AI had to translate or could not translate, used to extend the catalog. */
    public IntentExtractor(ObjectMapper mapper, LanguageModel model, MappingListener listener) throws IOException {
        this.mapper = mapper;
        this.model = model;
        this.listener = listener;
        this.jsonParser = new ModelJsonParser(mapper);

        try (var catalogFile = Resources.open("/catalog/fabric-keywords.json");
             var descriptionFile = Resources.open("/catalog/keyword-descriptions.json")) {
            catalog = new KeywordCatalog(mapper, catalogFile);
            descriptions = new KeywordDescriptions(mapper, descriptionFile, catalog);
        }
        extractPrompt = Resources.text("/prompts/extract-intent.txt");
        translatePrompt = Resources.text("/prompts/translate-phrase.txt");
        JsonNode resultSchema = mapper.readTree(Resources.text("/schema/extraction-result.schema.json"));
        assembler = new ResultAssembler(mapper);
        rules = new ResultRules(mapper, catalog);
        draftSchema = DraftSchema.from(mapper, resultSchema, catalog.groups());

        var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        resultValidator = registry.getSchema(resultSchema);
        draftValidator = registry.getSchema(draftSchema);
    }

    /** Returns the validated result. Throws IOException when the status is FAILED or there is no result. */
    public JsonNode extract(String query) throws IOException, InterruptedException {
        var outcome = extractOutcome(query);
        if (outcome.result() == null) {
            throw new IOException(outcome.message());
        }
        return outcome.result();
    }

    /**
     * Extracts and returns an explicit status. Infrastructure errors (llama-server not responding) are still IOException.
     * An invalid AI result after one fix attempt returns FAILED, including the first error.
     */
    public ExtractionOutcome extractOutcome(String query) throws IOException, InterruptedException {
        String sentence = cleanSentence(query);
        Optional<ExtractionOutcome> unusable = rejectUnusableSentence(sentence);
        if (unusable.isPresent()) {
            return unusable.get();
        }

        var aliasMatches = catalog.retrieve(sentence);
        Optional<String> standaloneFabric = catalog.findStandaloneFabric(sentence);
        if (standaloneFabric.isPresent()) {
            return lookUpFabric(standaloneFabric.get(), sentence, aliasMatches);
        }
        return askModel(sentence, aliasMatches);
    }

    private static String cleanSentence(String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Hãy nhập một câu cần phân tích.");
        }
        String sentence = Normalizer.normalize(query.strip(), Normalizer.Form.NFC);
        if (sentence.codePointCount(0, sentence.length()) > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException("Câu nhập vượt quá " + MAX_QUERY_LENGTH + " ký tự.");
        }
        return sentence;
    }

    /** A sentence the AI cannot read reliably: ask the customer again instead of guessing. */
    private Optional<ExtractionOutcome> rejectUnusableSentence(String sentence) {
        if (catalog.looksUnaccented(sentence)) {
            return Optional.of(ExtractionOutcome.needsClarification(
                    "Câu có vẻ viết không dấu. Hãy nhập lại bằng tiếng Việt có dấu để tránh nhầm từ."));
        }
        if (PriceMentions.hasOversizedAmount(sentence)) {
            return Optional.of(ExtractionOutcome.needsClarification(
                    "Số tiền trong câu quá lớn hoặc có thể nhập sai. Hãy kiểm tra lại mức giá."));
        }
        return Optional.empty();
    }

    /** A sentence with only a fabric name is always a lookup of that material. The result is deterministic, so no AI call. */
    private ExtractionOutcome lookUpFabric(String fabricId, String sentence,
                                           Map<String, Map<String, List<String>>> aliasMatches) {
        ObjectNode result = assembler.fabricLookup(fabricId);
        try {
            rules.apply(result, sentence, aliasMatches);
        } catch (IOException error) {
            LOG.log(System.Logger.Level.ERROR, "Tra cứu chất liệu đơn lẻ sai (lỗi chương trình): {0}",
                    error.getMessage());
            return ExtractionOutcome.failed(error.getMessage());
        }
        var mapping = new Mapping(sentence, "fabric_types", "subject", fabricId, Mapping.ALIAS);
        return ExtractionOutcome.ok(result, List.of(mapping));
    }

    /** Calls the AI, and if Java rejects the result, calls exactly once more with the error. */
    private ExtractionOutcome askModel(String sentence, Map<String, Map<String, List<String>>> aliasMatches)
            throws IOException, InterruptedException {
        // Lock the price with const when the sentence states a clear price, so the AI does not have to convert "200 nghìn" (200 thousand) to 200000.
        ObjectNode modelSchema = DraftSchema.forModel(draftSchema);
        PriceEvidence.constrainAbsentAmounts(modelSchema, sentence);
        JsonNode requestSchema = PriceEvidence.constrain(modelSchema, sentence);
        String instructions = extractPrompt + knownPhrases(aliasMatches);
        // Shared across both calls so phrases translated in the first call are not translated again.
        var translator = new PhraseTranslator(mapper, model, catalog, descriptions, translatePrompt);

        String firstReply = model.complete(instructions, sentence, requestSchema);
        Rejected firstError;
        try {
            return accept(process(firstReply, sentence, aliasMatches, translator), sentence);
        } catch (Rejected error) {
            firstError = error;
        }
        LOG.log(System.Logger.Level.WARNING, "Kết quả AI lần đầu bị từ chối: {0} | câu: {1} | phản hồi: {2}",
                firstError.getMessage(), sentence, clip(firstReply));

        var repair = RepairRequest.after(firstError, instructions, requestSchema);
        String secondReply = model.complete(repair.instructions(), sentence, repair.schema());
        try {
            return accept(process(secondReply, sentence, aliasMatches, translator), sentence);
        } catch (Rejected secondError) {
            LOG.log(System.Logger.Level.ERROR,
                    "Kết quả AI vẫn sai sau khi sửa: {0} | câu: {1} | phản hồi lần hai: {2}",
                    secondError.getMessage(), sentence, clip(secondReply));
            return ExtractionOutcome.failed(
                    secondError.getMessage() + " (lỗi lần đầu: " + firstError.getMessage() + ")");
        }
    }

    /** Reports phrases needing review to the listener, then returns the result. A rejected result is not reported. */
    private ExtractionOutcome accept(Processed processed, String sentence) {
        for (Mapping mapping : processed.mappings()) {
            if (mapping.needsReview()) {
                listener.accept(mapping, sentence);
            }
        }
        return ExtractionOutcome.ok(processed.result(), processed.mappings());
    }

    /** One AI response: read the draft, translate the phrases, assemble the result, validate. Throws {@link Rejected} when invalid. */
    private Processed process(String reply, String sentence, Map<String, Map<String, List<String>>> aliasMatches,
                              PhraseTranslator translator) throws IOException, InterruptedException {
        ObjectNode draft = readDraft(reply, sentence);

        var mentions = new ArrayList<PhraseTranslator.Mention>();
        for (JsonNode mention : draft.path("mentions")) {
            mentions.add(new PhraseTranslator.Mention(mention.path("phrase").asText().strip(),
                    mention.path("group").asText(), mention.path("role").asText()));
        }
        var mappings = translator.translateAll(mentions, sentence).stream().flatMap(List::stream).toList();

        ObjectNode result = assembler.fromDraft(draft, mappings);
        try {
            requireValid(resultValidator, result);
            rules.apply(result, sentence, aliasMatches);
        } catch (IOException error) {
            throw new Rejected(draft, false, error);
        }
        try {
            rules.checkPrice(result, sentence);
        } catch (IOException error) {
            throw new Rejected(draft, true, error);
        }
        return new Processed(result, mappings);
    }

    private ObjectNode readDraft(String reply, String sentence) throws Rejected {
        try {
            ObjectNode draft = jsonParser.parse(reply);
            ExtractionResultNormalizer.normalizeDraft(draft);
            requireValid(draftValidator, draft);
            verifyMentionsAppearIn(draft, sentence);
            return draft;
        } catch (IOException error) {
            throw new Rejected(null, false, error);
        }
    }

    private static void requireValid(Schema schema, JsonNode document) throws IOException {
        var errors = schema.validate(document);
        if (!errors.isEmpty()) {
            var firstError = errors.getFirst();
            throw new IOException("Kết quả AI sai JSON Schema tại " + firstError.getInstanceLocation()
                    + " (quy tắc " + firstError.getKeyword() + ").");
        }
    }

    /** Every phrase must appear in the original sentence. A fabricated phrase must not create a search condition. */
    private static void verifyMentionsAppearIn(JsonNode draft, String sentence) throws IOException {
        var mentions = draft.path("mentions");
        for (int index = 0; index < mentions.size(); index++) {
            String phrase = mentions.get(index).path("phrase").asText();
            if (!KeywordCatalog.occursInRequest(sentence, phrase)) {
                throw new IOException("mentions[" + index + "].phrase: \"" + phrase
                        + "\" does not appear in the customer message. Copy the exact wording or remove it.");
            }
        }
    }

    /** Hints to the AI which catalog phrases already matched in the sentence, so none are missed. */
    private static String knownPhrases(Map<String, Map<String, List<String>>> aliasMatches) {
        if (aliasMatches.isEmpty()) {
            return "";
        }
        var text = new StringBuilder(
                "\nCatalog phrases found in the message (include each one that states a requirement):");
        aliasMatches.forEach((group, ids) -> {
            var phrases = new LinkedHashSet<String>();
            ids.values().forEach(phrases::addAll);
            text.append("\n- ").append(group).append(": ").append(String.join(", ", phrases));
        });
        return text.toString();
    }

    /** Truncates long text before logging. */
    private static String clip(String text) {
        if (text == null) {
            return "null";
        }
        return text.length() > LOG_TEXT_LIMIT ? text.substring(0, LOG_TEXT_LIMIT) + "…" : text;
    }

    private record Processed(ObjectNode result, List<Mapping> mappings) {
    }

    /** The fix call: states the error and, when only the price is wrong, locks the correct part so the AI does not change it. */
    private record RepairRequest(String instructions, JsonNode schema) {
        static RepairRequest after(Rejected error, String instructions, JsonNode requestSchema) {
            String text = instructions
                    + "\nValidation error: " + error.getMessage()
                    + "\nCorrect the result using the original message. Return only the JSON object.";
            JsonNode schema = requestSchema.deepCopy();
            if (error.priceOnly && error.draft != null) {
                text += "\nCorrect the price fields. Keep advice_type and mentions unchanged.";
                ((ObjectNode) schema.at("/properties")).putObject("mentions")
                        .set("const", error.draft.path("mentions"));
                ((ObjectNode) schema.at("/properties/intent/properties")).putObject("advice_type")
                        .set("const", error.draft.at("/intent/advice_type"));
            }
            return new RepairRequest(text, schema);
        }
    }

    /**
     * An AI result rejected by Java. {@code priceOnly} says only the price part is wrong, in which case the draft is kept so the
     * fix only changes the price. {@code draft} is null when the draft could not be read.
     */
    private static final class Rejected extends IOException {
        private static final long serialVersionUID = 1L;
        private final transient ObjectNode draft;
        private final boolean priceOnly;

        private Rejected(ObjectNode draft, boolean priceOnly, IOException cause) {
            super(cause.getMessage(), cause);
            this.draft = draft;
            this.priceOnly = priceOnly;
        }
    }
}
