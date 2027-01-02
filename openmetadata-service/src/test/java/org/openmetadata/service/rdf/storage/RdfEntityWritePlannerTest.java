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

package org.openmetadata.service.rdf.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.query.Dataset;
import org.apache.jena.query.DatasetFactory;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.query.QueryExecutionFactory;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFList;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.update.UpdateAction;
import org.apache.jena.vocabulary.RDF;
import org.apache.jena.vocabulary.RDFS;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.Severity;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.tests.type.TestResultValue;
import org.openmetadata.schema.type.AccessDetails;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LifeCycle;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableConstraint.ConstraintType;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.topic.CleanupPolicy;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.RdfUtils;
import org.openmetadata.service.rdf.storage.RdfStorageInterface.EntityWriteRequest;
import org.openmetadata.service.rdf.translator.JsonLdTranslator;
import org.openmetadata.service.rdf.translator.ReferenceScope;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Runs the planned updates against an in-memory dataset with Jena's own SPARQL engine. Every
 * sequence of versions is also written through the full replacement, the write the planner
 * replaces, and both must leave the same graph.
 */
class RdfEntityWritePlannerTest {
  private static final String BASE = "https://open-metadata.org/";
  private static final String OM = BASE + "ontology/";
  private static final String GRAPH = BASE + "graph/knowledge";
  private static final String TABLE_FQN = "service.db.schema.orders";
  private static final UUID TABLE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  private static final String TABLE_URI = BASE + "entity/table/" + TABLE_ID;
  private static final UUID TOPIC_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
  private static final String TOPIC_URI = BASE + "entity/topic/" + TOPIC_ID;
  private static final String CLEANUP_POLICY = OM + "hasCleanupPolicy";
  private static final UUID TEST_CASE_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d3");
  private static final String TEST_CASE_URI = BASE + "entity/testCase/" + TEST_CASE_ID;

  private final JsonLdTranslator translator =
      new JsonLdTranslator(
          JsonUtils.getObjectMapper(),
          BASE,
          (type, fqns) ->
              Entity.TABLE.equals(type) && fqns.contains(TABLE_FQN)
                  ? Map.of(TABLE_FQN, TABLE_ID)
                  : Map.of(),
          ReferenceScope.ALL);
  private final Store diff = new Store();
  private final Store replace = new Store();

  @BeforeAll
  static void registerEntityTypes() {
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("aiskill", Entity.AI_SKILL);
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("table", "table");
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("topic", "topic");
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("testcase", "testCase");
    EntityInterface.CANONICAL_ENTITY_NAME_MAP.put("glossaryterm", Entity.GLOSSARY_TERM);
  }

  @AfterEach
  void close() {
    diff.close();
    replace.close();
  }

  @Test
  void anUnchangedProjectionSendsNothing() {
    final Table table = table(List.of(column("id"), column("amount")));
    final RdfEntityWriteResult first = diff.write(TABLE_URI, translator.toRdf(table));
    assertEquals(RdfEntityWriteResult.Outcome.CHANGED_TRIPLES, first.outcome());
    assertFalse(diff.updates.getFirst().contains("DELETE"), "a new entity only inserts");

    assertEquals(RdfEntityWriteResult.UNCHANGED, diff.write(TABLE_URI, translator.toRdf(table)));
    assertEquals(1, diff.updates.size(), "the unchanged write must not reach the store");
  }

  @Test
  void aSmallEditSendsOnlyTheTriplesThatDiffer() {
    final Table table = table(List.of(column("id"), column("amount"), column("placed_at")));
    final Model before = translator.toRdf(table);
    diff.write(TABLE_URI, before);
    table.setDescription("Orders placed online");
    final Model after = translator.toRdf(table);

    final RdfEntityWriteResult result = diff.write(TABLE_URI, after);

    assertEquals(
        RdfEntityWriteResult.changedTriples(
            before.difference(after).size(), after.difference(before).size()),
        result);
    assertTrue(result.deletedTriples() + result.insertedTriples() < after.size() / 4);
    assertFalse(diff.updates.getLast().contains("WHERE"), diff.updates.getLast());
    assertTrue(diff.graph().containsAll(after));
  }

