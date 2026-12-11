package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.AISkillRepository;
import org.openmetadata.service.util.FullyQualifiedName;

/** Contracts a caller relies on to know what it did and did not receive. */
class SearchMetadataCleanTest {

  private static Map<String, Object> hit(Map<String, Object> source) {
    return SearchMetadataTool.cleanSearchResult(new HashMap<>(source), List.of());
  }

  @Test
  void skillSearchDocumentsCannotAdvertiseAddressesOrReturnPackageBodies() {
    Map<String, Object> fields =
        Map.of(
            "entityType",
            "aiSkill",
            "fullyQualifiedName",
            "catalog/check %",
            "instructions",
            "# Private",
            "files",
            List.of(Map.of("content", "private file")),
            "instructionsUri",
            "stale instructions address",
            "manifestUri",
            "stale manifest address");
    Map<String, Object> summary =
        SearchMetadataTool.cleanSearchResult(
            fields, List.of("instructions", "files", "instructionsUri", "manifestUri"));

    assertNull(summary.get("instructionsUri"));
    assertNull(summary.get("manifestUri"));
    assertNull(summary.get("files"));
    assertNull(summary.get("instructions"));
    assertNull(
        hit(Map.of("entityType", "table", "fullyQualifiedName", "t")).get("instructionsUri"));
  }

  @Test
  void aMixedPageUsesOnePublicationLookupAndDropsStaleAddresses() {
    var hits =
        List.of(
            skillHit("live", "catalog/check %", false),
            skillHit("draft", "draft", false),
            skillHit("renamed", "old", false),
            skillHit("deleted", "deleted", true));
    var ids = List.of("live", "draft", "renamed");
    var repository = mock(AISkillRepository.class);
    when(repository.getPublishedSkillNameHashes(ids))
        .thenReturn(
            Map.of(
                "live",
                FullyQualifiedName.buildHash("catalog/check %"),
                "renamed",
                FullyQualifiedName.buildHash("new")));
    try (var entities = mockStatic(Entity.class)) {
      entities.when(() -> Entity.getEntityRepository(Entity.AI_SKILL)).thenReturn(repository);
      var response =
          SearchMetadataTool.buildEnhancedSearchResponse(
              Map.of("hits", Map.of("hits", hits)), "*", 10, List.of(), false, 0);
      var results = (List<?>) response.get("results");
      var published = (Map<?, ?>) results.getFirst();
      assertEquals(
          "openmetadata://ai-skill-instructions/catalog%2Fcheck%20%25",
          published.get("instructionsUri"));
      assertEquals(
          "openmetadata://ai-skill-manifest/catalog%2Fcheck%20%25/0", published.get("manifestUri"));
      for (Object result : results.subList(1, results.size())) {
        assertNull(((Map<?, ?>) result).get("instructionsUri"));
        assertNull(((Map<?, ?>) result).get("manifestUri"));
      }
      verify(repository).getPublishedSkillNameHashes(ids);
      verifyNoMoreInteractions(repository);
    }
  }

  private static Map<String, Object> skillHit(String id, String fqn, boolean deleted) {
    return Map.of(
        "_source",
        Map.of("entityType", "aiSkill", "id", id, "fullyQualifiedName", fqn, "deleted", deleted));
  }

  @Test
  void aCutDescriptionSaysThatItWasCut() {
    String long1 = "x".repeat(900);
    Map<String, Object> cleaned = hit(Map.of("entityType", "table", "description", long1));

    assertTrue(
        cleaned.get("description").toString().length() < long1.length(), "long text is shortened");
    assertEquals(
        Boolean.TRUE,
        cleaned.get("descriptionTruncated"),
        "a silent cut reads as the complete text - a caller reported a truncated description as "
            + "the whole field and lost the sentence that mattered");
  }

  @Test
  void aMetricHitShowsWhereItSitsInTheHierarchy() {
    Map<String, Object> cleaned =
        hit(
            Map.of(
                "entityType",
                "metric",
                "parent",
                Map.of("type", "metric", "fullyQualifiedName", "ActiveCustomers"),
                "metricGroup",
                Map.of("type", "metricGroup", "fullyQualifiedName", "CustomerKPIs"),
                "childrenCount",
                0));

    assertEquals("ActiveCustomers", cleaned.get("parent"));
    assertEquals("CustomerKPIs", cleaned.get("metricGroup"));
    assertEquals(
        0,
        cleaned.get("childrenCount"),
        "without the hierarchy an agent cannot tell a variant from its canonical metric");
  }

  @Test
  void aTableHitSaysWhenItsDataLastChangedAtTheSource() {
    Map<String, Object> updated =
        Map.of(
            "timestamp",
            1763489941262L,
            "accessedBy",
            Map.of("type", "user", "id", "u-1", "fullyQualifiedName", "bob"));
    Map<String, Object> cleaned =
        hit(Map.of("entityType", "table", "lifeCycle", Map.of("updated", updated)));

    assertEquals(
        Map.of(
            "updated",
            Map.of(
                "timestamp",
                1763489941262L,
                "utc",
                "2025-11-18T18:19:01.262Z",
                "accessedBy",
                "bob")),
        cleaned.get("lifeCycle"),
        "an agent answers when the data last changed from this, and misreads raw epoch millis");
  }

