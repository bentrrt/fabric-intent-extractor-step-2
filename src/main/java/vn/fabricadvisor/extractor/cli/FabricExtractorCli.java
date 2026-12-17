package vn.fabricadvisor.extractor.cli;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import vn.fabricadvisor.extractor.Resources;
import vn.fabricadvisor.extractor.ai.DeepSeekLanguageModel;
import vn.fabricadvisor.extractor.ai.LanguageModel;
import vn.fabricadvisor.extractor.ai.LlamaCppLanguageModel;
import vn.fabricadvisor.extractor.ai.ModelCallStats;
import vn.fabricadvisor.extractor.catalog.KeywordCatalog;
import vn.fabricadvisor.extractor.dataset.GoldenCase;
import vn.fabricadvisor.extractor.dataset.GoldenEvaluator;
import vn.fabricadvisor.extractor.dataset.MappingReview;
import vn.fabricadvisor.extractor.service.ExtractionOutcome;
import vn.fabricadvisor.extractor.service.IntentExtractor;
import vn.fabricadvisor.extractor.service.JsonlMappingLog;
import vn.fabricadvisor.extractor.service.RankingAnalyzer;
import vn.fabricadvisor.extractor.search.FabricCsv;
import vn.fabricadvisor.extractor.search.FabricSearch;
import vn.fabricadvisor.extractor.search.SearchResult;
import vn.fabricadvisor.extractor.search.SqliteFabricStore;
import vn.fabricadvisor.extractor.service.MappingListener;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
  * Runs layer 1 from the command line.
 * <ul>
  *   <li>no arguments: enter one sentence, print the result</li>
  *   <li>{@code --demo}: sample data, no AI call</li>
  *   <li>{@code --eval [file]}: run the golden set (sentences with expected answers) through llama-server and print accuracy</li>
  *   <li>{@code --review [file]}: summarize the pending-phrases file to extend the dictionary</li>
 *   <li>{@code --search [--demo] [--analyze]}: stage 1, then rank the demo fabrics and print the points table;
 *       {@code --analyze} adds a model-written paragraph from the top 5 only</li>
 *   <li>{@code --deepseek}: use the DeepSeek API instead of the local llama-server (can be combined with any mode)</li>
 * </ul>
 */
public final class FabricExtractorCli {
    /** Default file name where phrases the AI had to translate or could not translate are written. "off" disables writing. */
    static final String DEFAULT_MAPPING_LOG = "pending-mappings.jsonl";
    private static final String GOLDEN_SET = "/eval/golden-set.jsonl";
    private static final String USAGE = "Chạy không có đối số để nhập câu. Hoặc dùng --demo (dữ liệu mẫu), "
            + "--eval [file] (đo độ chính xác), --review [file] (xem lại cụm chờ duyệt) "
            + "hoặc --search [--demo] [--analyze] (xếp hạng vải mẫu; --analyze thêm phân tích AI từ top 5). "
            + "Thêm --deepseek để dùng DeepSeek API thay vì llama-server cục bộ.";
    private static final String DEMO_QUERY =
            "Mình muốn mua vải để may áo đi làm mùa hè, mặc thoáng mát, giá dưới 200 nghìn.";

    private FabricExtractorCli() {
    }

    /** Things every mode needs. */
    private record Context(ObjectMapper mapper, InputStream input, PrintStream output, PrintStream diagnostics,
                           Map<String, String> environment, boolean deepseek) {
    }

    @FunctionalInterface
    private interface Mode {
        int run(Context context, String[] args) throws IOException, InterruptedException, SQLException;
    }

    public static void main(String[] args) {
        // Force UTF-8 so Vietnamese text is not garbled on Windows or on a terminal whose default is not UTF-8.
        var out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        var err = new PrintStream(System.err, true, StandardCharsets.UTF_8);
        int status = run(args, System.in, out, err, System.getenv());
        if (status != 0) {
            System.exit(status);
        }
    }

    static int run(String[] args, InputStream input, PrintStream output, PrintStream diagnostics,
                   Map<String, String> environment) {
        var mapper = JsonMapper.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .build();
        boolean deepseek = false;
        var remaining = new ArrayList<String>();
        for (String arg : args) {
            if (arg.equals("--deepseek")) {
                deepseek = true;
            } else {
                remaining.add(arg);
            }
        }
        String[] modeArgs = remaining.toArray(String[]::new);
        var context = new Context(mapper, input, output, diagnostics, environment, deepseek);

        Mode mode;
        if (modeArgs.length == 0) {
            mode = FabricExtractorCli::extractOneSentence;
        } else if (modeArgs[0].equals("--demo") && modeArgs.length == 1) {
            mode = FabricExtractorCli::demo;
        } else if (modeArgs[0].equals("--eval") && modeArgs.length <= 2) {
            mode = FabricExtractorCli::evaluate;
        } else if (modeArgs[0].equals("--review") && modeArgs.length <= 2) {
            mode = FabricExtractorCli::review;
        } else if (modeArgs[0].equals("--search") && searchOptions(modeArgs) != null) {
            mode = FabricExtractorCli::search;
        } else {
            diagnostics.println(USAGE);
            return 2;
        }

        try {
            return mode.run(context, modeArgs);
        } catch (IllegalArgumentException error) {
            diagnostics.println(error.getMessage());
            return 2;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            diagnostics.println("Quá trình trích xuất đã bị gián đoạn.");
            return 1;
        } catch (IOException error) {
            diagnostics.println(error.getMessage());
            return 1;
        } catch (SQLException error) {
            diagnostics.println("Database error: " + error.getMessage());
            return 1;
        } catch (RuntimeException error) {
            diagnostics.println("Lỗi không mong đợi: " + error);
            return 1;
        }
    }

