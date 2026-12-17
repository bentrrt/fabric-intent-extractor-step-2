package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import vn.fabricadvisor.extractor.Resources;
import vn.fabricadvisor.extractor.ai.LanguageModel;
import vn.fabricadvisor.extractor.search.Match;
import vn.fabricadvisor.extractor.search.SearchResult;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Stage 3: turns the top 5 ranked fabrics from Stage 2 into a short Vietnamese analysis paragraph.
 * The model receives a compact, deterministic fact sheet (not the raw score table), must not invent facts,
 * and its answer is checked against the allowed prices before it is accepted; otherwise a Java summary is used.
 */
public final class RankingAnalyzer {
    public static final String NO_MATCH_MESSAGE =
            "Không tìm thấy loại vải nào phù hợp với các điều kiện đã lọc.";
    public static final String UNSUPPORTED_MESSAGE =
            "Hiện tại chỉ hỗ trợ tìm và xếp hạng vải cho nhu cầu tìm vải.";
    private static final String EMPTY_MESSAGE = "Chưa có phân tích cho kết quả này.";
    private static final Pattern TRIM_NOTE = Pattern.compile("Showing top \\d+ of (\\d+) matches\\.");
    private static final Pattern MONEY = Pattern.compile(
            "(\\d[\\d.,]*)\\s*(nghìn|triệu|k|đồng|vnd|vnđ|đ|/m|/meter)(?![\\p{L}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern COUNT_SENTENCE = Pattern.compile(
            "(\\d+)\\s+trong\\s+(?:tổng\\s+)?(?:số\\s+)?(\\d+)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final ObjectMapper mapper;
    private final LanguageModel model;
    private final String prompt;
    private final Consumer<String> diagnostics;

    public RankingAnalyzer(ObjectMapper mapper, LanguageModel model) throws IOException {
        this(mapper, model, null);
    }

    /** {@code diagnostics} receives Stage 3 acceptance/fallback reasons; defaults to System.Logger. */
    public RankingAnalyzer(ObjectMapper mapper, LanguageModel model, Consumer<String> diagnostics) throws IOException {
        this.mapper = mapper;
        this.model = model;
        this.prompt = Resources.text("/prompts/analyze-ranking.txt");
        this.diagnostics = diagnostics == null
                ? message -> System.getLogger(RankingAnalyzer.class.getName())
                        .log(System.Logger.Level.INFO, message)
                : diagnostics;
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
        ObjectNode payload = factSheet(top, customerSentence);
        String query = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload);
        String reply = model.complete(prompt, query, null);
        String text = reply == null ? "" : reply.strip();
        String fallbackReason = null;
        if (text.isEmpty()) {
            fallbackReason = "câu trả lời AI rỗng";
        } else {
            String unknownPrice = unknownPrice(text, top);
            if (unknownPrice != null) {
                fallbackReason = "giá không có trong dữ liệu: " + unknownPrice;
            } else {
                fallbackReason = trimmedCountError(text, top);
            }
        }
        if (fallbackReason != null) {
            diagnostics.accept("[Stage 3] dùng bản tóm tắt Java (lý do: " + fallbackReason + ").");
            return fallbackSummary(top);
        }
        diagnostics.accept("[Stage 3] dùng câu trả lời của AI.");
        return text;
    }