  @Test
  void aRequestedMetricExpressionIsCappedLikeEveryMetricSummary() {
    String longSql = "SELECT " + "x".repeat(2000);
    Map<String, Object> cleaned =
        SearchMetadataTool.cleanSearchResult(
            new HashMap<>(
                Map.of(
                    "entityType",
                    "metric",
                    "metricExpression",
                    Map.of("language", "SQL", "code", longSql))),
            List.of("metricExpression"));

    String code = ((Map<?, ?>) cleaned.get("metricExpression")).get("code").toString();
    assertTrue(
        code.length() < longSql.length() && code.endsWith("..."),
        "one long SQL body must not push the other hits out of the response budget");
  }

  @Test
  void aShortDescriptionCarriesNoTruncationMarker() {
    Map<String, Object> cleaned =
        hit(Map.of("entityType", "table", "description", "One row per customer address."));

    assertEquals("One row per customer address.", cleaned.get("description"));
    assertNull(
        cleaned.get("descriptionTruncated"), "an untouched field must not claim to be truncated");
  }

  @Test
  void aTestThatNeverRanIsFlaggedWithoutInventingAStatus() {
    Map<String, Object> cleaned = hit(Map.of("entityType", "testCase", "name", "row_count_check"));

    assertEquals(
        Boolean.TRUE,
        cleaned.get("neverRun"),
        "absence is ambiguous: callers spent extra calls on a test suite summary purely to learn "
            + "that a missing status meant the test had never executed");
    assertNull(
        cleaned.get("testCaseStatus"),
        "testCaseStatus is a closed schema enum (Success/Failed/Aborted/Queued) with a generated "
            + "parser behind it - writing 'NeverRun' into it invents a value that exists nowhere "
            + "in OpenMetadata and throws in any client that parses the field");
  }

  @Test
  void anExecutedTestKeepsItsRealStatusAndIsNotFlagged() {
    Map<String, Object> cleaned = hit(Map.of("entityType", "testCase", "testCaseStatus", "Failed"));

    assertEquals("Failed", cleaned.get("testCaseStatus"), "a real result is never overwritten");
    assertNull(cleaned.get("neverRun"), "a test that ran must not be flagged as never run");
  }

  @Test
  void nonTestEntitiesAreNotGivenATestStatus() {
    Map<String, Object> cleaned = hit(Map.of("entityType", "table", "name", "dim_address"));

    assertNull(cleaned.get("testCaseStatus"), "a table has no test status of its own");
  }

  @Test
  void aRequestedUpstreamLineageKeepsOnlyTheEdgeEnds() {
    Map<String, Object> edge =
        Map.of(
            "fromEntity",
            Map.of(
                "id", "0daeab77",
                "fullyQualifiedName", "svc.db.shop.dim_customer",
                "fqnHash", "57bce840",
                "type", "table"),
            // Indexed as the whole stored procedure entity, which has no type; the edge carries it.
            "pipeline",
            Map.of(
                "id",
                "9f1c",
                "name",
                "sp_load",
                "fullyQualifiedName",
                "svc.db.shop.sp_load",
                "code",
                "CREATE PROCEDURE sp_load AS INSERT INTO customers SELECT * FROM dim_customer"),
            "pipelineEntityType",
            "storedProcedure",
            "columns",
            List.of(
                Map.of("fromColumns", List.of("svc.db.shop.dim_customer.id"), "toColumn", "id")),
            "sqlQuery",
            "INSERT INTO customers SELECT * FROM dim_customer",
            "docId",
            "svc.db.shop.dim_customer--->svc.db.sales.customers",
            "createdBy",
            "admin");

    Map<String, Object> cleaned =
        SearchMetadataTool.cleanSearchResult(
            new HashMap<>(Map.of("entityType", "table", "upstreamLineage", List.of(edge))),
            List.of("upstreamLineage"));

    assertEquals(
        List.of(
            Map.of(
                "fromEntity",
                Map.of("fullyQualifiedName", "svc.db.shop.dim_customer", "type", "table"),
                "pipeline",
                Map.of("fullyQualifiedName", "svc.db.shop.sp_load", "type", "storedProcedure"))),
        cleaned.get("upstreamLineage"),
        "column mappings and SQL were most of each edge; get_entity_lineage returns them");
  }

  @Test
  void upstreamLineageIsCappedLikeEveryBulkField() {
    List<Map<String, Object>> edges =
        IntStream.range(0, 61)
            .mapToObj(
                i ->
                    Map.<String, Object>of(
                        "fromEntity",
                        Map.of("fullyQualifiedName", "svc.db.shop.source_" + i, "type", "table")))
            .toList();

    Map<String, Object> cleaned =
        SearchMetadataTool.cleanSearchResult(
            new HashMap<>(Map.of("entityType", "dashboard", "upstreamLineage", edges)),
            List.of("upstreamLineage"));

    assertEquals(60, ((List<?>) cleaned.get("upstreamLineage")).size());
    assertEquals(61, cleaned.get("upstreamLineageTotal"));
    assertEquals(Boolean.TRUE, cleaned.get("upstreamLineageTruncated"));
  }
}
