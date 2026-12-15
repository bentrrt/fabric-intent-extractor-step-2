package vn.fabricadvisor.extractor.dataset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import vn.fabricadvisor.extractor.service.ExtractionOutcome;
import vn.fabricadvisor.extractor.service.IntentExtractor;
import vn.fabricadvisor.extractor.service.Mapping;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/** Runs the golden set through layer 1 and measures accuracy per sentence and per result field. */
public final class GoldenEvaluator {
    private final IntentExtractor extractor;
    private final Consumer<String> progress;

    public GoldenEvaluator(IntentExtractor extractor, Consumer<String> progress) {
        this.extractor = extractor;
        this.progress = progress;
    }

    /** An infrastructure error (llama-server not responding) stops the whole batch because every later sentence would fail too. */
    public Report run(List<GoldenCase> cases) throws IOException, InterruptedException {
        var results = new ArrayList<CaseResult>();
        for (GoldenCase goldenCase : cases) {
            long start = System.nanoTime();
            var outcome = extractor.extractOutcome(goldenCase.sentence());
            long millis = (System.nanoTime() - start) / 1_000_000;
            var result = new CaseResult(goldenCase, outcome, compare(goldenCase, outcome), millis);
            results.add(result);
            progress.accept("[" + results.size() + "/" + cases.size() + "] "
                    + (result.passed() ? "đạt " : "lệch") + " " + millis + " ms  " + goldenCase.sentence());
        }
        return new Report(results);
    }

    private static List<Mismatch> compare(GoldenCase goldenCase, ExtractionOutcome outcome) {
        var mismatches = new ArrayList<Mismatch>();
        String status = outcome.status().name().toLowerCase(Locale.ROOT);
        if (!status.equals(goldenCase.status())) {
            String detail = outcome.message() == null ? "" : " (" + outcome.message() + ")";
            mismatches.add(new Mismatch("status", goldenCase.status(), status + detail));
        }
        for (var expected : goldenCase.expect().entrySet()) {
            JsonNode actual = outcome.result() == null
                    ? MissingNode.getInstance()
                    : outcome.result().at(expected.getKey());
            if (!same(expected.getValue(), actual)) {
                mismatches.add(new Mismatch(expected.getKey(), show(expected.getValue()), show(actual)));
            }
        }
        return mismatches;
    }

    static boolean same(JsonNode expected, JsonNode actual) {
        if (expected.isArray()) {
            return actual.isArray() && texts(expected).equals(texts(actual));
        }
        if (expected.isNull()) {
            return actual.isMissingNode() || actual.isNull();
        }
        if (expected.isNumber() && actual.isNumber()) {
            return expected.decimalValue().compareTo(actual.decimalValue()) == 0;
        }
        return expected.equals(actual);
    }

    private static Set<String> texts(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false)
                .map(JsonNode::asText).collect(Collectors.toCollection(TreeSet::new));
    }

    private static String show(JsonNode node) {
        if (node.isMissingNode()) {
            return "(không có)";
        }
        return node.isArray() ? texts(node).toString() : node.toString();
    }

    record Mismatch(String field, String expected, String actual) {
    }

    record CaseResult(GoldenCase goldenCase, ExtractionOutcome outcome, List<Mismatch> mismatches, long millis) {
        boolean passed() {
            return mismatches.isEmpty();
        }
    }

    /** The result of the whole batch. {@link #format()} is the human-readable report. */
    public record Report(List<CaseResult> results) {
        public boolean allPassed() {
            return results.stream().allMatch(CaseResult::passed);
        }

        public long passedCount() {
            return results.stream().filter(CaseResult::passed).count();
        }

        public String format() {
            var text = new StringBuilder();
            text.append("Bộ câu mẫu: ").append(results.size()).append(" câu, đạt ").append(passedCount())
                    .append(", lệch ").append(results.size() - passedCount()).append('\n');

            var perField = new TreeMap<String, int[]>();
            for (CaseResult result : results) {
                for (String field : result.goldenCase().expect().keySet()) {
                    int[] counts = perField.computeIfAbsent(field, key -> new int[2]);
                    counts[1]++;
                    if (result.mismatches().stream().noneMatch(m -> m.field().equals(field))) {
                        counts[0]++;
                    }
                }
            }
            text.append("\nĐộ chính xác từng trường:\n");
            for (Map.Entry<String, int[]> field : perField.entrySet()) {
                int[] counts = field.getValue();
                text.append(String.format(Locale.ROOT, "  %-48s %2d/%-2d %3d%%%n",
                        field.getKey(), counts[0], counts[1], Math.round(100.0 * counts[0] / counts[1])));
            }

            long total = results.stream().mapToLong(CaseResult::millis).sum();
            long slowest = results.stream().mapToLong(CaseResult::millis).max().orElse(0);
            text.append(String.format(Locale.ROOT, "%nThời gian: trung bình %d ms, chậm nhất %d ms%n",
                    results.isEmpty() ? 0 : total / results.size(), slowest));

            var failures = results.stream().filter(result -> !result.passed()).toList();
            if (!failures.isEmpty()) {
                text.append("\nCác câu lệch:\n");
                failures.forEach(result -> appendFailure(text, result));
            }
            return text.toString();
        }

        private static void appendFailure(StringBuilder text, CaseResult result) {
            text.append("  - ").append(result.goldenCase().sentence()).append('\n');
            for (Mismatch mismatch : result.mismatches()) {
                text.append("      ").append(mismatch.field()).append(": mong đợi ").append(mismatch.expected())
                        .append(", thực tế ").append(mismatch.actual()).append('\n');
            }
            // Shows which step caused the mismatch: a phrase that could not be translated or a phrase the AI did not list.
            var hints = result.outcome().mappings().stream()
                    .filter(mapping -> !Mapping.ALIAS.equals(mapping.source()))
                    .map(mapping -> "\"" + mapping.phrase() + "\" → "
                            + (mapping.id() == null ? "không dịch được" : mapping.id()) + " (" + mapping.source() + ")")
                    .toList();
            if (!hints.isEmpty()) {
                text.append("      AI đã dịch: ").append(String.join("; ", hints)).append('\n');
            }
            if (result.goldenCase().note() != null) {
                text.append("      ghi chú: ").append(result.goldenCase().note()).append('\n');
            }
        }
    }
}
