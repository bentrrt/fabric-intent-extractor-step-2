package vn.fabricadvisor.extractor.search;

import vn.fabricadvisor.extractor.catalog.KeywordCatalog;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads the hand-filled fabric file. Every tag is checked against the catalog, so the database can only hold
 * the ids the model translates phrases into. A typo is an error with its line number, not a fabric that never matches.
 */
public final class FabricCsv {
    static final String HEADER =
            "id,name,price_per_meter,fabric_type,characteristics,garment_types,occasions,seasons";
    /** Column name to catalog group, in file order after fabric_type. */
    private static final List<String> TAG_COLUMNS =
            List.of("characteristics", "garment_types", "occasions", "seasons");
    private static final Pattern ID = Pattern.compile("[a-z0-9_]+");

    private FabricCsv() {
    }

    public static List<FabricRow> read(InputStream input, KeywordCatalog catalog) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        var rows = new ArrayList<FabricRow>();
        var seenIds = new HashSet<String>();
        boolean headerSeen = false;
        String line;
        int number = 0;
        while ((line = reader.readLine()) != null) {
            number++;
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            if (!headerSeen) {
                if (!line.strip().equals(HEADER)) {
                    throw error(number, "the first line must be the header: " + HEADER);
                }
                headerSeen = true;
                continue;
            }
            rows.add(parse(line, number, catalog, seenIds));
        }
        if (rows.isEmpty()) {
            throw new IOException("The fabric file has no fabrics.");
        }
        return rows;
    }

    private static FabricRow parse(String line, int number, KeywordCatalog catalog, Set<String> seenIds)
            throws IOException {
        String[] cells = line.split(",", -1);
        if (cells.length != 8) {
            throw error(number, "expected 8 columns but found " + cells.length + " (no commas inside values)");
        }
        String id = cells[0].strip();
        if (!ID.matcher(id).matches() || !seenIds.add(id)) {
            throw error(number, "id '" + id + "' must be unique and use only a-z, 0-9 and _");
        }
        String name = cells[1].strip();
        if (name.isEmpty()) {
            throw error(number, "name is empty");
        }
        long price;
        try {
            price = Long.parseLong(cells[2].strip());
        } catch (NumberFormatException e) {
            throw error(number, "price_per_meter must be a whole number of VND");
        }
        if (price <= 0) {
            throw error(number, "price_per_meter must be greater than 0");
        }

        var tags = new ArrayList<Tag>();
        tags.add(checked(number, catalog, "fabric_types", cells[3].strip()));
        for (int i = 0; i < TAG_COLUMNS.size(); i++) {
            String group = TAG_COLUMNS.get(i);
            Set<String> ids = new LinkedHashSet<>();
            for (String tag : cells[4 + i].split("\\|")) {
                if (!tag.isBlank() && !ids.add(tag.strip())) {
                    throw error(number, "'" + tag.strip() + "' is repeated in " + group);
                }
            }
            for (String tag : ids) {
                tags.add(checked(number, catalog, group, tag));
            }
        }
        return new FabricRow(id, name, price, List.copyOf(tags));
    }

    private static Tag checked(int number, KeywordCatalog catalog, String group, String tag) throws IOException {
        if (!catalog.ids(group).contains(tag)) {
            throw error(number, "'" + tag + "' is not a " + group + " id in the catalog. Valid ids: "
                    + Arrays.toString(catalog.ids(group).toArray()));
        }
        return new Tag(group, tag);
    }

    private static IOException error(int number, String message) {
        return new IOException("Fabric file, line " + number + ": " + message);
    }
}
