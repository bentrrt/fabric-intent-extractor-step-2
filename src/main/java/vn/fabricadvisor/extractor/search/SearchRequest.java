package vn.fabricadvisor.extractor.search;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What the customer asked for, in the form stage 2 needs. Built from the stage 1 result.
 *
 * <ul>
 *   <li>{@code required}: required fabric types and characteristics, plus the seasons. Worth the most points.</li>
 *   <li>{@code preferred}: preferred fabric types and characteristics, plus garments and occasions.</li>
 *   <li>{@code excluded}: a fabric with any of these tags is never returned, and the tag is never shown as a row.</li>
 * </ul>
 */
public record SearchRequest(List<Tag> required, List<Tag> preferred, Set<Tag> excluded,
                            Bound lower, Bound upper, BigDecimal targetPrice, String priceLevel,
                            List<String> notes) {

    /** One end of a price range, in VND per meter. */
    public record Bound(BigDecimal amount, boolean inclusive) {
    }

    private static final String CURRENCY = "VND";

    public static SearchRequest from(JsonNode result) {
        var notes = new ArrayList<String>();
        Set<Tag> excluded = new LinkedHashSet<>();
        addAll(excluded, result, "/constraints/excluded_fabric_types", "fabric_types");
        addAll(excluded, result, "/constraints/excluded_characteristics", "characteristics");

        Set<Tag> required = new LinkedHashSet<>();
        addAll(required, result, "/constraints/required_fabric_types", "fabric_types");
        addAll(required, result, "/constraints/required_characteristics", "characteristics");
        addAll(required, result, "/constraints/seasons", "seasons");

        Set<Tag> preferred = new LinkedHashSet<>();
        addAll(preferred, result, "/preferences/fabric_types", "fabric_types");
        addAll(preferred, result, "/preferences/characteristics", "characteristics");
        addAll(preferred, result, "/intent/garment_types", "garment_types");
        addAll(preferred, result, "/intent/occasions", "occasions");

        // Excluded always wins. A tag asked for twice counts once, at the higher weight.
        required.removeAll(excluded);
        preferred.removeAll(excluded);
        preferred.removeAll(required);

        Bound lower = null;
        Bound upper = null;
        JsonNode budget = result.path("constraints").path("budget");
        if (budget.isObject()) {
            if (pricePerMeter(budget.path("currency"), budget.path("basis"), "budget", notes)) {
                lower = bound(budget.path("lower"));
                upper = bound(budget.path("upper"));
            }
        }

        BigDecimal target = null;
        JsonNode targetNode = result.path("preferences").path("target_price");
        if (targetNode.isObject()
                && pricePerMeter(targetNode.path("currency"), targetNode.path("basis"), "target price", notes)) {
            target = targetNode.path("amount").decimalValue();
        }
        String level = result.path("preferences").path("price_level").asText(null);

        return new SearchRequest(List.copyOf(required), List.copyOf(preferred), Set.copyOf(excluded),
                lower, upper, target, level, List.copyOf(notes));
    }

    private static void addAll(Set<Tag> into, JsonNode result, String path, String group) {
        for (JsonNode id : result.at(path)) {
            into.add(new Tag(group, id.asText()));
        }
    }

    private static Bound bound(JsonNode node) {
        return node.isObject() ? new Bound(node.path("amount").decimalValue(), node.path("inclusive").asBoolean()) : null;
    }

    /** The database prices are VND per meter. A price in another currency or unit cannot be compared, so it is skipped with a note. */
    private static boolean pricePerMeter(JsonNode currency, JsonNode basis, String what, List<String> notes) {
        String basisText = basis.asText();
        boolean comparable = CURRENCY.equals(currency.asText())
                && ("per_meter".equals(basisText) || "unspecified".equals(basisText));
        if (!comparable) {
            notes.add("The " + what + " is not in VND per meter (" + currency.asText() + ", " + basisText
                    + "), so it was not applied.");
        }
        return comparable;
    }
}
