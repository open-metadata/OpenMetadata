package org.openmetadata.it.tests.governance.scale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bench.BenchmarkMetrics;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.SizeFactor;
import org.openmetadata.it.search.IndexAliasInspector;
import org.openmetadata.it.search.SearchAssertions;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Periodic-batch workflow throughput on the shape of the Table certification workflow: three
 * chained checks (owners and description set, Tier1 or Tier2, Tier1) whose outcomes end in four
 * setters (no certification, Bronze, Silver, Gold). Seeds {@code 2000} tables in one schema, a
 * quarter per outcome ({@link SizeFactor} scales them, e.g. {@code -Djpw.sizeFactor=50} for
 * 100,000). The run's wall time and tables per second go to {@code
 * target/benchmark/workflow-batch-scale-<label>.json}; {@code -Dworkflow.scale.label} names the
 * build under test, so the same test run against main and against a change compares the two.
 *
 * <p>Tables meant to end uncertified are seeded Gold, so clearing it is observable.
 *
 * <p>Tagged {@code scale}, so PR runs exclude it.
 */
@Tag("scale")
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.SAME_THREAD)
class WorkflowBatchScaleIT {

  private static final int SEED_TABLES = SizeFactor.scale(2_000);
  private static final int SEED_WORKERS = 4;
  private static final int SEED_CHUNK = 500;
  private static final int VERIFIED_SAMPLE = 200;
  private static final Duration MIN_WAIT = Duration.ofMinutes(10);
  private static final int BATCH_SIZE = 500;
  private static final String LABEL = System.getProperty("workflow.scale.label", "current");
  private static final String DESCRIPTION = "Scale run table";
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final List<Column> COLUMNS =
      List.of(
          new Column().withName("id").withDataType(ColumnDataType.BIGINT),
          new Column().withName("name").withDataType(ColumnDataType.VARCHAR).withDataLength(255));

  /** The outcome a seeded table takes; its index modulo four picks it. */
  private enum Outcome {
    NONE(null),
    BRONZE("Certification.Bronze"),
    SILVER("Certification.Silver"),
    GOLD("Certification.Gold");

    private final String certification;

    Outcome(final String certification) {
      this.certification = certification;
    }

    static Outcome of(final int index) {
      return values()[index % values().length];
    }

    long countAmong(final int tableCount) {
      return IntStream.range(0, tableCount).filter(i -> of(i) == this).count();
    }
  }

  private static ServerHandle server;
  private static SearchAssertions search;
  private static String tableIndex;

  @BeforeAll
  static void setup() {
    server = OssTestServer.defaultHandle();
    search = new SearchAssertions(server);
    tableIndex = new IndexAliasInspector(server).indexNameFor(Entity.TABLE);
  }

  @Test
  void measurePeriodicBatchWorkflowThroughput(final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    final long seedStart = System.currentTimeMillis();
    final List<String> tables = seedTables(client, ns, schema);
    awaitIndexed(schema.getId(), tables.size());
    awaitSeedEventsConsumed(client, tables.size());
    final long seedMs = System.currentTimeMillis() - seedStart;

    final String workflowName =
        "scaleBatch%s".formatted(UUID.randomUUID().toString().substring(0, 8));
    client.workflowDefinitions().create(workflowRequest(workflowName, schema.getId()));
    awaitDeployed(client, workflowName);

    final long start = System.currentTimeMillis();
    client.workflowDefinitions().trigger(workflowName);
    final JsonNode instance = awaitRunEnded(client, workflowName);
    final long elapsedMs = System.currentTimeMillis() - start;

    assertThat(instance.path("status").asText()).as(instance.toString()).isEqualTo("FINISHED");
    awaitEveryTableTookItsOutcome(schema.getId(), tables.size());
    assertSampleTookItsOutcome(client, tables);
    writeMetrics(tables.size(), seedMs, elapsedMs);
  }

