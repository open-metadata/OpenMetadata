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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.jena.atlas.iterator.Iter;
import org.apache.jena.graph.Node;
import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.query.QueryFactory;
import org.apache.jena.query.ResultSetFormatter;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.sparql.core.DatasetGraph;
import org.apache.jena.sparql.core.DatasetGraphFactory;
import org.apache.jena.sparql.graph.GraphUnionRead;
import org.apache.jena.update.UpdateAction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.rdf.AgentSparqlErrorCode;
import org.openmetadata.schema.api.rdf.RdfProjectionState;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.agent.AgentSparqlException;
import org.openmetadata.service.rdf.agent.AgentSparqlResult;
import org.openmetadata.service.rdf.agent.AgentSparqlService;
import org.openmetadata.service.rdf.federation.SparqlFederationGuard;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.openmetadata.service.rdf.translator.JsonLdTranslator;
import org.openmetadata.service.rdf.translator.ReferenceScope;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** End-to-end lifecycle, rebuild preservation, PII masking, and RBAC read tests for graph/okf-signals. */
class RdfOkfSignalsLifecycleTest {
  private static final String BASE = "https://open-metadata.org/";
  private static final String OM = BASE + "ontology/";
  private static final String KNOWLEDGE_GRAPH = BASE + "graph/knowledge";
  private static final String OKF_GRAPH = BASE + "graph/okf-signals";
  private static final String INFERRED_PREFIX = BASE + "graph/inferred/";
  private static final UUID TABLE_ID = UUID.fromString("00000000-0000-0000-0000-000000000201");
  private static final String TABLE_FQN = "svc.db.schema.orders";

  private final Dataset servingDataset = DatasetFactory.create();
  private final Dataset buildDataset = DatasetFactory.create();

  @BeforeAll
  static void registerEntityTypes() {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", "table");
  }

  @AfterEach
  void closeDatasets() {
    servingDataset.close();
    buildDataset.close();
  }

  @Test
  void okfSignalsSurviveBlueGreenCopyAndInPlaceClearRestore() {
    final RdfRepository serving = datasetRepository(servingDataset, Map.of());
    final RdfRepository build = datasetRepository(buildDataset, Map.of());
    final Table table = sampleTable();

    serving.createOrUpdate(table);
    final Model servingOkf = servingDataset.getNamedModel(OKF_GRAPH);
    final Resource statusCol =
        servingOkf.createResource(RdfUtils.columnUri(BASE, TABLE_FQN + ".status"));
    servingOkf.add(
        statusCol, servingOkf.createProperty(OM, "derivedColumnDrift"), "Recompute exact ratio");

    // 1. Blue-green rebuild copies graph/okf-signals from serving to build dataset
    serving.copyOkfSignalsTo(build);
    final Model buildOkf = buildDataset.getNamedModel(OKF_GRAPH);
    assertEquals(
        50L,
        buildOkf
            .createResource(BASE + "entity/table/" + TABLE_ID)
            .getRequiredProperty(buildOkf.createProperty(OM, "rowCount"))
            .getLong());
    assertTrue(
        buildOkf.contains(
            statusCol, buildOkf.createProperty(OM, "derivedColumnDrift"), "Recompute exact ratio"),
        "blue-green copy must preserve external OKF triples alongside catalog-derived signals");

    // 2. In-place rebuild snapshots graph/okf-signals across CLEAR ALL and restores it cleanly
    final Model snapshot = serving.exportOkfSignalsGraphBestEffort();
    try {
      serving.clearAllAsMaintenance(Duration.ofSeconds(30));
      assertTrue(servingDataset.getNamedModel(OKF_GRAPH).isEmpty());
      serving.restoreOkfSignalsGraphBestEffort(snapshot);
    } finally {
      snapshot.close();
    }
    assertTrue(
        servingDataset
            .getNamedModel(OKF_GRAPH)
            .contains(
                statusCol,
                servingOkf.createProperty(OM, "derivedColumnDrift"),
                "Recompute exact ratio"));
    assertEquals(
        "'PAID', 'OPEN'",
        servingDataset
            .getNamedModel(OKF_GRAPH)
            .createResource(RdfUtils.columnUri(BASE, TABLE_FQN + ".status"))
            .getRequiredProperty(servingOkf.createProperty(OM, "profileTopValues"))
            .getString());
  }

