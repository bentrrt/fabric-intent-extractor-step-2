package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Builds a step 1 draft (phrases, groups, roles, price) for tests. */
final class Draft {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ObjectNode root = MAPPER.createObjectNode();

    private Draft(String adviceType) {
        root.putObject("intent").put("advice_type", adviceType);
        root.putArray("mentions");
        root.putObject("preferences").putNull("price_level").putNull("target_price");
        root.putObject("constraints").putNull("budget");
    }

    static Draft of(String adviceType) {
        return new Draft(adviceType);
    }

    Draft mention(String phrase, String group, String role) {
        root.withArray("mentions").addObject().put("phrase", phrase).put("group", group).put("role", role);
        return this;
    }

    Draft upper(long amount, boolean inclusive) {
        budget().putObject("upper").put("amount", amount).put("inclusive", inclusive);
        return this;
    }

    Draft lower(long amount, boolean inclusive) {
        budget().putObject("lower").put("amount", amount).put("inclusive", inclusive);
        return this;
    }

    Draft target(long amount) {
        root.withObject("/preferences").putObject("target_price")
                .put("amount", amount).put("currency", "VND").put("basis", "unspecified");
        return this;
    }

    /** Edits the JSON tree directly for special cases. */
    ObjectNode json() {
        return root;
    }

    private ObjectNode budget() {
        var constraints = root.withObject("/constraints");
        if (constraints.path("budget") instanceof ObjectNode existing) {
            return existing;
        }
        ObjectNode budget = constraints.putObject("budget");
        budget.put("currency", "VND").put("basis", "unspecified").putNull("lower").putNull("upper");
        return budget;
    }

    @Override
    public String toString() {
        return root.toString();
    }
}
