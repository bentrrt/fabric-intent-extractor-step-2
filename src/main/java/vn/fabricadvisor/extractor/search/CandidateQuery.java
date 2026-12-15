package vn.fabricadvisor.extractor.search;

import java.util.ArrayList;
import java.util.List;

/**
 * The SQL that applies the hard filters: no excluded tag, and the price inside the budget.
 * Values are always bound parameters, never pasted into the text.
 */
record CandidateQuery(String sql, List<Object> parameters) {

    static CandidateQuery of(SearchRequest request) {
        var sql = new StringBuilder("SELECT f.id, f.name, f.price_per_meter FROM fabric f WHERE 1 = 1");
        var parameters = new ArrayList<Object>();

        if (!request.excluded().isEmpty()) {
            sql.append(" AND NOT EXISTS (SELECT 1 FROM fabric_tag x WHERE x.fabric_id = f.id AND (");
            boolean first = true;
            for (Tag tag : request.excluded()) {
                sql.append(first ? "" : " OR ").append("(x.grp = ? AND x.tag = ?)");
                parameters.add(tag.group());
                parameters.add(tag.tag());
                first = false;
            }
            sql.append("))");
        }
        if (request.lower() != null) {
            sql.append(" AND f.price_per_meter ").append(request.lower().inclusive() ? ">=" : ">").append(" ?");
            parameters.add(request.lower().amount().doubleValue());
        }
        if (request.upper() != null) {
            sql.append(" AND f.price_per_meter ").append(request.upper().inclusive() ? "<=" : "<").append(" ?");
            parameters.add(request.upper().amount().doubleValue());
        }
        sql.append(" ORDER BY f.id");
        return new CandidateQuery(sql.toString(), List.copyOf(parameters));
    }
}