  @Test
  void okfSignalsGraphIsTrackedAsAssertedAndVisibleToNamedAndDefaultQueries() {
    final DatasetGraph dsg = DatasetGraphFactory.createGeneral();
    final AssertedOnlyQueries asserted =
        new AssertedOnlyQueries(
            () -> Iter.toList(Iter.map(dsg.listGraphNodes(), Node::getURI)),
            () -> INFERRED_PREFIX,
            Duration.ofMinutes(1));
    final RdfStorageInterface delegate = mock(RdfStorageInterface.class);
    doAnswer(
            call -> {
              UpdateAction.parseExecute(
                  call.getArgument(0, String.class), DatasetFactory.wrap(dsg));
              return null;
            })
        .when(delegate)
        .executeSparqlUpdate(anyString());
    final AssertedGraphTrackingRdfStorage tracking =
        new AssertedGraphTrackingRdfStorage(delegate, asserted, KNOWLEDGE_GRAPH);

    // Prime the asserted graph list before graph/okf-signals exists
    tracking.executeSparqlUpdate(
        "INSERT DATA { GRAPH <"
            + KNOWLEDGE_GRAPH
            + "> { <"
            + BASE
            + "entity/table/"
            + TABLE_ID
            + "> <"
            + OM
            + "fullyQualifiedName> \""
            + TABLE_FQN
            + "\" } }");
    asserted.restrict("ASK { ?s ?p ?o }");

    // Writing into graph/okf-signals invalidates the cached graph list and exposes it immediately
    tracking.executeSparqlUpdate(
        "INSERT DATA { GRAPH <"
            + OKF_GRAPH
            + "> { <"
            + RdfUtils.columnUri(BASE, TABLE_FQN + ".status")
            + "> <"
            + OM
            + "profileTopValues> \"'PAID', 'OPEN'\" } }");

    final String restrictedDefault =
        asserted.restrict(
            "PREFIX om: <" + OM + "> SELECT ?c ?v WHERE { ?c om:profileTopValues ?v }");
    final String restrictedNamed =
        asserted.restrict(
            "PREFIX om: <"
                + OM
                + "> SELECT ?c ?v WHERE { GRAPH <"
                + OKF_GRAPH
                + "> { ?c om:profileTopValues ?v } }");

    assertTrue(restrictedDefault.contains("<" + OKF_GRAPH + ">"));
    assertTrue(restrictedNamed.contains("FROM NAMED <" + OKF_GRAPH + ">"));
    assertTrue(
        askAgainstUnionView(
            dsg, asserted.restrict("ASK { ?c <" + OM + "profileTopValues> \"'PAID', 'OPEN'\" }")));
    assertTrue(
        askAgainstUnionView(
            dsg,
            asserted.restrict(
                "ASK { GRAPH <"
                    + OKF_GRAPH
                    + "> { ?c <"
                    + OM
                    + "profileTopValues> \"'PAID', 'OPEN'\" } }")));
  }

  @Test
  void agentSparqlAndRawSparqlEnforceAccessScopeForOkfQueries() {
    final SubjectContext nonAdmin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("analyst").withIsAdmin(false), null);
    final AccessScope userScope = AccessScope.forUser(nonAdmin);

