package org.openmetadata.it.tests.repositories;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.tests.CreateTestDefinition;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.tests.TestPlatform;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TestDefinitionEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.util.RestUtil;

/**
 * Verifies {@link org.openmetadata.service.jdbi3.EntityRepository#getCursorAtOffset} — the
 * OFFSET-based cursor lookup used by the distributed reindex coordinator/workers to seek to a
 * partition boundary.
 *
 * <p>The cursor computed at an absolute offset MUST equal the keyset cursor of the entity that
 * actually sits at that position in {@code ORDER BY name, id}, otherwise a partition would start
 * reading from the wrong row and silently skip or duplicate entities. The lookup must also select
 * only the bounded {@code name}/{@code id} columns rather than the {@code json} blob — selecting
 * {@code json} drags the full entity into MySQL's filesort and throws {@code ER_OUT_OF_SORTMEMORY}
 * on large catalogs regardless of {@code sort_buffer_size}.
 */
@ExtendWith(TestNamespaceExtension.class)
class EntityCursorOffsetIT {

  private static TableRepository tableRepository;

  @BeforeAll
  static void setupAll() {
    SdkClients.adminClient();
    tableRepository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
  }

  @Test
  void getCursorAtOffset_matchesKeysetOrderingAndHandlesBoundaries(TestNamespace ns) {
    // A token shared by every table this test creates, unique to this run, so a nameFilter
    // isolates exactly our rows even while other IT classes mutate table_entity in parallel.
    String token = "curoff" + ns.uniqueShortId();
    int count = 25;
    createTables(ns, token, count);

    ListFilter filter = new ListFilter(Include.NON_DELETED).addQueryParam("nameFilter", token);

    // Ground truth: the same ORDER BY name, id the cursor lookup uses, read via keyset.
    List<String> jsons = tableRepository.getDao().listAfter(filter, count + 5, "", "");
    List<Table> ordered = JsonUtils.readObjects(jsons, Table.class);
    assertEquals(count, ordered.size(), "nameFilter should isolate exactly the tables we created");

    for (int offset = 0; offset < count; offset++) {
      String expected = RestUtil.encodeCursor(tableRepository.getCursorValue(ordered.get(offset)));
      String actual = tableRepository.getCursorAtOffset(filter, offset);
      assertEquals(
          expected, actual, "cursor at offset " + offset + " must point at the offset-th row");
    }

    assertNull(
        tableRepository.getCursorAtOffset(filter, count),
        "offset at the row count must return null, not an error");
    assertNull(
        tableRepository.getCursorAtOffset(filter, count + 10),
        "offset past the end must return null, not an error");
  }

  /**
   * The reindex coordinator seeds every partition from {@code getCursorsAtOffsets}, and a worker
   * that misses that cache falls back to {@code getCursorAtOffset}; both must name the same row or
   * the two paths would start a partition in different places. Offsets arrive unsorted, repeated,
   * adjacent and past the end to cover every step of the forward walk.
   */
  @Test
  void getCursorsAtOffsets_matchesTheOffsetLookupForEveryRequestedOffset(TestNamespace ns) {
    String token = "curwalk" + ns.uniqueShortId();
    int count = 25;
    createTables(ns, token, count);
    ListFilter filter = new ListFilter(Include.NON_DELETED).addQueryParam("nameFilter", token);

    Map<Integer, String> cursors =
        tableRepository.getCursorsAtOffsets(
            filter, List.of(24, 0, 7, 3, 4, 7, 11, count, count + 10));

    assertEquals(Set.of(0, 3, 4, 7, 11, 24), cursors.keySet(), "offsets past the end have none");
    cursors.forEach(
        (offset, cursor) ->
            assertEquals(
                tableRepository.getCursorAtOffset(filter, offset),
                cursor,
                "walked cursor at offset " + offset + " must match the offset lookup"));
  }

