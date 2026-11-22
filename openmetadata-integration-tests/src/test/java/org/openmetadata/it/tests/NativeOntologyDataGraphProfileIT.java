package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.NativeOntologyPageFixtures.clusterPage;
import static org.openmetadata.it.tests.NativeOntologyPageFixtures.graphPage;
import static org.openmetadata.it.tests.OntologyBindingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyBindingFixtures.admin;
import static org.openmetadata.it.tests.OntologyBindingFixtures.bindAll;
import static org.openmetadata.it.tests.OntologyBindingFixtures.client;
import static org.openmetadata.it.tests.OntologyBindingFixtures.graph;
import static org.openmetadata.it.tests.OntologyBindingFixtures.readerReference;
import static org.openmetadata.it.tests.OntologyBindingFixtures.tables;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.api.data.NativeOntologyClusterAsset;
import org.openmetadata.schema.api.data.NativeOntologyDataGraph;
import org.openmetadata.schema.api.data.NativeOntologyDataGraphPage;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** Profile facts on the tables of {@code POST /dataGraph/pages}, and who may see them. */
@ExtendWith(TestNamespaceExtension.class)
class NativeOntologyDataGraphProfileIT extends BaseOntologyApprovalIT {
  private static final long PROFILED_AT = 1_700_000_000_000L;
  private static final long ROW_COUNT = 1234L;

  @Test
  void aViewableProfiledTableReturnsItsFactsAndAnUnprofiledOneReturnsNone(final TestNamespace ns) {
    final var fixture = profiledFixture(ns);
    for (final var assets : bothEndpoints(admin(), fixture)) {
      final var sampled = assets.get(fixture.sampled().getId());
      assertEquals(ROW_COUNT, sampled.getRowCount());
      assertEquals(PROFILED_AT, sampled.getProfiledAt());
      assertTrue(sampled.getSampled());
      final var whole = assets.get(fixture.whole().getId());
      assertEquals(7L, whole.getRowCount());
      assertEquals(PROFILED_AT, whole.getProfiledAt());
      assertFalse(whole.getSampled());
      assertNoFacts(assets.get(fixture.unprofiled().getId()));
    }
  }

  @Test
  void aReaderGetsTheFactsOfTheProfiledTableTheyOwnAndNoneOfTheOthers(final TestNamespace ns) {
    final var fixture = profiledFixture(ns);
    try (var fixtures = new RdfAccessFixtures("profileOwner" + ns.shortPrefix())) {
      final var denied =
          fixtures.denyRole(MetadataOperation.VIEW_DATA_PROFILE, Entity.TABLE, "!isOwner()");
      final OpenMetadataClient reader =
          client(fixtures.userToken("owner", List.of(denied.getId())));
      ownBy(fixture.sampled(), readerReference(reader));
      for (final var assets : bothEndpoints(reader, fixture)) {
        assertEquals(3, assets.size());
        final var owned = assets.get(fixture.sampled().getId());
        assertEquals(ROW_COUNT, owned.getRowCount());
        assertEquals(PROFILED_AT, owned.getProfiledAt());
        assertTrue(owned.getSampled());
        assertNoFacts(assets.get(fixture.whole().getId()));
        assertNoFacts(assets.get(fixture.unprofiled().getId()));
      }
    }
  }

  @Test
  void aReaderWithoutProfileViewSeesTheTablesWithoutTheFacts(final TestNamespace ns) {
    final var fixture = profiledFixture(ns);
    try (var fixtures = new RdfAccessFixtures("profileDenied" + ns.shortPrefix())) {
      final var denied = fixtures.denyRole(MetadataOperation.VIEW_DATA_PROFILE, Entity.TABLE);
      final OpenMetadataClient reader =
          client(fixtures.userToken("reader", List.of(denied.getId())));
      for (final var assets : bothEndpoints(reader, fixture)) {
        assertEquals(3, assets.size());
        assets.values().forEach(NativeOntologyDataGraphProfileIT::assertNoFacts);
      }
    }
  }