    /** Compact input: top-5 names, prices, scores, missing tags and precomputed ties/cheaper alternatives. */
    private ObjectNode factSheet(SearchResult top, String customerSentence) {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("customer_sentence", customerSentence == null ? "" : customerSentence);
        ObjectNode facts = payload.putObject("facts");
        int shown = top.matches().size();
        int total = totalMatches(top, shown);
        facts.put("shown_matches", shown);
        facts.put("total_matches", total);
        facts.put("trimmed", total > shown);

        ArrayNode notes = facts.putArray("notes");
        top.notes().forEach(notes::add);
        facts.set("applied_filters", top.toJson(mapper).path("applied_filters"));

        ArrayNode matches = facts.putArray("matches");
        int rank = 1;
        for (Match match : top.matches()) {
            ObjectNode item = matches.addObject();
            item.put("rank", rank++);
            item.put("name", match.name());
            item.put("price_per_meter", match.pricePerMeter());
            item.put("total_points", match.total());
            item.put("max_points", match.max());
            ArrayNode missing = item.putArray("missing");
            for (Match.Row row : match.rows()) {
                if (!row.matched() && row.kind() != Match.Kind.PRICE) {
                    missing.add(tagLabel(row));
                }
            }
        }
        facts.set("top", matches.get(0).deepCopy());

        ArrayNode ties = facts.putArray("score_ties");
        Map<Double, List<Match>> byTotal = new LinkedHashMap<>();
        for (Match match : top.matches()) {
            byTotal.computeIfAbsent(match.total(), key -> new ArrayList<>()).add(match);
        }
        for (var entry : byTotal.entrySet()) {
            if (entry.getValue().size() < 2) {
                continue;
            }
            ObjectNode tie = ties.addObject();
            tie.put("total_points", entry.getKey());
            tie.put("max_points", entry.getValue().get(0).max());
            ArrayNode ranks = tie.putArray("ranks");
            ArrayNode names = tie.putArray("names");
            Match cheapest = null;
            for (Match match : entry.getValue()) {
                int currentRank = top.matches().indexOf(match) + 1;
                ranks.add(currentRank);
                names.add(match.name());
                if (cheapest == null || match.pricePerMeter() < cheapest.pricePerMeter()
                        || match.pricePerMeter() == cheapest.pricePerMeter()
                        && match.name().compareTo(cheapest.name()) < 0) {
                    cheapest = match;
                }
            }
            tie.put("cheapest", cheapest == null ? "" : cheapest.name());
            tie.put("cheapest_price_per_meter", cheapest == null ? 0 : cheapest.pricePerMeter());
        }

        ArrayNode cheaper = facts.putArray("cheaper_alternatives");
        Match first = top.matches().get(0);
        for (int i = 1; i < top.matches().size(); i++) {
            Match match = top.matches().get(i);
            if (match.pricePerMeter() < first.pricePerMeter()) {
                ObjectNode item = cheaper.addObject();
                item.put("rank", i + 1);
                item.put("name", match.name());
                item.put("price_per_meter", match.pricePerMeter());
                item.set("missing", matches.get(i).path("missing").deepCopy());
            }
        }
        return payload;
    }

    private static int totalMatches(SearchResult top, int shown) {
        int total = shown;
        for (String note : top.notes()) {
            Matcher matcher = TRIM_NOTE.matcher(note);
            if (matcher.find()) {
                total = Integer.parseInt(matcher.group(1));
            }
        }
        return total;
    }

    /** When the list was trimmed, the answer must state the exact shown/total counts from the result. */
    private static String trimmedCountError(String text, SearchResult top) {
        int shown = top.matches().size();
        int total = totalMatches(top, shown);
        if (total <= shown) {
            return null;
        }
        Matcher matcher = COUNT_SENTENCE.matcher(text);
        Integer seenShown = null;
        Integer seenTotal = null;
        while (matcher.find()) {
            int foundShown = Integer.parseInt(matcher.group(1));
            int foundTotal = Integer.parseInt(matcher.group(2));
            if (foundShown == shown && foundTotal == total) {
                return null;
            }
            if (seenShown == null) {
                seenShown = foundShown;
                seenTotal = foundTotal;
            }
        }
        if (seenShown == null) {
            return "thiếu số kết quả hiển thị (mong đợi " + shown + " trong tổng số " + total + ")";
        }
        return "số kết quả hiển thị sai: thấy " + seenShown + " trong tổng số " + seenTotal
                + ", mong đợi " + shown + " trong tổng số " + total;
    }

