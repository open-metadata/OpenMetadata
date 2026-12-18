package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GlossaryTermPropertyCsvTest {
  @Test
  void parsesEntriesAndMultipleValues() {
    Map<String, List<String>> values =
        GlossaryTermPropertyCsv.parse("scope:GDPR|CCPA;owner:user:alice;when:2026-01-01T10:00:00Z");

    assertEquals(List.of("scope", "owner", "when"), List.copyOf(values.keySet()));
    assertEquals(List.of("GDPR", "CCPA"), values.get("scope"));
    assertEquals(List.of("user:alice"), values.get("owner"));
    assertEquals(List.of("2026-01-01T10:00:00Z"), values.get("when"));
  }

  @Test
  void anEmptyOrBlankCellNamesNothingAndAnEntryWithoutValueClears() {
    assertTrue(GlossaryTermPropertyCsv.parse(null).isEmpty());
    assertTrue(GlossaryTermPropertyCsv.parse("  ").isEmpty());
    assertEquals(List.of(), GlossaryTermPropertyCsv.parse("a:").get("a"));
  }

  @Test
  void valuesWithSeparatorsRoundTripThroughQuoting() {
    Map<String, List<String>> values = new LinkedHashMap<>();
    values.put("note;1", List.of("a;b", "c|d", "say \"hi\"", "line\nbreak", " padded "));
    values.put("ref", List.of("table:\"svc\".db.t"));

    String cell = GlossaryTermPropertyCsv.format(values);

    assertEquals(values, GlossaryTermPropertyCsv.parse(cell));
  }

  @Test
  void formatSkipsEmptyEntries() {
    assertEquals("", GlossaryTermPropertyCsv.format(Map.of("a", List.of())));
    assertEquals("a:1", GlossaryTermPropertyCsv.format(Map.of("a", List.of("1"))));
  }

  @Test
  void malformedCellsAreRejectedWithTheReason() {
    for (String bad : List.of("novalue", "a:1;a:2", "a:\"open", "a:1||2", ":x")) {
      IllegalArgumentException thrown =
          assertThrows(IllegalArgumentException.class, () -> GlossaryTermPropertyCsv.parse(bad));
      assertTrue(thrown.getMessage().startsWith("Invalid properties cell"), bad);
    }
  }
}
