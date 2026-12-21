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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.it.tests.NativeOntologyPageFixtures.clusterPage;
import static org.openmetadata.it.tests.NativeOntologyPageFixtures.graphPage;
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertionRequest;
import static org.openmetadata.it.tests.OntologyBindingFixtures.graph;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.join;
import static org.openmetadata.it.tests.OntologyMappingFixtures.objectProperty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.api.data.NativeOntologyCount;
import org.openmetadata.schema.api.data.NativeOntologyCount.State;
import org.openmetadata.schema.api.data.NativeOntologyDataGraphPage;
import org.openmetadata.schema.api.data.NativeOntologyLoadedPrefix;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the data graph says about a class that binds more tables than one read of its bindings
 * keeps. A class with a hub of table rows still counts its records and the relations onto it. A
 * relation from a class with other tables states the join the statements of the mapping would
 * find, whatever the number of its tables, and a page of such classes runs a fixed number of
 * statements, each scan of bindings well inside one scan page.
 */
@ExtendWith(TestNamespaceExtension.class)
class NativeOntologyDataGraphCountBoundIT extends BaseOntologyApprovalIT {
  private static final Logger LOG =
      LoggerFactory.getLogger(NativeOntologyDataGraphCountBoundIT.class);
  private static final long PROFILED_AT = 1_700_000_000_000L;
  private static final int SPOKES = 59;
  private static final int OTHER_ROWS_PER_SPOKE = 4;

  /** What the statements of the mapping accept, which a class over it is refused for. */
  private static final int MAX_CONTRIBUTING_TABLES = 32;

  /** One scan page of 500 rows holds the identity row and 33 contributing rows of 14 classes. */
  private static final int CLASSES_READ_BY_ONE_STATEMENT = 500 / (MAX_CONTRIBUTING_TABLES + 2);

  private static final String HOLDER_STATEMENT = "bindingrole in (";

  /** The identity row and four others fill the five rows of the first read. */
  private static final int CLASS_CUT_BEFORE_THE_HOLDER = 5;

  @Test
  void aHubOfTableRowsKeepsItsRecordsAndEveryRelationOntoItKeepsItsLinks(final TestNamespace ns) {
    final Star star = star(ns, "hub", OntologyJoinStatus.CONFIRMED, 0);
    insertFakeRows(star.hub(), 400, 0);

    final var observed = new NativeOntologyGraphScanProbe.ScanObservation();
    final Loaded all = observed.watch(() -> loadAll(star.ontology()));

    assertEquals(exact(77), all.records().get(star.hub().getId()));
    for (int index = 0; index < SPOKES; index++) {
      final UUID spoke = star.spokes().get(index).getId();
      assertEquals(exact(1000 + index), all.records().get(spoke));
      assertEquals(exact(10 + index), all.links().get(spoke));
    }
    assertEquals(SPOKES, all.links().size());
    assertEquals(
        0,
        observed.bindingSql().stream().filter(sql -> sql.contains(HOLDER_STATEMENT)).count(),
        "No class is cut with no confirmed join, so no class is read again");
    observed.assertBounded();
  }

