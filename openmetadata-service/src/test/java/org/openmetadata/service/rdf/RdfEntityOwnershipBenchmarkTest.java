/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QuerySolution;
import org.apache.jena.query.ResultSet;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.type.AccessDetails;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.LifeCycle;
import org.openmetadata.schema.type.StatusType;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.rdf.translator.JsonLdTranslator;
import org.openmetadata.service.rdf.translator.ReferenceScope;

/**
 * Verifies 1-hop materialized {@code om:belongsToEntity} projection across OpenMetadata entity
 * types ({@link Table}, {@link DashboardDataModel}, {@link Pipeline}, {@link Topic}, {@link
 * GlossaryTerm}) and benchmarks 1-hop ownership resolution against {@code main}'s multi-branch
 * reverse property-path traversal.
 */
class RdfEntityOwnershipBenchmarkTest {

  private static final String BASE = "https://open-metadata.org/";
  private static final String OM = "https://open-metadata.org/ontology/";
  private static final String PREFIXES =
      "PREFIX om: <" + OM + ">\nPREFIX dqv: <http://www.w3.org/ns/dqv#>\n";

  private final JsonLdTranslator translator =
      new JsonLdTranslator(
          JsonUtils.getObjectMapper(), BASE, (entityType, fqns) -> Map.of(), ReferenceScope.ALL);

  @BeforeAll
  static void registerEntityTypes() {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("table", "table");
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent(
        "dashboarddatamodel", "dashboardDataModel");
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("pipeline", "pipeline");
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("topic", "topic");
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.putIfAbsent("glossaryterm", "glossaryTerm");
  }

