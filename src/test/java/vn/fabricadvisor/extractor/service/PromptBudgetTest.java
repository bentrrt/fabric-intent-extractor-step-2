package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import vn.fabricadvisor.extractor.ai.LlamaCppLanguageModel;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
  * Checks that the AI calls stay within the llama-server context in the worst case.
  * The 8192 context is the value in the README ({@code --ctx-size 8192 --parallel 1}). The schema is only used to build the grammar,
  * so it does not count toward the prompt. The token estimate is deliberately pessimistic: accented Vietnamese costs about 2 characters per token.
 */
class PromptBudgetTest {
    private static final int CONTEXT_TOKENS = 8192;
    private static final double CHARS_PER_TOKEN = 2.0;
    private static final int MAX_SENTENCE = 4_000;

    private final JsonMapper mapper = new JsonMapper();

    private static int tokens(String text) {
        return (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }

    /** The longest allowed sentence, containing as many catalog phrases as possible, so the matched-phrase hint is as long as possible. */
    private String worstSentence() throws Exception {
        try (var file = getClass().getResourceAsStream("/catalog/fabric-keywords.json")) {
            var catalog = new KeywordCatalog(mapper, file);
            var text = new StringBuilder("Cần vải ");
            for (String group : catalog.groups()) {
                for (String id : catalog.ids(group)) {
                    for (String alias : catalog.aliasesOf(group, id)) {
                        text.append(alias).append(", ");
                    }
                }
            }
            while (text.length() < MAX_SENTENCE) {
                text.append("và nhiều yêu cầu khác nữa, ");
            }
            return text.substring(0, MAX_SENTENCE - 1) + ".";
        }
    }

    @Test
    void firstCallAndItsRepairFitInContext() throws Exception {
        String sentence = worstSentence();
        var model = new ScriptedModel().drafts("không phải JSON", "không phải JSON");

        new IntentExtractor(mapper, model).extractOutcome(sentence);

        var calls = model.draftCalls();
        assertTrue(calls.size() == 2, "cần cả lần gọi đầu và lần sửa");
        for (var call : calls) {
            int input = tokens(call.instructions()) + tokens(call.message());
            assertTrue(input + LlamaCppLanguageModel.MAX_OUTPUT_TOKENS <= CONTEXT_TOKENS,
                    "lời gọi bước 1 cần ~" + input + " token vào cộng "
                            + LlamaCppLanguageModel.MAX_OUTPUT_TOKENS + " token ra, vượt " + CONTEXT_TOKENS);
        }
    }

    @Test
    void translationCallWithEveryGroupAndTheMaximumNumberOfPhrasesFits() throws Exception {
        String[] groups = {"fabric_types", "characteristics", "garment_types", "occasions", "seasons"};
        var draft = Draft.of("find_fabric");
        var words = new ArrayList<String>();
        for (int index = 0; index < DraftSchema.MAX_MENTIONS; index++) {
            String word = "lạlạ" + index;
            words.add(word);
            draft.mention(word, groups[index % groups.length], "preferred");
        }
        // The longest allowed phrase and the longest allowed sentence.
        String longest = "x".repeat(DraftSchema.MAX_PHRASE_LENGTH);
        String sentence = ("Cần vải " + String.join(" ", words) + " " + longest + " ").repeat(1)
                + "y".repeat(MAX_SENTENCE);
        var model = new ScriptedModel().drafts(draft);

        new IntentExtractor(mapper, model).extractOutcome(sentence.substring(0, MAX_SENTENCE));

        var call = model.translationCalls().getFirst();
        int input = tokens(call.instructions()) + tokens(call.message());
        // Answer: one key and one short code per phrase.
        int output = DraftSchema.MAX_MENTIONS * tokens("\"p20\": \"wrinkle_resistant\", ");
        assertTrue(input + output <= CONTEXT_TOKENS,
                "lời gọi dịch cần ~" + input + " token vào cộng ~" + output + " token ra, vượt " + CONTEXT_TOKENS);
    }

    @Test
    void theLongestPossibleDraftAnswerFitsInTheOutputLimit() {
        // Each phrase: a fixed JSON frame (~60 characters) plus the longest phrase. Plus the price block and the leading fields.
        int perMention = tokens("{\"phrase\":\"\",\"group\":\"characteristics\",\"role\":\"preferred\"},")
                + tokens("x".repeat(DraftSchema.MAX_PHRASE_LENGTH));
        int fixedPart = tokens("{\"intent\":{\"advice_type\":\"ask_fabric_details\"},\"mentions\":[],"
                + "\"preferences\":{\"price_level\":\"mid_range\",\"target_price\":{\"amount\":1000000000000,"
                + "\"currency\":\"VND\",\"basis\":\"per_meter\"}},\"constraints\":{\"budget\":{\"currency\":\"VND\","
                + "\"basis\":\"per_meter\",\"lower\":{\"amount\":1000000000000,\"inclusive\":false},"
                + "\"upper\":{\"amount\":1000000000000,\"inclusive\":false}}}}");

        int worst = DraftSchema.MAX_MENTIONS * perMention + fixedPart;

        assertTrue(worst <= LlamaCppLanguageModel.MAX_OUTPUT_TOKENS,
                "bản nháp dài nhất ~" + worst + " token, vượt " + LlamaCppLanguageModel.MAX_OUTPUT_TOKENS);
    }
}
