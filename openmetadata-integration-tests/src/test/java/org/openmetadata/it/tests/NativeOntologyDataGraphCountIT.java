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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.it.tests.NativeOntologyGraphScanProbe.fewestReads;
import static org.openmetadata.it.tests.NativeOntologyPageFixtures.clusterPage;
import static org.openmetadata.it.tests.NativeOntologyPageFixtures.graphPage;
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertionRequest;
import static org.openmetadata.it.tests.OntologyBindingFixtures.client;
import static org.openmetadata.it.tests.OntologyBindingFixtures.graph;
import static org.openmetadata.it.tests.OntologyBindingFixtures.ownerReader;
import static org.openmetadata.it.tests.OntologyBindingFixtures.readerReference;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.health;
import static org.openmetadata.it.tests.OntologyMappingFixtures.join;
import static org.openmetadata.it.tests.OntologyMappingFixtures.objectProperty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.summary;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.net.URI;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.api.data.InstallNativeOntologyPack;
import org.openmetadata.schema.api.data.NativeOntologyAssetCluster;
import org.openmetadata.schema.api.data.NativeOntologyClusterAsset;
import org.openmetadata.schema.api.data.NativeOntologyConceptEdge;
import org.openmetadata.schema.api.data.NativeOntologyCount;
import org.openmetadata.schema.api.data.NativeOntologyCount.State;
import org.openmetadata.schema.api.data.NativeOntologyDataGraph;
import org.openmetadata.schema.api.data.OntologyPackInstallJob;
import org.openmetadata.schema.api.data.OntologyPackInstallJobStatus;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The records of each class and the links of each relation on {@code GET /dataGraph} and on {@code
 * POST /dataGraph/pages}, read from the stored profiles of identity tables. Every case compares
 * the whole graph, with each entity reference cut down to the id, type and name that identify it.
 */