    private static int extractOneSentence(Context context, String[] args) throws IOException, InterruptedException {
        return print(context, askLlama(context));
    }

    /** Demo mode: no AI call and no real data written. */
    private static int demo(Context context, String[] args) throws IOException, InterruptedException {
        return print(context, demoOutcome(context));
    }

    private record SearchOptions(boolean demo, boolean analyze) {
    }

    private static SearchOptions searchOptions(String[] args) {
        boolean demo = false;
        boolean analyze = false;
        for (int i = 1; i < args.length; i++) {
            if ("--demo".equals(args[i]) && !demo) {
                demo = true;
            } else if ("--analyze".equals(args[i]) && !analyze) {
                analyze = true;
            } else {
                return null;
            }
        }
        return new SearchOptions(demo, analyze);
    }

    private static String readQueryFromConsole(Context context) throws IOException {
        context.diagnostics().println("Nhập yêu cầu về vải rồi nhấn Enter:");
        return readQuery(new BufferedReader(new InputStreamReader(context.input(), StandardCharsets.UTF_8)));
    }

    private static ExtractionOutcome extractSentence(Context context, String query)
            throws IOException, InterruptedException {
        var extractor = new IntentExtractor(context.mapper(), languageModel(context), mappingLog(context));
        return extractor.extractOutcome(query);
    }

    private static ExtractionOutcome askLlama(Context context) throws IOException, InterruptedException {
        return extractSentence(context, readQueryFromConsole(context));
    }

    private static ExtractionOutcome demoOutcome(Context context) throws IOException, InterruptedException {
        context.diagnostics().println("Chế độ mẫu, không gọi AI. Câu mẫu: " + DEMO_QUERY);
        LanguageModel model = (instructions, userInput, schema) -> demoResponse();
        return new IntentExtractor(context.mapper(), model).extractOutcome(DEMO_QUERY);
    }

    /**
     * Stage 1, then stage 2 on the demo fabrics. Stdout is one JSON object with the stage 1 envelope and the ranked table;
     * stderr gets the same table as plain text. Stage 2 runs only when stage 1 answered {@code ok}.
     * With {@code --analyze}, stage 3 adds a paragraph generated from the top 5 matches only.
     */
    private static int search(Context context, String[] args)
            throws IOException, InterruptedException, SQLException {
        SearchOptions options = searchOptions(args);
        String query;
        ExtractionOutcome outcome;
        if (options.demo()) {
            outcome = demoOutcome(context);
            query = DEMO_QUERY;
        } else {
            query = readQueryFromConsole(context);
            outcome = extractSentence(context, query);
        }

        SearchResult found = null;
        if (outcome.status() == ExtractionOutcome.Status.OK) {
            try (var store = demoStore(context)) {
                found = new FabricSearch(store).search(outcome.result());
            }
        }
        if (found != null) {
            context.diagnostics().print(found.format());
        }

        String analysis = null;
        if (options.analyze() && found != null) {
            context.diagnostics().println("Đang tạo phân tích từ top 5...");
            LanguageModel analysisModel = options.demo() ? demoAnalysisModel() : languageModel(context);
            analysis = new RankingAnalyzer(context.mapper(), analysisModel,
                    context.diagnostics()::println).analyze(found, query);
        }

        ObjectNode output = context.mapper().createObjectNode();
        output.set("extraction", outcome.toEnvelope(context.mapper()));
        output.set("search", found == null ? context.mapper().nullNode() : found.toJson(context.mapper()));
        if (options.analyze()) {
            if (analysis == null) {
                output.putNull("analysis");
            } else {
                output.put("analysis", analysis);
            }
        }
        context.output().println(context.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(output));
        if (analysis != null) {
            context.diagnostics().println(analysis);
        }
        return outcome.status() == ExtractionOutcome.Status.FAILED ? 1 : 0;
    }

    /** Offline stand-in for --demo --analyze: demo mode never calls a model. */
    private static LanguageModel demoAnalysisModel() {
        return (instructions, userInput, schema) ->
                "Đây là phân tích mẫu cho chế độ demo (không gọi AI). "
                        + "Hãy xem bảng xếp hạng phía trên để so sánh giá và các tiêu chí còn thiếu.";
    }

    private static SqliteFabricStore demoStore(Context context) throws IOException, SQLException {
        KeywordCatalog catalog;
        try (InputStream keywords = Resources.open("/catalog/fabric-keywords.json")) {
            catalog = new KeywordCatalog(context.mapper(), keywords);
        }
        try (InputStream fabrics = Resources.open("/search/fabrics.csv")) {
            return new SqliteFabricStore(FabricCsv.read(fabrics, catalog));
        }
    }

