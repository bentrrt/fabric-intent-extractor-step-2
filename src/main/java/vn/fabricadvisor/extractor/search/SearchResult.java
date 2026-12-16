package vn.fabricadvisor.extractor.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * The answer of stage 2. {@code status}: {@code ok}, {@code no_match} (the filters removed every fabric) or
 * {@code unsupported_advice_type} (only find_fabric is ranked so far).
 */
public record SearchResult(String status, List<Match> matches, SearchRequest request, List<String> notes) {
    /** Default input size for Stage 3 analysis. */
    public static final int ANALYSIS_LIMIT = 5;

    /** Returns a copy limited to the top {@code limit} matches, preserving rank order. */
    public SearchResult limitedTo(int limit) {
        if (matches.size() <= limit) {
            return this;
        }
        var trimmedNotes = new ArrayList<>(notes);
        trimmedNotes.add("Showing top " + limit + " of " + matches.size() + " matches.");
        return new SearchResult(status, List.copyOf(matches.subList(0, limit)), request, List.copyOf(trimmedNotes));
    }

    public ObjectNode toJson(ObjectMapper mapper) {
        ObjectNode json = mapper.createObjectNode();
        json.put("status", status);
        var noteList = json.putArray("notes");
        notes.forEach(noteList::add);

        // What the database removed fabrics by. Excluded tags appear here only, never as rows of a fabric.
        var filters = json.putObject("applied_filters");
        var excluded = filters.putArray("excluded");
        if (request != null) {
            request.excluded().stream()
                    .sorted(java.util.Comparator.comparing(Tag::group).thenComparing(Tag::tag))
                    .forEach(tag -> excluded.addObject().put("group", tag.group()).put("tag", tag.tag()));
            putBound(filters, "lower", request.lower());
            putBound(filters, "upper", request.upper());
        }

        var list = json.putArray("matches");
        int rank = 1;
        for (Match match : matches) {
            ObjectNode item = list.addObject();
            item.put("rank", rank++);
            item.put("fabric_id", match.fabricId());
            item.put("name", match.name());
            item.put("price_per_meter", match.pricePerMeter());
            item.put("currency", "VND");
            item.put("total_points", match.total());
            item.put("max_points", match.max());
            var rows = item.putArray("rows");
            for (Match.Row row : match.rows()) {
                ObjectNode r = rows.addObject();
                r.put("kind", row.kind().label());
                r.put("group", row.group());
                r.put("tag", row.tag());
                r.put("matched", row.matched());
                r.put("points", row.points());
                r.put("max_points", row.maxPoints());
                if (row.note() != null) {
                    r.put("note", row.note());
                }
            }
        }
        return json;
    }

    private static void putBound(ObjectNode filters, String name, SearchRequest.Bound bound) {
        if (bound == null) {
            filters.putNull(name);
        } else {
            filters.putObject(name).put("amount", bound.amount()).put("inclusive", bound.inclusive());
        }
    }

    /** Plain-text table for a person reading the console. */
    public String format() {
        var out = new StringBuilder();
        notes.forEach(note -> out.append("Note: ").append(note).append('\n'));
        if (matches.isEmpty()) {
            return out.append("Status: ").append(status).append(" (no fabric to show)\n").toString();
        }
        int rank = 1;
        for (Match match : matches) {
            out.append(String.format("#%d %s (%d VND/m)  total %s / %s%n", rank++, match.name(),
                    match.pricePerMeter(), points(match.total()), points(match.max())));
            for (Match.Row row : match.rows()) {
                out.append(String.format("    %-9s %-16s %-26s %-3s %s / %s%s%n", row.kind().label(), row.group(),
                        row.tag(), row.matched() ? "yes" : "no", points(row.points()), points(row.maxPoints()),
                        row.note() == null ? "" : "  (" + row.note() + ")"));
            }
        }
        return out.toString();
    }

    private static String points(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }
}
