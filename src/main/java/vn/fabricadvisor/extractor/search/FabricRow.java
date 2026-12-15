package vn.fabricadvisor.extractor.search;

import java.util.List;

/** One fabric as read from the data file. */
public record FabricRow(String id, String name, long pricePerMeter, List<Tag> tags) {
}