  @Test
  void aPageOfClassesThatAreAllCutIsReadAgainInAFixedNumberOfStatements(final TestNamespace ns) {
    assumeFalse(OssTestServer.isExternalMode(), "Counts the embedded server's SQL statements");
    final Star whole = star(ns, "none", OntologyJoinStatus.CONFIRMED, 0);
    final Star cut = star(ns, "cut", OntologyJoinStatus.INFERRED, OTHER_ROWS_PER_SPOKE);
    insertFakeRows(whole.hub(), 400, 0);

    final Loaded wholeAll = loadAll(whole.ontology());
    final var wholePage = steadyLastPage(whole.ontology(), wholeAll).observation();
    final Loaded cutAll = loadAll(cut.ontology());
    final var cutResult = steadyLastPage(cut.ontology(), cutAll);
    final var cutPage = cutResult.observation();
    final var page = cutResult.page();

    final long wholeReads = holderStatements(wholePage);
    final long cutReads = holderStatements(cutPage);
    LOG.info(
        "Last page of {} classes: no class cut {} SELECT statements and {} second reads; every"
            + " class cut {} SELECT statements and {} second reads, binding scans mapped {}",
        SPOKES + 1,
        wholePage.selects(),
        wholeReads,
        cutPage.selects(),
        cutReads,
        cutPage.bindingRows());
    assertEquals(0, wholeReads);
    assertEquals(
        Math.ceilDiv(SPOKES, CLASSES_READ_BY_ONE_STATEMENT),
        cutReads,
        "Every cut class is read again, in groups that fit one scan page");
    assertEquals(wholePage.selects() + cutReads, cutPage.selects());
    cutPage.assertBounded();
    wholePage.assertBounded();
    assertEquals(SPOKES, page.getTopology().getEdges().size());
    page.getTopology()
        .getEdges()
        .forEach(edge -> assertEquals(state(State.JOIN_NOT_CONFIRMED), edge.getLinks()));
  }

  @Test
  void aClassWithOtherTablesAndOnlyAnInferredJoinOnItsIdentityTableIsNotConfirmed(
      final TestNamespace ns) {
    final Pair pair = pair(ns, "inferred", OntologyJoinStatus.INFERRED);
    bindOtherTables(ns, pair, 6);

    assertEquals(state(State.JOIN_NOT_CONFIRMED), links(pair));
  }

  @Test
  void aClassWithOtherTablesAndNoJoinHasNoJoin(final TestNamespace ns) {
    final Pair pair = pair(ns, "nojoin", null);
    bindOtherTables(ns, pair, 6);

    assertEquals(state(State.NO_JOIN), links(pair));
  }

  @Test
  void aConfirmedJoinOnADeletedContributingTableLeavesTheInferredJoinOfTheIdentityTable(
      final TestNamespace ns) {
    final Pair pair = pair(ns, "deleted", OntologyJoinStatus.INFERRED);
    bindOtherTables(ns, pair, 6);
    insertFakeRow(
        pair.spoke(),
        new UUID(0, 99),
        List.of(
            column(pair.relation(), "hub_id")
                .withJoin(join(pair.hubTable(), OntologyJoinStatus.CONFIRMED, "hub_id", "id"))));

    assertEquals(state(State.JOIN_NOT_CONFIRMED), links(pair));
  }

  @Test
  void aClassOverTheContributingTableLimitGivesNoJoinState(final TestNamespace ns) {
    final Pair pair = pair(ns, "overlimit", OntologyJoinStatus.INFERRED);
    insertFakeRows(pair.spoke(), MAX_CONTRIBUTING_TABLES + 1, 0);

    assertEquals(state(State.NOT_DERIVABLE), links(pair));
  }

  @Test
  void aClassAtTheContributingTableLimitStillStatesItsJoin(final TestNamespace ns) {
    final Pair pair = pair(ns, "atlimit", OntologyJoinStatus.INFERRED);
    insertFakeRows(pair.spoke(), MAX_CONTRIBUTING_TABLES, 0);

    assertEquals(state(State.JOIN_NOT_CONFIRMED), links(pair));
  }

  @Test
  void aDeletedContributingTableHoldsNoJoinWhenTheClassIsCutBeforeIt(final TestNamespace ns) {
    assertADeletedHolderHoldsNoJoin(ns, "deletedcut", CLASS_CUT_BEFORE_THE_HOLDER);
  }

  @Test
  void aDeletedContributingTableHoldsNoJoinWhenItIsAmongTheFirstRows(final TestNamespace ns) {
    assertADeletedHolderHoldsNoJoin(ns, "deletedfirst", 0);
  }

