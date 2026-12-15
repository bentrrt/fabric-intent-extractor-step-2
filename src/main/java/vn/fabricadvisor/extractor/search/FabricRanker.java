package vn.fabricadvisor.extractor.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import vn.fabricadvisor.extractor.search.Match.Kind;
import vn.fabricadvisor.extractor.search.Match.Row;

/**
 * Scores candidates against the request. All weights are here so they are easy to review and change.
 *
 * <ul>
 *   <li>a required tag the fabric has: {@value #REQUIRED_POINTS} points (a missing one earns 0, the fabric stays in the list)</li>
 *   <li>a preferred tag the fabric has: {@value #PREFERRED_POINTS} points</li>
 *   <li>target price: up to {@value #TARGET_PRICE_POINTS} points, falling to 0 as the price moves away from the target by 100%</li>
 *   <li>price level (economy, mid_range, premium): {@value #PRICE_LEVEL_POINTS} points when the fabric is in that band</li>
 * </ul>
 *
 * Ties go to the cheaper fabric, then to the name.
 */
public final class FabricRanker {
    static final double REQUIRED_POINTS = 10;
    static final double PREFERRED_POINTS = 3;
    static final double TARGET_PRICE_POINTS = 5;
    static final double PRICE_LEVEL_POINTS = 3;
    /** Demo bands in VND per meter: below ECONOMY_BELOW is economy, from PREMIUM_FROM is premium, the rest mid_range. */
    static final long ECONOMY_BELOW = 100_000;
    static final long PREMIUM_FROM = 250_000;

    private FabricRanker() {
    }

    public static List<Match> rank(SearchRequest request, List<Candidate> candidates) {
        var matches = new ArrayList<Match>();
        for (Candidate candidate : candidates) {
            // The database already removed these. Checking again guarantees an excluded tag never reaches the answer.
            if (request.excluded().stream().anyMatch(candidate.tags()::contains)) {
                continue;
            }
            matches.add(score(request, candidate));
        }
        matches.sort(Comparator.comparingDouble(Match::total).reversed()
                .thenComparingLong(Match::pricePerMeter)
                .thenComparing(Match::name));
        return matches;
    }

    private static Match score(SearchRequest request, Candidate candidate) {
        var rows = new ArrayList<Row>();
        for (Tag tag : request.required()) {
            rows.add(tagRow(Kind.REQUIRED, tag, candidate, REQUIRED_POINTS));
        }
        for (Tag tag : request.preferred()) {
            rows.add(tagRow(Kind.PREFERRED, tag, candidate, PREFERRED_POINTS));
        }
        if (request.targetPrice() != null) {
            rows.add(targetPriceRow(request.targetPrice().doubleValue(), candidate.pricePerMeter()));
        }
        if (request.priceLevel() != null) {
            String level = levelOf(candidate.pricePerMeter());
            boolean matched = level.equals(request.priceLevel());
            rows.add(new Row(Kind.PRICE, "price", "price_level:" + request.priceLevel(), matched,
                    matched ? PRICE_LEVEL_POINTS : 0, PRICE_LEVEL_POINTS, "fabric is " + level));
        }
        double total = round(rows.stream().mapToDouble(Row::points).sum());
        double max = round(rows.stream().mapToDouble(Row::maxPoints).sum());
        return new Match(candidate.id(), candidate.name(), candidate.pricePerMeter(), List.copyOf(rows), total, max);
    }

    private static Row tagRow(Kind kind, Tag tag, Candidate candidate, double points) {
        boolean matched = candidate.tags().contains(tag);
        return new Row(kind, tag.group(), tag.tag(), matched, matched ? points : 0, points, null);
    }

    private static Row targetPriceRow(double target, long price) {
        double closeness = target > 0 ? Math.max(0, 1 - Math.abs(price - target) / target) : 0;
        double points = round(TARGET_PRICE_POINTS * closeness);
        return new Row(Kind.PRICE, "price", "target_price", points > 0, points, TARGET_PRICE_POINTS,
                "price " + price + " vs target " + Math.round(target));
    }

    static String levelOf(long price) {
        if (price < ECONOMY_BELOW) {
            return "economy";
        }
        return price >= PREMIUM_FROM ? "premium" : "mid_range";
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