  @Test
  void aRewrittenLifeCycleKeepsOnlyItsLatestTimes() {
    final UUID userId = UUID.randomUUID();
    final Resource user = ResourceFactory.createResource(BASE + "entity/user/" + userId);
    for (Store store : List.of(diff, replace)) {
      seedRelationships(store);
      store.graph().add(user, RDFS.label, "alice");
    }
    // Created stays put; updated and accessed move a day on the second write.
    for (long moved : List.of(0L, 86_400_000L)) {
      final LifeCycle lifeCycle =
          new LifeCycle()
              .withCreated(new AccessDetails().withTimestamp(1705314600000L))
              .withUpdated(
                  new AccessDetails()
                      .withTimestamp(1705759200000L + moved)
                      .withAccessedBy(new EntityReference().withId(userId).withType(Entity.USER)))
              .withAccessed(new AccessDetails().withTimestamp(1705932000000L + moved));
      writeBoth(TABLE_URI, table(List.of()).withLifeCycle(lifeCycle));
    }

    assertSameGraph();
    for (Model graph : List.of(diff.graph(), replace.graph())) {
      assertEquals(
          List.of("2024-01-15T10:30:00Z", "2024-01-21T14:00:00Z", "2024-01-23T14:00:00Z"),
          accessTimes(graph));
      assertTrue(graph.contains(user, RDFS.label, "alice"));
      assertRelationshipsSurvive(graph);
    }
  }

  @Test
  void aWriteReplacesALifeCycleStoredUnderItsOldName() {
    // The old name dropped the id's leading digits and could hold every time ever written.
    final Resource oldLifeCycle =
        ResourceFactory.createResource(
            BASE + "lifecycle/" + ResourceFactory.createResource(TABLE_URI).getLocalName());
    final Resource oldUpdated =
        ResourceFactory.createResource(oldLifeCycle.getURI() + "/lifecycleUpdated");
    final Table table = table(List.of(column("id"), column("amount"), column("placed_at")));
    writeBoth(TABLE_URI, table);
    for (Store store : List.of(diff, replace)) {
      seedOldLifeCycle(store.graph(), oldLifeCycle, oldUpdated);
    }

    writeBoth(
        TABLE_URI,
        table.withLifeCycle(
            new LifeCycle().withUpdated(new AccessDetails().withTimestamp(1705845600000L))));

    assertFalse(diff.updates.getLast().contains("WHERE"), "the write sent only the difference");
    for (Model graph : List.of(diff.graph(), replace.graph())) {
      assertEquals(
          List.of(graph.createResource(BASE + "lifecycle/" + TABLE_ID)),
          graph
              .listObjectsOfProperty(
                  graph.createResource(TABLE_URI), graph.createProperty(OM + "hasLifeCycle"))
              .toList());
      assertFalse(graph.contains(oldLifeCycle, null, (RDFNode) null));
      assertFalse(graph.contains(oldUpdated, null, (RDFNode) null));
      assertEquals(List.of("2024-01-21T14:00:00Z"), accessTimes(graph));
    }
  }

  private static void seedOldLifeCycle(
      final Model graph, final Resource lifeCycle, final Resource updated) {
    graph.add(
        graph.createResource(TABLE_URI), graph.createProperty(OM + "hasLifeCycle"), lifeCycle);
    graph.add(lifeCycle, RDF.type, graph.createResource(OM + "LifeCycle"));
    graph.add(lifeCycle, graph.createProperty(OM + "lifecycleUpdated"), updated);
    for (String millis : List.of("1705600000000", "1705700000000")) {
      graph.add(
          updated,
          graph.createProperty(OM + "accessTimestamp"),
          graph.createTypedLiteral(millis, XSDDatatype.XSDdateTime));
    }
  }

  private static List<String> accessTimes(final Model graph) {
    return graph
        .listObjectsOfProperty(graph.createProperty(OM + "accessTimestamp"))
        .mapWith(time -> time.asLiteral().getLexicalForm())
        .toList()
        .stream()
        .sorted()
        .toList();
  }

  @Test
  void successiveVersionsEndInTheGraphAFullReplacementLeaves() {
    final Table table = table(List.of());
    seedRelationships(diff);
    seedRelationships(replace);
    for (Table version : versionsOf(table)) {
      writeBoth(TABLE_URI, version);
      assertSameGraph();
      assertRelationshipsSurvive(diff.graph());
    }
  }