  /**
   * A real contributing table holds the only confirmed join of the relation, and the identity
   * table holds an inferred one. While the table exists no count is stated, because the join sits
   * on a contributing table. Soft-deleted or hard-deleted, the table holds no join, and the state
   * is the inferred join of the identity table, as the statements of the mapping find it. Binding
   * rows that sort before the table are inserted after its binding is put, because a put rewrites
   * the rows of the class, so that with enough of them the table lies beyond the first read.
   */
  private static void assertADeletedHolderHoldsNoJoin(
      final TestNamespace ns, final String name, final int rowsBeforeTheHolder) {
    final Pair pair = pair(ns, name, OntologyJoinStatus.INFERRED);
    final Table holder = holderTable(ns, pair, name + "holder");
    put(
        admin(),
        pair.spoke(),
        binding(holder, OntologyBindingRole.CONTRIBUTING, "id")
            .withColumns(
                List.of(
                    column(pair.relation(), "hub_id")
                        .withJoin(
                            join(pair.hubTable(), OntologyJoinStatus.CONFIRMED, "hub_id", "id")))),
        1L);
    insertFakeRows(pair.spoke(), rowsBeforeTheHolder, 0);
    assertEquals(2 + rowsBeforeTheHolder, bindingRows(pair.spoke()), "The class's rows");

    assertEquals(state(State.NOT_DERIVABLE), links(pair));
    admin().tables().delete(holder.getId().toString(), Map.of("hardDelete", "false"));
    assertEquals(state(State.JOIN_NOT_CONFIRMED), links(pair));
    admin().tables().restore(holder.getId());
    assertEquals(state(State.NOT_DERIVABLE), links(pair));
    admin()
        .tables()
        .delete(holder.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    assertEquals(state(State.JOIN_NOT_CONFIRMED), links(pair));
  }

  private static Table holderTable(final TestNamespace ns, final Pair pair, final String name) {
    final Table holder =
        table(
            pair.schema(),
            ns.prefix(name),
            column("id", ColumnDataType.BIGINT),
            column("hub_id", ColumnDataType.BIGINT));
    profile(holder, columnProfile("id", 40, 0, 40), columnProfile("hub_id", 31, 0, 4));
    return holder;
  }

  private static long bindingRows(final OntologyConcept concept) {
    return Entity.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COUNT(*) FROM ontology_concept_binding WHERE conceptId = :id")
                    .bind("id", concept.getId().toString())
                    .mapTo(Long.class)
                    .one());
  }

  private static long holderStatements(
      final NativeOntologyGraphScanProbe.ScanObservation observed) {
    return observed.bindingSql().stream().filter(sql -> sql.contains(HOLDER_STATEMENT)).count();
  }

  private static NativeOntologyCount links(final Pair pair) {
    final var graph = graph(admin(), pair.ontology(), "");
    assertEquals(1, graph.getEdges().size());
    return graph.getEdges().getFirst().getLinks();
  }

  private static NativeOntologyCount exact(final long value) {
    return new NativeOntologyCount()
        .withState(State.EXACT)
        .withValue(value)
        .withProfiledAt(PROFILED_AT);
  }

  private static NativeOntologyCount state(final State state) {
    return new NativeOntologyCount().withState(state);
  }

  /** A hub class and classes that each hold a join onto the hub's identity table. */
  private record Star(Ontology ontology, OntologyConcept hub, List<OntologyConcept> spokes) {}