  @Test
  void projectsDirectBelongsToEntityAcrossAllEntitySubResourceTypes() {
    final UUID tableId = UUID.randomUUID();
    final Table table = buildNestedTable(tableId, "orders", 0);
    final UUID modelId = UUID.randomUUID();
    final DashboardDataModel dataModel = buildDashboardDataModel(modelId, "orders_model", 0);
    final UUID pipelineId = UUID.randomUUID();
    final Pipeline pipeline = buildPipeline(pipelineId, "etl_orders", 0);
    final UUID topicId = UUID.randomUUID();
    final Topic topic = buildTopic(topicId, "orders_events", 0);
    final UUID termId = UUID.randomUUID();
    final GlossaryTerm term = buildGlossaryTerm(termId, "net_revenue", 0);

    final Model union = ModelFactory.createDefaultModel();
    try {
      for (EntityInterface<?> entity : List.of(table, dataModel, pipeline, topic, term)) {
        final Model m = translator.toRdf(entity);
        union.add(m);
        m.close();
      }

      final Property belongsToEntity = union.createProperty(OM, "belongsToEntity");

      // 1. Table: columns, 3-level nested struct column, constraint + constraint member,
      // extension + property, and lifecycle + access details.
      final Resource tableRes = union.createResource(BASE + "entity/table/" + tableId);
      assertTrue(
          union.contains(
              union.createResource(RdfUtils.columnUri(BASE, "svc.db.sch.orders.payload")),
              belongsToEntity,
              tableRes),
          "Table top-level column must carry 1-hop om:belongsToEntity");
      assertTrue(
          union.contains(
              union.createResource(
                  RdfUtils.columnUri(BASE, "svc.db.sch.orders.payload.customer.email")),
              belongsToEntity,
              tableRes),
          "Table deeply nested child column must carry 1-hop om:belongsToEntity");
      assertTrue(
          union.contains(
              union.createResource(BASE + "entity/table/" + tableId + "/constraint/PRIMARY_KEY/0"),
              belongsToEntity,
              tableRes),
          "TableConstraint must carry 1-hop om:belongsToEntity");
      assertTrue(
          union.contains(
              union.createResource(
                  BASE + "entity/table/" + tableId + "/constraint/PRIMARY_KEY/0/member/1"),
              belongsToEntity,
              tableRes),
          "ConstraintMember must carry 1-hop om:belongsToEntity to owning Table");
      assertTrue(
          union.contains(
              union.createResource(BASE + "extension/" + tableId + "/property/costCenter"),
              belongsToEntity,
              tableRes),
          "Table ExtensionProperty must carry 1-hop om:belongsToEntity");
      assertTrue(
          union.contains(
              union.createResource(BASE + "lifecycle/" + tableId + "/lifecycleAccessed"),
              belongsToEntity,
              tableRes),
          "Table AccessDetails must carry 1-hop om:belongsToEntity");

      // 2. DashboardDataModel: columns, nested child columns, and extension property.
      final Resource dmRes = union.createResource(BASE + "entity/dashboardDataModel/" + modelId);
      assertTrue(
          union.contains(
              union.createResource(
                  RdfUtils.columnUri(BASE, "looker.model.orders_model.metrics.net_sales")),
              belongsToEntity,
              dmRes),
          "DashboardDataModel nested column must carry 1-hop om:belongsToEntity");
      assertTrue(
          union.contains(
              union.createResource(BASE + "extension/" + modelId + "/property/ownerTeam"),
              belongsToEntity,
              dmRes),
          "DashboardDataModel ExtensionProperty must carry 1-hop om:belongsToEntity");

      // 3. Pipeline: PipelineExecution (prov:Activity), LifeCycle, ExtensionProperty.
      final Resource pipeRes = union.createResource(BASE + "entity/pipeline/" + pipelineId);
      assertTrue(
          union.listStatements(null, belongsToEntity, pipeRes).toList().stream()
              .anyMatch(st -> st.getSubject().getURI().contains("/run/")),
          "PipelineExecution must carry 1-hop om:belongsToEntity to Pipeline");
      assertTrue(
          union.contains(
              union.createResource(BASE + "extension/" + pipelineId + "/property/slaMinutes"),
              belongsToEntity,
              pipeRes),
          "Pipeline ExtensionProperty must carry 1-hop om:belongsToEntity");

      // 4. Topic: ExtensionProperty and LifeCycle AccessDetails.
      final Resource topicRes = union.createResource(BASE + "entity/topic/" + topicId);
      assertTrue(
          union.contains(
              union.createResource(BASE + "extension/" + topicId + "/property/retentionTier"),
              belongsToEntity,
              topicRes),
          "Topic ExtensionProperty must carry 1-hop om:belongsToEntity");
      assertTrue(
          union.contains(
              union.createResource(BASE + "lifecycle/" + topicId + "/lifecycleCreated"),
              belongsToEntity,
              topicRes),
          "Topic AccessDetails must carry 1-hop om:belongsToEntity");

      // 5. GlossaryTerm: ExtensionProperty.
      final Resource termRes = union.createResource(BASE + "entity/glossaryTerm/" + termId);
      assertTrue(
          union.contains(
              union.createResource(BASE + "extension/" + termId + "/property/stewardGroup"),
              belongsToEntity,
              termRes),
          "GlossaryTerm ExtensionProperty must carry 1-hop om:belongsToEntity");
    } finally {
      union.close();
    }
  }