  /**
   * Seeds through the bulk endpoint, {@value #SEED_CHUNK} tables per request, and returns their
   * FQNs in index order.
   */
  private static List<String> seedTables(
      final OpenMetadataClient client, final TestNamespace ns, final DatabaseSchema schema)
      throws Exception {
    try (ExecutorService pool = Executors.newFixedThreadPool(SEED_WORKERS)) {
      final List<Future<BulkOperationResult>> chunks = new ArrayList<>();
      for (int from = 0; from < SEED_TABLES; from += SEED_CHUNK) {
        final List<CreateTable> chunk =
            IntStream.range(from, Math.min(from + SEED_CHUNK, SEED_TABLES))
                .mapToObj(i -> tableRequest(ns, schema, i))
                .toList();
        chunks.add(pool.submit(() -> client.tables().bulkCreateOrUpdate(chunk)));
      }
      for (final Future<BulkOperationResult> chunk : chunks) {
        final BulkOperationResult result = chunk.get();
        assertThat(result.getNumberOfRowsFailed()).as(result.toString()).isZero();
      }
    }
    return IntStream.range(0, SEED_TABLES)
        .mapToObj(i -> "%s.%s".formatted(schema.getFullyQualifiedName(), tableName(ns, i)))
        .toList();
  }

  private static String tableName(final TestNamespace ns, final int index) {
    return ns.prefix(
        "%sScaleTable%06d".formatted(Outcome.of(index).name().toLowerCase(Locale.ROOT), index));
  }

  private static CreateTable tableRequest(
      final TestNamespace ns, final DatabaseSchema schema, final int index) {
    final Outcome outcome = Outcome.of(index);
    final CreateTable request =
        new CreateTable()
            .withName(
                ns.prefix(
                    "%sScaleTable%06d".formatted(outcome.name().toLowerCase(Locale.ROOT), index)))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(COLUMNS);
    switch (outcome) {
      case NONE -> request.withCertification(certification(Outcome.GOLD.certification));
      case BRONZE -> request.withOwners(List.of(owner())).withDescription(DESCRIPTION);
      case SILVER -> request
          .withOwners(List.of(owner()))
          .withDescription(DESCRIPTION)
          .withTags(List.of(tag("Tier.Tier2")));
      case GOLD -> request
          .withOwners(List.of(owner()))
          .withDescription(DESCRIPTION)
          .withTags(List.of(tag("Tier.Tier1")));
    }
    return request;
  }

  private static EntityReference owner() {
    return SharedEntities.get().USER1_REF;
  }