  private static Star star(
      final TestNamespace ns,
      final String name,
      final OntologyJoinStatus status,
      final int otherRows) {
    final Ontology ontology = createOntology(ns, name);
    final DatabaseSchema schema = OntologyMappingFixtures.schema(ns);
    final OntologyConcept hub = declareClass(ontology, "Hub", URI.create("urn:Hub"));
    final Table hubTable =
        table(schema, ns.prefix(name + "hub"), column("id", ColumnDataType.BIGINT));
    put(admin(), hub, binding(hubTable, OntologyBindingRole.IDENTITY, "id"), 0L);
    profile(hubTable, columnProfile("id", 77, 0, 77));
    final List<OntologyConcept> spokes = new ArrayList<>();
    for (int index = 0; index < SPOKES; index++) {
      final URI iri = URI.create("urn:C" + index);
      final OntologyConcept spoke = declareClass(ontology, "C" + index, iri);
      final OntologyProperty relation = objectProperty(ontology, "r" + index, spoke, hub);
      admin()
          .ontologyAxioms()
          .create(
              assertionRequest(ontology, iri, URI.create("urn:Hub"), "ax" + index)
                  .withPropertyIri(relation.getIri()));
      final Table spokeTable =
          table(
              schema,
              ns.prefix(name + "c" + index),
              column("id", ColumnDataType.BIGINT),
              column("hub_id", ColumnDataType.BIGINT));
      put(
          admin(),
          spoke,
          binding(spokeTable, OntologyBindingRole.IDENTITY, "id")
              .withColumns(
                  List.of(
                      column(relation, "hub_id").withJoin(join(hubTable, status, "hub_id", "id")))),
          0L);
      profile(
          spokeTable,
          columnProfile("id", 1000 + index, 0, 1000 + index),
          columnProfile("hub_id", 10 + index, 0, 3));
      insertFakeRows(spoke, otherRows, 0);
      spokes.add(spoke);
    }
    return new Star(ontology, hub, spokes);
  }

  /** One class related to a hub class, over an identity table of its own. */
  private record Pair(
      Ontology ontology,
      OntologyConcept spoke,
      Table hubTable,
      Table spokeTable,
      OntologyProperty relation,
      DatabaseSchema schema) {}

  private static Pair pair(
      final TestNamespace ns, final String name, final OntologyJoinStatus join) {
    final Ontology ontology = createOntology(ns, name);
    final DatabaseSchema schema = OntologyMappingFixtures.schema(ns);
    final OntologyConcept hub = declareClass(ontology, "Hub", URI.create("urn:Hub"));
    final OntologyConcept spoke = declareClass(ontology, "Spoke", URI.create("urn:Spoke"));
    final Table hubTable =
        table(schema, ns.prefix(name + "hub"), column("id", ColumnDataType.BIGINT));
    final Table spokeTable =
        table(
            schema,
            ns.prefix(name + "spoke"),
            column("id", ColumnDataType.BIGINT),
            column("hub_id", ColumnDataType.BIGINT));
    final OntologyProperty relation = objectProperty(ontology, "toHub", spoke, hub);
    admin()
        .ontologyAxioms()
        .create(
            assertionRequest(ontology, URI.create("urn:Spoke"), URI.create("urn:Hub"), "axT")
                .withPropertyIri(relation.getIri()));
    put(admin(), hub, binding(hubTable, OntologyBindingRole.IDENTITY, "id"), 0L);
    final var identity = binding(spokeTable, OntologyBindingRole.IDENTITY, "id");
    put(
        admin(),
        spoke,
        join == null
            ? identity
            : identity.withColumns(
                List.of(column(relation, "hub_id").withJoin(join(hubTable, join, "hub_id", "id")))),
        0L);
    profile(hubTable, columnProfile("id", 5, 0, 5));
    profile(spokeTable, columnProfile("id", 9, 0, 9), columnProfile("hub_id", 9, 0, 5));
    return new Pair(ontology, spoke, hubTable, spokeTable, relation, schema);
  }

  /** Real contributing tables, bound after the identity table. */
  private static void bindOtherTables(final TestNamespace ns, final Pair pair, final int count) {
    for (int index = 0; index < count; index++) {
      final Table other =
          table(
              pair.schema(),
              ns.prefix(
                  "o" + Integer.toHexString(pair.ontology().getName().hashCode()) + "x" + index),
              column("id", ColumnDataType.BIGINT));
      put(
          admin(),
          pair.spoke(),
          binding(other, OntologyBindingRole.CONTRIBUTING, "id"),
          index + 1L);
    }
  }

  private static ColumnProfile columnProfile(
      final String name, final double values, final double nulls, final double distinct) {
    return new ColumnProfile()
        .withName(name)
        .withTimestamp(PROFILED_AT)
        .withValuesCount(values)
        .withNullCount(nulls)
        .withDistinctCount(distinct);
  }

