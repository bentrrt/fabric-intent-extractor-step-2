package vn.fabricadvisor.extractor.search;

import java.util.Set;

/** A fabric that passed the database filters, with all of its tags. */
public record Candidate(String id, String name, long pricePerMeter, Set<Tag> tags) {
}
