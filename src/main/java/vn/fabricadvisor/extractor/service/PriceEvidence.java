package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;

import vn.fabricadvisor.extractor.service.PriceMentions.Money;
import vn.fabricadvisor.extractor.service.PriceMentions.Side;

/** Matches the amount, unit and operator in the AI result against the customer sentence. */
final class PriceEvidence {
    private PriceEvidence() {
    }

    static void validate(JsonNode result, String query) throws IOException {
        var mentions = PriceMentions.find(query);
        var budget = result.at("/constraints/budget");
        var target = result.at("/preferences/target_price");
        String advice = result.at("/intent/advice_type").asText();
        boolean requireLimits = !List.of("other", "unclear").contains(advice);
        // A budget has a single currency and a single unit for both bounds.
        boolean incompatibleRange = PriceMentions.incompatibleRange(mentions);
        validateSide(mentions, Side.LOWER, budget.path("lower"), budget, requireLimits && !incompatibleRange);
        validateSide(mentions, Side.UPPER, budget.path("upper"), budget, requireLimits && !incompatibleRange);
        validateSide(mentions, Side.TARGET, target, target, requireLimits);
        if (!PriceMentions.hasPriceLevel(query) && !result.at("/preferences/price_level").isNull()) {
            throw new IOException("/preferences/price_level: use null. The request does not state a price tier.");
        }
        validateTargetInsideBudget(budget, target);
    }

    /** A target price outside the budget range is a contradiction that the original sentence rarely intends. */
    private static void validateTargetInsideBudget(JsonNode budget, JsonNode target) throws IOException {
        if (!budget.isObject() || !target.isObject()
                || !budget.path("currency").asText().equals(target.path("currency").asText())) {
            return;
        }
        String budgetBasis = budget.path("basis").asText();
        String targetBasis = target.path("basis").asText();
        if (!budgetBasis.equals("unspecified") && !targetBasis.equals("unspecified")
                && !budgetBasis.equals(targetBasis)) {
            throw new IOException("/preferences/target_price: basis differs from constraints.budget.basis.");
        }
        BigDecimal amount = target.path("amount").decimalValue();
        JsonNode lower = budget.path("lower");
        JsonNode upper = budget.path("upper");
        if ((lower.isObject() && amount.compareTo(lower.path("amount").decimalValue()) < 0)
                || (upper.isObject() && amount.compareTo(upper.path("amount").decimalValue()) > 0)) {
            throw new IOException("/preferences/target_price: the target price lies outside constraints.budget.");
        }
    }

    static void constrainAbsentAmounts(JsonNode schema, String query) {
        // Only lock the money fields when the original sentence has no sign of stating an amount.
        if (PriceMentions.hasAmountClue(query)) {
            return;
        }
        var preferences = (ObjectNode) schema.at("/properties/preferences/properties");
        preferences.putObject("target_price").putNull("const");
        if (!PriceMentions.hasPriceLevel(query)) {
            preferences.putObject("price_level").putNull("const");
        }
        ((ObjectNode) schema.at("/properties/constraints/properties"))
                .putObject("budget").putNull("const");
    }