  @Test
  void benchmarkMaterializedOneHopOwnershipAcrossEntityTypes() {
    final Model union = ModelFactory.createDefaultModel();
    final List<String> sampleNodes = new ArrayList<>();
    final int batchSize = 50; // 50 * 4 entity families = 200 entities

    try {
      for (int i = 0; i < batchSize; i++) {
        final UUID tableId = new UUID(0x1000L, i + 1L);
        final String tableName = "orders_" + i;
        addToModel(union, buildNestedTable(tableId, tableName, i));
        sampleNodes.add(
            RdfUtils.columnUri(BASE, "svc.db.sch." + tableName + ".payload.customer.email"));
        sampleNodes.add(BASE + "entity/table/" + tableId + "/constraint/PRIMARY_KEY/0");
        sampleNodes.add(BASE + "extension/" + tableId + "/property/costCenter");
        sampleNodes.add(BASE + "lifecycle/" + tableId + "/lifecycleAccessed");

        final UUID dmId = new UUID(0x2000L, i + 1L);
        final String dmName = "orders_model_" + i;
        addToModel(union, buildDashboardDataModel(dmId, dmName, i));
        sampleNodes.add(RdfUtils.columnUri(BASE, "looker.model." + dmName + ".metrics.net_sales"));
        sampleNodes.add(BASE + "extension/" + dmId + "/property/ownerTeam");

        final UUID pipeId = new UUID(0x3000L, i + 1L);
        addToModel(union, buildPipeline(pipeId, "etl_orders_" + i, i));
        sampleNodes.add(BASE + "extension/" + pipeId + "/property/slaMinutes");

        final UUID topicId = new UUID(0x4000L, i + 1L);
        addToModel(union, buildTopic(topicId, "orders_events_" + i, i));
        sampleNodes.add(BASE + "extension/" + topicId + "/property/retentionTier");
        sampleNodes.add(BASE + "lifecycle/" + topicId + "/lifecycleCreated");
      }

      // Warmup
      runPropertyPathLookup(union, sampleNodes);
      runDirectLookup(union, sampleNodes);

      final int rounds = 3;
      long legacyNs = 0L;
      Map<String, String> legacyOwners = Map.of();
      for (int r = 0; r < rounds; r++) {
        final long t0 = System.nanoTime();
        legacyOwners = runPropertyPathLookup(union, sampleNodes);
        legacyNs += System.nanoTime() - t0;
      }

      long directNs = 0L;
      Map<String, String> directOwners = Map.of();
      for (int r = 0; r < rounds; r++) {
        final long t0 = System.nanoTime();
        directOwners = runDirectLookup(union, sampleNodes);
        directNs += System.nanoTime() - t0;
      }

      final double legacyMs = legacyNs / 1_000_000.0;
      final double directMs = directNs / 1_000_000.0;
      final double speedup = legacyMs / Math.max(directMs, 0.01);

      System.out.printf(
          Locale.ROOT,
          """

          ========================================================================
            OPENMETADATA RDF BENCHMARK: 1-Hop om:belongsToEntity vs Property Paths
            Graph: %d multi-type entities, %,d triples, %d sub-resources x %d rounds
          ========================================================================
          | Lookup Strategy | Resolved Owners | Total Latency | Speedup |
          |---|---:|---:|---:|
          | main (multi-branch reverse property paths) | %d / %d | %.2f ms | 1.0x |
          | Improved (1-hop om:belongsToEntity) | %d / %d | %.2f ms | %.2fx |
          %n""",
          batchSize * 4,
          union.size(),
          sampleNodes.size(),
          rounds,
          legacyOwners.size(),
          sampleNodes.size(),
          legacyMs,
          directOwners.size(),
          sampleNodes.size(),
          directMs,
          speedup);

      assertEquals(sampleNodes.size(), legacyOwners.size());
      assertEquals(legacyOwners, directOwners, "1-hop lookup must return identical entity owners");
      // Timing is reported above for information only; do not gate the build on wall-clock results.
    } finally {
      union.close();
    }
  }

  private void addToModel(final Model target, final EntityInterface<?> entity) {
    final Model m = translator.toRdf(entity);
    target.add(m);
    m.close();
  }

  private static Map<String, String> runPropertyPathLookup(
      final Model model, final List<String> nodes) {
    final String values = nodes.stream().map(n -> "<" + n + ">").collect(Collectors.joining(" "));
    final String query =
        PREFIXES
            + """
            SELECT DISTINCT ?node ?entity WHERE {
              VALUES ?node { %s }
              { ?node ^om:hasChildColumn*/^om:hasColumn ?entity }
              UNION { ?node ^om:hasConstraint ?entity }
              UNION { ?node ^om:hasExtensionProperty?/^om:hasExtension ?entity }
              UNION { ?node (^om:lifecycleCreated|^om:lifecycleUpdated|^om:lifecycleAccessed)?/^om:hasLifeCycle ?entity }
              UNION { ?node ^om:hasExecution ?entity }
            }
            """
                .formatted(values);
    return executePairQuery(model, query);
  }

