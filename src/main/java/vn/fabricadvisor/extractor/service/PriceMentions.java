package vn.fabricadvisor.extractor.service;

import vn.fabricadvisor.extractor.Resources;

import java.io.IOException;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds price amounts in the customer sentence. This class has no JSON dependency, so it can be tested on its own. */
final class PriceMentions {
    private static final Pattern NUMBER = Pattern.compile("(?iU)(?<![\\p{L}\\p{N}])(?:(?<symbol>[$€])\\s*)?"
            + "(?<amount>[0-9]+(?:[.,][0-9]+)*)"
            + "(?:\\s*(?<scale>nghìn|ngàn|triệu|tr|tỷ|tỉ|k)"
            + "(?:(?<frac>[0-9]+)|\\s+(?<half>rưỡi))?(?![\\p{L}\\p{N}]))?"
            + "(?:\\s*(?<currency>vnd|usd|eur|đồng|đô la|đô|đ|₫)(?![\\p{L}\\p{N}]))?"
            + "(?:\\s*(?:/|(?:mỗi|một|cho mỗi)\\s+)(?<basis>mét|m|cái|chiếc|sản phẩm)(?![\\p{L}\\p{N}]))?");
    private static final Pattern CUE = Pattern.compile("(?iU)(?:\\b(?:"
            + "(?<lowerOpen>trên|cao hơn|lớn hơn|nhiều hơn|over|above|more than)"
            + "|(?<lowerClosed>ít nhất|tối thiểu|không dưới|không ít hơn|không thấp hơn|từ|at least|from)"
            + "|(?<upperOpen>dưới|ít hơn|thấp hơn|nhỏ hơn|rẻ hơn|under|below|less than)"
            + "|(?<upperClosed>tối đa|không quá|không trên|không cao hơn|không lớn hơn|không vượt quá"
            + "|không hơn|up to|at most|max)"
            + "|(?<target>tầm|khoảng|cỡ|xấp xỉ|ước chừng|quanh|nhắm tới|about|around)"
            + "|(?<rangeEnd>đến|tới))|(?<dash>[-–~]))\\s*$");
    private static final Pattern POSTFIX_LOWER = Pattern.compile("(?iU)^\\s*(?:trở lên|đổ lên|trở đi)\\b");
    private static final Pattern POSTFIX_UPPER = Pattern.compile("(?iU)^\\s*(?:trở xuống|đổ xuống)\\b");
    private static final Pattern PRICE_PREFIX = Pattern.compile(
            "(?iU)\\b(?:giá|mức giá|ngân sách|chi phí)(?:\\s+là)?\\s*$");
    private static final Pattern PRICE_LEVEL = priceLevelPattern();
    /** An amount larger than this (in the currency base unit) is treated as a typo. */
    static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000000000");
    private static final Pattern TOTAL_PREFIX = Pattern.compile(
            "(?iU)\\b(?:tổng\\s+(?:giá|ngân sách|chi phí)|tổng cộng)\\b");
    private static final Pattern GROUPED_NUMBER = Pattern.compile("[0-9]{1,3}(?:[.,][0-9]{3})+");
    private static final Pattern AMOUNT_CLUE = Pattern.compile(
            "(?iU)[\\p{Nd}$€₫£¥]|\\b(?:giá|ngân sách|chi phí|tiền|đồng|vnd|usd|eur"
                    + "|chục|trăm|nghìn|ngàn|triệu|tỷ|tỉ)\\b");

    private PriceMentions() {
    }

    private static Pattern priceLevelPattern() {
        try {
            var words = Resources.text("/catalog/price-level-words.txt").lines()
                    .map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .map(line -> Pattern.quote(Normalizer.normalize(line, Normalizer.Form.NFC))
                            .replace(" ", "\\E\\s+\\Q"))
                    .toList();
            if (words.isEmpty()) {
                throw new IllegalStateException("price-level-words.txt không có cụm nào.");
            }
            return Pattern.compile("(?iU)(?<![\\p{L}\\p{N}])(?:" + String.join("|", words)
                    + ")(?![\\p{L}\\p{N}])");
        } catch (IOException error) {
            throw new IllegalStateException("Không đọc được price-level-words.txt", error);
        }
    }