  @Test
  void literalsTheStoreReturnsInCanonicalFormCountAsUnchanged() {
    final Table table = table(List.of(column("id"))).withUpdatedAt(1_700_000_000_120L);
    table.setVersion(0.1);
    diff.write(TABLE_URI, translator.toRdf(table));
    rewriteStoredLexicalForm(
        "http://purl.org/dc/terms/modified", XSDDatatype.XSDdateTime, "2023-11-14T22:13:20.12Z");
    rewriteStoredLexicalForm("http://www.w3.org/ns/dcat#version", XSDDatatype.XSDdouble, "0.10");

    assertEquals(RdfEntityWriteResult.UNCHANGED, diff.write(TABLE_URI, translator.toRdf(table)));
  }

  @Test
  void listCellsAreNamedAndLeaveWithTheirList() {
    final Topic topic = topic(List.of(CleanupPolicy.DELETE, CleanupPolicy.COMPACT));
    final Model projection = translator.toRdf(topic);
    assertFalse(RdfEntityWritePlanner.hasBlankNode(projection.getGraph()));
    final RDFNode head =
        projection.getProperty(projection.createResource(TOPIC_URI), cleanupPolicy()).getObject();
    assertEquals(
        List.of("delete", "compact"),
        head.as(RDFList.class).iterator().mapWith(item -> item.asLiteral().getString()).toList());

    writeBoth(TOPIC_URI, topic);
    assertEquals(2, listCells(diff.graph()));
    writeBoth(TOPIC_URI, topic.withCleanupPolicies(List.of(CleanupPolicy.COMPACT)));
    assertSameGraph();
    assertEquals(1, listCells(diff.graph()));
    writeBoth(TOPIC_URI, topic.withCleanupPolicies(List.of()));
    assertSameGraph();
    assertTrue(
        diff.graph().contains(diff.graph().createResource(TOPIC_URI), cleanupPolicy(), RDF.nil));
    writeBoth(TOPIC_URI, topic.withCleanupPolicies(null));
    assertSameGraph();
    assertEquals(0, listCells(diff.graph()));
    assertFalse(diff.graph().contains(diff.graph().createResource(TOPIC_URI), cleanupPolicy()));
  }

  @Test
  void aListWrittenWithBlankCellsIsReplacedWithTheCellsItHeld() {
    final Topic topic = topic(List.of(CleanupPolicy.DELETE));
    final Model projection = translator.toRdf(topic);
    final Model stored = diff.graph();
    final Resource entity = stored.createResource(TOPIC_URI);
    stored.add(projection);
    stored.removeAll(entity, cleanupPolicy(), null);
    stored.removeAll(null, RDF.first, null);
    stored.removeAll(null, RDF.rest, null);
    final RDFList attached = stored.createList(stored.createLiteral("delete"));
    stored.add(entity, cleanupPolicy(), attached);
    final RDFList orphan = stored.createList(stored.createLiteral("compact"));

    final RdfEntityWriteResult result = diff.write(TOPIC_URI, projection);

    assertEquals(RdfEntityWriteResult.REPLACED, result);
    assertFalse(stored.contains(attached, RDF.first));
    assertFalse(stored.contains(entity, cleanupPolicy(), attached));
    assertTrue(stored.containsAll(projection));
    assertTrue(
        stored.contains(orphan, RDF.first),
        "cells an earlier rewrite left attached to nothing are a recreate reindex's to remove");
  }

  @Test
  void aReplacementNeitherReadsNorTrustsTheStore() {
    final Table table = table(List.of(column("id")));
    diff.write(TABLE_URI, translator.toRdf(table));
    final int reads = diff.reads.get();

    final RdfEntityWriteResult result =
        diff.write(TABLE_URI, translator.toRdf(table), RdfEntityWriteStrategy.REPLACE);

    assertEquals(RdfEntityWriteResult.REPLACED, result);
    assertEquals(reads, diff.reads.get());
    assertTrue(diff.graph().containsAll(translator.toRdf(table)));
  }

  @Test
  void aDifferenceLargerThanTheProjectionIsSentAsAReplacement() {
    final List<Column> columns = new ArrayList<>();
    for (int index = 0; index < 12; index++) {
      columns.add(column("column_" + index));
    }
    final Table table = table(columns);
    writeBoth(TABLE_URI, table);

    final RdfEntityWriteResult result =
        writeBoth(TABLE_URI, renamedTable(table, "service.db.schema.orders_v2"));

    assertEquals(RdfEntityWriteResult.REPLACED, result);
    assertSameGraph();
  }

