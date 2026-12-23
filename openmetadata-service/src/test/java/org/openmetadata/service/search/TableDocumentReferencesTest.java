package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TableDocumentReferencesTest {
  @Test
  void sqlQueriesAreDroppedWhenTheDocumentHasNoLineageEntries() {
    Map<String, Object> document = new HashMap<>();
    document.put("lineageSqlQueries", new HashMap<>(Map.of("key", "select * from secret")));

    Map<String, Object> cleaned = TableDocumentReferences.restrict(document, t -> true, Set.of());

    assertTrue(((Map<?, ?>) cleaned.get("lineageSqlQueries")).isEmpty());
    assertTrue(!cleaned.containsKey("upstreamLineage"));
  }

  @Test
  void aConstraintWithNullReferredColumnsIsKept() {
    Map<String, Object> constraint = new HashMap<>();
    constraint.put("constraintType", "PRIMARY_KEY");
    constraint.put("referredColumns", null);
    Map<String, Object> document = Map.of("tableConstraints", List.of(constraint));

    Map<String, Object> cleaned = TableDocumentReferences.restrict(document, t -> false, Set.of());

    assertEquals(List.of(constraint), cleaned.get("tableConstraints"));
  }

  @Test
  void aConstraintWithAReferredColumnsValueThatIsNotAListIsDropped() {
    Map<String, Object> constraint =
        Map.of("constraintType", "FOREIGN_KEY", "referredColumns", "s.d.sc.t.c");
    Map<String, Object> document = Map.of("tableConstraints", List.of(constraint));

    Map<String, Object> cleaned = TableDocumentReferences.restrict(document, t -> true, Set.of());

    assertEquals(List.of(), cleaned.get("tableConstraints"));
  }
}
