package vn.fabricadvisor.extractor.search;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricCsvTest {
    private static final String HEADER = FabricCsv.HEADER + "\n";

    @Test
    void loadsTheDemoFabricsAndEveryTagIsACatalogId() throws IOException {
        var fabrics = SearchTestData.demoFabrics();

        assertEquals(21, fabrics.size());
        var catalog = SearchTestData.catalog();
        for (FabricRow fabric : fabrics) {
            for (Tag tag : fabric.tags()) {
                assertTrue(catalog.ids(tag.group()).contains(tag.tag()), fabric.id() + " " + tag);
            }
            assertEquals(1L, fabric.tags().stream().filter(t -> t.group().equals("fabric_types")).count(), fabric.id());
        }
    }

    @Test
    void everyCatalogFabricTypeAppearsInTheDemoData() throws IOException {
        var used = SearchTestData.demoFabrics().stream().flatMap(f -> f.tags().stream())
                .filter(t -> t.group().equals("fabric_types")).map(Tag::tag).collect(java.util.stream.Collectors.toSet());

        assertEquals(SearchTestData.catalog().ids("fabric_types"), used);
    }

    @Test
    void rejectsATagThatIsNotInTheCatalogAndNamesTheLine() {
        var error = assertThrows(IOException.class, () -> read(HEADER + "# comment\nx,X,1000,cotton,breathble,,,\n"));

        assertTrue(error.getMessage().contains("line 3"), error.getMessage());
        assertTrue(error.getMessage().contains("breathble"), error.getMessage());
    }

    @Test
    void rejectsTheWrongNumberOfColumnsADuplicateIdAndABadPrice() {
        assertTrue(assertThrows(IOException.class, () -> read(HEADER + "x,X,1000,cotton\n"))
                .getMessage().contains("8 columns"));
        assertTrue(assertThrows(IOException.class,
                () -> read(HEADER + "x,X,1000,cotton,,,,\nx,Y,2000,linen,,,,\n")).getMessage().contains("unique"));
        assertTrue(assertThrows(IOException.class, () -> read(HEADER + "x,X,abc,cotton,,,,\n"))
                .getMessage().contains("price_per_meter"));
        assertTrue(assertThrows(IOException.class, () -> read(HEADER + "x,X,0,cotton,,,,\n"))
                .getMessage().contains("greater than 0"));
    }

    @Test
    void rejectsAMissingHeaderAndAnEmptyFile() {
        assertTrue(assertThrows(IOException.class, () -> read("x,X,1000,cotton,,,,\n"))
                .getMessage().contains("header"));
        assertTrue(assertThrows(IOException.class, () -> read(HEADER)).getMessage().contains("no fabrics"));
    }

    @Test
    void rejectsARepeatedTagInOneColumn() {
        assertTrue(assertThrows(IOException.class, () -> read(HEADER + "x,X,1000,cotton,soft|soft,,,\n"))
                .getMessage().contains("repeated"));
    }

    private static java.util.List<FabricRow> read(String text) throws IOException {
        return FabricCsv.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), SearchTestData.catalog());
    }
}