  @Test
  void aProjectionWithABlankNodeIsReplacedWithoutReading() {
    final Model projection = ModelFactory.createDefaultModel();
    projection
        .createResource(TABLE_URI)
        .addProperty(RDFS.label, "orders")
        .addProperty(projection.createProperty(OM + "detail"), projection.createResource());

    assertEquals(RdfEntityWriteResult.REPLACED, diff.write(TABLE_URI, projection));
    assertEquals(0, diff.reads.get());
  }

  @Test
  void factsOutsideTheScopeAreCheckedInBoundedReads() {
    final Model projection = ModelFactory.createDefaultModel();
    projection.createResource(TABLE_URI).addProperty(RDFS.label, "orders");
    final int shared = RdfEntityWritePlanner.EXISTENCE_CHECK_CHUNK * 2 + 1;
    for (int index = 0; index < shared; index++) {
      projection.createResource("urn:shared:" + index).addProperty(RDFS.label, "label " + index);
    }

    // A changed write reads its scope and three chunks, then the same again to check what it left.
    diff.write(TABLE_URI, projection);
    assertEquals(8, diff.reads.get());
    assertEquals(RdfEntityWriteResult.UNCHANGED, diff.write(TABLE_URI, projection));
    assertEquals(12, diff.reads.get());
  }

  /**
   * A write already queued for TDB2's writer when the difference was read, such as a reindex chunk
   * OpenMetadata stopped waiting for or a request from a server that died, commits between the read
   * and the update. The update alone would leave that write's description next to the new one.
   */
  @Test
  void aWriteThatCommitsBetweenTheReadAndTheUpdateIsReplacedAway() {
    final Table table = table(List.of(column("id"), column("amount")));
    writeBoth(TABLE_URI, table.withDescription("old"));
    final String queuedAhead =
        JenaFusekiStorage.buildEntityUpsertUpdate(
            TABLE_URI, translator.toRdf(copy(table).withDescription("middle")));
    diff.commitAfterNextRead(queuedAhead);

    final RdfEntityWriteResult result = writeBoth(TABLE_URI, table.withDescription("latest"));

    assertEquals(RdfEntityWriteResult.CORRECTED, result);
    assertSameGraph();
  }

  @Test
  void aChangedWriteNobodyInterferedWithIsNotReplaced() {
    final Table table = table(List.of(column("id"), column("amount")));
    writeBoth(TABLE_URI, table.withDescription("old"));

    final RdfEntityWriteResult result = writeBoth(TABLE_URI, table.withDescription("latest"));

    assertEquals(RdfEntityWriteResult.Outcome.CHANGED_TRIPLES, result.outcome());
    assertEquals(2, diff.updates.size(), "only the first write and the difference were sent");
  }

  @Test
  void reprojectingAGlossaryTermKeepsTheFqnItsAssetsAreMatchedOn() {
    final UUID termId = UUID.fromString("00000000-0000-0000-0000-0000000000e4");
    final String termFqn = "Sales.Customer Data";
    final String termUri = BASE + "entity/glossaryTerm/" + termId;
    final JsonLdTranslator resolving =
        new JsonLdTranslator(
            JsonUtils.getObjectMapper(),
            BASE,
            (type, fqns) ->
                Entity.GLOSSARY_TERM.equals(type) && fqns.contains(termFqn)
                    ? Map.of(termFqn, termId)
                    : Map.of(),
            ReferenceScope.ALL);
    final GlossaryTerm term =
        new GlossaryTerm()
            .withId(termId)
            .withName("Customer Data")
            .withFullyQualifiedName(termFqn)
            .withDescription("Customer records");
    diff.write(termUri, resolving.toRdf(term));
    final TagLabel label =
        new TagLabel()
            .withTagFQN(termFqn)
            .withName("Customer Data")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    diff.write(TABLE_URI, resolving.toRdf(table(List.of(column("id"))).withTags(List.of(label))));
    final Model graph = diff.graph();
    final Resource termResource = graph.createResource(termUri);
    final Property tagFqn = graph.createProperty(OM + "tagFQN");
    assertTrue(graph.contains(termResource, tagFqn, termFqn));

    diff.write(termUri, resolving.toRdf(term.withDescription("Customer master records")));

    assertTrue(
        diff.graph().contains(termResource, tagFqn, termFqn),
        "the term's own write must keep the FQN its assets' projections state on it");
    assertTrue(
        diff.graph()
            .contains(
                graph.createResource(TABLE_URI),
                graph.createProperty(OM + "hasGlossaryTerm"),
                termResource));
  }

