package vn.fabricadvisor.extractor.search;

import java.util.List;
import java.util.Locale;

/** One ranked fabric with the table of every requirement and the points it earned. */
public record Match(String fabricId, String name, long pricePerMeter, List<Row> rows, double total, double max) {

    public enum Kind {
        REQUIRED, PREFERRED, PRICE;

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One line of the table. {@code points} is what the fabric earned, {@code maxPoints} what it could have earned.
     * {@code note} explains price rows.
     */
    public record Row(Kind kind, String group, String tag, boolean matched, double points, double maxPoints,
                      String note) {
    }
}