    /** Returns the first mentioned price not present in the top 5 or the applied price filters, or null. */
    private static String unknownPrice(String text, SearchResult top) {
        Set<BigDecimal> allowed = new HashSet<>();
        for (Match match : top.matches()) {
            allowed.add(BigDecimal.valueOf(match.pricePerMeter()));
        }
        if (top.request() != null) {
            if (top.request().lower() != null) {
                allowed.add(top.request().lower().amount());
            }
            if (top.request().upper() != null) {
                allowed.add(top.request().upper().amount());
            }
            if (top.request().targetPrice() != null) {
                allowed.add(top.request().targetPrice());
            }
        }
        Matcher matcher = MONEY.matcher(text);
        while (matcher.find()) {
            BigDecimal value = parseMoney(matcher.group(1), matcher.group(2));
            if (value == null) {
                return matcher.group(0).strip();
            }
            boolean known = allowed.stream().anyMatch(price -> price.compareTo(value) == 0);
            if (!known) {
                return matcher.group(0).strip();
            }
        }
        return null;
    }

    private static BigDecimal parseMoney(String rawNumber, String rawUnit) {
        String unit = rawUnit.toLowerCase(Locale.ROOT);
        String number = rawNumber;
        try {
            BigDecimal value;
            if (number.matches("\\d{1,3}([.,]\\d{3})+")) {
                value = new BigDecimal(number.replace(".", "").replace(",", ""));
            } else {
                value = new BigDecimal(number.replace(",", "."));
            }
            return switch (unit) {
                case "nghìn", "k" -> value.multiply(BigDecimal.valueOf(1_000));
                case "triệu" -> value.multiply(BigDecimal.valueOf(1_000_000));
                default -> value;
            };
        } catch (NumberFormatException error) {
            return null;
        }
    }

    /** Deterministic Vietnamese summary used when the model reply is empty or mentions an unknown price. */
    private static String fallbackSummary(SearchResult top) {
        List<Match> matches = top.matches();
        Match first = matches.get(0);
        var text = new StringBuilder();
        text.append(first.name()).append(" là lựa chọn tốt nhất với ")
                .append(points(first.total())).append('/').append(points(first.max())).append(" điểm");
        List<String> firstMissing = missing(first);
        if (firstMissing.isEmpty()) {
            text.append(", đạt đủ các tiêu chí");
        } else {
            text.append(", còn thiếu ").append(String.join(", ", firstMissing));
        }
        text.append(", giá ").append(price(first.pricePerMeter())).append(" đồng/m.");

        List<Match> tied = matches.stream()
                .skip(1)
                .filter(match -> Double.compare(match.total(), first.total()) == 0
                        && Double.compare(match.max(), first.max()) == 0)
                .toList();
        if (!tied.isEmpty()) {
            text.append(" Cùng ").append(points(first.total())).append('/').append(points(first.max()))
                    .append(" điểm với ")
                    .append(tied.stream().map(Match::name).collect(Collectors.joining(", ")));
            boolean strictlyCheaper = tied.stream()
                    .allMatch(match -> match.pricePerMeter() > first.pricePerMeter());
            if (strictlyCheaper) {
                text.append("; ").append(first.name()).append(" rẻ hơn (")
                        .append(price(first.pricePerMeter())).append(" so với ")
                        .append(tied.stream().map(match -> price(match.pricePerMeter()))
                                .collect(Collectors.joining(", ")))
                        .append(" đồng/m).");
            } else {
                text.append(" và có cùng giá hoặc thấp hơn, nên xếp trước theo giá rồi theo tên.");
            }
        }

        List<Match> cheaper = matches.stream().skip(1)
                .filter(match -> match.pricePerMeter() < first.pricePerMeter()).toList();
        for (Match match : cheaper) {
            List<String> missing = missing(match);
            text.append(' ').append(match.name()).append(" rẻ hơn (")
                    .append(price(match.pricePerMeter())).append(" đồng/m) nhưng ")
                    .append(missing.isEmpty() ? "không đạt một số tiêu chí"
                            : "không đạt " + String.join(", ", missing))
                    .append('.');
        }

        int shown = matches.size();
        int total = totalMatches(top, shown);
        if (total > shown) {
            text.append(" Đây là top ").append(shown).append(" trong tổng số ").append(total)
                    .append(" kết quả phù hợp.");
        }
        return text.toString();
    }

