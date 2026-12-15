package vn.fabricadvisor.extractor.search;

import java.sql.SQLException;
import java.util.List;

/** Where fabrics come from. The database applies the hard filters; the ranker scores what is returned. */
public interface FabricStore {
    /** Fabrics that carry none of the excluded tags and fit the budget, with all of their tags. */
    List<Candidate> candidates(SearchRequest request) throws SQLException;
}