    /**
     * Narrows the schema using unambiguous price evidence in the original sentence. Java still re-validates the response.
     * Used for both the first call and the fix call so the model does not have to convert 200 nghìn (200 thousand) to 200000 itself.
     */
    static JsonNode constrain(JsonNode schema, String query) {
        JsonNode repaired = schema.deepCopy();
        var preferenceFields = (ObjectNode) repaired.at("/properties/preferences/properties");
        if (!PriceMentions.hasPriceLevel(query)) {
            preferenceFields.putObject("price_level").putNull("const");
        }
        var prices = PriceMentions.find(query);
        if (prices.isEmpty() || prices.stream().anyMatch(price -> price.side() == null)
                || PriceMentions.incompatibleRange(prices)) {
            return repaired;
        }
        var lowers = PriceMentions.forSide(prices, Side.LOWER);
        var uppers = PriceMentions.forSide(prices, Side.UPPER);
        var targets = PriceMentions.forSide(prices, Side.TARGET);
        if (lowers.size() > 1 || uppers.size() > 1 || targets.size() > 1) {
            return repaired;
        }

        var budgetFields = (ObjectNode) repaired.at("/properties/constraints/properties");
        if (lowers.isEmpty() && uppers.isEmpty()) {
            budgetFields.putObject("budget").putNull("const");
        } else {
            var budget = (ObjectNode) budgetFields.at("/budget/anyOf/0").deepCopy();
            var fields = (ObjectNode) budget.path("properties");
            constrainBound(fields, "lower", lowers, repaired.at("/$defs/nullable_bound/anyOf/0"));
            constrainBound(fields, "upper", uppers, repaired.at("/$defs/nullable_bound/anyOf/0"));
            Money unit = lowers.isEmpty() ? uppers.getFirst() : lowers.getFirst();
            fields.putObject("currency").put("const", unit.currency());
            if (unit.basis() == null && !uppers.isEmpty()) {
                unit = uppers.getFirst();
            }
            fields.putObject("basis").put("const", unit.basisOrDefault());
            budgetFields.set("budget", budget);
        }
        if (targets.isEmpty()) {
            preferenceFields.putObject("target_price").putNull("const");
        } else {
            var target = (ObjectNode) preferenceFields.at("/target_price/anyOf/0").deepCopy();
            var fields = (ObjectNode) target.path("properties");
            Money price = targets.getFirst();
            fields.putObject("amount").put("const", PriceMentions.plain(price.amount()));
            fields.putObject("currency").put("const", price.currency());
            fields.putObject("basis").put("const", price.basisOrDefault());
            preferenceFields.set("target_price", target);
        }
        return repaired;
    }

    private static void constrainBound(ObjectNode properties, String field, List<Money> values, JsonNode template) {
        if (values.isEmpty()) {
            properties.putObject(field).putNull("const");
            return;
        }
        Money price = values.getFirst();
        var bound = (ObjectNode) template.deepCopy();
        var fields = (ObjectNode) bound.path("properties");
        fields.putObject("amount").put("const", PriceMentions.plain(price.amount()));
        fields.putObject("inclusive").put("const", price.inclusive());
        properties.set(field, bound);
    }

    private static void validateSide(List<Money> mentions, Side side, JsonNode value, JsonNode terms,
                                     boolean requireExplicit) throws IOException {
        var explicit = PriceMentions.forSide(mentions, side);
        String path = switch (side) {
            case LOWER -> "/constraints/budget/lower";
            case UPPER -> "/constraints/budget/upper";
            case TARGET -> "/preferences/target_price";
        };
        if (!value.isObject()) {
            if (requireExplicit && explicit.size() == 1) {
                throw new IOException(path + ": " + describe(explicit.getFirst()));
            }
            return;
        }
        // A stated price bound must not be reused as the target price when the original sentence has no matching price.
        var allowed = explicit.isEmpty() ? mentions.stream().filter(price -> price.side() == null).toList() : explicit;
        if (allowed.stream().noneMatch(price -> matches(price, value, terms))) {
            String detail = explicit.size() == 1 ? describe(explicit.getFirst())
                    : "Recheck amount, currency, unit and operator against the original request. Use null when absent.";
            throw new IOException(path + ": " + detail);
        }
    }

    private static boolean matches(Money price, JsonNode value, JsonNode terms) {
        return value.isObject() && price.amount().compareTo(value.path("amount").decimalValue()) == 0
                && price.currency().equals(terms.path("currency").asText())
                && price.basisOrDefault().equals(terms.path("basis").asText())
                && (price.side() == null || price.side() == Side.TARGET
                || value.path("inclusive").booleanValue() == price.inclusive());
    }

    private static String describe(Money price) {
        String operator = switch (price.side()) {
            case LOWER -> price.inclusive() ? ">=" : ">";
            case UPPER -> price.inclusive() ? "<=" : "<";
            case TARGET -> "near";
        };
        return "The request specifies " + operator + " " + price.amount().toPlainString() + " " + price.currency()
                + " (" + price.basisOrDefault() + ")"
                + (price.side() == Side.TARGET ? ". Use target_price." : ". Set inclusive to " + price.inclusive() + ".");
    }
}