    private static final Map<String, String> TAG_LABELS = Map.ofEntries(
            Map.entry("characteristics/breathable", "thoáng mát"),
            Map.entry("characteristics/absorbent", "thấm hút mồ hôi"),
            Map.entry("characteristics/soft", "mềm mại"),
            Map.entry("characteristics/lightweight", "nhẹ"),
            Map.entry("characteristics/warm", "giữ ấm"),
            Map.entry("characteristics/thick", "dày dặn"),
            Map.entry("characteristics/stretchy", "co giãn"),
            Map.entry("characteristics/quick_drying", "nhanh khô"),
            Map.entry("characteristics/wrinkle_resistant", "ít nhăn"),
            Map.entry("characteristics/durable", "bền"),
            Map.entry("characteristics/water_resistant", "chống nước"),
            Map.entry("characteristics/itchy", "không gây ngứa"),
            Map.entry("characteristics/transparent", "không xuyên thấu"),
            Map.entry("seasons/summer", "mùa hè"),
            Map.entry("seasons/winter", "mùa đông"),
            Map.entry("seasons/rainy_season", "mùa mưa"),
            Map.entry("occasions/office", "đi làm"),
            Map.entry("occasions/casual", "đi chơi hằng ngày"),
            Map.entry("occasions/formal", "trang trọng"),
            Map.entry("occasions/sport", "tập luyện"),
            Map.entry("occasions/outdoor", "ngoài trời"),
            Map.entry("garment_types/top", "may áo"),
            Map.entry("garment_types/shirt", "áo sơ mi"),
            Map.entry("garment_types/t_shirt", "áo thun"),
            Map.entry("garment_types/jacket", "áo khoác"),
            Map.entry("garment_types/pants", "quần"),
            Map.entry("garment_types/trousers", "quần tây"),
            Map.entry("garment_types/dress", "đầm"),
            Map.entry("garment_types/ao_dai", "áo dài"),
            Map.entry("garment_types/sportswear", "đồ tập"),
            Map.entry("garment_types/uniform", "đồng phục"),
            Map.entry("garment_types/blazer", "áo vest"),
            Map.entry("garment_types/shorts", "quần short"),
            Map.entry("fabric_types/cotton", "cotton"),
            Map.entry("fabric_types/linen", "linen"),
            Map.entry("fabric_types/silk", "lụa"),
            Map.entry("fabric_types/wool", "len"),
            Map.entry("fabric_types/denim", "denim"),
            Map.entry("fabric_types/polyester", "polyester"),
            Map.entry("fabric_types/viscose", "viscose"),
            Map.entry("fabric_types/nylon", "nylon"),
            Map.entry("fabric_types/spandex", "spandex"),
            Map.entry("fabric_types/chiffon", "voan"),
            Map.entry("fabric_types/satin", "satin"),
            Map.entry("fabric_types/velvet", "nhung"));

    private static List<String> missing(Match match) {
        return match.rows().stream()
                .filter(row -> !row.matched() && row.kind() != Match.Kind.PRICE)
                .map(RankingAnalyzer::tagLabel)
                .toList();
    }

    private static String tagLabel(Match.Row row) {
        return TAG_LABELS.getOrDefault(row.group() + "/" + row.tag(), row.tag().replace('_', ' '));
    }

    private static String points(double value) {
        BigDecimal rounded = BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros();
        return rounded.toPlainString();
    }

    private static String price(long value) {
        return String.format(Locale.ROOT, "%,d", value).replace(',', '.');
    }
}