    private static int print(Context context, ExtractionOutcome outcome) throws IOException {
        context.output().println(context.mapper().writerWithDefaultPrettyPrinter()
                .writeValueAsString(outcome.toEnvelope(context.mapper())));
        // Needing clarification or being out of scope are valid results. Only FAILED is an error.
        return outcome.status() == ExtractionOutcome.Status.FAILED ? 1 : 0;
    }

    /** Exit code 1 when any sentence mismatches, so it can be used in an automated check. */
    private static int evaluate(Context context, String[] args) throws IOException, InterruptedException {
        List<GoldenCase> cases;
        try (InputStream file = args.length == 2 ? Files.newInputStream(Path.of(args[1])) : Resources.open(GOLDEN_SET)) {
            cases = GoldenCase.read(context.mapper(), file);
        }
        context.diagnostics().println("Chạy " + cases.size() + " câu mẫu qua mô hình AI...");
        // Do not write pending phrases: the golden set is our own data, not customer sentences.
        var extractor = new IntentExtractor(context.mapper(), languageModel(context));
        var report = new GoldenEvaluator(extractor, context.diagnostics()::println).run(cases);
        context.output().print(report.format());
        return report.allPassed() ? 0 : 1;
    }

    private static int review(Context context, String[] args) throws IOException {
        Path file = Path.of(args.length == 2 ? args[1]
                : context.environment().getOrDefault("MAPPING_LOG", DEFAULT_MAPPING_LOG));
        if (!Files.exists(file)) {
            throw new IOException("Chưa có file " + file + ". File này được tạo khi AI dịch cụm lạ.");
        }
        KeywordCatalog catalog;
        try (InputStream keywords = Resources.open("/catalog/fabric-keywords.json")) {
            catalog = new KeywordCatalog(context.mapper(), keywords);
        }
        try (InputStream lines = Files.newInputStream(file)) {
            context.output().print(new MappingReview(context.mapper(), catalog).review(lines));
        }
        return 0;
    }

    /** --deepseek flag or LLM_PROVIDER selects the cloud provider; otherwise local llama-server is used. */
    private static LanguageModel languageModel(Context context) {
        var environment = context.environment();
        String provider = context.deepseek()
                ? "deepseek"
                : environment.getOrDefault("LLM_PROVIDER", "llama").strip().toLowerCase(Locale.ROOT);
        Consumer<ModelCallStats> stats = info -> context.diagnostics().println(info.format());
        return switch (provider) {
            case "", "llama" -> new LlamaCppLanguageModel(context.mapper(),
                    environment.getOrDefault("LLAMA_BASE_URL", LlamaCppLanguageModel.DEFAULT_BASE_URL),
                    environment.get("LLAMA_MODEL"), environment.get("LLAMA_API_KEY"),
                    requestTimeout(environment, "LLAMA_TIMEOUT_SECONDS"), stats);
            case "deepseek" -> new DeepSeekLanguageModel(context.mapper(),
                    environment.getOrDefault("DEEPSEEK_BASE_URL", DeepSeekLanguageModel.DEFAULT_BASE_URL),
                    environment.getOrDefault("DEEPSEEK_MODEL", DeepSeekLanguageModel.DEFAULT_MODEL),
                    environment.get("DEEPSEEK_API_KEY"),
                    requestTimeout(environment, "DEEPSEEK_TIMEOUT_SECONDS"), stats);
            default -> throw new IllegalArgumentException("LLM_PROVIDER chỉ hỗ trợ llama hoặc deepseek.");
        };
    }

    /** Default 3-minute limit. Set *_TIMEOUT_SECONDS for a slow model or network. */
    private static Duration requestTimeout(Map<String, String> environment, String variable) {
        String raw = environment.get(variable);
        if (raw == null || raw.isBlank()) {
            return Duration.ofMinutes(3);
        }
        try {
            long seconds = Long.parseLong(raw.strip());
            if (seconds <= 0) {
                throw new NumberFormatException();
            }
            return Duration.ofSeconds(seconds);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(variable + " phải là số giây dương.");
        }
    }

    private static MappingListener mappingLog(Context context) {
        String file = context.environment().getOrDefault("MAPPING_LOG", DEFAULT_MAPPING_LOG);
        return file.isBlank() || file.equalsIgnoreCase("off")
                ? MappingListener.NONE : new JsonlMappingLog(context.mapper(), Path.of(file));
    }

    /** Reads the first line, plus any lines already available when the customer pastes several lines or pipes data in. */
    private static String readQuery(BufferedReader reader) throws IOException {
        String first = reader.readLine();
        if (first == null) {
            return null;
        }
        var query = new StringBuilder(first);
        while (reader.ready()) {
            String line = reader.readLine();
            if (line == null) {
                break;
            }
            query.append('\n').append(line);
        }
        return query.toString();
    }

    private static String demoResponse() throws IOException {
        return Resources.text("/demo/draft-result.json");
    }
}