  /**
   * Test definitions page by display name, not by name. The walk has to carry the display-name
   * key from one step to the next; display names here run opposite to names, so walking by name
   * would land on the wrong row at every offset.
   */
  @Test
  void getCursorsAtOffsets_followsTheTestDefinitionDisplayNameOrder(TestNamespace ns) {
    String token = "curtd" + ns.uniqueShortId();
    int count = 12;
    createTestDefinitionsWithReversedDisplayNames(token, count);
    EntityRepository<?> repository = Entity.getEntityRepository(Entity.TEST_DEFINITION);
    ListFilter filter = new ListFilter(Include.ALL).addQueryParam("nameFilter", token);
    List<Integer> offsets = IntStream.range(0, count).boxed().toList();

    Map<Integer, String> cursors = repository.getCursorsAtOffsets(filter, offsets);

    assertEquals(Set.copyOf(offsets), cursors.keySet(), "every definition needs a cursor");
    offsets.forEach(
        offset ->
            assertEquals(
                repository.getCursorAtOffset(filter, offset),
                cursors.get(offset),
                "walked cursor at offset " + offset + " must match the offset lookup"));
  }

  /**
   * Metrics narrow the walk to one parent's children the same way the offset lookup does. The
   * parent shares the name token and sorts first, so a walk that ignored the hierarchy filter would
   * return the parent at offset 0.
   */
  @Test
  void getCursorsAtOffsets_keepsTheMetricHierarchyFilter(TestNamespace ns) {
    String token = "curmet" + ns.uniqueShortId();
    int count = 8;
    Metric parent = createMetricChildren(token, count);
    EntityRepository<?> repository = Entity.getEntityRepository(Entity.METRIC);
    ListFilter filter =
        new ListFilter(Include.ALL)
            .addQueryParam("nameFilter", token)
            .addQueryParam("parentMetricId", parent.getId().toString());
    List<Integer> offsets = IntStream.range(0, count).boxed().toList();

    Map<Integer, String> cursors = repository.getCursorsAtOffsets(filter, offsets);

    assertEquals(Set.copyOf(offsets), cursors.keySet(), "every child needs a cursor");
    offsets.forEach(
        offset ->
            assertEquals(
                repository.getCursorAtOffset(filter, offset),
                cursors.get(offset),
                "walked cursor at offset " + offset + " must match the offset lookup"));
  }

  private static void createTables(TestNamespace ns, String token, int count) {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    for (int i = 0; i < count; i++) {
      CreateTable request = new CreateTable();
      request.setName(token + "tbl" + String.format("%02d", i));
      request.setDatabaseSchema(schema.getFullyQualifiedName());
      request.setColumns(List.of(ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build()));
      client.tables().create(request);
    }
  }

  private static Metric createMetricChildren(String token, int count) {
    OpenMetadataClient client = SdkClients.adminClient();
    Metric parent =
        client
            .metrics()
            .create(new CreateMetric().withName(token + "a").withDescription("Cursor walk parent"));
    for (int i = 0; i < count; i++) {
      client
          .metrics()
          .create(
              new CreateMetric()
                  .withName(token + "c" + String.format("%02d", i))
                  .withDescription("Cursor walk child")
                  .withParent(parent.getFullyQualifiedName()));
    }
    return parent;
  }

  private static void createTestDefinitionsWithReversedDisplayNames(String token, int count) {
    OpenMetadataClient client = SdkClients.adminClient();
    for (int i = 0; i < count; i++) {
      client
          .testDefinitions()
          .create(
              new CreateTestDefinition()
                  .withName(token + "n" + String.format("%02d", i))
                  .withDisplayName(token + "d" + String.format("%02d", count - 1 - i))
                  .withDescription("Cursor walk ordering")
                  .withEntityType(TestDefinitionEntityType.TABLE)
                  .withTestPlatforms(List.of(TestPlatform.OPEN_METADATA)));
    }
  }
}
