package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.type.AccessDetails;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.LifeCycle;

/**
 * The MCP search description tells agents to find stale assets with a range on
 * lifeCycle.updated.timestamp and to list the assets that report no time with must_not exists.
 * Both only work when the index maps the timestamp as a date.
 * ADR:2026-12-01-mcp-returns-and-filters-source-lifecycle-times
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class LifeCycleSearchIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String TABLE_SEARCH_INDEX = "table_search_index";
  private static final long FORTY_DAYS_MILLIS = Duration.ofDays(40).toMillis();

  @Test
  void staleAndUnreportedTablesAreFoundByTheDocumentedFilters(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    String stale =
        createTable(schema, ns.prefix("stale"), System.currentTimeMillis() - FORTY_DAYS_MILLIS);
    String fresh = createTable(schema, ns.prefix("fresh"), System.currentTimeMillis());
    String unreported = createTable(schema, ns.prefix("unreported"), null);
    // The test schema's FQN is longer than the 256-char keyword limit, so match the table ids;
    // id itself is a text field, so the exact match is on id.keyword.
    String ours =
        "{\"terms\":{\"id.keyword\":[\"" + String.join("\",\"", stale, fresh, unreported) + "\"]}}";
    String staleFilter =
        "{\"query\":{\"bool\":{\"must\":["
            + ours
            + ",{\"range\":{\"lifeCycle.updated.timestamp\":{\"lt\":\"now-30d\"}}}]}}}";
    String unreportedFilter =
        "{\"query\":{\"bool\":{\"must\":["
            + ours
            + "],\"must_not\":[{\"exists\":{\"field\":\"lifeCycle.updated.timestamp\"}}]}}}";

    Awaitility.await()
        .atMost(Duration.ofSeconds(90))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertEquals(Set.of(stale, fresh, unreported), ids("{\"query\":" + ours + "}"));
              assertEquals(Set.of(stale), ids(staleFilter));
              assertEquals(Set.of(unreported), ids(unreportedFilter));
            });
  }

  private static String createTable(DatabaseSchema schema, String name, Long updatedMillis) {
    CreateTable request =
        new CreateTable()
            .withName(name)
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
    if (updatedMillis != null) {
      request.withLifeCycle(
          new LifeCycle().withUpdated(new AccessDetails().withTimestamp(updatedMillis)));
    }
    return SdkClients.adminClient().tables().create(request).getId().toString();
  }

  private static Set<String> ids(String queryFilter) throws Exception {
    String response =
        SdkClients.adminClient()
            .search()
            .query("*")
            .index(TABLE_SEARCH_INDEX)
            .queryFilter(queryFilter)
            .size(10)
            .deleted(false)
            .execute();
    Set<String> ids = new HashSet<>();
    for (JsonNode hit : MAPPER.readTree(response).path("hits").path("hits")) {
      ids.add(hit.path("_source").path("id").asText());
    }
    return ids;
  }
}