  private static TagLabel tag(final String tagFqn) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL);
  }

  private static AssetCertification certification(final String tagFqn) {
    final long now = System.currentTimeMillis();
    return new AssetCertification()
        .withTagLabel(tag(tagFqn))
        .withAppliedDate(now)
        .withExpiryDate(now + Duration.ofDays(365).toMillis());
  }

  private static void awaitIndexed(final UUID schemaId, final long expected) {
    final String query =
        """
        {"query": {"term": {"databaseSchema.id": "%s"}}}""".formatted(schemaId);
    await("%d tables indexed".formatted(expected))
        .atMost(waitFor(expected))
        .pollInterval(Duration.ofSeconds(5))
        .until(() -> search.countMatching(tableIndex, query) >= expected);
  }

  /**
   * Waits until the workflow event consumer has handled every seed event, so its catch-up does not
   * compete with the timed run for the database.
   */
  private static void awaitSeedEventsConsumed(final OpenMetadataClient client, final long seeded) {
    final String path = "/v1/events/subscriptions/name/WorkflowEventConsumer/eventsRecord";
    await("workflow event consumer to handle the seed events")
        .atMost(waitFor(seeded))
        .pollInterval(Duration.ofSeconds(10))
        .ignoreExceptions()
        .until(
            () ->
                MAPPER
                        .readTree(
                            client
                                .getHttpClient()
                                .executeForString(
                                    HttpMethod.GET, path, null, RequestOptions.builder().build()))
                        .path("pendingEventsCount")
                        .asLong(-1)
                    == 0);
  }

  /** The Table certification workflow's graph, scoped to the seeded schema. */
  private static CreateWorkflowDefinition workflowRequest(final String name, final UUID schemaId)
      throws Exception {
    final String json =
        """
        {
          "name": "%1$s",
          "displayName": "%1$s",
          "description": "Periodic batch scale run",
          "trigger": {
            "type": "periodicBatchEntity",
            "config": {
              "entityTypes": ["table"],
              "schedule": {"scheduleTimeline": "None"},
              "batchSize": %2$d,
              "filters": {
                "table": "{\\"query\\":{\\"bool\\":{\\"filter\\":[{\\"term\\":{\\"databaseSchema.id\\":\\"%3$s\\"}}]}}}"
              }
            },
            "output": ["relatedEntity", "updatedBy"]
          },
          "nodes": [
            {"name": "start", "displayName": "start", "type": "startEvent", "subType": "startEvent"},
            {"name": "ownersAndDescription", "displayName": "ownersAndDescription",
             "type": "automatedTask", "subType": "checkEntityAttributesTask",
             "config": {"rules": "{\\"and\\":[{\\"!!\\":[{\\"var\\":\\"owners\\"}]},{\\"!!\\":[{\\"var\\":\\"description\\"}]}]}"},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"name": "isTier1OrTier2", "displayName": "isTier1OrTier2",
             "type": "automatedTask", "subType": "checkEntityAttributesTask",
             "config": {"rules": "{\\"and\\":[{\\"or\\":[{\\"some\\":[{\\"var\\":\\"tags\\"},{\\"==\\":[{\\"var\\":\\"tagFQN\\"},\\"Tier.Tier1\\"]}]},{\\"some\\":[{\\"var\\":\\"tags\\"},{\\"==\\":[{\\"var\\":\\"tagFQN\\"},\\"Tier.Tier2\\"]}]}]}]}"},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"name": "isTier1", "displayName": "isTier1",
             "type": "automatedTask", "subType": "checkEntityAttributesTask",
             "config": {"rules": "{\\"and\\":[{\\"some\\":[{\\"var\\":\\"tags\\"},{\\"==\\":[{\\"var\\":\\"tagFQN\\"},\\"Tier.Tier1\\"]}]}]}"},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"name": "setNone", "displayName": "setNone", "type": "automatedTask",
             "subType": "setEntityAttributeTask",
             "config": {"fieldName": "certification", "fieldValue": ""},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"name": "setBronze", "displayName": "setBronze", "type": "automatedTask",
             "subType": "setEntityAttributeTask",
             "config": {"fieldName": "certification", "fieldValue": "Certification.Bronze"},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"name": "setSilver", "displayName": "setSilver", "type": "automatedTask",
             "subType": "setEntityAttributeTask",
             "config": {"fieldName": "certification", "fieldValue": "Certification.Silver"},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"name": "setGold", "displayName": "setGold", "type": "automatedTask",
             "subType": "setEntityAttributeTask",
             "config": {"fieldName": "certification", "fieldValue": "Certification.Gold"},
             "inputNamespaceMap": {"relatedEntity": "global"}},
            {"name": "noneEnd", "displayName": "noneEnd", "type": "endEvent", "subType": "endEvent"},
            {"name": "bronzeEnd", "displayName": "bronzeEnd", "type": "endEvent", "subType": "endEvent"},
            {"name": "silverEnd", "displayName": "silverEnd", "type": "endEvent", "subType": "endEvent"},
            {"name": "goldEnd", "displayName": "goldEnd", "type": "endEvent", "subType": "endEvent"}
          ],
          "edges": [
            {"from": "start", "to": "ownersAndDescription"},
            {"from": "ownersAndDescription", "to": "setNone", "condition": "false"},
            {"from": "ownersAndDescription", "to": "isTier1OrTier2", "condition": "true"},
            {"from": "setNone", "to": "noneEnd"},
            {"from": "isTier1OrTier2", "to": "setBronze", "condition": "false"},
            {"from": "isTier1OrTier2", "to": "isTier1", "condition": "true"},
            {"from": "setBronze", "to": "bronzeEnd"},
            {"from": "isTier1", "to": "setSilver", "condition": "false"},
            {"from": "isTier1", "to": "setGold", "condition": "true"},
            {"from": "setSilver", "to": "silverEnd"},
            {"from": "setGold", "to": "goldEnd"}
          ],
          "config": {"storeStageStatus": false}
        }"""
            .formatted(name, BATCH_SIZE, schemaId);
    return MAPPER.readValue(json, CreateWorkflowDefinition.class);
  }

  private static void awaitDeployed(final OpenMetadataClient client, final String name) {
    await("workflow %s deployed".formatted(name))
        .atMost(Duration.ofMinutes(2))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () ->
                Boolean.TRUE.equals(
                    client.workflowDefinitions().getByName(name, "deployed").getDeployed()));
  }

  private static JsonNode awaitRunEnded(final OpenMetadataClient client, final String name) {
    return await("run of %s to end".formatted(name))
        .atMost(Duration.ofHours(4))
        .pollInterval(Duration.ofSeconds(5))
        .ignoreExceptions()
        .until(() -> onlyRun(client, name), run -> run != null && endedRun(run));
  }

  private static boolean endedRun(final JsonNode run) {
    return !"RUNNING".equals(run.path("status").asText());
  }

  private static JsonNode onlyRun(final OpenMetadataClient client, final String name)
      throws Exception {
    final String path =
        "/v1/governance/workflowInstances?workflowDefinitionName=%s&startTs=0&endTs=%d&limit=10"
            .formatted(name, System.currentTimeMillis());
    final JsonNode runs =
        MAPPER
            .readTree(
                client
                    .getHttpClient()
                    .executeForString(HttpMethod.GET, path, null, RequestOptions.builder().build()))
            .path("data");
    return runs.size() == 1 ? runs.get(0) : null;
  }

  /** Every outcome's tables carry its certification, counted once search has caught up. */
  private static void awaitEveryTableTookItsOutcome(final UUID schemaId, final int tableCount) {
    await("every table to carry its outcome's certification")
        .atMost(waitFor(tableCount))
        .pollInterval(Duration.ofSeconds(5))
        .until(
            () ->
                Arrays.stream(Outcome.values())
                    .allMatch(
                        outcome ->
                            countWithOutcome(schemaId, outcome) == outcome.countAmong(tableCount)));
  }

  private static long countWithOutcome(final UUID schemaId, final Outcome outcome) {
    final String certificationClause =
        outcome.certification == null
            ? """
              "must_not": [{"exists": {"field": "certification.tagLabel.tagFQN"}}]"""
            : """
              "filter": [{"term": {"certification.tagLabel.tagFQN": "%s"}}]"""
                .formatted(outcome.certification);
    final String query =
        """
        {"query": {"bool": {%s, "must": [{"term": {"databaseSchema.id": "%s"}}]}}}"""
            .formatted(certificationClause, schemaId);
    return search.countMatching(tableIndex, query);
  }

  /** Reads a spread of tables from the database, so the check does not rest on search alone. */
  private static void assertSampleTookItsOutcome(
      final OpenMetadataClient client, final List<String> tableFqns) {
    final int step = Math.max(1, tableFqns.size() / VERIFIED_SAMPLE);
    for (int i = 0; i < tableFqns.size(); i += step) {
      final Table table = client.tables().getByName(tableFqns.get(i), "certification");
      final String certification =
          Optional.ofNullable(table.getCertification())
              .map(AssetCertification::getTagLabel)
              .map(TagLabel::getTagFQN)
              .orElse(null);
      assertThat(certification).as(table.getName()).isEqualTo(Outcome.of(i).certification);
    }
  }

  private static Duration waitFor(final long entities) {
    final Duration scaled = Duration.ofMillis(entities * 30L);
    return scaled.compareTo(MIN_WAIT) > 0 ? scaled : MIN_WAIT;
  }

  private static void writeMetrics(final int tableCount, final long seedMs, final long elapsedMs)
      throws Exception {
    final Map<String, Object> metrics = new LinkedHashMap<>();
    metrics.put("label", LABEL);
    metrics.put("workload", "table-certification");
    metrics.put("tables", tableCount);
    metrics.put("batch_size", BATCH_SIZE);
    metrics.put("seed_and_index_ms", seedMs);
    metrics.put("run_ms", elapsedMs);
    metrics.put("tables_per_sec", tableCount * 1000.0 / Math.max(1L, elapsedMs));
    BenchmarkMetrics.write(metrics, "workflow-batch-scale-%s.json".formatted(LABEL));
  }
}
