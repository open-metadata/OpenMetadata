package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.DomainLineageSteps.assertEdgeAbsent;
import static org.openmetadata.it.tests.DomainLineageSteps.assetEdges;
import static org.openmetadata.it.tests.DomainLineageSteps.client;
import static org.openmetadata.it.tests.DomainLineageSteps.deleteEdge;
import static org.openmetadata.it.tests.DomainLineageSteps.domain;
import static org.openmetadata.it.tests.DomainLineageSteps.edge;
import static org.openmetadata.it.tests.DomainLineageSteps.putEdge;
import static org.openmetadata.it.tests.DomainLineageSteps.setDomains;
import static org.openmetadata.it.tests.DomainLineageSteps.setTableDomains;
import static org.openmetadata.it.tests.DomainLineageSteps.table;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.migration.utils.v212.DomainLineageRebuild;
import org.openmetadata.service.migration.utils.v212.DomainLineageRebuild.Change;

/**
 * Covers the 2.1.2 repair that recounts domain lineage from the asset edges. Before #33961 was
 * fixed, domains given to services after their tables' lineage existed were never counted, and
 * re-sending an edge created the domain edge at one asset edge. A server with the fix keeps the
 * count, so these tests delete the domain edge a container's domain change wrote, which leaves the
 * store as an older server did.
 *
 * <p>The repair runs on a scratch database holding a copy of the relationship rows that start at
 * this test's own tables, services and domains. It reads the domains each copied edge's ends hold
 * through the server, for this test's own entities only. Where a test then goes on through the
 * API, the rebuilt edge between its own domains is written back to the server first. The upgrade
 * and the ops command run the repair over the server's database, in {@link DomainLineageUpgradeIT}
 * and {@link DomainLineageRebuildCommandIT}.
 */
@ExtendWith(TestNamespaceExtension.class)
public class DomainLineageRebuildIT {

  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();
  private static final String RELATIONSHIPS = "entity_relationship";

  @Test
  void rebuildCreatesTheDomainEdgeTheServicesDomainsNeverGot(TestNamespace ns) {
    IssueTopology issue = IssueTopology.create(ns);
    assertEdgeAbsent(issue.d1(), issue.d2());

    withCopyOf(
        issue.owned(),
        scratch -> {
          DomainLineageRebuild.rebuild(scratch);

          LineageDetails rebuilt = details(scratch, issue.d1(), issue.d2());
          assertEquals(3, rebuilt.getAssetEdges());
          assertEquals(LineageDetails.Source.CHILD_ASSETS, rebuilt.getSource());
        });
  }

  @Test
  void rebuildCountsInheritedDomainsAndIsAFixedPoint(TestNamespace ns) {
    IssueTopology issue = IssueTopology.create(ns);
    putEdge(issue.t1(), issue.t2());
    putEdge(issue.d1(), issue.d2());
    assertEquals(LineageDetails.Source.MANUAL, edge(issue.d1(), issue.d2()).getSource());
    Domain orphanFrom = domain(ns, "orphan_from");
    Domain orphanTo = domain(ns, "orphan_to");
    Domain looped = domain(ns, "looped");
    Domain manualFrom = domain(ns, "manual_from");
    Domain manualTo = domain(ns, "manual_to");
    Domain detailsFreeFrom = domain(ns, "details_free_from");
    Domain detailsFreeTo = domain(ns, "details_free_to");
    Domain countlessFrom = domain(ns, "countless_from");
    Domain countlessTo = domain(ns, "countless_to");
    DatabaseSchema schema = DomainLineageSteps.newSchema(ns);
    Table countlessSource = table(ns, schema, "countless_source");
    Table countlessTarget = table(ns, schema, "countless_target");
    setTableDomains(countlessSource, countlessFrom);
    setTableDomains(countlessTarget, countlessTo);
    putEdge(countlessSource, countlessTarget);
    List<String> owned = new ArrayList<>(issue.owned());
    owned.addAll(idsOf(countlessFrom, countlessTo, countlessSource, countlessTarget));
    owned.add(countlessSource.getService().getId().toString());

    withCopyOf(
        owned,
        scratch -> {
          seed(scratch, orphanFrom, orphanTo, "{\"source\":\"ChildAssets\",\"assetEdges\":5}");
          seed(scratch, looped, looped, "{\"source\":\"ChildAssets\",\"assetEdges\":2}");
          seed(scratch, manualFrom, manualTo, "{\"source\":\"Manual\",\"createdBy\":\"admin\"}");
          String manualBefore = storedJson(scratch, manualFrom, manualTo);
          seed(scratch, detailsFreeFrom, detailsFreeTo, "null");
          String detailsFreeBefore = storedJson(scratch, detailsFreeFrom, detailsFreeTo);
          seed(scratch, countlessFrom, countlessTo, "{\"source\":\"ChildAssets\"}");

          DomainLineageRebuild.rebuild(scratch);

          LineageDetails rebuilt = details(scratch, issue.d1(), issue.d2());
          assertEquals(3, rebuilt.getAssetEdges(), "the three asset edges, not the service edge");
          assertEquals(LineageDetails.Source.MANUAL, rebuilt.getSource());
          assertNoEdge(scratch, orphanFrom, orphanTo);
          assertNoEdge(scratch, looped, looped);
          assertEquals(manualBefore, storedJson(scratch, manualFrom, manualTo));
          assertEquals(detailsFreeBefore, storedJson(scratch, detailsFreeFrom, detailsFreeTo));
          assertEquals(1, details(scratch, countlessFrom, countlessTo).getAssetEdges());
          String issueEdgeBefore = storedJson(scratch, issue.d1(), issue.d2());

          Map<Change, Long> secondRun = DomainLineageRebuild.rebuild(scratch);

          assertEquals(Set.of(Change.NONE), secondRun.keySet(), secondRun.toString());
          assertEquals(issueEdgeBefore, storedJson(scratch, issue.d1(), issue.d2()));
        });
  }

