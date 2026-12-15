package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;
import vn.fabricadvisor.extractor.catalog.KeywordDescriptions;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhraseTranslatorTest {
    private final JsonMapper mapper = new JsonMapper();

    private PhraseTranslator translator(ScriptedModel model) throws IOException {
        try (var catalogFile = getClass().getResourceAsStream("/catalog/fabric-keywords.json");
             var descriptionFile = getClass().getResourceAsStream("/catalog/keyword-descriptions.json")) {
            var catalog = new KeywordCatalog(mapper, catalogFile);
            var descriptions = new KeywordDescriptions(mapper, descriptionFile, catalog);
            return new PhraseTranslator(mapper, model, catalog, descriptions, "TRANSLATE PROMPT");
        }
    }

    @Test
    void aMatchingCatalogPhraseNeedsNoModel() throws Exception {
        var model = new ScriptedModel();

        var result = translator(model).translate("thoáng mát", "characteristics", "preferred", "câu");

        assertEquals(List.of(new Mapping("thoáng mát", "characteristics", "preferred", "breathable", Mapping.ALIAS)),
                result);
        assertTrue(model.calls().isEmpty());
    }

    @Test
    void aPhraseWithTwoCatalogPhrasesGivesBothIds() throws Exception {
        var result = translator(new ScriptedModel()).translate("cotton và linen", "fabric_types", "subject", "câu");

        assertEquals(List.of("cotton", "linen"), result.stream().map(Mapping::id).toList());
    }

    @Test
    void anUnknownPhraseIsAskedWithOnlyTheIdsOfItsGroup() throws Exception {
        var model = new ScriptedModel().translates("sợi bông", "cotton");

        var result = translator(model).translate("sợi bông", "fabric_types", "preferred", "Tìm vải sợi bông");

        assertEquals(List.of(new Mapping("sợi bông", "fabric_types", "preferred", "cotton", Mapping.MODEL)), result);
        var call = model.calls().getFirst();
        assertTrue(call.instructions().startsWith("TRANSLATE PROMPT"));
        assertTrue(call.instructions().contains("Group fabric_types:"));
        assertTrue(call.instructions().contains("- cotton: "));
        assertFalse(call.instructions().contains("- breathable: "));
        assertEquals("Customer message: Tìm vải sợi bông\nPhrases to translate:\np1: sợi bông (group: fabric_types)\n", call.message());
        assertEquals(13, call.schema().at("/properties/p1/enum").size());
    }

    @Test
    void theSamePhraseIsAskedOnlyOnce() throws Exception {
        var model = new ScriptedModel().translates("sợi bông", "cotton");
        var translator = translator(model);

        translator.translate("sợi bông", "fabric_types", "preferred", "câu");
        translator.translate("Sợi bông", "fabric_types", "required", "câu");

        assertEquals(1, model.calls().size());
    }

    @Test
    void anAnswerOutsideTheGroupBecomesNone() throws Exception {
        var model = new ScriptedModel().translates("mặc không hầm", "cotton");

        var result = translator(model).translate("mặc không hầm", "characteristics", "preferred", "câu");

        assertEquals(List.of(new Mapping("mặc không hầm", "characteristics", "preferred", null, Mapping.NONE)), result);
        assertTrue(result.getFirst().needsReview());
    }

    @Test
    void severalUnknownPhrasesAreAskedInOneCallAndKeepTheirOrder() throws Exception {
        var model = new ScriptedModel().translates("sợi bông", "cotton").translates("mặc không hầm", "breathable");
        var mentions = List.of(
                new PhraseTranslator.Mention("mặc không hầm", "characteristics", "preferred"),
                new PhraseTranslator.Mention("thoáng mát", "other", "preferred"),
                new PhraseTranslator.Mention("sợi bông", "fabric_types", "required"),
                new PhraseTranslator.Mention("màu be", "other", "preferred"),
                new PhraseTranslator.Mention("sợi bông", "fabric_types", "required"));

        var result = translator(model).translateAll(mentions, "câu");

        assertEquals(1, model.calls().size());
        assertEquals(2, model.calls().getFirst().schema().path("required").size());
        assertEquals("breathable", result.get(0).getFirst().id());
        assertEquals(Mapping.MODEL, result.get(0).getFirst().source());
        assertEquals(Mapping.ALIAS, result.get(1).getFirst().source());
        assertEquals("cotton", result.get(2).getFirst().id());
        assertEquals(Mapping.NONE, result.get(3).getFirst().source());
        assertEquals("cotton", result.get(4).getFirst().id());
    }

    @Test
    void noModelCallWhenEveryPhraseIsKnownOrOther() throws Exception {
        var model = new ScriptedModel();

        translator(model).translateAll(List.of(
                new PhraseTranslator.Mention("thoáng mát", "other", "preferred"),
                new PhraseTranslator.Mention("màu be", "other", "preferred")), "câu");

        assertTrue(model.calls().isEmpty());
    }

    @Test
    void aModelFailureIsNotHiddenAsNone() throws Exception {
        var model = new ScriptedModel().failsTranslationWith(new IOException("down"));
        var translator = translator(model);

        assertThrows(IOException.class,
                () -> translator.translate("sợi bông", "fabric_types", "preferred", "câu"));
    }
}