  private static Map<String, String> runDirectLookup(final Model model, final List<String> nodes) {
    final String values = nodes.stream().map(n -> "<" + n + ">").collect(Collectors.joining(" "));
    final String query =
        PREFIXES
            + """
            SELECT DISTINCT ?node ?entity WHERE {
              VALUES ?node { %s }
              ?node om:belongsToEntity ?entity .
            }
            """
                .formatted(values);
    return executePairQuery(model, query);
  }

  private static Map<String, String> executePairQuery(final Model model, final String query) {
    final Map<String, String> resolved = new LinkedHashMap<>();
    try (QueryExecution qe = QueryExecutionFactory.create(query, model)) {
      final ResultSet rs = qe.execSelect();
      while (rs.hasNext()) {
        final QuerySolution sol = rs.next();
        resolved.put(sol.getResource("node").getURI(), sol.getResource("entity").getURI());
      }
    }
    return resolved;
  }

  private static Table buildNestedTable(final UUID id, final String name, final int index) {
    final String tableFqn = "svc.db.sch." + name;
    final Column email =
        new Column()
            .withName("email")
            .withFullyQualifiedName(tableFqn + ".payload.customer.email")
            .withDataType(ColumnDataType.STRING)
            .withProfile(new ColumnProfile().withNullCount(3.0).withTimestamp(1734800000000L));
    final Column customer =
        new Column()
            .withName("customer")
            .withFullyQualifiedName(tableFqn + ".payload.customer")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(email));
    final Column payload =
        new Column()
            .withName("payload")
            .withFullyQualifiedName(tableFqn + ".payload")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(customer));
    final Column pk =
        new Column()
            .withName("id")
            .withFullyQualifiedName(tableFqn + ".id")
            .withDataType(ColumnDataType.BIGINT);
    return new Table()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(tableFqn)
        .withExtension(Map.of("costCenter", "finance_" + index))
        .withLifeCycle(
            new LifeCycle().withAccessed(new AccessDetails().withTimestamp(1734800000000L)))
        .withColumns(List.of(pk, payload))
        .withTableConstraints(
            List.of(
                new TableConstraint()
                    .withConstraintType(TableConstraint.ConstraintType.PRIMARY_KEY)
                    .withColumns(List.of("id"))));
  }

  private static DashboardDataModel buildDashboardDataModel(
      final UUID id, final String name, final int index) {
    final String fqn = "looker.model." + name;
    final Column netSales =
        new Column()
            .withName("net_sales")
            .withFullyQualifiedName(fqn + ".metrics.net_sales")
            .withDataType(ColumnDataType.DOUBLE);
    final Column metrics =
        new Column()
            .withName("metrics")
            .withFullyQualifiedName(fqn + ".metrics")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(netSales));
    return new DashboardDataModel()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(fqn)
        .withExtension(Map.of("ownerTeam", "analytics_" + index))
        .withColumns(List.of(metrics));
  }

  private static Pipeline buildPipeline(final UUID id, final String name, final int index) {
    return new Pipeline()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName("airflow." + name)
        .withExtension(Map.of("slaMinutes", 30 + index))
        .withPipelineStatus(
            new PipelineStatus()
                .withTimestamp(1734800000000L + index)
                .withExecutionStatus(StatusType.Successful));
  }

  private static Topic buildTopic(final UUID id, final String name, final int index) {
    return new Topic()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName("kafka." + name)
        .withExtension(Map.of("retentionTier", "hot_" + index))
        .withLifeCycle(
            new LifeCycle().withCreated(new AccessDetails().withTimestamp(1734800000000L)));
  }

  private static GlossaryTerm buildGlossaryTerm(final UUID id, final String name, final int index) {
    return new GlossaryTerm()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName("finance." + name)
        .withExtension(Map.of("stewardGroup", "revops_" + index));
  }
}