    // 1. AgentSparqlService executes union-default-graph OKF query with caller AccessScope
    final RdfRepository mockRepo = mock(RdfRepository.class);
    final AtomicReference<AccessScope> capturedScope = new AtomicReference<>();
    when(mockRepo.getConfig()).thenReturn(new RdfConfiguration());
    when(mockRepo.executeAssertedSparqlQuery(
            anyString(), eq("application/sparql-results+json"), any(AccessScope.class)))
        .thenAnswer(
            call -> {
              capturedScope.set(call.getArgument(2, AccessScope.class));
              return """
                  {"head":{"vars":["c","v"]},
                   "results":{"bindings":[{
                     "c":{"type":"uri","value":"https://open-metadata.org/entity/column/svc.db.schema.orders.status"},
                     "v":{"type":"literal","value":"'PAID', 'OPEN'"}}]}}
                  """;
            });
    final AgentSparqlService agentService =
        AgentSparqlService.forRepository(() -> mockRepo, () -> RdfProjectionState.READY);

    final AgentSparqlResult agentResult =
        agentService.execute(
            "analyst",
            "PREFIX om: <" + OM + "> SELECT ?c ?v WHERE { ?c om:profileTopValues ?v } LIMIT 10",
            userScope);
    assertEquals(1, agentResult.rowCount());
    assertEquals(userScope, capturedScope.get());

    // AgentSparqlService still forbids explicit GRAPH clauses per
    // ADR:2026-09-16-agent-sparql-execution
    final AgentSparqlException rejected =
        assertThrows(
            AgentSparqlException.class,
            () ->
                agentService.execute(
                    "analyst",
                    "PREFIX om: <"
                        + OM
                        + "> SELECT ?c ?v WHERE { GRAPH <"
                        + OKF_GRAPH
                        + "> { ?c om:profileTopValues ?v } }",
                    userScope));
    assertEquals(AgentSparqlErrorCode.GRAPH_SELECTION_NOT_ALLOWED, rejected.getCode());

