package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import vn.fabricadvisor.extractor.Resources;
import vn.fabricadvisor.extractor.ai.LanguageModel;
import vn.fabricadvisor.extractor.search.SearchResult;

import java.io.IOException;

/**
 * Stage 3: turns the top 5 ranked fabrics from Stage 2 into a short Vietnamese analysis paragraph.
 * The model is given only the bounded result (at most 5 matches) and must not invent facts.
 */
public final class RankingAnalyzer {
    public static final String NO_MATCH_MESSAGE =
            "Không tìm thấy loại vải nào phù hợp với các điều kiện đã lọc.";
    public static final String UNSUPPORTED_MESSAGE =
            "Hiện tại chỉ hỗ trợ tìm và xếp hạng vải cho nhu cầu tìm vải.";
    private static final String EMPTY_MESSAGE = "Chưa có phân tích cho kết quả này.";

    private final ObjectMapper mapper;
    private final LanguageModel model;
    private final String prompt;

    public RankingAnalyzer(ObjectMapper mapper, LanguageModel model) throws IOException {
        this.mapper = mapper;
        this.model = model;
        this.prompt = Resources.text("/prompts/analyze-ranking.txt");
    }

    /** Returns a fixed message without calling the model when Stage 2 did not produce ranked matches. */
    public String analyze(SearchResult result, String customerSentence) throws IOException, InterruptedException {
        if ("no_match".equals(result.status())) {
            return NO_MATCH_MESSAGE;
        }
        if ("unsupported_advice_type".equals(result.status())) {
            return UNSUPPORTED_MESSAGE;
        }
        if (!"ok".equals(result.status()) || result.matches().isEmpty()) {
            return NO_MATCH_MESSAGE;
        }

        SearchResult top = result.limitedTo(SearchResult.ANALYSIS_LIMIT);
        ObjectNode payload = mapper.createObjectNode();
        payload.put("customer_sentence", customerSentence == null ? "" : customerSentence);
        payload.set("search", top.toJson(mapper));

        String reply = model.complete(prompt, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload), null);
        String text = reply == null ? "" : reply.strip();
        return text.isEmpty() ? EMPTY_MESSAGE : text;
    }
}