  @Test
  void deletingAnEdgeAfterTheRebuildKeepsTheDomainEdge(TestNamespace ns) {
    IssueTopology issue = IssueTopology.create(ns);
    putEdge(issue.t1(), issue.t2());
    assertEquals(1, assetEdges(issue.d1(), issue.d2()), "a re-sent edge creates it at one");

    withCopyOf(
        issue.owned(),
        scratch -> {
          DomainLineageRebuild.rebuild(scratch);
          writeBack(scratch, issue.d1(), issue.d2());
        });

    deleteEdge(issue.t5(), issue.t4());
    assertEquals(2, assetEdges(issue.d1(), issue.d2()));
    deleteEdge(issue.t1(), issue.t2());
    assertEquals(1, assetEdges(issue.d1(), issue.d2()));
    deleteEdge(issue.t3(), issue.t2());
    assertEdgeAbsent(issue.d1(), issue.d2());
  }

  /** The live delta subtracts what the store holds, so it needs the recount first. */
  @Test
  void rebuildThenMoveThenDeleteKeepsTheEdge(TestNamespace ns) {
    DatabaseService serviceA = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schemaA = DatabaseSchemaTestFactory.createSimple(ns, serviceA);
    DatabaseService serviceX = DatabaseServiceTestFactory.createPostgres(ns);
    Domain d0 = domain(ns, "d0");
    Domain d1 = domain(ns, "d1");
    Domain dx = domain(ns, "dx");
    setDomains(client().databaseServices(), serviceX.getId(), dx);
    Table x = table(ns, DatabaseSchemaTestFactory.createSimple(ns, serviceX), "x");
    Table t1 = table(ns, schemaA, "t1");
    Table t3 = table(ns, schemaA, "t3");
    Table t5 = table(ns, schemaA, "t5");
    putEdge(t1, x);
    setDomains(client().databaseServices(), serviceA.getId(), d0);
    forgetDomainEdge(d0, dx);
    putEdge(t3, x);
    putEdge(t5, x);
    assertEquals(2, assetEdges(d0, dx), "t1's edge predates its service's domain");

    withCopyOf(
        idsOf(serviceA, serviceX, d0, d1, dx, x, t1, t3, t5),
        scratch -> {
          DomainLineageRebuild.rebuild(scratch);
          writeBack(scratch, d0, dx);
        });
    assertEquals(3, assetEdges(d0, dx));
    setTableDomains(t1, d1);
    assertEquals(2, assetEdges(d0, dx));
    assertEquals(1, assetEdges(d1, dx));
    deleteEdge(t3, x);

    assertEquals(1, assetEdges(d0, dx));
  }