  @Test
  void aBindingsPageCarriesTheFactsOfEachTableItsReaderMayProfileView(final TestNamespace ns) {
    final var ontology = createOntology(ns, "bindingFacts");
    final var concept = declareClass(ontology, "Customer", CUSTOMER);
    final var schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    final var all = NativeOntologyPageFixtures.sortedTables(ns, schema, 7);
    bindAll(concept, all);
    final Table sampled = all.get(4);
    final Table whole = all.get(5);
    final Table unprofiled = all.get(6);
    put(sampled, profile(PROFILED_AT, (double) ROW_COUNT, 10.0));
    put(whole, profile(PROFILED_AT, 7.0, null));

    assertBindingFacts(admin(), ontology, sampled, whole, unprofiled, true, true);
    try (var fixtures = new RdfAccessFixtures("bindingProfile" + ns.shortPrefix())) {
      final var ownerOnly =
          fixtures.denyRole(MetadataOperation.VIEW_DATA_PROFILE, Entity.TABLE, "!isOwner()");
      final OpenMetadataClient owner =
          client(fixtures.userToken("bindingOwner", List.of(ownerOnly.getId())));
      ownBy(sampled, readerReference(owner));
      assertBindingFacts(owner, ontology, sampled, whole, unprofiled, true, false);
    }
    try (var fixtures = new RdfAccessFixtures("bindingDenied" + ns.shortPrefix())) {
      final var denied = fixtures.denyRole(MetadataOperation.VIEW_DATA_PROFILE, Entity.TABLE);
      final OpenMetadataClient reader =
          client(fixtures.userToken("bindingReader", List.of(denied.getId())));
      assertBindingFacts(reader, ontology, sampled, whole, unprofiled, false, false);
    }
  }

  @Test
  void aLaterClustersPageCarriesTheFactsOfItsNewTables(final TestNamespace ns) {
    final var ontology = createOntology(ns, "laterPageFacts");
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var order = declareClass(ontology, "Order", OntologyBindingFixtures.ORDER);
    final var schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    final var customers = tables(ns, schema, 2);
    final var orders = tables(ns, schema, 1);
    bindAll(customer, customers);
    bindAll(order, orders);
    put(customers.get(0), profile(PROFILED_AT, 11.0, null));
    put(orders.getFirst(), profile(PROFILED_AT, (double) ROW_COUNT, 10.0));

    final var first = graphPage(admin(), ontology, List.of(), clusterPage(0, 1));
    final var second =
        graphPage(
            admin(), ontology, first.getLoaded(), clusterPage(first.getNextClusterOffset(), 1));

    assertEquals(
        List.of(customer.getId()),
        first.getClusters().stream().map(cluster -> cluster.getConcept().getId()).toList());
    assertEquals(
        List.of(order.getId()),
        second.getClusters().stream().map(cluster -> cluster.getConcept().getId()).toList());
    final var added = second.getClusters().getFirst().getAssets().getFirst();
    assertEquals(orders.getFirst().getId(), added.getAsset().getId());
    assertEquals(ROW_COUNT, added.getRowCount());
    assertEquals(PROFILED_AT, added.getProfiledAt());
    assertTrue(added.getSampled());
  }

