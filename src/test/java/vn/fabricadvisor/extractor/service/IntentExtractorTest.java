package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntentExtractorTest {
    private static final String QUERY =
            "Mình muốn mua vải để may áo đi làm mùa hè, mặc thoáng mát, giá dưới 200 nghìn.";

    private final JsonMapper mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    // ---- Main flow ----

    @Test
    void sendsDraftSchemaAndKnownPhrasesAndKeepsTheExclusiveBudget() throws Exception {
        var model = new ScriptedModel().drafts(searchDraft());
        var extractor = new IntentExtractor(mapper, model);

        var result = extractor.extract("  " + QUERY + "  ");

        assertEquals(1, model.calls().size());
        var call = model.calls().getFirst();
        assertEquals(QUERY, call.message());
        assertTrue(call.instructions().contains("You are a fabric advisor"));
        assertTrue(call.instructions().contains("characteristics: thoáng, thoáng mát, mát"));
        assertEquals("FabricIntentDraft", call.schema().path("title").asText());
        var group = call.schema().at("/properties/mentions/items/properties/group/enum");
        assertTrue(contains(group, "other"));
        assertTrue(contains(group, "fabric_types"));
        assertTrue(call.schema().at("/properties/mentions/items/properties/phrase/pattern").isMissingNode());
        assertEquals(20, call.schema().at("/properties/mentions/maxItems").asInt());

        assertEquals(array("top"), result.at("/intent/garment_types"));
        assertEquals(array("office"), result.at("/intent/occasions"));
        assertEquals(array("summer"), result.at("/constraints/seasons"));
        assertEquals(array("breathable"), result.at("/preferences/characteristics"));
        assertEquals(200_000, result.at("/constraints/budget/upper/amount").asInt());
        assertFalse(result.at("/constraints/budget/upper/inclusive").asBoolean());
        assertTrue(result.path("unmapped_terms").isEmpty());
    }

    @Test
    void lockedPriceFieldsAreSentOnTheFirstCall() throws Exception {
        var model = new ScriptedModel().drafts(searchDraft());

        new IntentExtractor(mapper, model).extract(QUERY);

        var budget = model.calls().getFirst().schema().at("/properties/constraints/properties/budget/properties");
        assertEquals(200_000, budget.at("/upper/properties/amount/const").asInt());
        assertFalse(budget.at("/upper/properties/inclusive/const").asBoolean());
        assertTrue(budget.at("/lower/const").isNull());
        assertEquals("VND", budget.at("/currency/const").asText());
    }

    @Test
    void rejectsBlankInputBeforeCallingTheModel() throws IOException {
        var model = new ScriptedModel();
        var extractor = new IntentExtractor(mapper, model);

        assertThrows(IllegalArgumentException.class, () -> extractor.extract("   "));
        assertThrows(IllegalArgumentException.class, () -> extractor.extract("x".repeat(4_001)));
        assertTrue(model.calls().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "not JSON", "{\"intent\":{}}", "{} {}", "{\"a\":1,\"a\":2}", "<json>{} {}</json>"
    })
    void rejectsInvalidModelOutput(String response) throws IOException {
        var extractor = new IntentExtractor(mapper, new ScriptedModel().drafts(response));

        assertThrows(IOException.class, () -> extractor.extract(QUERY));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "```json\n%s\n```",
            "<json>%s</json>",
            "﻿<think>Phân tích yêu cầu.</think>\n<json>\n```json\n%s\n```\n</json>"
    })
    void acceptsJsonInsideKnownWrappers(String wrapper) throws Exception {
        var model = new ScriptedModel().drafts(wrapper.formatted(searchDraft()));

        var result = new IntentExtractor(mapper, model).extract(QUERY);

        assertEquals(array("top"), result.at("/intent/garment_types"));
    }

    @Test
    void stillValidatesSchemaAfterRemovingWrapper() throws Exception {
        var invalid = searchDraft();
        invalid.json().withObject("/intent").remove("advice_type");
        var extractor = new IntentExtractor(mapper, new ScriptedModel().drafts("<json>" + invalid + "</json>"));

        var failure = assertThrows(IOException.class, () -> extractor.extract(QUERY));
        assertTrue(failure.getMessage().contains("JSON Schema"));
    }

    @Test
    void rejectsBlankPhraseAndMissingRole() throws Exception {
        var blank = Draft.of("find_fabric").mention("   ", "characteristics", "preferred");
        var failure = assertThrows(IOException.class,
                () -> extract(QUERY, blank));
        assertTrue(failure.getMessage().contains("JSON Schema"));

        var noRole = Draft.of("find_fabric").mention("mùa hè", "seasons", "preferred");
        noRole.json().withArray("mentions").get(0).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) noRole.json().withArray("mentions").get(0)).remove("role");
        assertThrows(IOException.class, () -> extract(QUERY, noRole));
    }

    @Test
    void normalizesMissingOptionalFieldsWithoutRetry() throws Exception {
        String draft = """
                {
                  "intent": {"advice_type":"find_fabric"},
                  "mentions": [{"phrase":"cotton","group":"fabric_types","role":"preferred"},
                               {"phrase":"áo","group":"garment_types","role":"preferred"}],
                  "preferences": {"price_level":"   ", "target_price":""},
                  "constraints": {"budget":" "}
                }
                """;
        var model = new ScriptedModel().drafts(draft);

        var result = new IntentExtractor(mapper, model).extract("Tìm vải cotton để may áo.");

        assertEquals(array("cotton"), result.at("/preferences/fabric_types"));
        assertEquals(array(), result.at("/intent/occasions"));
        assertEquals(array(), result.at("/constraints/seasons"));
        assertTrue(result.at("/preferences/price_level").isNull());
        assertTrue(result.at("/preferences/target_price").isNull());
        assertTrue(result.at("/constraints/budget").isNull());
        assertEquals(1, model.calls().size());
    }

    @Test
    void normalizesDecomposedUnicodeInput() throws Exception {
        String decomposed = java.text.Normalizer.normalize(QUERY, java.text.Normalizer.Form.NFD);
        var model = new ScriptedModel().drafts(searchDraft());

        var result = new IntentExtractor(mapper, model).extract(decomposed);

        assertEquals(QUERY, model.calls().getFirst().message());
        assertEquals(200_000, result.at("/constraints/budget/upper/amount").asInt());
    }

    // ---- Uncommon wording: translation step ----

    @Test
    void translatesUncommonWordingWithTheModelAndReportsItForReview() throws Exception {
        var seen = new ArrayList<Mapping>();
        var sentences = new ArrayList<String>();
        var model = new ScriptedModel()
                .drafts(Draft.of("find_fabric")
                        .mention("mặc không hầm", "characteristics", "preferred")
                        .mention("áo", "garment_types", "preferred")
                        .mention("đi làm", "occasions", "preferred"))
                .translates("mặc không hầm", "breathable");
        var extractor = new IntentExtractor(mapper, model, (mapping, sentence) -> {
            seen.add(mapping);
            sentences.add(sentence);
        });
        String query = "Cần vải mặc không hầm để may áo đi làm.";

        var outcome = extractor.extractOutcome(query);

        assertEquals(ExtractionOutcome.Status.OK, outcome.status());
        assertEquals(array("breathable"), outcome.result().at("/preferences/characteristics"));
        assertEquals(array("top"), outcome.result().at("/intent/garment_types"));
        assertTrue(outcome.result().path("unmapped_terms").isEmpty());

        assertEquals(3, outcome.mappings().size());
        assertEquals(List.of(new Mapping("mặc không hầm", "characteristics", "preferred", "breathable", Mapping.MODEL)),
                seen);
        assertEquals(List.of(query), sentences);

        var translation = model.translationCalls();
        assertEquals(1, translation.size());
        var call = translation.getFirst();
        assertTrue(call.instructions().contains("Group characteristics:"));
        assertTrue(call.instructions().contains("- breathable: "));
        assertFalse(call.instructions().contains("- cotton: "));
        assertTrue(call.message().contains(query));
        var ids = call.schema().at("/properties/p1/enum");
        assertEquals(14, ids.size());
        assertTrue(contains(ids, "none"));
        assertTrue(contains(ids, "breathable"));
        assertFalse(contains(ids, "cotton"));
    }

    @Test
    void keepsWhatTheCatalogCannotNameAsUnmappedAndReportsIt() throws Exception {
        var seen = new ArrayList<Mapping>();
        var model = new ScriptedModel().drafts(Draft.of("find_fabric")
                .mention("sợi tre", "fabric_types", "preferred")
                .mention("màu be", "other", "preferred")
                .mention("nhẹ", "characteristics", "required"));
        var extractor = new IntentExtractor(mapper, model, (mapping, sentence) -> seen.add(mapping));

        var outcome = extractor.extractOutcome("Muốn vải sợi tre màu be, chỉ lấy loại nhẹ.");

        assertEquals(array("sợi tre", "màu be"), outcome.result().path("unmapped_terms"));
        assertEquals(array("lightweight"), outcome.result().at("/constraints/required_characteristics"));
        // Only phrases in groups that have a catalog ask the AI. The "other" group needs no translation.
        assertEquals(1, model.translationCalls().size());
        assertEquals(2, seen.size());
        assertTrue(seen.stream().allMatch(mapping -> Mapping.NONE.equals(mapping.source()) && mapping.id() == null));
        assertEquals(3, outcome.toEnvelope(mapper).path("mappings").size());
    }

    @Test
    void treatsAnAnswerOutsideTheGroupOrUnreadableAsNone() throws Exception {
        var outside = new ScriptedModel()
                .drafts(Draft.of("find_fabric").mention("mặc không hầm", "characteristics", "preferred"))
                .translates("mặc không hầm", "cotton");
        var first = new IntentExtractor(mapper, outside).extractOutcome("Cần vải mặc không hầm.");
        assertTrue(first.result().at("/preferences/characteristics").isEmpty());
        assertEquals(array("mặc không hầm"), first.result().path("unmapped_terms"));

        var unreadable = new ScriptedModel()
                .drafts(Draft.of("find_fabric").mention("mặc không hầm", "characteristics", "preferred"))
                .translationReply("xin chào");
        var second = new IntentExtractor(mapper, unreadable).extractOutcome("Cần vải mặc không hầm.");
        assertEquals(array("mặc không hầm"), second.result().path("unmapped_terms"));
    }

    @Test
    void translatesAllUnfamiliarPhrasesInOneCall() throws Exception {
        var model = new ScriptedModel()
                .drafts(Draft.of("find_fabric")
                        .mention("mặc không hầm", "characteristics", "preferred")
                        .mention("sợi bông", "fabric_types", "preferred")
                        .mention("dễ chịu", "characteristics", "preferred")
                        .mention("màu be", "other", "preferred")
                        .mention("áo", "garment_types", "preferred"))
                .translates("mặc không hầm", "breathable")
                .translates("sợi bông", "cotton");
        var seen = new ArrayList<Mapping>();
        var extractor = new IntentExtractor(mapper, model, (mapping, sentence) -> seen.add(mapping));

        var outcome = extractor.extractOutcome("Cần vải sợi bông mặc không hầm, dễ chịu, màu be để may áo.");

        assertEquals(1, model.translationCalls().size());
        var call = model.translationCalls().getFirst();
        assertTrue(call.message().contains("p1: mặc không hầm (group: characteristics)"));
        assertTrue(call.message().contains("p2: sợi bông (group: fabric_types)"));
        assertTrue(call.message().contains("p3: dễ chịu (group: characteristics)"));
        assertFalse(call.message().contains("(group: other)"));
        assertTrue(call.instructions().contains("Group characteristics:"));
        assertTrue(call.instructions().contains("Group fabric_types:"));
        assertFalse(call.instructions().contains("Group seasons:"));
        // Each phrase may only pick a code from its own group.
        assertTrue(contains(call.schema().at("/properties/p1/enum"), "breathable"));
        assertFalse(contains(call.schema().at("/properties/p1/enum"), "cotton"));
        assertTrue(contains(call.schema().at("/properties/p2/enum"), "cotton"));
        assertFalse(contains(call.schema().at("/properties/p2/enum"), "breathable"));
        assertEquals(array("p1", "p2", "p3"), call.schema().path("required"));

        assertEquals(array("breathable"), outcome.result().at("/preferences/characteristics"));
        assertEquals(array("cotton"), outcome.result().at("/preferences/fabric_types"));
        assertEquals(array("dễ chịu", "màu be"), outcome.result().path("unmapped_terms"));
        assertEquals(4, seen.size());
    }

    @Test
    void aCatalogPhraseTheModelFiledAsOtherIsStillMatched() throws Exception {
        var model = new ScriptedModel().drafts(
                Draft.of("find_fabric").mention("thoáng mát", "other", "preferred"));
        var seen = new ArrayList<Mapping>();
        var extractor = new IntentExtractor(mapper, model, (mapping, sentence) -> seen.add(mapping));

        var outcome = extractor.extractOutcome("Cần vải thoáng mát.");

        assertEquals(array("breathable"), outcome.result().at("/preferences/characteristics"));
        assertTrue(outcome.result().path("unmapped_terms").isEmpty());
        assertTrue(model.translationCalls().isEmpty());
        assertTrue(seen.isEmpty());
        assertEquals(Mapping.ALIAS, outcome.mappings().getFirst().source());
        assertEquals("characteristics", outcome.mappings().getFirst().group());
    }

    @Test
    void doesNotReportPhrasesThatMatchedTheCatalog() throws Exception {
        var seen = new ArrayList<Mapping>();
        var extractor = new IntentExtractor(mapper, new ScriptedModel().drafts(searchDraft()),
                (mapping, sentence) -> seen.add(mapping));

        var outcome = extractor.extractOutcome(QUERY);

        assertTrue(seen.isEmpty());
        assertEquals(4, outcome.mappings().size());
        assertTrue(outcome.mappings().stream().allMatch(mapping -> Mapping.ALIAS.equals(mapping.source())));
        var evidence = outcome.toEnvelope(mapper).path("mappings");
        assertEquals("thoáng mát", evidence.get(3).path("phrase").asText());
        assertEquals("alias", evidence.get(3).path("source").asText());
    }

    @Test
    void failedOutcomesAreNotReported() throws Exception {
        var seen = new ArrayList<Mapping>();
        var model = new ScriptedModel()
                .drafts(Draft.of("find_fabric").mention("mặc không hầm", "characteristics", "preferred"))
                .translates("mặc không hầm", "breathable");
        var extractor = new IntentExtractor(mapper, model, (mapping, sentence) -> seen.add(mapping));

        // The sentence has a price but the draft has none: rejected twice.
        var outcome = extractor.extractOutcome("Cần vải mặc không hầm, giá dưới 200 nghìn.");

        assertEquals(ExtractionOutcome.Status.FAILED, outcome.status());
        assertTrue(seen.isEmpty());
        assertTrue(outcome.mappings().isEmpty());
    }

    @Test
    void repairDoesNotAskTheModelToTranslateTheSamePhraseAgain() throws Exception {
        var wrong = Draft.of("find_fabric").mention("mặc không hầm", "characteristics", "preferred")
                .upper(300_000, false);
        var right = Draft.of("find_fabric").mention("mặc không hầm", "characteristics", "preferred")
                .upper(200_000, false);
        var model = new ScriptedModel().drafts(wrong, right).translates("mặc không hầm", "breathable");

        var result = new IntentExtractor(mapper, model).extract("Cần vải mặc không hầm, giá dưới 200 nghìn.");

        assertEquals(200_000, result.at("/constraints/budget/upper/amount").asInt());
        assertEquals(array("breathable"), result.at("/preferences/characteristics"));
        assertEquals(2, model.draftCalls().size());
        assertEquals(1, model.translationCalls().size());
        // A price-only fix keeps the phrases that were already translated.
        var repair = model.draftCalls().get(1);
        assertEquals(wrong.json().path("mentions"), repair.schema().at("/properties/mentions/const"));
        assertEquals("find_fabric", repair.schema().at("/properties/intent/properties/advice_type/const").asText());
        assertTrue(repair.instructions().contains("/constraints/budget/upper"));
    }

    @Test
    void infrastructureFailureWhileTranslatingIsAnIoError() throws Exception {
        var model = new ScriptedModel()
                .drafts(Draft.of("find_fabric").mention("mặc không hầm", "characteristics", "preferred"))
                .failsTranslationWith(new IOException("llama-server không phản hồi"));
        var extractor = new IntentExtractor(mapper, model);

        var failure = assertThrows(IOException.class, () -> extractor.extractOutcome("Cần vải mặc không hầm."));

        assertTrue(failure.getMessage().contains("llama-server"));
    }

    @Test
    void capsUnmappedTermsAtTheSchemaLimit() throws Exception {
        var draft = Draft.of("find_fabric");
        String[] words = {"alpha", "beta", "gamma", "delta", "epsilon", "zeta", "omega", "sigma", "kappa", "lambda"};
        for (String word : words) {
            draft.mention(word, "other", "preferred");
        }

        var outcome = new IntentExtractor(mapper, new ScriptedModel().drafts(draft))
                .extractOutcome("Cần vải loại " + String.join(", ", words) + ".");

        assertEquals(ExtractionOutcome.Status.OK, outcome.status());
        assertEquals(8, outcome.result().path("unmapped_terms").size());
        assertEquals(10, outcome.mappings().size());
    }

    // ---- Phrases must appear in the sentence ----

    @Test
    void repairsAPhraseThatIsNotInTheRequest() throws Exception {
        var invented = Draft.of("find_fabric").mention("kháng khuẩn", "characteristics", "preferred");
        var model = new ScriptedModel().drafts(invented, searchDraft());

        var result = new IntentExtractor(mapper, model).extract(QUERY);

        assertEquals(array("breathable"), result.at("/preferences/characteristics"));
        assertEquals(2, model.draftCalls().size());
        assertTrue(model.draftCalls().get(1).instructions().contains("mentions[0].phrase"));
        assertTrue(model.translationCalls().isEmpty());
    }

    @Test
    void failsWhenThePhraseStaysInvented() throws Exception {
        var invented = Draft.of("find_fabric").mention("kháng khuẩn", "characteristics", "preferred");

        var failure = assertThrows(IOException.class, () -> extract(QUERY, invented));

        assertTrue(failure.getMessage().contains("does not appear"));
    }

    // ---- Price ----

    @Test
    void rejectsAnEmptyPriceIntervalEvenWhenTheJsonSchemaPasses() throws Exception {
        var draft = searchDraft().lower(200_000, true);

        var failure = assertThrows(IOException.class, () -> extract(QUERY, draft));

        assertTrue(failure.getMessage().contains("khoảng giá rỗng"));
    }

    @Test
    void repairsExclusiveUpperLimitRepeatedAsTargetPrice() throws Exception {
        var wrong = searchDraft().target(200_000);
        var model = new ScriptedModel().drafts(wrong, searchDraft());

        var result = new IntentExtractor(mapper, model).extract(QUERY);

        assertTrue(result.at("/preferences/target_price").isNull());
        assertEquals(2, model.draftCalls().size());
        assertTrue(model.draftCalls().get(1).instructions().contains("/preferences/target_price"));

        var explicit = extract(QUERY + " Tầm 200 nghìn là mức giá mình nhắm tới.", wrong);
        assertEquals(200_000, explicit.at("/preferences/target_price/amount").asInt());
    }

    @Test
    void repairsInclusiveUpperBudgetRepeatedAsTargetPrice() throws Exception {
        var wrong = searchDraft().upper(200_000, true).target(200_000);
        var right = searchDraft().upper(200_000, true);
        var model = new ScriptedModel().drafts(wrong, right);

        var result = new IntentExtractor(mapper, model)
                .extract(QUERY.replace("giá dưới", "giá không quá"));

        assertTrue(result.at("/preferences/target_price").isNull());
        assertTrue(result.at("/constraints/budget/upper/inclusive").asBoolean());
    }

    @Test
    void fillsMissingBudgetBoundAndKeepsExplicitAmount() throws Exception {
        var draft = searchDraft();
        draft.json().withObject("/constraints/budget").remove("lower");

        var budget = extract(QUERY, draft).at("/constraints/budget");

        assertTrue(budget.path("lower").isNull());
        assertEquals(200_000, budget.at("/upper/amount").asInt());
    }

    @Test
    void repairsInventedUpperBoundAndPriceUnitFromLowerLimit() throws Exception {
        String query = "Tôi cần vải để may áo thun mùa thu, chỉ lấy len, giá trên 200000 đồng.";
        var wrong = Draft.of("find_fabric")
                .mention("áo thun", "garment_types", "preferred")
                .mention("mùa thu", "seasons", "preferred")
                .mention("len", "fabric_types", "required")
                .lower(200_000, false).upper(300_000, true);
        wrong.json().withObject("/constraints/budget").put("basis", "per_meter");
        wrong.json().withObject("/preferences").put("price_level", "mid_range");
        wrong.target(200_000);
        var right = Draft.of("find_fabric")
                .mention("áo thun", "garment_types", "preferred")
                .mention("mùa thu", "seasons", "preferred")
                .mention("len", "fabric_types", "required")
                .lower(200_000, false);
        var model = new ScriptedModel().drafts(wrong, right);

        var result = new IntentExtractor(mapper, model).extract(query);

        assertEquals(2, model.draftCalls().size());
        var repair = model.draftCalls().get(1);
        assertTrue(repair.instructions().contains("/constraints/budget/lower"));
        var price = repair.schema().at("/properties/constraints/properties/budget/properties");
        assertEquals("unspecified", price.at("/basis/const").asText());
        assertEquals(200_000, price.at("/lower/properties/amount/const").asInt());
        assertTrue(price.at("/upper/const").isNull());
        assertTrue(repair.schema().at("/properties/preferences/properties/target_price/const").isNull());
        assertTrue(result.at("/constraints/budget/upper").isNull());
        assertEquals(array("wool"), result.at("/constraints/required_fabric_types"));
        assertTrue(result.at("/preferences/price_level").isNull());
    }

    @Test
    void retriesEmptyBudgetWhenRequestStatesAnUpperLimit() throws Exception {
        var wrong = searchDraft();
        wrong.json().withObject("/constraints/budget").putNull("upper");
        var model = new ScriptedModel().drafts(wrong, searchDraft());

        var result = new IntentExtractor(mapper, model).extract(QUERY);

        assertEquals(200_000, result.at("/constraints/budget/upper/amount").asInt());
        assertTrue(model.draftCalls().get(1).instructions().contains("/constraints/budget/upper"));
    }

    @Test
    void readsSpelledOutAmountsAndMillionShortcuts() throws Exception {
        var draft = searchDraft().upper(1_200_000, false);

        var result = extract(QUERY.replace("200 nghìn", "1tr2"), draft);

        assertEquals(1_200_000, result.at("/constraints/budget/upper/amount").asInt());
    }

    @Test
    void rejectsTargetPriceOutsideTheBudget() throws Exception {
        var draft = searchDraft().target(300_000);

        var failure = assertThrows(IOException.class,
                () -> extract(QUERY + " Tầm 300 nghìn là mức giá mình nhắm tới.", draft));

        assertTrue(failure.getMessage().contains("target_price"));
    }

    @Test
    void asksForCheckingAnAbsurdAmountWithoutCallingTheModel() throws Exception {
        var model = new ScriptedModel();

        var outcome = new IntentExtractor(mapper, model)
                .extractOutcome("Tìm vải cotton giá dưới " + "9".repeat(3_000) + " đồng");

        assertEquals(ExtractionOutcome.Status.NEEDS_CLARIFICATION, outcome.status());
        assertTrue(model.calls().isEmpty());
    }

    // ---- Materials, roles and negation ----

    @Test
    void keepsRequiredFabricOnceAndPreservesASeparatePreference() throws Exception {
        var draft = searchDraft()
                .mention("len", "fabric_types", "required")
                .mention("len", "fabric_types", "preferred")
                .mention("cotton", "fabric_types", "preferred");

        var result = extract(QUERY + " Chỉ lấy len, ưu tiên cotton.", draft);

        assertTrue(result.at("/intent/fabric_types").isEmpty());
        assertEquals(array("cotton"), result.at("/preferences/fabric_types"));
        assertEquals(array("wool"), result.at("/constraints/required_fabric_types"));
    }

    @Test
    void rejectsFabricThatIsBothRequiredAndExcluded() throws Exception {
        var draft = searchDraft()
                .mention("cotton", "fabric_types", "required")
                .mention("cotton", "fabric_types", "excluded");

        var failure = assertThrows(IOException.class, () -> extract(QUERY + " Chỉ lấy cotton.", draft));

        assertTrue(failure.getMessage().contains("mâu thuẫn"));
    }

    @Test
    void dropsPreferencesAlreadyRequiredOrExcluded() throws Exception {
        var draft = Draft.of("find_fabric")
                .mention("polyester", "fabric_types", "excluded")
                .mention("polyester", "fabric_types", "preferred")
                .mention("cotton", "fabric_types", "preferred")
                .mention("thoáng mát", "characteristics", "required")
                .mention("thoáng mát", "characteristics", "preferred")
                .mention("xuyên thấu", "characteristics", "excluded")
                .mention("mềm", "characteristics", "preferred");

        var result = extract("Phải thoáng mát và không xuyên thấu. Loại polyester. Ưu tiên cotton và mềm.", draft);

        assertEquals(array("cotton"), result.at("/preferences/fabric_types"));
        assertEquals(array("soft"), result.at("/preferences/characteristics"));
        assertEquals(array("polyester"), result.at("/constraints/excluded_fabric_types"));
        assertEquals(array("breathable"), result.at("/constraints/required_characteristics"));
        assertEquals(array("transparent"), result.at("/constraints/excluded_characteristics"));
    }

    @Test
    void treatsASubjectFabricInASearchAsAPreference() throws Exception {
        var draft = Draft.of("find_fabric")
                .mention("cotton", "fabric_types", "subject")
                .mention("mùa hè", "seasons", "preferred");

        var result = extract("Tìm vải cotton cho mùa hè.", draft);

        assertTrue(result.at("/intent/fabric_types").isEmpty());
        assertEquals(array("cotton"), result.at("/preferences/fabric_types"));
    }

    @Test
    void movesNegatedFabricFromPreferencesToExclusionsWithoutRetry() throws Exception {
        var model = new ScriptedModel().drafts(Draft.of("find_fabric")
                .mention("mùa hè", "seasons", "preferred")
                .mention("polyester", "fabric_types", "preferred"));

        var result = new IntentExtractor(mapper, model).extract("Tìm vải mùa hè, không lấy polyester.");

        assertEquals(array("polyester"), result.at("/constraints/excluded_fabric_types"));
        assertTrue(result.at("/preferences/fabric_types").isEmpty());
        assertEquals(1, model.calls().size());
    }

    @Test
    void addsNegatedFabricTheModelForgotToExclude() throws Exception {
        var draft = Draft.of("find_fabric").mention("mùa hè", "seasons", "preferred");

        var result = extract("Tìm vải mùa hè, tránh polyester.", draft);

        assertEquals(array("polyester"), result.at("/constraints/excluded_fabric_types"));
    }

    @Test
    void movesRequiredFabricThatTheRequestRejects() throws Exception {
        var draft = Draft.of("find_fabric")
                .mention("mùa hè", "seasons", "preferred")
                .mention("polyester", "fabric_types", "required");

        var result = extract("Tìm vải mùa hè, không phải polyester.", draft);

        assertTrue(result.at("/constraints/required_fabric_types").isEmpty());
        assertEquals(array("polyester"), result.at("/constraints/excluded_fabric_types"));
    }

    @Test
    void doesNotExcludeAFabricThatIsMerelyNotRequired() throws Exception {
        var draft = Draft.of("find_fabric")
                .mention("mùa hè", "seasons", "preferred")
                .mention("cotton", "fabric_types", "preferred")
                .mention("linen", "fabric_types", "preferred");

        var result = extract("Tìm vải mùa hè, không cần cotton, linen cũng được.", draft);

        assertTrue(result.at("/constraints/excluded_fabric_types").isEmpty());
        assertEquals(array("cotton", "linen"), result.at("/preferences/fabric_types"));
    }

    @Test
    void rejectsRetrievedFabricThatTheModelDropped() throws Exception {
        var draft = Draft.of("find_fabric").mention("mùa hè", "seasons", "preferred");

        var failure = assertThrows(IOException.class, () -> extract("Tìm vải cotton cho mùa hè.", draft));

        assertTrue(failure.getMessage().contains("cotton"));
    }

    @Test
    void extractsNeutralSewingRequestWithEmptyBudget() throws Exception {
        var draft = Draft.of("compare_fabrics")
                .mention("cotton", "fabric_types", "subject")
                .mention("áo", "garment_types", "preferred");
        var model = new ScriptedModel().drafts(draft);

        var result = new IntentExtractor(mapper, model).extract("Tôi cần vải cotton để may áo.");

        var schema = model.calls().getFirst().schema();
        assertTrue(schema.at("/properties/constraints/properties/budget/const").isNull());
        assertTrue(schema.at("/properties/preferences/properties/target_price/const").isNull());
        assertEquals("find_fabric", result.at("/intent/advice_type").asText());
        assertEquals(array("top"), result.at("/intent/garment_types"));
        assertEquals(array("cotton"), result.at("/preferences/fabric_types"));
        assertTrue(result.at("/constraints/budget").isNull());
        assertEquals(1, model.calls().size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void distinguishesNeutralFabricFromExplicitRequirement(boolean explicitlyRequired) throws Exception {
        var draft = Draft.of("find_fabric")
                .mention("cotton", "fabric_types", "required")
                .mention("áo", "garment_types", "preferred");
        String query = explicitlyRequired
                ? "Tôi cần vải cotton để may áo, chỉ dùng cotton."
                : "Tôi cần vải cotton để may áo.";

        var result = extract(query, draft);

        assertEquals(explicitlyRequired ? array("cotton") : array(), result.at("/constraints/required_fabric_types"));
        assertEquals(explicitlyRequired ? array() : array("cotton"), result.at("/preferences/fabric_types"));
        assertTrue(result.path("unmapped_terms").isEmpty());
    }

    @Test
    void readsExplicitFabricRequirementWhenModelOmitsIt() throws Exception {
        var draft = Draft.of("compare_fabrics").mention("áo", "garment_types", "preferred");

        var result = extract("Tôi cần vải cotton để may áo, chỉ dùng cotton.", draft);

        assertEquals("find_fabric", result.at("/intent/advice_type").asText());
        assertEquals(array("cotton"), result.at("/constraints/required_fabric_types"));
        assertTrue(result.at("/preferences/fabric_types").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Mình cần một ít vải cotton để may áo.",
            "Tôi muốn mua vải cotton để may áo.",
            "Mình đang cần 3 m vải cotton đặt may áo.",
            "Tôi cần vải cotton cho việc may áo."
    })
    void recognizesVariantsOfASewingRequest(String query) throws Exception {
        var draft = Draft.of("compare_fabrics")
                .mention("cotton", "fabric_types", "subject")
                .mention("áo", "garment_types", "preferred");

        var result = extract(query, draft);

        assertEquals("find_fabric", result.at("/intent/advice_type").asText());
        assertEquals(array("cotton"), result.at("/preferences/fabric_types"));
    }

    // ---- Information questions, comparison, status ----

    @Test
    void keepsAskedCharacteristicForFabricDetails() throws Exception {
        var draft = Draft.of("ask_fabric_details")
                .mention("Cotton", "fabric_types", "subject")
                .mention("thoáng mát", "characteristics", "asked");

        var result = extract("Cotton có thoáng mát không?", draft);

        assertEquals(array("cotton"), result.at("/intent/fabric_types"));
        assertEquals(array("breathable"), result.at("/intent/asked_characteristics"));
        assertTrue(result.at("/preferences/characteristics").isEmpty());
    }

    @Test
    void fabricDetailsWithAPreferredRoleStillAnswerAboutThatFabric() throws Exception {
        var draft = Draft.of("ask_fabric_details")
                .mention("Cotton", "fabric_types", "preferred")
                .mention("thoáng mát", "characteristics", "preferred");

        var result = extract("Cotton có thoáng mát không?", draft);

        assertEquals(array("cotton"), result.at("/intent/fabric_types"));
        assertEquals(array("breathable"), result.at("/intent/asked_characteristics"));
    }

    @Test
    void movesAskedCharacteristicToPreferencesForASearch() throws Exception {
        var draft = searchDraft();
        ((com.fasterxml.jackson.databind.node.ObjectNode) draft.json().withArray("mentions").get(3)).put("role", "asked");

        var result = extract(QUERY, draft);

        assertTrue(result.at("/intent/asked_characteristics").isEmpty());
        assertEquals(array("breathable"), result.at("/preferences/characteristics"));
    }

    @Test
    void comparesTwoFabrics() throws Exception {
        var draft = Draft.of("compare_fabrics")
                .mention("Cotton", "fabric_types", "subject")
                .mention("linen", "fabric_types", "subject")
                .mention("mát", "characteristics", "asked");

        var result = extract("Cotton với linen cái nào mát hơn?", draft);

        assertEquals(array("cotton", "linen"), result.at("/intent/fabric_types"));
        assertEquals(array("breathable"), result.at("/intent/asked_characteristics"));
    }

    @Test
    void rejectsCompareWithFewerThanTwoFabrics() throws Exception {
        var draft = Draft.of("compare_fabrics")
                .mention("cotton", "fabric_types", "subject")
                .mention("thoáng mát", "characteristics", "asked");

        var failure = assertThrows(IOException.class, () -> extract("So sánh cotton với độ thoáng mát.", draft));

        assertTrue(failure.getMessage().contains("compare_fabrics"));
    }

    @Test
    void answersStandaloneFabricNameWithoutCallingTheModel() throws Exception {
        var model = new ScriptedModel();

        var outcome = new IntentExtractor(mapper, model).extractOutcome("linen");

        assertEquals(ExtractionOutcome.Status.OK, outcome.status());
        var result = outcome.result();
        assertEquals("ask_fabric_details", result.at("/intent/advice_type").asText());
        assertEquals(array("linen"), result.at("/intent/fabric_types"));
        assertTrue(result.at("/constraints/budget").isNull());
        assertTrue(result.path("unmapped_terms").isEmpty());
        assertTrue(model.calls().isEmpty());
        assertEquals(1, outcome.mappings().size());
        assertEquals(Mapping.ALIAS, outcome.mappings().getFirst().source());
    }

    @Test
    void answersFabricNameWithLeadingWordWithoutCallingTheModel() throws Exception {
        var model = new ScriptedModel();

        var result = new IntentExtractor(mapper, model).extract("vải cotton");

        assertEquals("ask_fabric_details", result.at("/intent/advice_type").asText());
        assertEquals(array("cotton"), result.at("/intent/fabric_types"));
        assertTrue(model.calls().isEmpty());
    }

    @Test
    void reportsUnclearAndOffTopicRequestsAsStatusesWithEmptyConstraints() throws Exception {
        var unclear = new IntentExtractor(mapper, new ScriptedModel().drafts(Draft.of("unclear")))
                .extractOutcome("Tư vấn giúp mình với.");

        assertEquals(ExtractionOutcome.Status.NEEDS_CLARIFICATION, unclear.status());
        assertTrue(unclear.result().at("/constraints/budget").isNull());
        assertTrue(unclear.result().at("/intent/garment_types").isEmpty());

        var other = new IntentExtractor(mapper, new ScriptedModel().drafts(Draft.of("other")))
                .extractOutcome("Hôm nay thời tiết thế nào?");
        assertEquals(ExtractionOutcome.Status.OUT_OF_SCOPE, other.status());
    }

    @Test
    void asksForVietnameseDiacriticsInsteadOfGuessing() throws Exception {
        var model = new ScriptedModel();
        var extractor = new IntentExtractor(mapper, model);

        var outcome = extractor.extractOutcome("can vai de may ao khoac mua dong");

        assertEquals(ExtractionOutcome.Status.NEEDS_CLARIFICATION, outcome.status());
        assertThrows(IOException.class, () -> extractor.extract("can vai de may ao khoac mua dong"));
        assertTrue(model.calls().isEmpty());
    }

    @Test
    void failedOutcomeKeepsBothErrors() throws Exception {
        var extractor = new IntentExtractor(mapper, new ScriptedModel().drafts("not JSON"));

        var outcome = extractor.extractOutcome(QUERY);

        assertEquals(ExtractionOutcome.Status.FAILED, outcome.status());
        assertTrue(outcome.message().contains("lỗi lần đầu"));
        assertEquals("failed", outcome.toEnvelope(mapper).path("status").asText());
        assertTrue(outcome.toEnvelope(mapper).path("result").isNull());
        assertTrue(outcome.toEnvelope(mapper).path("mappings").isEmpty());
    }

    // ---- Helpers ----

    /** A valid draft for QUERY. */
    private static Draft searchDraft() {
        return Draft.of("find_fabric")
                .mention("áo", "garment_types", "preferred")
                .mention("đi làm", "occasions", "preferred")
                .mention("mùa hè", "seasons", "preferred")
                .mention("thoáng mát", "characteristics", "preferred")
                .upper(200_000, false);
    }

    private JsonNode extract(String query, Draft draft) throws IOException, InterruptedException {
        return new IntentExtractor(mapper, new ScriptedModel().drafts(draft)).extract(query);
    }

    private JsonNode array(String... values) {
        var array = mapper.createArrayNode();
        for (String value : values) {
            array.add(value);
        }
        return array;
    }

    private static boolean contains(JsonNode array, String value) {
        for (JsonNode item : array) {
            if (item.asText().equals(value)) {
                return true;
            }
        }
        return false;
    }
}