// Counts SQL statements while serving the native data graph over HTTP
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class NativeOntologyDataGraphCountIT extends BaseOntologyApprovalIT {
  private static final Logger LOG = LoggerFactory.getLogger(NativeOntologyDataGraphCountIT.class);
  private static final long PROFILED_AT = 1_700_000_000_000L;
  private static final double MISLEADING_ROW_COUNT = 999d;

  @Test
  void anUnfilteredClassAndItsConfirmedRelationCountFromTheStoredProfiles(final TestNamespace ns) {
    final World world = world(ns, "counts", OntologyJoinStatus.CONFIRMED, false, false);

    final var expected = world.expected(exact(100), exact(50), exact(90), true, true);
    assertAllEndpoints(admin(), world, expected);
  }

  @Test
  void aFilteredClassAndTheRelationFromItCountNothing(final TestNamespace ns) {
    final World world = world(ns, "counts", OntologyJoinStatus.CONFIRMED, true, false);

    final var expected =
        world.expected(
            state(State.NOT_DERIVABLE), exact(50), state(State.NOT_DERIVABLE), true, true);
    assertAllEndpoints(admin(), world, expected);
  }

  @Test
  void aRelationHeldByALinkTableCountsNothingAndItsClassStillCountsItsRecords(
      final TestNamespace ns) {
    final World world = world(ns, "counts", OntologyJoinStatus.CONFIRMED, false, true);

    final var expected =
        world.expectedWithLinkTable(exact(100), exact(50), state(State.NOT_DERIVABLE));
    assertAllEndpoints(admin(), world, expected);
  }

  @Test
  void aJoinThatIsOnlyInferredIsNotConfirmed(final TestNamespace ns) {
    final World world = world(ns, "counts", OntologyJoinStatus.INFERRED, false, false);

    final var expected =
        world.expected(exact(100), exact(50), state(State.JOIN_NOT_CONFIRMED), true, true);
    assertAllEndpoints(admin(), world, expected);
  }

  @Test
  void aReaderWithoutTheDataProfileRightSeesNoProfileInsteadOfACount(final TestNamespace ns) {
    final World world = world(ns, "counts", OntologyJoinStatus.CONFIRMED, false, false);
    try (var fixtures = new RdfAccessFixtures("countDenied" + ns.shortPrefix())) {
      final var denied = fixtures.denyRole(MetadataOperation.VIEW_DATA_PROFILE, Entity.TABLE);
      final OpenMetadataClient reader =
          client(fixtures.userToken("noProfile", List.of(denied.getId())));

      final var expected =
          world.expected(
              state(State.NO_PROFILE),
              state(State.NO_PROFILE),
              state(State.NO_PROFILE),
              false,
              false);
      assertAllEndpoints(reader, world, expected);
    }
  }

  @Test
  void aReaderWhoMayNotViewTheIdentityTableSeesItHiddenAndLearnsNothingMore(
      final TestNamespace ns) {
    final World world = world(ns, "counts", OntologyJoinStatus.CONFIRMED, false, false);
    final Table notes =
        table(world.schema(), ns.prefix("order_notes"), column("order_id", ColumnDataType.BIGINT));
    put(admin(), world.order(), binding(notes, OntologyBindingRole.CONTRIBUTING, "order_id"), 1L);
    try (var fixtures = new RdfAccessFixtures("countHidden" + ns.shortPrefix())) {
      final OpenMetadataClient reader = ownerReader(fixtures, Entity.TABLE);
      final EntityReference owner = readerReference(reader);
      own(world.customers(), owner);
      own(notes, owner);

      final var expected =
          world.expectedHidden(notes, state(State.IDENTITY_TABLE_HIDDEN), exact(50));
      assertAllEndpoints(reader, world, expected);
    }
  }

  @Test
  void aLibraryPackAddsNoClassToTheCountsOrToMappingHealth(final TestNamespace ns) {
    final World world = world(ns, "pack", OntologyJoinStatus.INFERRED, false, false);
    final List<String> healthBefore = summary(health(admin(), world.ontology(), "").getEntries());
    assertFalse(healthBefore.isEmpty());

    installPack(world.ontology(), "epcis", Set.of("cbv", "epcis"));

    final var expected =
        world.expected(exact(100), exact(50), state(State.JOIN_NOT_CONFIRMED), true, true);
    assertAllEndpoints(admin(), world, expected);
    assertEquals(healthBefore, summary(health(admin(), world.ontology(), "").getEntries()));
  }

  @Test
  void theStatementsOfAReadDoNotGrowWithTheClassesAndRelations(final TestNamespace ns) {
    assumeFalse(OssTestServer.isExternalMode(), "Counts the embedded server's SQL statements");
    final World narrow = world(ns, "narrow", OntologyJoinStatus.CONFIRMED, false, false);
    final World wide = world(ns, "wide", OntologyJoinStatus.CONFIRMED, false, false);
    for (int index = 0; index < 8; index++) {
      relatedClass(ns, wide, index);
    }

    final int narrowReads = fewestReads(admin(), narrow.ontology());
    final int wideReads = fewestReads(admin(), wide.ontology());

    LOG.info(
        "Graph read SQL statements with counts: 2 classes={}, 10 classes={}",
        narrowReads,
        wideReads);
    assertEquals(narrowReads, wideReads);
  }

  /** A class over a table of its own, with a relation to the customers. */
  private static void relatedClass(final TestNamespace ns, final World world, final int index) {
    final URI iri = URI.create("urn:Extra" + index);
    final OntologyConcept extra = declareClass(world.ontology(), "Extra" + index, iri);
    final OntologyProperty relation =
        objectProperty(world.ontology(), "relatesTo" + index, extra, world.customer());
    admin()
        .ontologyAxioms()
        .create(
            assertionRequest(
                    world.ontology(), iri, OntologyBindingFixtures.CUSTOMER, "extra" + index)
                .withPropertyIri(relation.getIri()));
    final Table extras =
        table(
            world.schema(),
            ns.prefix("extra" + index),
            column("id", ColumnDataType.BIGINT),
            column("customer_id", ColumnDataType.BIGINT));
    put(
        admin(),
        extra,
        binding(extras, OntologyBindingRole.IDENTITY, "id")
            .withColumns(
                List.of(
                    column(relation, "customer_id")
                        .withJoin(
                            join(
                                world.customers(),
                                OntologyJoinStatus.CONFIRMED,
                                "customer_id",
                                "id")))),
        0L);
    profile(extras, columnProfile("id", 10, 0, 10), columnProfile("customer_id", 10, 0, 5));
  }

  private static void installPack(
      final Ontology ontology, final String packId, final Set<String> moduleIds) {
    final OntologyPackInstallJob started =
        admin()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/ontologies/" + ontology.getId() + "/library/" + packId + "/install",
                new InstallNativeOntologyPack().withModuleIds(moduleIds),
                OntologyPackInstallJob.class);
    final OntologyPackInstallJob done =
        Awaitility.await()
            .atMost(Duration.ofMinutes(3))
            .pollInterval(Duration.ofMillis(500))
            .until(() -> packJob(ontology, started.getId()), job -> isFinished(job.getStatus()));
    assertEquals(OntologyPackInstallJobStatus.COMPLETED, done.getStatus(), done.getError());
  }

  private static OntologyPackInstallJob packJob(final Ontology ontology, final long jobId) {
    return admin()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologies/" + ontology.getId() + "/library/jobs/" + jobId,
            null,
            OntologyPackInstallJob.class);
  }

  private static boolean isFinished(final OntologyPackInstallJobStatus status) {
    return Set.of(
            OntologyPackInstallJobStatus.COMPLETED,
            OntologyPackInstallJobStatus.FAILED,
            OntologyPackInstallJobStatus.CANCELLED)
        .contains(status);
  }

  private static void assertAllEndpoints(
      final OpenMetadataClient caller, final World world, final NativeOntologyDataGraph expected) {
    final NativeOntologyDataGraph graph = graph(caller, world.ontology(), "?limit=12");
    assertEquals(expected, slim(graph));
    final var page = graphPage(caller, world.ontology(), List.of(), clusterPage(0, 12));
    assertEquals(expected.getClusters(), slim(page.getClusters()));
    assertEquals(expected.getEdges(), slimEdges(page.getTopology().getEdges()));
    assertEquals(List.of(), page.getTopology().getLineageEdges());
    assertNull(page.getBindings());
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

  /** Customers and orders, with a profile for each that covered the whole table. */
  private static World world(
      final TestNamespace ns,
      final String name,
      final OntologyJoinStatus status,
      final boolean filteredOrders,
      final boolean joinOnLinkTable) {
    final Ontology ontology = createOntology(ns, name);
    final OntologyConcept order = declareClass(ontology, "Order", OntologyBindingFixtures.ORDER);
    final OntologyConcept customer =
        declareClass(ontology, "Customer", OntologyBindingFixtures.CUSTOMER);
    final OntologyProperty placedBy = objectProperty(ontology, "placedBy", order, customer);
    admin()
        .ontologyAxioms()
        .create(
            assertionRequest(
                    ontology,
                    OntologyBindingFixtures.ORDER,
                    OntologyBindingFixtures.CUSTOMER,
                    "placedByAxiom")
                .withPropertyIri(placedBy.getIri()));
    final DatabaseSchema schema = OntologyMappingFixtures.schema(ns);
    final Table customers =
        table(schema, ns.prefix("customers"), column("id", ColumnDataType.BIGINT));
    final Table orders =
        table(
            schema,
            ns.prefix("orders"),
            column("id", ColumnDataType.BIGINT),
            column("customer_id", ColumnDataType.BIGINT),
            column("status", ColumnDataType.VARCHAR));
    put(admin(), customer, binding(customers, OntologyBindingRole.IDENTITY, "id"), 0L);
    final var joined =
        column(placedBy, "customer_id").withJoin(join(customers, status, "customer_id", "id"));
    var orderBinding =
        binding(orders, OntologyBindingRole.IDENTITY, "id")
            .withColumns(joinOnLinkTable ? List.of() : List.of(joined));
    if (filteredOrders) {
      orderBinding =
          orderBinding.withRowFilter(
              filter("status", OntologyRowFilterOperator.NOT_EQUALS, "DELETED"));
    }
    put(admin(), order, orderBinding, 0L);
    Table items = null;
    if (joinOnLinkTable) {
      items =
          table(
              schema,
              ns.prefix("order_items"),
              column("order_id", ColumnDataType.BIGINT),
              column("customer_id", ColumnDataType.BIGINT));
      put(
          admin(),
          order,
          binding(items, OntologyBindingRole.CONTRIBUTING, "order_id").withColumns(List.of(joined)),
          1L);
    }
    profile(customers, columnProfile("id", 50, 0, 50));
    profile(
        orders,
        columnProfile("id", 100, 0, 100),
        columnProfile("customer_id", 90, 10, 40),
        columnProfile("status", 100, 0, 3));
    return new World(ontology, order, customer, placedBy, schema, customers, orders, items);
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
                .withTableProfile(
                    new TableProfile()
                        .withTimestamp(PROFILED_AT)
                        .withRowCount(MISLEADING_ROW_COUNT))
                .withColumnProfile(List.of(columns)),
            Table.class);
  }

  private static void own(final Table table, final EntityReference owner) {
    final var current = admin().tables().get(table.getId().toString());
    admin().tables().update(table.getId().toString(), current.withOwners(List.of(owner)));
  }

  private static EntityReference slim(final EntityReference reference) {
    return reference == null
        ? null
        : new EntityReference()
            .withId(reference.getId())
            .withType(reference.getType())
            .withFullyQualifiedName(reference.getFullyQualifiedName());
  }

  private static NativeOntologyDataGraph slim(final NativeOntologyDataGraph graph) {
    return graph.withClusters(slim(graph.getClusters())).withEdges(slimEdges(graph.getEdges()));
  }

  private static List<NativeOntologyAssetCluster> slim(
      final List<NativeOntologyAssetCluster> clusters) {
    clusters.forEach(
        cluster -> {
          cluster.withConcept(slim(cluster.getConcept()));
          cluster.getAssets().forEach(asset -> asset.withAsset(slim(asset.getAsset())));
        });
    return clusters.stream()
        .sorted(Comparator.comparing(cluster -> cluster.getConcept().getFullyQualifiedName()))
        .toList();
  }

  private static List<NativeOntologyConceptEdge> slimEdges(
      final List<NativeOntologyConceptEdge> edges) {
    edges.forEach(edge -> edge.withProperty(slim(edge.getProperty())));
    return edges;
  }

  /** What the tests built: an order class over orders, a customer class over customers. */
  private record World(
      Ontology ontology,
      OntologyConcept order,
      OntologyConcept customer,
      OntologyProperty placedBy,
      DatabaseSchema schema,
      Table customers,
      Table orders,
      Table items) {
    NativeOntologyDataGraph expected(
        final NativeOntologyCount orderRecords,
        final NativeOntologyCount customerRecords,
        final NativeOntologyCount links,
        final boolean orderFacts,
        final boolean customerFacts) {
      return graph(
          List.of(
              cluster(customer, asset(customers, 0, customerFacts), customerRecords),
              cluster(order, asset(orders, 1, orderFacts), orderRecords)),
          links);
    }

    NativeOntologyDataGraph expectedWithLinkTable(
        final NativeOntologyCount orderRecords,
        final NativeOntologyCount customerRecords,
        final NativeOntologyCount links) {
      final var orderCluster =
          cluster(order, asset(orders, 0, true), orderRecords)
              .withAssetCount(2)
              .withAssets(
                  Stream.of(asset(orders, 0, true), asset(items, 1, false))
                      .sorted(
                          Comparator.comparing(
                              (NativeOntologyClusterAsset one) ->
                                  one.getAsset().getId().toString()))
                      .toList());
      return graph(
          List.of(cluster(customer, asset(customers, 0, true), customerRecords), orderCluster),
          links);
    }

    NativeOntologyDataGraph expectedHidden(
        final Table notes,
        final NativeOntologyCount orderRecords,
        final NativeOntologyCount customerRecords) {
      final var noFacts =
          new NativeOntologyClusterAsset().withAsset(slim(notes.getEntityReference()));
      return graph(
          List.of(
              cluster(customer, asset(customers, 0, true), customerRecords),
              cluster(
                  order,
                  noFacts.withServiceType(serviceType(notes)).withColumnCount(0),
                  orderRecords)),
          orderRecords);
    }

    private NativeOntologyDataGraph graph(
        final List<NativeOntologyAssetCluster> clusters, final NativeOntologyCount links) {
      return new NativeOntologyDataGraph()
          .withClusters(
              clusters.stream()
                  .sorted(Comparator.comparing(item -> item.getConcept().getFullyQualifiedName()))
                  .toList())
          .withEdges(
              List.of(
                  new NativeOntologyConceptEdge()
                      .withFromConceptId(order.getId())
                      .withToConceptId(customer.getId())
                      .withPropertyIri(placedBy.getIri())
                      .withLabel("placedBy")
                      .withProperty(slim(placedBy.getEntityReference()))
                      .withLinks(links)))
          .withLineageEdges(List.of())
          .withPaging(new Paging().withOffset(0).withLimit(12).withTotal(clusters.size()));
    }

    private static NativeOntologyAssetCluster cluster(
        final OntologyConcept concept,
        final NativeOntologyClusterAsset asset,
        final NativeOntologyCount records) {
      return new NativeOntologyAssetCluster()
          .withConcept(slim(concept.getEntityReference()))
          .withAssetCount(1)
          .withAssets(List.of(asset))
          .withRecords(records);
    }

    private static NativeOntologyClusterAsset asset(
        final Table table, final int columns, final boolean facts) {
      final var asset =
          new NativeOntologyClusterAsset()
              .withAsset(slim(table.getEntityReference()))
              .withServiceType(serviceType(table))
              .withColumnCount(columns);
      return facts
          ? asset
              .withRowCount((long) MISLEADING_ROW_COUNT)
              .withProfiledAt(PROFILED_AT)
              .withSampled(false)
          : asset;
    }

    private static String serviceType(final Table table) {
      return admin().tables().get(table.getId().toString()).getServiceType().value();
    }
  }
}
