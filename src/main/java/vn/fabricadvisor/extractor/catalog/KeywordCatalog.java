package vn.fabricadvisor.extractor.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class KeywordCatalog {
    private static final Set<String> GROUPS =
            Set.of("fabric_types", "characteristics", "garment_types", "occasions", "seasons");
    private static final Pattern CANONICAL_ID = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern TOKEN_SEPARATOR = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");

    private final Map<String, Map<String, List<String>>> entries;

    public KeywordCatalog(ObjectMapper mapper, InputStream input) throws IOException {
        entries = mapper.readValue(input, new TypeReference<>() {});
        if (entries == null || !entries.keySet().equals(GROUPS)) {
            throw new IOException("File từ khóa phải có đủ năm nhóm quy định.");
        }

        for (var group : entries.entrySet()) {
            if (group.getValue() == null || group.getValue().isEmpty()) {
                throw new IOException("Nhóm từ khóa rỗng: " + group.getKey());
            }
            var owners = new HashMap<String, String>();
            var unaccentedOwners = new HashMap<String, String>();
            for (var entry : group.getValue().entrySet()) {
                List<String> aliases = entry.getValue();
                if (!CANONICAL_ID.matcher(entry.getKey()).matches()
                        || aliases == null
                        || aliases.isEmpty()
                        || aliases.stream().anyMatch(alias -> alias == null || normalize(alias).isEmpty())) {
                    throw new IOException("Mã hoặc cụm từ khóa không hợp lệ: " + entry.getKey());
                }
                rejectDuplicateAliases(group.getKey(), entry.getKey(), aliases, owners, unaccentedOwners);
            }
        }
    }

    /**
     * A phrase belongs to only one code within the same group. Phrases that differ only by diacritics ("lanh" and "lạnh")
     * also must not belong to two different codes, because they cannot be told apart when the customer types without diacritics.
     * Manual entry errors are caught at startup, rather than waiting until a lookup returns a wrong result.
     */
    private static void rejectDuplicateAliases(
            String group, String id, List<String> aliases,
            Map<String, String> owners, Map<String, String> unaccentedOwners) throws IOException {
        for (String alias : aliases) {
            String key = normalize(alias);
            String owner = owners.putIfAbsent(key, id);
            if (owner != null) {
                throw new IOException("Cụm từ khóa \"" + alias + "\" bị trùng trong nhóm " + group
                        + " (" + owner + (owner.equals(id) ? ", lặp lại trong cùng mã" : " và " + id) + ").");
            }
            String plain = normalize(stripMarks(alias));
            String plainOwner = unaccentedOwners.putIfAbsent(plain, id);
            if (plainOwner != null && !plainOwner.equals(id)) {
                throw new IOException("Cụm từ khóa \"" + alias + "\" chỉ khác dấu với cụm của mã " + plainOwner
                        + " trong nhóm " + group + ".");
            }
        }
    }

    public Map<String, Map<String, List<String>>> retrieve(String query) {
        String tokenizedQuery = " " + normalize(query) + " ";
        var result = new LinkedHashMap<String, Map<String, List<String>>>();

        entries.forEach((group, values) -> {
            var matches = "garment_types".equals(group)
                    ? retrieveGarments(tokenizedQuery, values)
                    : retrieveAliases(tokenizedQuery, values);
            if (!matches.isEmpty()) {
                result.put(group, matches);
            }
        });
        return result;
    }

    private static Map<String, List<String>> retrieveAliases(String query, Map<String, List<String>> values) {
        var result = new LinkedHashMap<String, List<String>>();
        values.forEach((id, aliases) -> {
            // Match whole words and keep Vietnamese diacritics to distinguish “lạnh” from “lanh”.
            var matches = aliases.stream().filter(alias -> query.contains(wholeAlias(alias))).toList();
            if (!matches.isEmpty()) {
                result.put(id, matches);
            }
        });
        return result;
    }

    private static Map<String, List<String>> retrieveGarments(String query, Map<String, List<String>> values) {
        var occurrences = new ArrayList<AliasMatch>();
        values.forEach((id, aliases) -> {
            for (String alias : aliases) {
                String phrase = wholeAlias(alias);
                for (int start = query.indexOf(phrase); start >= 0; start = query.indexOf(phrase, start + 1)) {
                    occurrences.add(new AliasMatch(id, alias, start, start + phrase.length()));
                }
            }
        });
        occurrences.sort(Comparator.comparingInt(AliasMatch::start)
                .thenComparing(Comparator.comparingInt(AliasMatch::end).reversed()));

        var result = new LinkedHashMap<String, List<String>>();
        AliasMatch covering = null;
        for (AliasMatch occurrence : occurrences) {
            // Drop “áo” inside “áo khoác”, but keep standalone occurrences of “áo”.
            if (covering != null && occurrence.end() <= covering.end()
                    && (occurrence.start() != covering.start() || occurrence.end() != covering.end())) {
                continue;
            }
            covering = occurrence;
            var aliases = result.computeIfAbsent(occurrence.id(), ignored -> new ArrayList<>());
            if (!aliases.contains(occurrence.alias())) {
                aliases.add(occurrence.alias());
            }
        }
        return result;
    }

    private static String wholeAlias(String alias) {
        return " " + normalize(alias) + " ";
    }

    public Optional<String> findStandaloneFabric(String query) {
        String normalizedQuery = normalize(query);
        // "vải cotton" and "cotton" are both the name of one fabric type.
        var names = normalizedQuery.startsWith("vải ")
                ? List.of(normalizedQuery, normalizedQuery.substring(4)) : List.of(normalizedQuery);

        // Applies only when the whole sentence matches the name of exactly one fabric type.
        var matchingIds = entries.get("fabric_types").entrySet().stream()
                .filter(entry -> entry.getValue().stream()
                        .anyMatch(alias -> names.contains(normalize(alias))))
                .map(Map.Entry::getKey)
                .limit(2)
                .toList();

        return matchingIds.size() == 1 ? Optional.of(matchingIds.getFirst()) : Optional.empty();
    }

    // There is no "cần": "không cần cotton" (no need for cotton) means cotton is not required, not that cotton is excluded.
    private static final String NEGATION = "(?:(?:không|ko|chẳng)\\s+(?:(?:lấy|dùng|muốn|chọn|thích|có|phải)\\s+)?"
            + "|tránh\\s+|đừng\\s+(?:lấy\\s+|dùng\\s+)?|trừ\\s+|ngoại trừ\\s+|loại bỏ\\s+|loại trừ\\s+|bỏ\\s+)(?:vải\\s+)?";

    /** Material code appearing right after a negation word such as "không lấy" (do not take), "tránh" (avoid), "trừ" (except). */
    public Set<String> negatedFabricIds(String query) {
        String tokenized = " " + normalize(query) + " ";
        var negated = new LinkedHashSet<String>();
        entries.get("fabric_types").forEach((id, aliases) -> {
            for (String alias : aliases) {
                var pattern = Pattern.compile("(?U)(?<![\\p{L}\\p{M}\\p{N}])" + NEGATION
                        + Pattern.quote(normalize(alias)) + "(?![\\p{L}\\p{M}\\p{N}])");
                if (pattern.matcher(tokenized).find()) {
                    negated.add(id);
                }
            }
        });
        return negated;
    }

    /**
     * The sentence is written without diacritics but contains catalog phrases that need them ("vai lanh", "ao khoac"). Diacritic-stripped matching is error-prone
     * ("lên" becomes "len"), so the calling layer should ask the customer to retype with diacritics.
     */
    public boolean looksUnaccented(String query) {
        String text = Normalizer.normalize(query.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        if (text.codePoints().anyMatch(cp -> Character.getType(cp) == Character.NON_SPACING_MARK) || text.contains("đ")) {
            return false;
        }
        String tokenized = " " + normalize(stripMarks(query)) + " ";
        for (var group : entries.values()) {
            for (var aliases : group.values()) {
                for (String alias : aliases) {
                    String plain = normalize(stripMarks(alias));
                    if (!plain.equals(normalize(alias)) && tokenized.contains(" " + plain + " ")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static String stripMarks(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replace('đ', 'd');
    }

    /** Names of the keyword groups. */
    public Set<String> groups() {
        return entries.keySet();
    }

    /** The codes of a group, in file order. */
    public Set<String> ids(String group) {
        return entries.getOrDefault(group, Map.of()).keySet();
    }

    /** All phrases of a code. An empty list when the code does not exist. */
    public List<String> aliasesOf(String group, String id) {
        return entries.getOrDefault(group, Map.of()).getOrDefault(id, List.of());
    }

    public static boolean isExactAlias(String term, List<String> aliases) {
        String normalizedTerm = normalize(term);
        return !normalizedTerm.isEmpty()
                && aliases.stream().anyMatch(alias -> normalize(alias).equals(normalizedTerm));
    }

    public static boolean occursInRequest(String query, String term) {
        String phrase = normalizeLiteral(term);
        if (phrase.isEmpty()) {
            return false;
        }

        // Match the whole phrase and keep symbols such as the + sign in UPF 50+.
        String wordCharacter = "[\\p{L}\\p{M}\\p{N}]";
        return Pattern.compile("(?<!" + wordCharacter + ")" + Pattern.quote(phrase)
                        + "(?!" + wordCharacter + ")")
                .matcher(normalizeLiteral(query)).find();
    }

    private static String normalizeLiteral(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFC)
                .replaceAll("(?U)\\s+", " ").strip();
    }

    private static String normalize(String text) {
        String unicodeText = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
        return TOKEN_SEPARATOR.matcher(unicodeText).replaceAll(" ").strip();
    }

    private record AliasMatch(String id, String alias, int start, int end) {
    }
}
