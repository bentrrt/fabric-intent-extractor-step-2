package vn.fabricadvisor.extractor.search;

import com.fasterxml.jackson.databind.JsonNode;

import java.sql.SQLException;
import java.util.List;

/** Stage 2: from the stage 1 result to a ranked table of fabrics. */
public final class FabricSearch {
    private final FabricStore store;

    public FabricSearch(FabricStore store) {
        this.store = store;
    }

    /** {@code result} is the {@code result} of an {@code ok} stage 1 envelope. */
    public SearchResult search(JsonNode result) throws SQLException {
        SearchRequest request = SearchRequest.from(result);
        String advice = result.at("/intent/advice_type").asText();
        if (!"find_fabric".equals(advice)) {
            return new SearchResult("unsupported_advice_type", List.of(), request,
                    List.of("Only find_fabric is ranked so far; got " + advice + "."));
        }
        List<Match> matches = FabricRanker.rank(request, store.candidates(request));
        return new SearchResult(matches.isEmpty() ? "no_match" : "ok", matches, request, request.notes())
                .limitedTo(SearchResult.ANALYSIS_LIMIT);
    }
}
