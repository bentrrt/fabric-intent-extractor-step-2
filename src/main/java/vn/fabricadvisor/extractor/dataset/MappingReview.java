package vn.fabricadvisor.extractor.dataset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
  * Reads the {@code pending-mappings.jsonl} file and groups phrases the AI had to translate or could not translate into a report for
  * a person to review: which phrases are worth adding to the dictionary, which the AI translates inconsistently, which need a new code.
 */
public final class MappingReview {
    private static final int MAX_EXAMPLES = 2;

    private final ObjectMapper mapper;
    private final KeywordCatalog catalog;

    public MappingReview(ObjectMapper mapper, KeywordCatalog catalog) {
        this.mapper = mapper;
        this.catalog = catalog;
    }

    public String review(InputStream input) throws IOException {
        var phrases = new LinkedHashMap<String, PhraseStats>();
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        int total = 0;
        for (String line = reader.readLine(); line != null; line = reader.readLine()) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode row;
            try {
                row = mapper.readTree(line);
            } catch (IOException error) {
                continue; // one corrupt line does not lose the whole report
            }
            String phrase = row.path("phrase").asText("").strip();
            if (phrase.isEmpty()) {
                continue;
            }
            total++;
            String group = row.path("group").asText("other");
            phrases.computeIfAbsent(group + '\u0000' + normalize(phrase), key -> new PhraseStats(group, phrase))
                    .add(row.path("id").isNull() ? null : row.path("id").asText(null), row.path("sentence").asText(""));
        }
        return format(phrases.values().stream()
                .sorted(Comparator.comparingInt(PhraseStats::count).reversed()
                        .thenComparing(PhraseStats::phrase)).toList(), total);
    }

    private String format(List<PhraseStats> phrases, int total) {
        var text = new StringBuilder();
        text.append("Xem lại cụm từ chờ duyệt: ").append(total).append(" dòng, ")
                .append(phrases.size()).append(" cụm khác nhau\n");
        if (phrases.isEmpty()) {
            return text.append("Chưa có cụm nào cần xem lại.\n").toString();
        }

        var additions = new TreeMap<String, List<String>>();
        for (PhraseStats stats : phrases) {
            text.append("\n[").append(stats.group()).append("] \"").append(stats.phrase()).append("\" ×")
                    .append(stats.count()).append('\n');
            String verdict = verdict(stats, additions);
            text.append("    ").append(verdict).append('\n');
            stats.examples().forEach(example -> text.append("    ví dụ: ").append(example).append('\n'));
        }

        if (!additions.isEmpty()) {
            text.append("\nCụm đề nghị thêm vào fabric-keywords.json (kiểm tra từng cụm trước khi dán):\n");
            additions.forEach((target, list) -> text.append("  ").append(target).append(": ")
                    .append(list.stream().map(phrase -> "\"" + phrase + "\"")
                            .collect(Collectors.joining(", "))).append('\n'));
        }
        return text.toString();
    }

    private String verdict(PhraseStats stats, Map<String, List<String>> additions) {
        if (!catalog.retrieve(stats.phrase()).isEmpty()) {
            return "Đã có trong từ điển (có thể đã được thêm sau khi dòng này được ghi). Bỏ qua.";
        }
        if (stats.ids().isEmpty()) {
            return "Chưa có mã nào. Nếu cụm lặp lại nhiều lần, cân nhắc thêm mã mới (từ điển, mô tả, bảng dữ liệu).";
        }
        if (stats.ids().size() > 1) {
            return "AI dịch không nhất quán: " + stats.ids() + ". Xem lại mô tả của các mã này.";
        }
        String id = stats.ids().keySet().iterator().next();
        if (!catalog.ids(stats.group()).contains(id)) {
            return "Mã " + id + " không thuộc nhóm " + stats.group() + ". Bỏ qua.";
        }
        additions.computeIfAbsent(stats.group() + " / " + id, key -> new ArrayList<>()).add(stats.phrase());
        String note = stats.count() >= 2 ? "ổn định" : "mới thấy một lần, nên kiểm tra";
        return "AI dịch thành " + id + " (" + note + "). Thêm làm cụm của " + id + ".";
    }

    private static String normalize(String phrase) {
        return Normalizer.normalize(phrase.toLowerCase(Locale.ROOT), Normalizer.Form.NFC).replaceAll("\\s+", " ");
    }

    /** Statistics for one phrase: number of occurrences, the codes the AI chose (with counts) and a few example sentences. */
    private static final class PhraseStats {
        private final String group;
        private final String phrase;
        private final Map<String, Integer> ids = new LinkedHashMap<>();
        private final List<String> examples = new ArrayList<>();
        private int count;

        private PhraseStats(String group, String phrase) {
            this.group = group;
            this.phrase = phrase;
        }

        void add(String id, String sentence) {
            count++;
            if (id != null) {
                ids.merge(id, 1, Integer::sum);
            }
            if (!sentence.isBlank() && examples.size() < MAX_EXAMPLES && !examples.contains(sentence)) {
                examples.add(sentence);
            }
        }

        String group() {
            return group;
        }

        String phrase() {
            return phrase;
        }

        int count() {
            return count;
        }

        Map<String, Integer> ids() {
            return ids;
        }

        List<String> examples() {
            return examples;
        }
    }
}