  private static void profile(final Table table, final ColumnProfile... columns) {
    admin()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/tables/" + table.getId() + "/tableProfile",
            new CreateTableProfile()
                .withTableProfile(new TableProfile().withTimestamp(PROFILED_AT).withRowCount(999d))
                .withColumnProfile(List.of(columns)),
            Table.class);
  }

  /** Contributing rows to tables that do not exist, ids ascending from {@code base}. */
  private static void insertFakeRows(
      final OntologyConcept concept, final int count, final long base) {
    for (int index = 1; index <= count; index++) {
      insertFakeRow(concept, new UUID(0, base + index), List.of());
    }
  }

  private static void insertFakeRow(
      final OntologyConcept concept, final UUID id, final List<OntologyColumnBinding> columns) {
    Entity.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(
                        "INSERT INTO ontology_concept_binding "
                            + "(conceptId, assetId, assetType, assetFqnHash, columnBindings, "
                            + "bindingRole) VALUES (:conceptId, :assetId, 'table', :hash, "
                            + columnsParameter()
                            + ", 'contributing')")
                    .bind("conceptId", concept.getId().toString())
                    .bind("assetId", id.toString())
                    .bind("hash", "fake-" + concept.getId() + id)
                    .bind("columns", JsonUtils.pojoToJson(columns))
                    .execute());
  }

  private static String columnsParameter() {
    return TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES
        ? "(:columns :: jsonb)"
        : ":columns";
  }

  private record Loaded(
      List<NativeOntologyLoadedPrefix> loaded,
      Map<UUID, NativeOntologyCount> records,
      Map<UUID, NativeOntologyCount> links,
      List<NativeOntologyLoadedPrefix> beforeLast,
      int lastOffset) {}

  private static Loaded loadAll(final Ontology ontology) {
    final OpenMetadataClient client = admin();
    List<NativeOntologyLoadedPrefix> loaded = List.of();
    List<NativeOntologyLoadedPrefix> beforeLast = List.of();
    final Map<UUID, NativeOntologyCount> records = new LinkedHashMap<>();
    final Map<UUID, NativeOntologyCount> links = new LinkedHashMap<>();
    Integer offset = 0;
    int lastOffset = 0;
    while (offset != null) {
      beforeLast = loaded;
      lastOffset = offset;
      final var response = graphPage(client, ontology, loaded, clusterPage(offset, 12));
      response
          .getClusters()
          .forEach(cluster -> records.put(cluster.getConcept().getId(), cluster.getRecords()));
      response
          .getTopology()
          .getEdges()
          .forEach(edge -> links.put(edge.getFromConceptId(), edge.getLinks()));
      loaded = response.getLoaded();
      offset = response.getNextClusterOffset();
    }
    return new Loaded(loaded, records, links, beforeLast, lastOffset);
  }

  private record ObservedPage(
      NativeOntologyDataGraphPage page, NativeOntologyGraphScanProbe.ScanObservation observation) {}

  // Take the fewest-select sample over two warm reads so an entity cache entry expiring at its
  // 30s write TTL between setup and measurement reloads on sample 1 without skewing the count.
  private static ObservedPage steadyLastPage(final Ontology ontology, final Loaded loaded) {
    lastPage(ontology, loaded);
    ObservedPage fewest = observeLastPage(ontology, loaded);
    final ObservedPage second = observeLastPage(ontology, loaded);
    if (second.observation().selects() < fewest.observation().selects()) {
      fewest = second;
    }
    return fewest;
  }

  private static ObservedPage observeLastPage(final Ontology ontology, final Loaded loaded) {
    final var observation = new NativeOntologyGraphScanProbe.ScanObservation();
    final var page = observation.watch(() -> lastPage(ontology, loaded));
    return new ObservedPage(page, observation);
  }

  private static NativeOntologyDataGraphPage lastPage(final Ontology ontology, final Loaded all) {
    return graphPage(admin(), ontology, all.beforeLast(), clusterPage(all.lastOffset(), 12));
  }
}