  @Test
  void correctedProfilesReplaceValuesOnTheTableAndNestedColumns() {
    final Column nested =
        child("customer.address", "zip")
            .withProfile(new ColumnProfile().withTimestamp(1000L).withNullCount(12.0));
    final Table table =
        table(
                List.of(
                    column("customer")
                        .withChildren(
                            List.of(child("customer", "address").withChildren(List.of(nested))))))
            .withProfile(new TableProfile().withTimestamp(1000L).withRowCount(100.0));
    writeBoth(TABLE_URI, table);

    table.getProfile().setRowCount(101.0);
    nested.getProfile().setNullCount(0.0);
    final RdfEntityWriteResult result = writeBoth(TABLE_URI, table);

    assertEquals(RdfEntityWriteResult.Outcome.CHANGED_TRIPLES, result.outcome());
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table)));

    table.getProfile().setTimestamp(2000L);
    nested.getProfile().setTimestamp(2000L);
    writeBoth(TABLE_URI, table);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table)));

    table.setColumns(List.of());
    writeBoth(TABLE_URI, table);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table)));
  }

  @Test
  void removingProfilesRemovesTheirLinksAndMeasurements() {
    final Column column = column("id").withProfile(new ColumnProfile().withNullCount(2.0));
    final Table table = table(List.of(column)).withProfile(new TableProfile().withRowCount(100.0));
    writeBoth(TABLE_URI, table);

    table.setProfile(null);
    column.setProfile(null);
    writeBoth(TABLE_URI, table);

    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table)));
  }

  @Test
  void aNewerTestResultReplacesTheOlderOneAndDeletingTheTestCaseRemovesIt() {
    final Table table = table(List.of(column("amount")));
    final Model tableProjection = translator.toRdf(table);
    writeBoth(TABLE_URI, table);
    final TestCase testCase =
        new TestCase()
            .withId(TEST_CASE_ID)
            .withName("amount_positive")
            .withFullyQualifiedName(TABLE_FQN + ".amount.amount_positive")
            .withEntityLink("<#E::table::" + TABLE_FQN + "::columns::amount>")
            .withEntityFQN(TABLE_FQN + ".amount")
            .withTestCaseResult(testResult(1000L, TestCaseStatus.Failed, "-3", "9"))
            .withIncidentStatus(
                new TestCaseResolutionStatus()
                    .withTimestamp(1000L)
                    .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New)
                    .withSeverity(Severity.Severity1));
    writeBoth(TEST_CASE_URI, testCase);

    testCase.setTestCaseResult(testResult(2000L, TestCaseStatus.Success, "0"));
    testCase.setIncidentStatus(null);
    writeBoth(TEST_CASE_URI, testCase);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(testCase).union(tableProjection)));

    testCase.setTestCaseResult(null);
    writeBoth(TEST_CASE_URI, testCase);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(testCase).union(tableProjection)));

    testCase.setTestCaseResult(testResult(3000L, TestCaseStatus.Aborted, "1"));
    writeBoth(TEST_CASE_URI, testCase);
    assertTrue(
        diff.graph()
            .contains(
                diff.graph().createResource(TEST_CASE_URI),
                diff.graph().createProperty(OM, "testsEntity"),
                diff.graph().createResource(TABLE_URI)));
    UpdateAction.parseExecute(RdfRepository.buildEntityDeleteUpdate(TEST_CASE_URI), diff.dataset);
    assertTrue(
        diff.graph().isIsomorphicWith(tableProjection),
        () -> diff.graph().listStatements().toList().toString());
  }

  private static TestCaseResult testResult(
      final long timestamp, final TestCaseStatus status, final String... observed) {
    final List<TestResultValue> values = new ArrayList<>();
    for (String value : observed) {
      values.add(new TestResultValue().withName("value" + values.size()).withValue(value));
    }
    return new TestCaseResult()
        .withTimestamp(timestamp)
        .withTestCaseStatus(status)
        .withResult("observed " + String.join(",", observed))
        .withFailedRows(timestamp / 1000)
        .withTestResultValue(values);
  }

  @ParameterizedTest
  @ValueSource(strings = {"id", "a.b", "a\"b"})
  void changingAndRemovingConstraintsLeavesOnlyCurrentMembersAndReferences(String firstColumn) {
    final TableConstraint constraint =
        new TableConstraint()
            .withConstraintType(ConstraintType.FOREIGN_KEY)
            .withColumns(List.of(firstColumn, "tenant_id"))
            .withReferredColumns(
                List.of("service.db.schema.customers.id", "service.db.schema.customers.tenant_id"));
    final Table table =
        table(List.of(column(firstColumn), column("tenant_id")))
            .withTableConstraints(List.of(constraint));
    writeBoth(TABLE_URI, table);
    final Model shared = ModelFactory.createDefaultModel();
    for (String fqn : constraint.getReferredColumns()) {
      shared
          .createResource(RdfUtils.columnUri(BASE, fqn))
          .addProperty(RDF.type, shared.createResource(OM + "Column"))
          .addProperty(shared.createProperty(OM + "fullyQualifiedName"), fqn);
    }
    shared
        .createResource(RdfUtils.columnUri(BASE, "service.db.schema.customers.tenant_id"))
        .addProperty(RDFS.label, "Customer tenant");
    diff.graph().add(shared);
    replace.graph().add(shared);

    constraint.setColumns(List.of(firstColumn));
    constraint.setReferredColumns(List.of("service.db.schema.customers.id"));
    writeBoth(TABLE_URI, table);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table).add(shared)));

    table.setTableConstraints(List.of());
    writeBoth(TABLE_URI, table);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table).add(shared)));
  }

  @Test
  void aKeyThatLosesMembersOrIsDroppedLeavesOnlyWhatItStillStates() {
    final TableConstraint key =
        new TableConstraint()
            .withConstraintType(ConstraintType.PRIMARY_KEY)
            .withColumns(List.of("tenant_id", "line_no", "legacy_id"));
    final Table table =
        table(List.of(column("tenant_id"), column("line_no"))).withTableConstraints(List.of(key));
    writeBoth(TABLE_URI, table);
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table)));

    key.setColumns(List.of("line_no"));
    writeBoth(TABLE_URI, table);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table)));

    table.setTableConstraints(List.of());
    table.setColumns(
        List.of(
            column("tenant_id").withConstraint(ColumnConstraint.PRIMARY_KEY),
            column("line_no").withConstraint(ColumnConstraint.PRIMARY_KEY)));
    writeBoth(TABLE_URI, table);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table)));

    table.setColumns(
        List.of(
            column("tenant_id"), column("line_no").withConstraint(ColumnConstraint.PRIMARY_KEY)));
    writeBoth(TABLE_URI, table);
    assertSameGraph();
    assertTrue(diff.graph().isIsomorphicWith(translator.toRdf(table)));
  }

  @Test
  void reexportingASkillRemovesPreviouslyStoredPackageLiterals() {
    final var skill =
        new AISkill()
            .withId(UUID.randomUUID())
            .withName("catalog-skill")
            .withFullyQualifiedName("catalog-skill")
            .withInstructions("current-body");
    final String uri = BASE + "entity/aiSkill/" + skill.getId();
    for (final Store store : List.of(diff, replace)) {
      final Model graph = store.graph();
      graph
          .createResource(uri)
          .addLiteral(graph.createProperty(OM + "instructions"), "former-body")
          .addLiteral(graph.createProperty(OM + "files"), "former-files")
          .addLiteral(graph.createProperty(OM + "incrementalChangeDescription"), "former-change");
    }
    final Model current = translator.page(List.of(skill)).toRdf(skill);
    UpdateAction.parseExecute(
        JenaFusekiStorage.buildBulkReconcileUpdate(
            BASE, List.of(new EntityWriteRequest(Entity.AI_SKILL, skill.getId(), current))),
        replace.dataset);
    diff.write(uri, translator.toRdf(skill));
    assertSameGraph();
    final Model graph = diff.graph();
    for (final String field : List.of("instructions", "files", "incrementalChangeDescription")) {
      assertFalse(
          graph.contains(graph.createResource(uri), graph.createProperty(OM + field)), field);
    }
    assertTrue(graph.contains(null, null, "catalog-skill"));
  }

  @Test
  void bulkReindexAndDeletionCleanUpConstraintsAndProfiles() {
    final Table table =
        table(List.of(column("id").withProfile(new ColumnProfile().withNullCount(2.0))))
            .withProfile(new TableProfile().withRowCount(100.0))
            .withTableConstraints(
                List.of(
                    new TableConstraint()
                        .withConstraintType(ConstraintType.UNIQUE)
                        .withColumns(List.of("id"))));
    final Model original = translator.toRdf(table);
    diff.graph().add(original);
    table.setProfile(null);
    table.getColumns().getFirst().setProfile(null);
    table.setTableConstraints(null);
    final Model current = translator.toRdf(table);

    UpdateAction.parseExecute(
        JenaFusekiStorage.buildBulkReconcileUpdate(
            BASE, List.of(new EntityWriteRequest("table", TABLE_ID, current))),
        diff.dataset);
    assertTrue(diff.graph().isIsomorphicWith(current));

    diff.graph().add(original);
    UpdateAction.parseExecute(RdfRepository.buildEntityDeleteUpdate(TABLE_URI), diff.dataset);
    assertTrue(diff.graph().isEmpty());
  }

  private List<Table> versionsOf(final Table table) {
    final List<Table> versions = new ArrayList<>();
    final Column customer =
        column("customer")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(
                List.of(
                    child("customer", "name"),
                    child("customer", "address")
                        .withDataType(ColumnDataType.STRUCT)
                        .withChildren(List.of(child("customer.address", "zip")))));
    versions.add(
        copy(table)
            .withDescription("Orders")
            .withColumns(List.of(column("id").withTags(List.of(tag("PII.Sensitive"))), customer))
            .withTags(List.of(tag("Tier.Tier1")))
            .withExtension(Map.of("costCenter", "finance")));
    versions.add(
        copy(table)
            .withColumns(
                List.of(
                    column("id").withTags(List.of(tag("PII.None"))),
                    column("customer")
                        .withDataType(ColumnDataType.STRUCT)
                        .withChildren(List.of(child("customer", "full_name"))),
                    column("amount")))
            .withExtension(Map.of("costCenter", "sales", "region", "eu")));
    versions.add(copy(table).withColumns(List.of()));
    versions.add(versions.getFirst());
    return versions;
  }

  private RdfEntityWriteResult writeBoth(final String uri, final EntityInterface<?> entity) {
    replace.write(uri, translator.toRdf(entity), RdfEntityWriteStrategy.REPLACE);
    return diff.write(uri, translator.toRdf(entity));
  }

  private void assertSameGraph() {
    final Model diffGraph = diff.graph();
    final Model replaceGraph = replace.graph();
    assertTrue(
        diffGraph.isIsomorphicWith(replaceGraph),
        () ->
            "only after the difference: "
                + diffGraph.difference(replaceGraph).listStatements().toList()
                + "\nonly after the replacement: "
                + replaceGraph.difference(diffGraph).listStatements().toList());
  }

  private static void seedRelationships(final Store store) {
    final Model graph = store.graph();
    final Resource table = graph.createResource(TABLE_URI);
    table.addProperty(graph.createProperty(OM + "upstream"), graph.createResource(BASE + "u"));
    table.addProperty(graph.createProperty(OM + "downstream"), graph.createResource(BASE + "d"));
    table.addProperty(graph.createProperty(OM + "contains"), graph.createResource(BASE + "c"));
    graph.createResource(BASE + "team").addProperty(graph.createProperty(OM + "owns"), table);
  }

  private static void assertRelationshipsSurvive(final Model graph) {
    final Resource table = graph.createResource(TABLE_URI);
    assertTrue(graph.contains(table, graph.createProperty(OM + "upstream")));
    assertTrue(graph.contains(table, graph.createProperty(OM + "downstream")));
    assertTrue(graph.contains(table, graph.createProperty(OM + "contains")));
    assertTrue(graph.contains(null, graph.createProperty(OM + "owns"), table));
  }

  /**
   * Rewrites the entity's well-formed {@code type} values of {@code predicate} the way TDB2 can
   * return them: the same datatype and value in another lexical form.
   */
  private void rewriteStoredLexicalForm(
      final String predicate, final XSDDatatype type, final String sameValue) {
    final Model graph = diff.graph();
    final Literal rewritten = graph.createTypedLiteral(sameValue, type);
    final List<Statement> statements =
        graph
            .listStatements(
                graph.createResource(TABLE_URI), graph.createProperty(predicate), (RDFNode) null)
            .filterKeep(statement -> statement.getObject().isLiteral())
            .filterKeep(statement -> type.getURI().equals(statement.getLiteral().getDatatypeURI()))
            .toList();
    assertFalse(statements.isEmpty(), () -> "the projection carries no " + type + " " + predicate);
    for (Statement statement : statements) {
      final Literal stored = statement.getLiteral();
      assertNotEquals(stored.getLexicalForm(), sameValue);
      assertTrue(stored.sameValueAs(rewritten), () -> stored + " vs " + rewritten);
      graph.remove(statement);
      graph.add(statement.getSubject(), statement.getPredicate(), rewritten);
    }
  }

  private static int listCells(final Model graph) {
    return graph
        .listSubjects()
        .filterKeep(Resource::isURIResource)
        .filterKeep(subject -> subject.getURI().startsWith(TOPIC_URI + "/list/"))
        .toList()
        .size();
  }

  private static Property cleanupPolicy() {
    return ResourceFactory.createProperty(CLEANUP_POLICY);
  }

  private static Table table(final List<Column> columns) {
    return new Table()
        .withId(TABLE_ID)
        .withName("orders")
        .withFullyQualifiedName(TABLE_FQN)
        .withColumns(columns);
  }

  private static Table copy(final Table table) {
    return JsonUtils.readValue(JsonUtils.pojoToJson(table), Table.class);
  }

  private static Table renamedTable(final Table table, final String fqn) {
    final List<Column> columns = new ArrayList<>();
    for (Column column : table.getColumns()) {
      columns.add(
          new Column()
              .withName(column.getName())
              .withDataType(column.getDataType())
              .withFullyQualifiedName(fqn + "." + column.getName()));
    }
    return copy(table).withFullyQualifiedName(fqn).withColumns(columns);
  }

  private static Topic topic(final List<CleanupPolicy> policies) {
    return new Topic()
        .withId(TOPIC_ID)
        .withName("events")
        .withFullyQualifiedName("kafka.events")
        .withCleanupPolicies(policies);
  }

  private static Column column(final String name) {
    return new Column()
        .withName(name)
        .withDataType(ColumnDataType.INT)
        .withFullyQualifiedName(FullyQualifiedName.add(TABLE_FQN, name));
  }

  private static Column child(final String parentPath, final String name) {
    return new Column()
        .withName(name)
        .withDataType(ColumnDataType.STRING)
        .withFullyQualifiedName(TABLE_FQN + "." + parentPath + "." + name);
  }

  private static TagLabel tag(final String fqn) {
    return new TagLabel()
        .withTagFQN(fqn)
        .withName(fqn.substring(fqn.indexOf('.') + 1))
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  /** An in-memory knowledge graph that applies the planned updates as Fuseki would. */
  private static final class Store implements AutoCloseable {
    private final Dataset dataset = DatasetFactory.create();
    private final List<String> updates = new ArrayList<>();
    private final AtomicInteger reads = new AtomicInteger();
    private final RdfEntityWritePlanner planner = new RdfEntityWritePlanner(this::construct);
    private String queuedAhead;

    Model graph() {
      return dataset.getNamedModel(GRAPH);
    }

    RdfEntityWriteResult write(final String uri, final Model projection) {
      return write(uri, projection, RdfEntityWriteStrategy.DIFFERENCE);
    }

    RdfEntityWriteResult write(
        final String uri, final Model projection, final RdfEntityWriteStrategy strategy) {
      return planner.write(uri, projection, strategy, this::send);
    }

    /** Commits {@code update} after the next read, as a write queued ahead in TDB2 would. */
    void commitAfterNextRead(final String update) {
      queuedAhead = update;
    }

    private void send(final String update) {
      updates.add(update);
      UpdateAction.parseExecute(update, dataset);
    }

    private Model construct(final String query) {
      reads.incrementAndGet();
      final Model result;
      try (QueryExecution execution = QueryExecutionFactory.create(query, dataset)) {
        result = execution.execConstruct();
      }
      if (queuedAhead != null) {
        UpdateAction.parseExecute(queuedAhead, dataset);
        queuedAhead = null;
      }
      return result;
    }

    @Override
    public void close() {
      dataset.close();
    }
  }
}