  /**
   * The issue's topology: tables t1, t3, t5 in service A and t2, t4 in service B, with the edges
   * t1→t2, t3→t2 and t5→t4 written before the services got domains D1 and D2. The domain edge is
   * then removed through the API, from the store and the domain view alike, as an older server
   * never wrote it there, so none exists until an asset edge is sent again.
   */
  record IssueTopology(Domain d1, Domain d2, Table t1, Table t2, Table t3, Table t4, Table t5) {

    /** The ids of the domains, tables and services the topology owns. */
    List<String> owned() {
      List<String> owned = new ArrayList<>(idsOf(d1, d2, t1, t2, t3, t4, t5));
      owned.add(t1.getService().getId().toString());
      owned.add(t2.getService().getId().toString());
      return owned;
    }

    static IssueTopology create(TestNamespace ns) {
      DatabaseService serviceA = DatabaseServiceTestFactory.createPostgres(ns);
      DatabaseService serviceB = DatabaseServiceTestFactory.createPostgres(ns);
      DatabaseSchema schemaA = DatabaseSchemaTestFactory.createSimple(ns, serviceA);
      DatabaseSchema schemaB = DatabaseSchemaTestFactory.createSimple(ns, serviceB);
      IssueTopology issue =
          new IssueTopology(
              domain(ns, "d1"),
              domain(ns, "d2"),
              table(ns, schemaA, "t1"),
              table(ns, schemaB, "t2"),
              table(ns, schemaA, "t3"),
              table(ns, schemaB, "t4"),
              table(ns, schemaA, "t5"));
      putEdge(issue.t1(), issue.t2());
      putEdge(issue.t3(), issue.t2());
      putEdge(issue.t5(), issue.t4());
      setDomains(client().databaseServices(), serviceA.getId(), issue.d1());
      setDomains(client().databaseServices(), serviceB.getId(), issue.d2());
      deleteEdge(issue.d1(), issue.d2());
      return issue;
    }
  }

  /** A scratch database holding the relationship rows that start at the given ids. */
  private static void withCopyOf(List<String> fromIds, Consumer<CollectionDAO> body) {
    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(scratch, RELATIONSHIPS);
          ScratchTables.copyRows(scratch, RELATIONSHIPS, "fromId", fromIds);
          body.accept(scratch.attach(CollectionDAO.class));
        });
  }

  // R2a interim: the rebuilt edge between this test's own domains replaces the server's.
  private static void writeBack(CollectionDAO scratch, Domain from, Domain to) {
    String rebuilt = storedJson(scratch, from, to);
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            shared ->
                shared
                    .attach(CollectionDAO.class)
                    .relationshipDAO()
                    .insert(
                        from.getId(), to.getId(), Entity.DOMAIN, Entity.DOMAIN, UPSTREAM, rebuilt));
  }

  private static List<String> idsOf(EntityInterface<?>... entities) {
    return Stream.of(entities).map(entity -> entity.getId().toString()).toList();
  }

  private static void forgetDomainEdge(Domain from, Domain to) {
    Entity.getCollectionDAO()
        .relationshipDAO()
        .delete(from.getId(), Entity.DOMAIN, to.getId(), Entity.DOMAIN, UPSTREAM);
  }

  private static void seed(CollectionDAO scratch, Domain from, Domain to, String lineageJson) {
    scratch
        .relationshipDAO()
        .insert(from.getId(), to.getId(), Entity.DOMAIN, Entity.DOMAIN, UPSTREAM, lineageJson);
  }

  private static void assertNoEdge(CollectionDAO dao, Domain from, Domain to) {
    assertNull(
        dao.relationshipDAO().getRecord(from.getId(), to.getId(), UPSTREAM),
        "no domain edge is expected");
  }

  private static LineageDetails details(CollectionDAO dao, Domain from, Domain to) {
    return JsonUtils.readValue(storedJson(dao, from, to), LineageDetails.class);
  }

  static String storedJson(CollectionDAO dao, Domain from, Domain to) {
    CollectionDAO.EntityRelationshipObject row =
        dao.relationshipDAO().getRecord(from.getId(), to.getId(), UPSTREAM);
    assertNotNull(row, "a stored domain edge is expected");
    return row.getJson();
  }
}
