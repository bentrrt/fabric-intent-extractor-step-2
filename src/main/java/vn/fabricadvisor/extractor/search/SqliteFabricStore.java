package vn.fabricadvisor.extractor.search;

import vn.fabricadvisor.extractor.Resources;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Demo store: an in-memory SQLite database filled from the fabric file at startup. */
public final class SqliteFabricStore implements FabricStore, AutoCloseable {
    private final Connection connection;

    public SqliteFabricStore(List<FabricRow> fabrics) throws SQLException, IOException {
        connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        try {
            createSchema();
            insert(fabrics);
        } catch (SQLException | IOException | RuntimeException error) {
            connection.close();
            throw error;
        }
    }

    private void createSchema() throws SQLException, IOException {
        try (Statement statement = connection.createStatement()) {
            for (String command : Resources.text("/search/schema.sql").split(";")) {
                if (!command.replaceAll("(?m)^--.*$", "").isBlank()) {
                    statement.execute(command);
                }
            }
        }
    }

    private void insert(List<FabricRow> fabrics) throws SQLException {
        try (var fabric = connection.prepareStatement("INSERT INTO fabric (id, name, price_per_meter) VALUES (?, ?, ?)");
             var tag = connection.prepareStatement("INSERT INTO fabric_tag (fabric_id, grp, tag) VALUES (?, ?, ?)")) {
            for (FabricRow row : fabrics) {
                fabric.setString(1, row.id());
                fabric.setString(2, row.name());
                fabric.setLong(3, row.pricePerMeter());
                fabric.executeUpdate();
                for (Tag t : row.tags()) {
                    tag.setString(1, row.id());
                    tag.setString(2, t.group());
                    tag.setString(3, t.tag());
                    tag.executeUpdate();
                }
            }
        }
    }

    @Override
    public List<Candidate> candidates(SearchRequest request) throws SQLException {
        CandidateQuery query = CandidateQuery.of(request);
        var found = new LinkedHashMap<String, String[]>();   // id -> {name, price}
        try (PreparedStatement statement = connection.prepareStatement(query.sql())) {
            for (int i = 0; i < query.parameters().size(); i++) {
                statement.setObject(i + 1, query.parameters().get(i));
            }
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    found.put(rows.getString(1), new String[]{rows.getString(2), Long.toString(rows.getLong(3))});
                }
            }
        }
        Map<String, Set<Tag>> tags = tagsOf(found.keySet());
        var candidates = new ArrayList<Candidate>();
        found.forEach((id, info) -> candidates.add(
                new Candidate(id, info[0], Long.parseLong(info[1]), tags.getOrDefault(id, Set.of()))));
        return candidates;
    }

    private Map<String, Set<Tag>> tagsOf(Set<String> ids) throws SQLException {
        Map<String, Set<Tag>> tags = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return tags;
        }
        String marks = String.join(", ", ids.stream().map(id -> "?").toList());
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT fabric_id, grp, tag FROM fabric_tag WHERE fabric_id IN (" + marks + ")")) {
            int i = 1;
            for (String id : ids) {
                statement.setString(i++, id);
            }
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    tags.computeIfAbsent(rows.getString(1), k -> new HashSet<>())
                            .add(new Tag(rows.getString(2), rows.getString(3)));
                }
            }
        }
        return tags;
    }

    @Override
    public void close() throws SQLException {
        connection.close();
    }
}
