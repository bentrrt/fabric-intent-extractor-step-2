package vn.fabricadvisor.extractor.dataset;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MappingReviewTest {
    private final JsonMapper mapper = new JsonMapper();

    private String review(String lines) throws Exception {
        try (var file = getClass().getResourceAsStream("/catalog/fabric-keywords.json")) {
            var catalog = new KeywordCatalog(mapper, file);
            return new MappingReview(mapper, catalog)
                    .review(new ByteArrayInputStream(lines.getBytes(StandardCharsets.UTF_8)));
        }
    }

    private static String line(String phrase, String group, String id, String source, String sentence) {
        return "{\"time\":\"t\",\"sentence\":\"" + sentence + "\",\"phrase\":\"" + phrase + "\",\"group\":\""
                + group + "\",\"role\":\"preferred\",\"id\":" + (id == null ? "null" : "\"" + id + "\"")
                + ",\"source\":\"" + source + "\"}\n";
    }

    @Test
    void stableModelAnswersBecomeAliasSuggestions() throws Exception {
        String text = review(
                line("mặc không hầm", "characteristics", "breathable", "model", "Cần vải mặc không hầm")
                        + line("Mặc không hầm", "characteristics", "breathable", "model", "Áo mặc không hầm")
                        + line("dễ chịu", "characteristics", "soft", "model", "Vải dễ chịu"));

        assertTrue(text.contains("3 dòng, 2 cụm khác nhau"), text);
        // The most repeated phrase comes first, and phrases are grouped case-insensitively.
        assertTrue(text.indexOf("\"mặc không hầm\" ×2") < text.indexOf("\"dễ chịu\" ×1"), text);
        assertTrue(text.contains("AI dịch thành breathable (ổn định)"), text);
        assertTrue(text.contains("AI dịch thành soft (mới thấy một lần, nên kiểm tra)"), text);
        assertTrue(text.contains("characteristics / breathable: \"mặc không hầm\""), text);
        assertTrue(text.contains("ví dụ: Cần vải mặc không hầm"), text);
    }

    @Test
    void inconsistentAnswersAreFlaggedAndNotSuggested() throws Exception {
        String text = review(
                line("dễ chịu", "characteristics", "soft", "model", "a")
                        + line("dễ chịu", "characteristics", "breathable", "model", "b"));

        assertTrue(text.contains("AI dịch không nhất quán"), text);
        assertFalse(text.contains("Cụm đề nghị thêm"), text);
    }

    @Test
    void unmappedPhrasesAreCandidatesForNewIds() throws Exception {
        String text = review(line("sợi tre", "fabric_types", null, "none", "Vải sợi tre"));

        assertTrue(text.contains("Chưa có mã nào"), text);
        assertFalse(text.contains("Cụm đề nghị thêm"), text);
    }

    @Test
    void phrasesNowInTheCatalogAreSkippedAndBadLinesIgnored() throws Exception {
        String text = review("không phải json\n"
                + line("thoáng mát", "characteristics", "breathable", "model", "x"));

        assertTrue(text.contains("Đã có trong từ điển"), text);
        assertFalse(text.contains("Cụm đề nghị thêm"), text);
    }

    @Test
    void anEmptyFileSaysThereIsNothingToReview() throws Exception {
        assertTrue(review("").contains("Chưa có cụm nào cần xem lại."));
    }
}