    /** Has an amount exceeding MAX_AMOUNT. Later layers should not receive such an absurd price. */
    static boolean hasOversizedAmount(String query) {
        return find(query).stream().anyMatch(price -> price.amount().compareTo(MAX_AMOUNT) > 0);
    }

    enum Side {
        LOWER, UPPER, TARGET
    }

    record Money(BigDecimal amount, String currency, String basis, Side side, boolean inclusive) {
        boolean isBound() {
            return side == Side.LOWER || side == Side.UPPER;
        }

        String basisOrDefault() {
            return basis == null ? "unspecified" : basis;
        }
    }

    static boolean hasPriceLevel(String query) {
        return PRICE_LEVEL.matcher(query).find();
    }

    static boolean hasAmountClue(String query) {
        return AMOUNT_CLUE.matcher(Normalizer.normalize(query, Normalizer.Form.NFC)).find();
    }

    static List<Money> forSide(List<Money> prices, Side side) {
        return prices.stream().filter(price -> price.side() == side).distinct().toList();
    }

    static boolean incompatibleRange(List<Money> prices) {
        var lowers = prices.stream().filter(price -> price.side() == Side.LOWER).toList();
        var uppers = prices.stream().filter(price -> price.side() == Side.UPPER).toList();
        return lowers.size() == 1 && uppers.size() == 1
                && (!lowers.getFirst().currency().equals(uppers.getFirst().currency())
                || (lowers.getFirst().basis() != null && uppers.getFirst().basis() != null
                && !lowers.getFirst().basis().equals(uppers.getFirst().basis())));
    }

    static List<Money> find(String query) {
        String source = VietnameseNumberWords.digitize(
                Normalizer.normalize(query, Normalizer.Form.NFC).toLowerCase(Locale.ROOT));
        var found = new ArrayList<Money>();
        var matcher = NUMBER.matcher(source);
        Candidate rangeStart = null;
        int previousEnd = 0;
        while (matcher.find()) {
            String before = source.substring(previousEnd, matcher.start());
            previousEnd = matcher.end();
            var cue = CUE.matcher(before);
            boolean hasCue = cue.find();
            String operator = hasCue ? cue.group().strip() : "";
            if (isDash(operator) && rangeStart == null) {
                // A dash only joins two numbers when a number precedes it. Other cases are ignored.
                hasCue = false;
                operator = "";
            }
            boolean atPrice = PRICE_PREFIX.matcher(hasCue ? before.substring(0, cue.start()) : before).find();
            BigDecimal digits = parseNumber(matcher.group("amount"));
            if (digits == null) {
                if (rangeStart != null && rangeStart.isMoney()) {
                    found.add(rangeStart.money());
                }
                rangeStart = null;
                continue;
            }
            if (matcher.group("frac") != null) {
                digits = digits.add(new BigDecimal("0." + matcher.group("frac")));
            }
            if (matcher.group("half") != null) {
                digits = digits.add(new BigDecimal("0.5"));
            }
            String statedBasis = basis(matcher.group("basis"));
            if (statedBasis == null && TOTAL_PREFIX.matcher(before).find()) {
                statedBasis = "total";
            }
            Side side = hasCue ? side(cue) : null;
            if (side == null) {
                String after = source.substring(matcher.end());
                if (POSTFIX_LOWER.matcher(after).find()) {
                    side = Side.LOWER;
                } else if (POSTFIX_UPPER.matcher(after).find()) {
                    side = Side.UPPER;
                }
            }
            boolean exclusive = hasCue && (cue.group("lowerOpen") != null || cue.group("upperOpen") != null);
            var candidate = new Candidate(digits, scale(matcher.group("scale")),
                    currency(matcher.group("symbol"), matcher.group("currency")), statedBasis,
                    atPrice, side, exclusive);

            if (rangeStart != null) {
                if (isRangeJoin(operator) && before.strip().equals(operator)
                        && (rangeStart.isMoney() || candidate.isMoney())) {
                    found.add(rangeStart.sharedWith(candidate, Side.LOWER).money());
                    found.add(candidate.sharedWith(rangeStart, Side.UPPER).money());
                    rangeStart = null;
                    continue;
                }
                if (rangeStart.isMoney()) {
                    found.add(rangeStart.money());
                }
                rangeStart = null;
            }
            if (operator.equals("từ") || !hasCue) {
                rangeStart = candidate;
            } else if (candidate.isMoney()) {
                found.add(candidate.money());
            }
        }
        if (rangeStart != null && rangeStart.isMoney()) {
            found.add(rangeStart.money());
        }
        shareBudgetBasis(found);
        return found;
    }