    // 2. RdfSparqlService (/v1/rdf/sparql) allows GRAPH <okf-signals> and fails closed for
    // non-admin
    // when storage does not advertise Policy AST pushdown
    try (MockedStatic<PolicyEnforcement> enforced =
        PolicyEnforcementStubs.enforcing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH)) {
      final RdfRepository failClosedRepo = datasetRepository(servingDataset, Map.of());
      final RdfSparqlService sparqlService =
          new RdfSparqlService(failClosedRepo, new SparqlFederationGuard(null));
      final String okfNamedQuery =
          "PREFIX om: <"
              + OM
              + "> SELECT ?c ?v WHERE { GRAPH <"
              + OKF_GRAPH
              + "> { ?c om:profileTopValues ?v } }";
      assertThrows(
          RdfPolicyFilterUnavailableException.class,
          () -> sparqlService.query(okfNamedQuery, "json", "none", userScope));
    }
  }

  @Test
  void maskedSampleDataStripsPiiColumnsAndDeleteRemovesOkfSignals() {
    final Table table = sampleTable();
    final Column email =
        new Column()
            .withName("email")
            .withFullyQualifiedName(TABLE_FQN + ".email")
            .withDataType(ColumnDataType.VARCHAR);
    table.withColumns(List.of(table.getColumns().getFirst(), email));
    final TableData rawSample =
        new TableData()
            .withColumns(List.of("status", "email"))
            .withRows(List.of(List.of("N/A", "alice@example.com")));
    final TableData masked =
        RdfQualityEvidence.stripSensitiveSampleColumns(
            table,
            rawSample,
            Map.of(TABLE_FQN + ".email", List.of(new TagLabel().withTagFQN("PII.Sensitive"))));

    final RdfRepository repo = datasetRepository(servingDataset, Map.of(TABLE_ID, masked));
    repo.createOrUpdate(table);

    final Model okfModel = servingDataset.getNamedModel(OKF_GRAPH);
    assertEquals(
        "N/A",
        okfModel
            .createResource(RdfUtils.columnUri(BASE, TABLE_FQN + ".status"))
            .getRequiredProperty(okfModel.createProperty(OM, "sentinelValues"))
            .getString());
    assertFalse(
        okfModel.contains(
            okfModel.createResource(RdfUtils.columnUri(BASE, TABLE_FQN + ".email")),
            okfModel.createProperty(OM, "profileSampleValues")),
        "PII.Sensitive columns must not leak sample values into graph/okf-signals");

    repo.delete(
        new EntityReference()
            .withType(Entity.TABLE)
            .withId(TABLE_ID)
            .withFullyQualifiedName(TABLE_FQN));
    assertTrue(okfModel.isEmpty(), "deleting a table must clear its OKF signals");
  }

  private static Table sampleTable() {
    return new Table()
        .withId(TABLE_ID)
        .withName("orders")
        .withFullyQualifiedName(TABLE_FQN)
        .withProfile(new TableProfile().withRowCount(50.0))
        .withColumns(
            List.of(
                new Column()
                    .withName("status")
                    .withFullyQualifiedName(TABLE_FQN + ".status")
                    .withDataType(ColumnDataType.VARCHAR)
                    .withProfile(
                        new ColumnProfile()
                            .withName("status")
                            .withDistinctCount(2.0)
                            .withCardinalityDistribution(
                                new CardinalityDistribution()
                                    .withCategories(List.of("PAID", "OPEN"))
                                    .withCounts(List.of(30, 20))))));
  }

  private RdfRepository datasetRepository(
      final Dataset dataset, final Map<UUID, TableData> sampleDataByTable) {
    final RdfStorageInterface storage = mock(RdfStorageInterface.class);
    doAnswer(
            call -> {
              dataset.getNamedModel(KNOWLEDGE_GRAPH).add(call.getArgument(2, Model.class));
              return null;
            })
        .when(storage)
        .storeEntity(anyString(), any(UUID.class), any(Model.class));
    doAnswer(
            call -> {
              UpdateAction.parseExecute(call.getArgument(0, String.class), dataset);
              return null;
            })
        .when(storage)
        .executeSparqlUpdate(anyString());
    doAnswer(
            call -> {
              UpdateAction.parseExecute(call.getArgument(0, String.class), dataset);
              return null;
            })
        .when(storage)
        .executeMaintenanceUpdate(anyString(), any(Duration.class));
    doAnswer(
            call ->
                runQuery(
                    dataset, call.getArgument(0, String.class), call.getArgument(1, String.class)))
        .when(storage)
        .executeSparqlQuery(anyString(), anyString());
    when(storage.executeSparqlQuery(anyString(), anyString(), any(AccessScope.class)))
        .thenCallRealMethod();
    final JsonLdTranslator translator =
        new JsonLdTranslator(
            JsonUtils.getObjectMapper(), BASE, (type, fqns) -> Map.of(), ReferenceScope.ALL);
    return new RdfRepository(
        new RdfConfiguration().withEnabled(true).withBaseUri(URI.create(BASE)),
        storage,
        translator,
        () -> null,
        new RdfProjectionLoaders(
            null, null, null, null, null, null, null, tableFqn -> {}, tables -> sampleDataByTable));
  }

  private static String runQuery(final Dataset dataset, final String sparql, final String format) {
    final Query parsed = QueryFactory.create(sparql);
    final String output;
    try (QueryExecution execution = QueryExecutionFactory.create(parsed, dataset)) {
      if (parsed.isConstructType()) {
        final StringWriter writer = new StringWriter();
        execution.execConstruct().write(writer, "N-TRIPLES");
        output = writer.toString();
      } else {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        ResultSetFormatter.outputAsJSON(out, execution.execSelect());
        output = out.toString(StandardCharsets.UTF_8);
      }
    }
    return output;
  }

  private static boolean askAgainstUnionView(final DatasetGraph dsg, final String query) {
    final DatasetGraph view = DatasetGraphFactory.createGeneral(new GraphUnionRead(dsg));
    dsg.listGraphNodes().forEachRemaining(name -> view.addGraph(name, dsg.getGraph(name)));
    try (QueryExecution execution =
        QueryExecutionFactory.create(query, DatasetFactory.wrap(view))) {
      return execution.execAsk();
    }
  }
}