  /** The first page holds four tables, so the rest of the class arrives as a bindings page. */
  private static void assertBindingFacts(
      final OpenMetadataClient caller,
      final org.openmetadata.schema.entity.data.Ontology ontology,
      final Table sampled,
      final Table whole,
      final Table unprofiled,
      final boolean seesSampled,
      final boolean seesWhole) {
    final var first = graphPage(caller, ontology, List.of(), page());
    final var cluster = first.getClusters().getFirst();
    final var prefix = first.getLoaded().getFirst();
    final var next =
        graphPage(
            caller,
            ontology,
            first.getLoaded(),
            NativeOntologyPageFixtures.bindingsPage(prefix, 10, cluster.getAfter()));

    final var assets =
        next.getBindings().getAssets().stream()
            .collect(Collectors.toMap(asset -> asset.getAssetId(), Function.identity()));
    assertEquals(3, assets.size());
    final var sampledAsset = assets.get(sampled.getId());
    assertEquals(seesSampled ? ROW_COUNT : null, sampledAsset.getRowCount());
    assertEquals(seesSampled ? PROFILED_AT : null, sampledAsset.getProfiledAt());
    assertEquals(seesSampled ? Boolean.TRUE : null, sampledAsset.getSampled());
    final var wholeAsset = assets.get(whole.getId());
    assertEquals(seesWhole ? 7L : null, wholeAsset.getRowCount());
    assertEquals(seesWhole ? PROFILED_AT : null, wholeAsset.getProfiledAt());
    assertEquals(seesWhole ? Boolean.FALSE : null, wholeAsset.getSampled());
    final var bare = assets.get(unprofiled.getId());
    assertNull(bare.getRowCount());
    assertNull(bare.getProfiledAt());
    assertNull(bare.getSampled());
  }

  /** The assets of {@code POST /dataGraph/pages} and of {@code GET /dataGraph}, in that order. */
  private static List<Map<UUID, NativeOntologyClusterAsset>> bothEndpoints(
      final OpenMetadataClient caller, final Fixture fixture) {
    final NativeOntologyDataGraph graph = graph(caller, fixture.ontology(), "?limit=12");
    return List.of(
        assetsById(graphPage(caller, fixture.ontology(), List.of(), page())),
        graph.getClusters().stream()
            .flatMap(cluster -> cluster.getAssets().stream())
            .collect(Collectors.toMap(asset -> asset.getAsset().getId(), Function.identity())));
  }

  private static void ownBy(final Table table, final EntityReference owner) {
    final var current = admin().tables().get(table.getId().toString());
    admin().tables().update(table.getId().toString(), current.withOwners(List.of(owner)));
  }

  private static void assertNoFacts(final NativeOntologyClusterAsset asset) {
    assertNull(asset.getRowCount());
    assertNull(asset.getProfiledAt());
    assertNull(asset.getSampled());
  }

  private static Map<UUID, NativeOntologyClusterAsset> assetsById(
      final NativeOntologyDataGraphPage page) {
    return page.getClusters().stream()
        .flatMap(cluster -> cluster.getAssets().stream())
        .collect(Collectors.toMap(asset -> asset.getAsset().getId(), Function.identity()));
  }

  private static org.openmetadata.schema.api.data.NativeOntologyGraphPageSelection page() {
    return clusterPage(0, 12);
  }

  private static Fixture profiledFixture(final TestNamespace ns) {
    final var ontology = createOntology(ns, "profileFacts");
    final var concept = declareClass(ontology, "Customer", CUSTOMER);
    final var schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    final var all = tables(ns, schema, 3);
    bindAll(concept, all);
    put(all.get(0), profile(PROFILED_AT - 60_000L, 5.0, null));
    put(all.get(0), profile(PROFILED_AT, (double) ROW_COUNT, 10.0));
    put(all.get(1), profile(PROFILED_AT, 7.0, null));
    return new Fixture(ontology, all.get(0), all.get(1), all.get(2));
  }

  private static TableProfile profile(
      final long timestamp, final double rowCount, final Double profileSample) {
    return new TableProfile()
        .withTimestamp(timestamp)
        .withRowCount(rowCount)
        .withProfileSample(profileSample);
  }

  private static void put(final Table table, final TableProfile profile) {
    admin()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/tables/" + table.getId() + "/tableProfile",
            new CreateTableProfile().withTableProfile(profile).withColumnProfile(List.of()),
            Table.class);
  }

  private record Fixture(
      org.openmetadata.schema.entity.data.Ontology ontology,
      Table sampled,
      Table whole,
      Table unprofiled) {}
}