    private static boolean isDash(String operator) {
        return operator.equals("-") || operator.equals("–") || operator.equals("~");
    }

    private static boolean isRangeJoin(String operator) {
        return operator.equals("đến") || operator.equals("tới") || isDash(operator);
    }

    private static void shareBudgetBasis(List<Money> prices) {
        if (forSide(prices, Side.LOWER).isEmpty() || forSide(prices, Side.UPPER).isEmpty()) {
            return;
        }
        var bases = prices.stream().filter(Money::isBound).map(Money::basis)
                .filter(basis -> basis != null).distinct().toList();
        if (bases.size() == 1) {
            prices.replaceAll(price -> price.isBound() && price.basis() == null
                    ? new Money(price.amount(), price.currency(), bases.getFirst(), price.side(), price.inclusive())
                    : price);
        }
    }

    private static Side side(Matcher cue) {
        if (cue.group("lowerOpen") != null || cue.group("lowerClosed") != null) {
            return Side.LOWER;
        }
        if (cue.group("upperOpen") != null || cue.group("upperClosed") != null
                || cue.group("rangeEnd") != null || cue.group("dash") != null) {
            return Side.UPPER;
        }
        return Side.TARGET;
    }

    private static BigDecimal parseNumber(String text) {
        String decimal = GROUPED_NUMBER.matcher(text).matches()
                ? text.replace(".", "").replace(",", "") : text.replace(',', '.');
        try {
            return new BigDecimal(decimal);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static int scale(String value) {
        if (value == null) {
            return 0;
        }
        return switch (value) {
            case "triệu", "tr" -> 6;
            case "tỷ", "tỉ" -> 9;
            default -> 3;
        };
    }

    private static String currency(String symbol, String word) {
        if (symbol != null) {
            return "$".equals(symbol) ? "USD" : "EUR";
        }
        if (word == null) {
            return null;
        }
        return switch (word) {
            case "usd", "đô la", "đô" -> "USD";
            case "eur" -> "EUR";
            default -> "VND";
        };
    }

    private static String basis(String value) {
        if (value == null) {
            return null;
        }
        return List.of("m", "mét").contains(value) ? "per_meter" : "per_item";
    }

    /** An integer that does not use scientific notation such as 2E+5. */
    static BigDecimal plain(BigDecimal value) {
        return value.scale() < 0 ? value.setScale(0) : value;
    }

    private record Candidate(BigDecimal digits, int scale, String currency, String basis, boolean atPrice,
                             Side side, boolean exclusive) {
        boolean isMoney() {
            return atPrice || scale != 0 || currency != null || basis != null;
        }

        Candidate sharedWith(Candidate other, Side newSide) {
            return new Candidate(digits, scale == 0 && currency == null ? other.scale : scale,
                    currency == null ? other.currency : currency, basis == null ? other.basis : basis,
                    true, newSide, false);
        }

        Money money() {
            return new Money(plain(digits.scaleByPowerOfTen(scale)), currency == null ? "VND" : currency,
                    basis, side, !exclusive);
        }
    }
}
