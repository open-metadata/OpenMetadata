package org.openmetadata.service.search.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StoredSpellingTest {
  private static final Map<String, Object> TABLE =
      Map.of(
          "ownerDisplayName", List.of("Marco Rossi", "Elena Fischer"),
          "domains", List.of(Map.of("displayName", "Finance"), Map.of("name", "unnamed")),
          "service", Map.of("displayName", "Snowflake EU"));

  @Test
  void findsAValueInAList() {
    assertEquals("Elena Fischer", StoredSpelling.of(TABLE, "ownerDisplayName", "elena fischer"));
  }

  @Test
  void findsAValueInsideObjects() {
    assertEquals("Finance", StoredSpelling.of(TABLE, "domains.displayName.keyword", "finance"));
    assertEquals(
        "Snowflake EU", StoredSpelling.of(TABLE, "service.displayName.keyword", "snowflake eu"));
  }

  @Test
  void keepsAValueTheDocumentDoesNotHave() {
    assertEquals("growth", StoredSpelling.of(TABLE, "domains.displayName.keyword", "growth"));
    assertEquals("Tier.Tier1", StoredSpelling.of(TABLE, "tier.tagFQN", "Tier.Tier1"));
  }
}
