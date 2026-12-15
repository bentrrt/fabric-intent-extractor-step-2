package vn.fabricadvisor.extractor.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
  * Converts amounts written in words ("hai trăm nghìn" = two hundred thousand, "một triệu rưỡi" = one and a half million) to digits.
  * Only converts phrases with the unit nghìn, ngàn, triệu or tỷ, to avoid confusion with ordinary words such as "năm" (five/year).
 */
final class VietnameseNumberWords {
    private static final Map<String, Integer> DIGITS = Map.ofEntries(
            Map.entry("một", 1), Map.entry("mốt", 1), Map.entry("hai", 2), Map.entry("ba", 3),
            Map.entry("bốn", 4), Map.entry("tư", 4), Map.entry("năm", 5), Map.entry("lăm", 5),
            Map.entry("sáu", 6), Map.entry("bảy", 7), Map.entry("bẩy", 7), Map.entry("tám", 8),
            Map.entry("chín", 9));
    private static final Map<String, Long> SCALES = Map.of(
            "nghìn", 1_000L, "ngàn", 1_000L, "triệu", 1_000_000L, "tỷ", 1_000_000_000L,
            "tỉ", 1_000_000_000L);
    private static final String WORD = "(?:không|một|mốt|hai|ba|bốn|tư|năm|lăm|sáu|bảy|bẩy|tám|chín"
            + "|mười|mươi|linh|lẻ|trăm|chục|nghìn|ngàn|triệu|tỷ|tỉ|rưỡi)";
    private static final Pattern RUN = Pattern.compile(
            "(?iU)(?<![\\p{L}\\p{N}])" + WORD + "(?:\\s+" + WORD + ")*(?![\\p{L}\\p{N}])");
    private static final Pattern CURRENCY_AFTER = Pattern.compile(
            "(?iU)^\\s*(?:đồng|vnd|usd|eur|đô|đ|₫)(?![\\p{L}\\p{N}])");

    private VietnameseNumberWords() {
    }

    /** Replaces each number-in-words phrase that has a currency unit with the digit form. The text is already lowercase. */
    static String digitize(String text) {
        Matcher matcher = RUN.matcher(text);
        var result = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            Long value = parse(List.of(matcher.group().split("\\s+")));
            if (value == null) {
                continue;
            }
            result.append(text, last, matcher.start()).append(value);
            if (!CURRENCY_AFTER.matcher(text.substring(matcher.end())).find()) {
                result.append(" đồng");
            }
            last = matcher.end();
        }
        return last == 0 ? text : result.append(text, last, text.length()).toString();
    }

    /** Returns null when the phrase has no thousand/million/billion unit or cannot be parsed. */
    static Long parse(List<String> words) {
        long total = 0;
        long chunk = 0;
        long lastScale = 0;
        boolean previousBare = false;
        var tokens = new ArrayList<>(words);

        for (int index = 0; index < tokens.size(); index++) {
            String word = tokens.get(index);
            String next = index + 1 < tokens.size() ? tokens.get(index + 1) : "";
            Integer digit = DIGITS.get(word);
            Long scale = SCALES.get(word);
            boolean bare = false;

            if (digit != null) {
                if (next.equals("trăm")) {
                    chunk += digit * 100L;
                    index++;
                } else if (next.equals("mươi") || next.equals("chục")) {
                    chunk += digit * 10L;
                    index++;
                } else {
                    if (previousBare) {
                        return null;
                    }
                    chunk += digit;
                    bare = true;
                }
            } else if (word.equals("mười") || word.equals("chục")) {
                chunk += 10;
            } else if (word.equals("trăm")) {
                chunk += 100;
            } else if (word.equals("linh") || word.equals("lẻ") || word.equals("không")) {
                // Only marks an empty tens place, does not change the value.
            } else if (word.equals("rưỡi")) {
                if (lastScale == 0 || chunk != 0) {
                    return null;
                }
                total += lastScale / 2;
                lastScale = 0;
            } else if (scale != null) {
                if (chunk == 0) {
                    return null;
                }
                total += chunk * scale;
                lastScale = scale;
                chunk = 0;
            } else {
                return null;
            }
            previousBare = bare;
        }

        if (lastScale == 0 && total == 0) {
            return null;
        }
        if (chunk > 0) {
            if (lastScale == 0) {
                return null;
            }
            // "ba triệu hai" is 3.2 million. "hai triệu năm trăm" is 2.5 million.
            total += chunk < 10 ? chunk * lastScale / 10 : chunk * lastScale / 1_000;
        }
        return total;
    }
}
