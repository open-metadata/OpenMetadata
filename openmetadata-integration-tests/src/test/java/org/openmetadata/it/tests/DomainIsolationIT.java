package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.QueuedSearchWrites;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.HydrateLineageRequest;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestCaseResolutionStatus;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.tests.Datum;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.Severity;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Integration tests for GitHub issue #24180 — domain isolation for multi-tenant setups.
 *
 * <p>A user holding the seeded {@code DomainOnlyAccessRole} must only see lineage nodes within their
 * accessible domains (own domains, sub-domains, and domainless entities) and must only see their own
 * domains in domain listings/hierarchy/search. Admins and users without the role are unaffected.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
public class DomainIsolationIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Column COLUMN = new Column().withName("id").withDataType(ColumnDataType.INT);

  @Test
  void test_lineage_restrictedUserSeesOnlyOwnDomainNodes(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain d1 = createDomain(admin, p + "_d1", cleanup);
      Domain d2 = createDomain(admin, p + "_d2", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);

      // Chain: t0(no domain) -> t1(d1) -> t2(d2) -> t3(d1)
      Table t0 = createTable(admin, p + "_t0", schema, null, cleanup);
      Table t1 = createTable(admin, p + "_t1", schema, d1, cleanup);
      Table t2 = createTable(admin, p + "_t2", schema, d2, cleanup);
      Table t3 = createTable(admin, p + "_t3", schema, d1, cleanup);
      addLineage(admin, t0, t1);
      addLineage(admin, t1, t2);
      addLineage(admin, t2, t3);
      QueuedSearchWrites.await();

      String t1Fqn = t1.getFullyQualifiedName();
      OpenMetadataClient restricted = createRestrictedUserClient(admin, p, d1, cleanup);

      // Wait until the admin view of the full chain is fully indexed before checking the prune.
      QueuedSearchWrites.await();
      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .ignoreExceptions()
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                Set<String> adminNodes = nodeFqns(searchLineage(admin, t1Fqn));
                assertTrue(
                    adminNodes.containsAll(
                        List.of(
                            t0.getFullyQualifiedName(),
                            t1Fqn,
                            t2.getFullyQualifiedName(),
                            t3.getFullyQualifiedName())),
                    "Admin should see the full lineage chain. Saw: " + adminNodes);
              });

      Set<String> restrictedNodes = nodeFqns(searchLineage(restricted, t1Fqn));
      assertTrue(restrictedNodes.contains(t1Fqn), "Restricted user sees own-domain root");
      assertTrue(
          restrictedNodes.contains(t0.getFullyQualifiedName()),
          "Restricted user sees domainless neighbor");
      assertFalse(
          restrictedNodes.contains(t2.getFullyQualifiedName()),
          "Restricted user must NOT see foreign-domain node t2");
      assertFalse(
          restrictedNodes.contains(t3.getFullyQualifiedName()),
          "Restricted user must NOT see t3 reachable only via foreign t2 (severed)");

      // DB-graph endpoint is filtered too.
      Set<String> dbGraphNodes = dbGraphNodeFqns(restricted, "table", t1.getId().toString());
      assertFalse(
          dbGraphNodes.contains(t2.getFullyQualifiedName()),
          "DB-graph lineage must NOT expose foreign-domain node");
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_createInAnotherDomainsSchema_isDeniedEvenNamingTheCallersDomain(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain finance = createDomain(admin, p + "_fin", cleanup);
      Domain marketing = createDomain(admin, p + "_mkt", cleanup);
      DatabaseSchema financeSchema = createSchemaInDomain(admin, p + "_f", finance, cleanup);
      DatabaseSchema marketingSchema = createSchemaInDomain(admin, p + "_m", marketing, cleanup);
      OpenMetadataClient marketer = createRestrictedUserClient(admin, p, marketing, cleanup);

      assertThrows(
          ForbiddenException.class,
          () ->
              marketer
                  .tables()
                  .create(
                      new CreateTable()
                          .withName(p + "_naming_own")
                          .withDatabaseSchema(financeSchema.getFullyQualifiedName())
                          .withColumns(List.of(COLUMN))
                          .withDomains(List.of(marketing.getFullyQualifiedName()))));
      assertThrows(
          ForbiddenException.class,
          () ->
              marketer
                  .tables()
                  .create(
                      new CreateTable()
                          .withName(p + "_naming_foreign")
                          .withDatabaseSchema(marketingSchema.getFullyQualifiedName())
                          .withColumns(List.of(COLUMN))
                          .withDomains(List.of(finance.getFullyQualifiedName()))));
      Table own =
          marketer
              .tables()
              .create(
                  new CreateTable()
                      .withName(p + "_own")
                      .withDatabaseSchema(marketingSchema.getFullyQualifiedName())
                      .withColumns(List.of(COLUMN)));
      cleanup.push(() -> admin.tables().delete(own.getId()));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_tagCreateInAnotherDomainsClassification_isDenied(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain finance = createDomain(admin, p + "_fin", cleanup);
      Domain sales = createDomain(admin, p + "_sal", cleanup);
      Classification financeLabels =
          admin
              .classifications()
              .create(
                  new CreateClassification()
                      .withName(p + "_labels")
                      .withDescription("Classification in another domain")
                      .withDomains(List.of(finance.getFullyQualifiedName())));
      cleanup.push(
          () ->
              admin
                  .classifications()
                  .delete(
                      financeLabels.getId().toString(),
                      Map.of("recursive", "true", "hardDelete", "true")));
      OpenMetadataClient seller = createRestrictedUserClient(admin, p, sales, cleanup);

      assertThrows(
          ForbiddenException.class,
          () ->
              seller
                  .tags()
                  .create(
                      new CreateTag()
                          .withName("approved")
                          .withDescription("Tag in another domain's classification")
                          .withClassification(financeLabels.getFullyQualifiedName())));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_putOnASoftDeletedTableOutsideTheCallersDomain_isDenied(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain finance = createDomain(admin, p + "_fin", cleanup);
      Domain marketing = createDomain(admin, p + "_mkt", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table table = createTable(admin, p + "_ledger", schema, finance, cleanup);
      admin.tables().delete(table.getId().toString());
      OpenMetadataClient marketer = createRestrictedUserClient(admin, p, marketing, cleanup);

      assertThrows(
          ForbiddenException.class,
          () ->
              marketer
                  .getHttpClient()
                  .execute(
                      HttpMethod.PUT,
                      "/v1/tables",
                      new CreateTable()
                          .withName(table.getName())
                          .withDatabaseSchema(schema.getFullyQualifiedName())
                          .withColumns(List.of(COLUMN))
                          .withDescription("Rewritten"),
                      Table.class));
      assertTrue(
          admin.tables().get(table.getId().toString(), null, "deleted").getDeleted(),
          "The table must stay soft-deleted");
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_columnAndLineageHydrateOfAnotherDomainsTable_areDenied(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain finance = createDomain(admin, p + "_fin", cleanup);
      Domain marketing = createDomain(admin, p + "_mkt", cleanup);
      Table ledger = createTable(admin, p + "_ledger", createSchema(ns, cleanup), finance, cleanup);
      OpenMetadataClient marketer = createRestrictedUserClient(admin, p, marketing, cleanup);

      String columnPath =
          "/v1/columns/name/"
              + URLEncoder.encode(
                  ledger.getFullyQualifiedName() + "." + COLUMN.getName(), StandardCharsets.UTF_8)
              + "?entityType=table";
      assertThrows(
          ForbiddenException.class,
          () -> marketer.getHttpClient().executeForString(HttpMethod.GET, columnPath, null));

      HydrateLineageRequest hydrate =
          new HydrateLineageRequest()
              .withEntities(
                  List.of(new EntityReference().withType(Entity.TABLE).withId(ledger.getId())));
      JsonNode response =
          MAPPER.readTree(
              marketer
                  .getHttpClient()
                  .executeForString(HttpMethod.POST, "/v1/lineage/hydrate", hydrate));
      assertFalse(response.path("entitiesByType").has(Entity.TABLE), response.toString());
      assertEquals(1, response.path("droppedCount").asInt(), response.toString());
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_referenceListsLeaveOutEntitiesOfAnotherDomain(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain finance = createDomain(admin, p + "_fin", cleanup);
      Domain marketing = createDomain(admin, p + "_mkt", cleanup);
      String ownerName = p + "_owner";
      User owner =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName(ownerName)
                      .withEmail(ownerName + "@test.openmetadata.org"));
      cleanup.push(() -> admin.users().delete(owner.getId()));
      Table ledger = createTable(admin, p + "_ledger", createSchema(ns, cleanup), finance, cleanup);
      admin
          .tables()
          .patch(
              ledger.getId(),
              MAPPER.readTree(
                  "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\""
                      + owner.getId()
                      + "\",\"type\":\"user\"}]}]"));
      Team financeTeam =
          admin
              .teams()
              .create(
                  new CreateTeam()
                      .withName(p + "_finteam")
                      .withTeamType(CreateTeam.TeamType.DEPARTMENT)
                      .withDomains(List.of(finance.getFullyQualifiedName())));
      cleanup.push(
          () ->
              admin
                  .teams()
                  .delete(
                      financeTeam.getId().toString(),
                      Map.of("hardDelete", "true", "recursive", "true")));
      OpenMetadataClient marketer = createRestrictedUserClient(admin, p, marketing, cleanup);

      User seenOwner = marketer.users().getByName(ownerName, "owns");
      assertFalse(
          seenOwner.getOwns().stream().anyMatch(ref -> ref.getId().equals(ledger.getId())),
          "owns must not name another domain's table");
      Team organization = marketer.teams().getByName("Organization", "children");
      assertFalse(
          organization.getChildren().stream()
              .anyMatch(ref -> ref.getId().equals(financeTeam.getId())),
          "children must not name another domain's team");
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_userDomainChange_appliesToAuthorizationImmediately(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_d1", cleanup);
      Table table = createTable(admin, p + "_t1", createSchema(ns, cleanup), domain, cleanup);
      Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
      String email = p + "_late@test.openmetadata.org";
      User user =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName(p + "_late")
                      .withEmail(email)
                      .withRoles(List.of(domainOnlyRole.getId())));
      cleanup.push(() -> admin.users().delete(user.getId()));
      OpenMetadataClient client = SdkClients.createClient(email, email, new String[] {});
      String tableId = table.getId().toString();

      // The denied read caches the domainless user for authorization
      assertThrows(ForbiddenException.class, () -> client.tables().get(tableId));

      User withDomain = admin.users().get(user.getId().toString(), "domains");
      withDomain.setDomains(List.of(domain.getEntityReference()));
      admin.users().update(user.getId().toString(), withDomain);

      assertEquals(tableId, client.tables().get(tableId).getId().toString());
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_adminRevocation_appliesToAuthorizationImmediately(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_d1", cleanup);
      Table table = createTable(admin, p + "_t1", createSchema(ns, cleanup), domain, cleanup);
      Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
      String email = p + "_exadmin@test.openmetadata.org";
      User user =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName(p + "_exadmin")
                      .withEmail(email)
                      .withIsAdmin(true)
                      .withRoles(List.of(domainOnlyRole.getId())));
      cleanup.push(() -> admin.users().delete(user.getId()));
      OpenMetadataClient client = SdkClients.createClient(email, email, new String[] {});
      String tableId = table.getId().toString();

      // The admin read caches the user for authorization
      assertEquals(tableId, client.tables().get(tableId).getId().toString());

      User demoted = admin.users().get(user.getId().toString());
      demoted.setIsAdmin(false);
      admin.users().update(user.getId().toString(), demoted);

      assertThrows(ForbiddenException.class, () -> client.tables().get(tableId));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_teamDomainChange_appliesToMemberAuthorizationImmediately(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_d1", cleanup);
      Table table = createTable(admin, p + "_t1", createSchema(ns, cleanup), domain, cleanup);
      Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
      String email = p + "_member@test.openmetadata.org";
      User user =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName(p + "_member")
                      .withEmail(email)
                      .withRoles(List.of(domainOnlyRole.getId())));
      cleanup.push(() -> admin.users().delete(user.getId()));
      Team team =
          admin
              .teams()
              .create(
                  new CreateTeam()
                      .withName(p + "_team")
                      .withTeamType(CreateTeam.TeamType.GROUP)
                      .withUsers(List.of(user.getId())));
      cleanup.push(() -> admin.teams().delete(team.getId()));
      OpenMetadataClient client = SdkClients.createClient(email, email, new String[] {});
      String tableId = table.getId().toString();

      // The denied read caches the member, who has no domain yet, for authorization
      assertThrows(ForbiddenException.class, () -> client.tables().get(tableId));

      Team withDomain = admin.teams().get(team.getId().toString(), "domains");
      withDomain.setDomains(List.of(domain.getEntityReference()));
      admin.teams().update(team.getId().toString(), withDomain);

      assertEquals(tableId, client.tables().get(tableId).getId().toString());
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_domainRename_keepsMemberAccess(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_d1", cleanup);
      Table table = createTable(admin, p + "_t1", createSchema(ns, cleanup), domain, cleanup);
      Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
      String email = p + "_member@test.openmetadata.org";
      User user =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName(p + "_member")
                      .withEmail(email)
                      .withDomains(List.of(domain.getFullyQualifiedName()))
                      .withRoles(List.of(domainOnlyRole.getId())));
      cleanup.push(() -> admin.users().delete(user.getId()));
      OpenMetadataClient client = SdkClients.createClient(email, email, new String[] {});
      String tableId = table.getId().toString();

      // The allowed read caches the member with the domain's original FQN
      assertEquals(tableId, client.tables().get(tableId).getId().toString());

      Domain renamed = admin.domains().get(domain.getId().toString());
      renamed.setName(p + "_d1_renamed");
      admin.domains().update(domain.getId().toString(), renamed);

      assertEquals(tableId, client.tables().get(tableId).getId().toString());
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_domainDeleteAndRecreate_formerMemberDenied(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String domainName = p + "_dr";
      Domain oldDomain = createDomain(admin, domainName, cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table oldTable = createTable(admin, p + "_t_old", schema, oldDomain, cleanup);
      Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
      String email = p + "_former@test.openmetadata.org";
      User user =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName(p + "_former")
                      .withEmail(email)
                      .withDomains(List.of(oldDomain.getFullyQualifiedName()))
                      .withRoles(List.of(domainOnlyRole.getId())));
      cleanup.push(() -> admin.users().delete(user.getId()));
      OpenMetadataClient client = SdkClients.createClient(email, email, new String[] {});

      // Caches the member's context holding the old domain's FQN
      assertEquals(
          oldTable.getId().toString(),
          client.tables().get(oldTable.getId().toString()).getId().toString());

      admin
          .domains()
          .delete(oldDomain.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      Domain newDomain = createDomain(admin, domainName, cleanup);
      Table newTable = createTable(admin, p + "_t_new", schema, newDomain, cleanup);

      assertThrows(
          ForbiddenException.class,
          () -> client.tables().get(newTable.getId().toString()),
          "A member of the deleted domain must not reach the same-named new domain's assets");
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_parentDomainRename_keepsParentAndSubDomainMembersAccess(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain parent = createDomain(admin, p + "_par", cleanup);
      Domain sub = createSubDomain(admin, p + "_sub", parent, cleanup);
      Table table = createTable(admin, p + "_t1", createSchema(ns, cleanup), sub, cleanup);
      OpenMetadataClient parentMember =
          createRestrictedUserClient(admin, p + "_pm", parent, cleanup);
      OpenMetadataClient subMember = createRestrictedUserClient(admin, p + "_sm", sub, cleanup);
      String tableId = table.getId().toString();

      // The allowed reads cache both members with the original parent and sub-domain FQNs
      assertEquals(tableId, parentMember.tables().get(tableId).getId().toString());
      assertEquals(tableId, subMember.tables().get(tableId).getId().toString());

      Domain renamed = admin.domains().get(parent.getId().toString());
      renamed.setName(p + "_par_renamed");
      admin.domains().update(parent.getId().toString(), renamed);

      assertEquals(tableId, parentMember.tables().get(tableId).getId().toString());
      assertEquals(
          tableId,
          subMember.tables().get(tableId).getId().toString(),
          "Renaming the parent changes the sub-domain's FQN too");
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_domainRename_keepsTeamInheritedMemberAccess(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_td", cleanup);
      Table table = createTable(admin, p + "_t1", createSchema(ns, cleanup), domain, cleanup);
      Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
      String email = p + "_inherits@test.openmetadata.org";
      User user =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName(p + "_inherits")
                      .withEmail(email)
                      .withRoles(List.of(domainOnlyRole.getId())));
      cleanup.push(() -> admin.users().delete(user.getId()));
      Team team =
          admin
              .teams()
              .create(
                  new CreateTeam()
                      .withName(p + "_team")
                      .withTeamType(CreateTeam.TeamType.GROUP)
                      .withDomains(List.of(domain.getFullyQualifiedName()))
                      .withUsers(List.of(user.getId())));
      cleanup.push(() -> admin.teams().delete(team.getId()));
      OpenMetadataClient client = SdkClients.createClient(email, email, new String[] {});
      String tableId = table.getId().toString();

      // The allowed read caches the member with the domain it inherits from its team
      assertEquals(tableId, client.tables().get(tableId).getId().toString());

      Domain renamed = admin.domains().get(domain.getId().toString());
      renamed.setName(p + "_td_renamed");
      admin.domains().update(domain.getId().toString(), renamed);

      assertEquals(tableId, client.tables().get(tableId).getId().toString());
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_lineage_userWithoutRoleSeesFullChain(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain d1 = createDomain(admin, p + "_d1", cleanup);
      Domain d2 = createDomain(admin, p + "_d2", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table t1 = createTable(admin, p + "_t1", schema, d1, cleanup);
      Table t2 = createTable(admin, p + "_t2", schema, d2, cleanup);
      addLineage(admin, t1, t2);
      QueuedSearchWrites.await();

      String t1Fqn = t1.getFullyQualifiedName();
      OpenMetadataClient plainUser = createPlainUserClient(admin, p, cleanup);

      QueuedSearchWrites.await();
      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .ignoreExceptions()
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                Set<String> nodes = nodeFqns(searchLineage(plainUser, t1Fqn));
                assertTrue(
                    nodes.contains(t1Fqn) && nodes.contains(t2.getFullyQualifiedName()),
                    "A user WITHOUT DomainOnlyAccessRole must see the full lineage. Saw: " + nodes);
              });
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_domainListing_restrictedUserSeesOnlyOwnDomains(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain d1 = createDomain(admin, p + "_d1", cleanup);
      Domain d2 = createDomain(admin, p + "_d2", cleanup);
      OpenMetadataClient restricted = createRestrictedUserClient(admin, p, d1, cleanup);

      Set<String> listNames = domainNames(restricted, "/v1/domains?limit=1000");
      assertTrue(listNames.contains(d1.getFullyQualifiedName()), "Own domain visible in list");
      assertFalse(listNames.contains(d2.getFullyQualifiedName()), "Foreign domain hidden in list");

      Set<String> hierarchyNames = hierarchyNames(restricted);
      assertTrue(hierarchyNames.contains(d1.getName()), "Own domain visible in hierarchy");
      assertFalse(hierarchyNames.contains(d2.getName()), "Foreign domain hidden in hierarchy");

      Set<String> adminList = domainNames(admin, "/v1/domains?limit=1000");
      assertTrue(
          adminList.contains(d1.getFullyQualifiedName())
              && adminList.contains(d2.getFullyQualifiedName()),
          "Admin sees all domains");
    } finally {
      drain(cleanup);
    }
  }

  /**
   * The asset-count map is keyed by domain FQN, so it must not name a domain the restricted user's
   * own listing hides.
   */
  @Test
  void test_domainAssetCounts_restrictedUserSeesOnlyOwnDomains(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain d1 = createDomain(admin, p + "_d1", cleanup);
      Domain d2 = createDomain(admin, p + "_d2", cleanup);
      OpenMetadataClient restricted = createRestrictedUserClient(admin, p, d1, cleanup);

      Set<String> restrictedKeys = countKeys(restricted, "/v1/domains/assets/counts");
      assertTrue(restrictedKeys.contains(d1.getFullyQualifiedName()), "Own domain is counted");
      assertFalse(restrictedKeys.contains(d2.getFullyQualifiedName()), "Foreign domain hidden");

      Set<String> adminKeys = countKeys(admin, "/v1/domains/assets/counts");
      assertTrue(
          adminKeys.contains(d1.getFullyQualifiedName())
              && adminKeys.contains(d2.getFullyQualifiedName()),
          "Admin counts every domain");
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_domainSearch_restrictedUserSeesOnlyOwnDomains(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain d1 = createDomain(admin, p + "_d1", cleanup);
      Domain d2 = createDomain(admin, p + "_d2", cleanup);
      OpenMetadataClient restricted = createRestrictedUserClient(admin, p, d1, cleanup);

      // Domain-index search isolation is driven through search RBAC, which is gated on the search
      // toggle
      // of RBAC preferences.
      boolean originalAccessControl = enableSearchAccessControl(admin);
      cleanup.push(() -> restoreSearchAccessControl(admin, originalAccessControl));

      String d2Fqn = d2.getFullyQualifiedName();
      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .ignoreExceptions()
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                Set<String> searchNames = domainSearchFqns(restricted);
                assertTrue(
                    searchNames.contains(d1.getFullyQualifiedName()),
                    "Own domain visible in search. Saw: " + searchNames);
                assertFalse(
                    searchNames.contains(d2Fqn),
                    "Foreign domain hidden in search. Saw: " + searchNames);
              });
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_entityTypeCounts_respectPermissionsAndCachePrincipal(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String prefix = ns.shortPrefix();
      Domain own = createDomain(admin, prefix + "_own", cleanup);
      createDomain(admin, prefix + "_foreign", cleanup);
      OpenMetadataClient restricted = createRestrictedUserClient(admin, prefix, own, cleanup);
      boolean original = enableSearchAccessControl(admin);
      cleanup.push(() -> restoreSearchAccessControl(admin, original));
      // Wait only until both domains are searchable for each caller; each poll of the full matrix
      // makes twelve requests, which outlasts the timeout on a loaded search node.
      Awaitility.await("both domains indexed")
          .atMost(Duration.ofSeconds(30))
          .ignoreExceptions()
          .untilAsserted(
              () -> {
                assertEquals(2, domainCount(admin, prefix, false));
                assertEquals(1, domainCount(restricted, prefix, false));
              });
      for (boolean includeTopHit : List.of(false, true)) {
        assertEquals(2, domainCount(admin, prefix, includeTopHit));
        assertEquals(1, domainCount(restricted, prefix, includeTopHit));
        assertEquals(2, domainCount(admin, prefix, includeTopHit));
      }
    } finally {
      drain(cleanup);
    }
  }

  private long domainCount(OpenMetadataClient client, String prefix, boolean includeTopHit)
      throws Exception {
    JsonNode results =
        MAPPER.readTree(client.search().query(prefix + "*").index("domain").size(100).execute());
    JsonNode counts =
        client
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/search/entityTypeCounts",
                null,
                JsonNode.class,
                RequestOptions.builder()
                    .queryParam("q", prefix + "*")
                    .queryParam("index", "domain")
                    .queryParam("include_top_hit", Boolean.toString(includeTopHit))
                    .build());
    assertEquals(results.at("/hits/total/value").asLong(), counts.at("/hits/total/value").asLong());
    return counts.at("/hits/total/value").asLong();
  }

  @Test
  void test_assetSearch_botIsNarrowedByItsOwnPolicy(TestNamespace ns) throws Exception {
    // #30023: SearchUtils#shouldApplyRbacConditions skipped policy injection whenever the caller
    // was a bot, and a skipped injection leaves the query matching everything rather than failing
    // closed. Bot-authenticated tokens are the standard MCP wiring, so search_metadata ignored the
    // caller's policies entirely.
    //
    // Neither bot here has any domain. That is deliberate: asset and domain search are both
    // narrowed by a separate, domain-field-driven mechanism that applies even to a caller whose
    // RBAC allow side compiles to match_all, so any domain-based assertion would pass with or
    // without this fix.
    //
    // The narrowing is a DENY rather than a resource-scoped allow because OpenMetadata attaches
    // DefaultBotRole to every bot user, and its DataConsumerPolicy grants an unconditioned ViewAll
    // on All resources. Allow rules are OR'd, so every bot's allow side is match_all and an extra
    // allow rule can never narrow one. Denies are AND'd as mustNot regardless of the allow side,
    // which is also why the seeded, deny-based DomainOnlyAccessRole works where a hand-written
    // allow-only domain role would not.
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table table = createTable(admin, p + "_scoped_asset", schema, null, cleanup);
      String tableFqn = table.getFullyQualifiedName();

      Role tableDenyRole = createResourceDenyRole(admin, p, "table", cleanup);
      OpenMetadataClient scopedBot =
          createBotClient(admin, p + "_tabdeny", null, List.of(tableDenyRole.getId()), cleanup);
      OpenMetadataClient unscopedBot =
          createBotClient(admin, p + "_norole", null, List.of(), cleanup);

      boolean originalAccessControl = enableSearchAccessControl(admin);
      cleanup.push(() -> restoreSearchAccessControl(admin, originalAccessControl));

      // Control: the table is indexed and visible to a bot whose policies do not restrict it.
      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .ignoreExceptions()
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                assertTrue(
                    tableSearchFqns(admin, p).contains(tableFqn), "Admin must see the table");
                assertTrue(
                    tableSearchFqns(unscopedBot, p).contains(tableFqn),
                    "A bot with no role compiles to match_all and must see the table");
              });

      Set<String> scopedBotTables = tableSearchFqns(scopedBot, p);
      assertFalse(
          scopedBotTables.contains(tableFqn),
          "A bot denied ViewAll on tables must not see them in search. Seeing it means the "
              + "caller's policies were never compiled into the query. Saw: "
              + scopedBotTables);
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_assetSearch_stockBotIsUnaffected(TestNamespace ns) throws Exception {
    // The seeded bots carry an unconditioned ViewAll on All resources, which compiles to match_all,
    // so applying their policies must not narrow anything.
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain d1 = createDomain(admin, p + "_stockd1", cleanup);
      Domain d2 = createDomain(admin, p + "_stockd2", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table t1 = createTable(admin, p + "_stock_t1", schema, d1, cleanup);
      Table t2 = createTable(admin, p + "_stock_t2", schema, d2, cleanup);

      boolean originalAccessControl = enableSearchAccessControl(admin);
      cleanup.push(() -> restoreSearchAccessControl(admin, originalAccessControl));

      OpenMetadataClient ingestionBot = SdkClients.ingestionBotClient();
      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .ignoreExceptions()
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                Set<String> botTables = tableSearchFqns(ingestionBot, p);
                assertTrue(
                    botTables.containsAll(
                        List.of(t1.getFullyQualifiedName(), t2.getFullyQualifiedName())),
                    "A stock bot keeps its full view. Saw: " + botTables);
              });
    } finally {
      drain(cleanup);
    }
  }

  /**
   * With search access control on, each DomainOnlyAccessRole user finds their own domain's table
   * and a domainless one, never the other tenant's; an admin finds both tenants' tables.
   */
  @Test
  void test_assetSearch_restrictedUsersFindOwnAndDomainlessTablesOnly(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain tenantA = createDomain(admin, p + "_tenantA", cleanup);
      Domain tenantB = createDomain(admin, p + "_tenantB", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      String tableA =
          createTable(admin, p + "_ta", schema, tenantA, cleanup).getFullyQualifiedName();
      String tableB =
          createTable(admin, p + "_tb", schema, tenantB, cleanup).getFullyQualifiedName();
      String domainless =
          createTable(admin, p + "_tnone", schema, null, cleanup).getFullyQualifiedName();
      OpenMetadataClient userA = createRestrictedUserClient(admin, p + "a", tenantA, cleanup);
      OpenMetadataClient userB = createRestrictedUserClient(admin, p + "b", tenantB, cleanup);

      boolean originalAccessControl = enableSearchAccessControl(admin);
      cleanup.push(() -> restoreSearchAccessControl(admin, originalAccessControl));

      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                Set<String> adminTables = tableSearchFqns(admin, p);
                assertTrue(
                    adminTables.containsAll(List.of(tableA, tableB, domainless)),
                    "Admin finds both tenants' tables. Saw: " + adminTables);
                Set<String> seenByA = tableSearchFqns(userA, p);
                assertTrue(
                    seenByA.containsAll(List.of(tableA, domainless)),
                    "userA finds tenantA and domainless tables. Saw: " + seenByA);
                assertFalse(seenByA.contains(tableB), "userA must not find tenantB's table");
                Set<String> seenByB = tableSearchFqns(userB, p);
                assertTrue(
                    seenByB.containsAll(List.of(tableB, domainless)),
                    "userB finds tenantB and domainless tables. Saw: " + seenByB);
                assertFalse(seenByB.contains(tableA), "userB must not find tenantA's table");
              });
    } finally {
      drain(cleanup);
    }
  }

  /** The ingestion bot reads assets moved into a domain, and their service once it joins too. */
  @Test
  void test_ingestionBot_readsDomainAssetsAndServices(final TestNamespace ns) throws Exception {
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      for (final String suffix : List.of("_ingest1", "_ingest2")) {
        assertBotReadsDomainTableAndService(ns, ns.shortPrefix() + suffix, cleanup);
      }
    } finally {
      drain(cleanup);
    }
  }

  /** A table moved into a new domain, then its service, both read back with that domain. */
  private void assertBotReadsDomainTableAndService(
      final TestNamespace ns, final String name, final Deque<Runnable> cleanup) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final OpenMetadataClient bot = SdkClients.ingestionBotClient();
    final Domain domain = createDomain(admin, name, cleanup);
    final DatabaseSchema schema = createSchema(ns, cleanup);
    final Table table = createTable(admin, name, schema, null, cleanup);
    addAssetsToDomain(admin, domain, table.getEntityReference());
    assertEquals(
        List.of(domain.getFullyQualifiedName()),
        domainFqns(bot.tables().get(table.getId().toString(), "domains").getDomains()));
    final String serviceId = schema.getService().getId().toString();
    moveServiceToDomain(admin, serviceId, domain);
    assertEquals(
        List.of(domain.getFullyQualifiedName()),
        domainFqns(bot.databaseServices().get(serviceId, "domains").getDomains()));
  }

  private void moveServiceToDomain(
      final OpenMetadataClient admin, final String serviceId, final Domain domain) {
    final DatabaseService service = admin.databaseServices().get(serviceId, "domains");
    service.setDomains(List.of(domain.getEntityReference()));
    admin.databaseServices().update(service.getId().toString(), service);
  }

  private void addAssetsToDomain(
      final OpenMetadataClient admin, final Domain domain, final EntityReference asset) {
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/domains/" + domain.getFullyQualifiedName() + "/assets/add",
            new BulkAssets().withAssets(List.of(asset)).withDryRun(false),
            Void.class);
  }

  private List<String> domainFqns(final List<EntityReference> domains) {
    return domains.stream().map(EntityReference::getFullyQualifiedName).toList();
  }

  @Test
  void test_ingestionBot_readsDomainAssetAndService(TestNamespace ns) throws Exception {
    // Moved from playwright Flow/IngestionBot.spec.ts, which drove the UI with the ingestion bot's
    // token. The UI now rejects bot tokens, so the same guarantee is checked here at the API. The
    // stored bot JWT (isBot / tokenType=BOT claims) is used rather than a minted one so the request
    // takes the same server path as real ingestion traffic.
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_ingbot", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table table = createTable(admin, p + "_ingbot_t", schema, domain, cleanup);

      String serviceId = schema.getService().getId().toString();
      DatabaseService service = admin.databaseServices().get(serviceId, "domains");
      service.setDomains(List.of(domain.getEntityReference()));
      admin.databaseServices().update(serviceId, service);

      OpenMetadataClient ingestionBot = storedIngestionBotClient(admin);
      String domainFqn = domain.getFullyQualifiedName();

      Table botTable = ingestionBot.tables().get(table.getId().toString(), "domains");
      assertEquals(domainFqn, botTable.getDomains().get(0).getFullyQualifiedName());

      DatabaseService botService = ingestionBot.databaseServices().get(serviceId, "domains");
      assertEquals(domainFqn, botService.getDomains().get(0).getFullyQualifiedName());
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_lineage_restrictedBotSeesOnlyOwnDomainNodes(TestNamespace ns) throws Exception {
    // Deliberately does NOT enable search access control: the lineage prune is gated on the role
    // alone (DomainAccessFilter#shouldApply), independently of the search RBAC setting.
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain d1 = createDomain(admin, p + "_lbotd1", cleanup);
      Domain d2 = createDomain(admin, p + "_lbotd2", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);

      Table t1 = createTable(admin, p + "_lbot_t1", schema, d1, cleanup);
      Table t2 = createTable(admin, p + "_lbot_t2", schema, d2, cleanup);
      addLineage(admin, t1, t2);
      QueuedSearchWrites.await();

      String t1Fqn = t1.getFullyQualifiedName();
      String t2Fqn = t2.getFullyQualifiedName();
      OpenMetadataClient restrictedBot = createRestrictedBotClient(admin, p, d1, cleanup);

      QueuedSearchWrites.await();
      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .ignoreExceptions()
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                Set<String> adminNodes = nodeFqns(searchLineage(admin, t1Fqn));
                assertTrue(
                    adminNodes.containsAll(List.of(t1Fqn, t2Fqn)),
                    "Admin should see the full chain first. Saw: " + adminNodes);
              });

      Set<String> botNodes = nodeFqns(searchLineage(restrictedBot, t1Fqn));
      assertTrue(botNodes.contains(t1Fqn), "Domain-scoped bot sees its own-domain root");
      assertFalse(
          botNodes.contains(t2Fqn),
          "Foreign-domain node must be pruned for a domain-scoped bot. Saw: " + botNodes);
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void test_domainOnlyUser_cannotChangeAdministrationResources(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_gd", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table ownTable = createTable(admin, p + "_gt", schema, domain, cleanup);
      Table domainlessTable = createTable(admin, p + "_gnt", schema, null, cleanup);
      Team team =
          admin
              .teams()
              .create(
                  new CreateTeam().withName(p + "_gteam").withTeamType(CreateTeam.TeamType.GROUP));
      cleanup.push(() -> admin.teams().delete(team.getId().toString()));
      createResourceDenyRole(admin, p, "chart", cleanup);
      Policy policy = admin.policies().getByName(p + "_chartDenyPolicy");
      // A policy in the user's own domain still governs users outside it
      Policy policyInDomain =
          admin
              .policies()
              .create(
                  new CreatePolicy()
                      .withName(p + "_domainPolicy")
                      .withDomains(List.of(domain.getFullyQualifiedName()))
                      .withRules(policy.getRules()));
      cleanup.push(() -> admin.policies().delete(policyInDomain.getId()));
      createBotClient(admin, p + "_tok", null, List.of(), cleanup);
      User bot = admin.users().getByName(p + "_tok_bot");
      OpenMetadataClient client = createRestrictedUserClient(admin, p, domain, cleanup);
      // Every user may edit descriptions (DataConsumer), so change fields only EditAll covers
      JsonNode allowRule =
          MAPPER.readTree(
              "[{\"op\":\"replace\",\"path\":\"/rules/0/effect\",\"value\":\"allow\"}]");
      JsonNode rename =
          MAPPER.readTree("[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"changed\"}]");

      // Apps stay runnable as configured (e.g. AutoPilot for a service), but not reconfigurable
      String app = "/v1/apps/name/SearchIndexingApplication";
      assertThrows(
          ForbiddenException.class,
          () -> client.getHttpClient().executeForString(HttpMethod.PATCH, app, rename));
      JsonNode appPermissions =
          MAPPER.readTree(
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET, "/v1/permissions/app/name/SearchIndexingApplication", null));
      assertEquals("allow", access(appPermissions, "Trigger"));
      assertEquals("deny", access(appPermissions, "EditAll"));

      // Policies and bots in any domain, and teams in no domain: readable, not changeable
      assertEquals(policy.getId(), client.policies().get(policy.getId().toString()).getId());
      assertThrows(
          ForbiddenException.class,
          () -> client.policies().patch(policy.getId().toString(), allowRule));
      assertThrows(
          ForbiddenException.class,
          () -> client.policies().patch(policyInDomain.getId().toString(), allowRule));
      assertThrows(
          ForbiddenException.class,
          () -> client.users().generateToken(bot.getId(), JWTTokenExpiry.OneHour));
      assertThrows(
          ForbiddenException.class, () -> client.teams().patch(team.getId().toString(), rename));

      // Assets in the user's own domain, and assets in no domain, stay fully editable
      Table patched = client.tables().patch(ownTable.getId().toString(), rename);
      assertEquals("changed", patched.getDisplayName());
      Table patchedDomainless = client.tables().patch(domainlessTable.getId().toString(), rename);
      assertEquals("changed", patchedDomainless.getDisplayName());
    } finally {
      drain(cleanup);
    }
  }

  private static String access(JsonNode resourcePermission, String operation) {
    for (JsonNode permission : resourcePermission.path("permissions")) {
      if (operation.equals(permission.path("operation").asText())) {
        return permission.path("access").asText();
      }
    }
    return null;
  }

  // Task /v1/tasks domain isolation is covered comprehensively by
  // TaskResourceIT.testDomainOnlyUserCanOnlyListTasksFromAllowedDomains (a domain-only user there
  // also carries a baseline role, which the bare DomainOnlyAccessRole strips). The UI task list is
  // additionally exercised by playwright DomainIsolation/DomainTaskIsolation.spec.ts.

  @Test
  void test_incidents_restrictedUserSeesOnlyOwnDomain(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain ownDomain = createDomain(admin, p + "_d1", cleanup);
      Domain foreignDomain = createDomain(admin, p + "_d2", cleanup);
      DatabaseSchema schema = createShortNamedSchema(admin, p, cleanup);
      Table ownTable = createTable(admin, p + "_own", schema, ownDomain, cleanup);
      Table foreignTable = createTable(admin, p + "_foreign", schema, foreignDomain, cleanup);

      // Lists INT among its supported types, so it fits the INT `id` column the incidents are on.
      String testDefinitionFqn = "columnValuesToBeNotNull";
      String ownIncidentFqn = createIncident(admin, ownTable, p + "_own_tc", testDefinitionFqn);
      String foreignIncidentFqn =
          createIncident(admin, foreignTable, p + "_foreign_tc", testDefinitionFqn);

      OpenMetadataClient restricted = createRestrictedUserClient(admin, p, ownDomain, cleanup);

      // Incident listing isolation is driven through search RBAC, which is gated on the search
      // toggle
      // of RBAC preferences.
      boolean originalAccessControl = enableSearchAccessControl(admin);
      cleanup.push(() -> restoreSearchAccessControl(admin, originalAccessControl));

      Awaitility.await("Incident manager listing honours domain isolation")
          .atMost(Duration.ofSeconds(90))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                for (boolean latest : new boolean[] {false, true}) {
                  Set<String> visible = incidentTestCaseFqns(restricted, latest);
                  assertTrue(
                      visible.contains(ownIncidentFqn),
                      "Own-domain incident visible (latest=" + latest + "). Saw: " + visible);
                  assertFalse(
                      visible.contains(foreignIncidentFqn),
                      "Foreign-domain incident hidden (latest=" + latest + "). Saw: " + visible);
                }
              });
    } finally {
      drain(cleanup);
    }
  }

  /**
   * A user with no domain sends no {@code domain} param, so the server-side policy is the only thing
   * that can withhold an incident from them (issue #31740). A user with a domain is no guard here:
   * the page sends {@code domain=<their domain>}, which hides foreign incidents on its own.
   */
  @Test
  void test_incidents_userWithoutDomainSeesOnlyDomainlessIncidents(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_d1", cleanup);
      DatabaseSchema schema = createShortNamedSchema(admin, p, cleanup);
      Table domainTable = createTable(admin, p + "_domain", schema, domain, cleanup);
      Table domainlessTable = createTable(admin, p + "_nodomain", schema, null, cleanup);

      String testDefinitionFqn = "columnValuesToBeNotNull";
      String domainIncidentFqn =
          createIncident(admin, domainTable, p + "_domain_tc", testDefinitionFqn);
      String domainlessIncidentFqn =
          createIncident(admin, domainlessTable, p + "_nodomain_tc", testDefinitionFqn);

      OpenMetadataClient noDomainUser =
          createDomainOnlyUserClient(admin, p + "_nodomain", List.of(), cleanup);

      boolean originalAccessControl = enableSearchAccessControl(admin);
      cleanup.push(() -> restoreSearchAccessControl(admin, originalAccessControl));

      Awaitility.await("Incident listing withholds domain incidents from a domainless user")
          .atMost(Duration.ofSeconds(90))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                Set<String> adminVisible = incidentTestCaseFqns(admin, true);
                assertTrue(
                    adminVisible.containsAll(List.of(domainIncidentFqn, domainlessIncidentFqn)),
                    "Admin sees incidents from every domain. Saw: " + adminVisible);
                for (boolean latest : new boolean[] {false, true}) {
                  Set<String> visible = incidentTestCaseFqns(noDomainUser, latest);
                  assertTrue(
                      visible.contains(domainlessIncidentFqn),
                      "Domainless incident visible (latest=" + latest + "). Saw: " + visible);
                  assertFalse(
                      visible.contains(domainIncidentFqn),
                      "Domain incident hidden (latest=" + latest + "). Saw: " + visible);
                }
              });
    } finally {
      drain(cleanup);
    }
  }

  /** Creates a column-level test case on {@code table} plus an open incident for it. */
  private String createIncident(
      OpenMetadataClient admin, Table table, String name, String testDefinitionFqn) {
    TestCase testCase =
        admin
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(name)
                    .withEntityLink(
                        "<#E::table::" + table.getFullyQualifiedName() + "::columns::id>")
                    .withTestDefinition(testDefinitionFqn));
    admin
        .testCaseResolutionStatuses()
        .create(
            new CreateTestCaseResolutionStatus()
                .withTestCaseResolutionStatusType(TestCaseResolutionStatusTypes.New)
                .withTestCaseReference(testCase.getFullyQualifiedName())
                .withSeverity(Severity.Severity2));
    return testCase.getFullyQualifiedName();
  }

  /**
   * @param latest {@code true} exercises the aggregation branch of the listing, which picks the
   *     latest status per test case through a different server path than the plain search listing.
   *     Both must enforce the caller's policies, otherwise {@code latest=true} is a trivial bypass.
   */
  private Set<String> incidentTestCaseFqns(OpenMetadataClient client, boolean latest)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/dataQuality/testCases/testCaseIncidentStatus/search/list",
                null,
                RequestOptions.builder()
                    .queryParam("limit", "1000")
                    .queryParam("latest", String.valueOf(latest))
                    .build());
    Set<String> fqns = new HashSet<>();
    for (JsonNode incident : MAPPER.readTree(response).path("data")) {
      JsonNode reference = incident.path("testCaseReference");
      if (reference.hasNonNull("fullyQualifiedName")) {
        fqns.add(reference.get("fullyQualifiedName").asText());
      }
    }
    return fqns;
  }

  @Test
  void test_subDomain_parentDomainUserSeesSubDomainAssetsAndDataQualityCounts(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain parent = createDomain(admin, p + "_parent", cleanup);
      Domain child = createSubDomain(admin, p + "_child", parent, cleanup);
      Domain foreign = createDomain(admin, p + "_foreign", cleanup);
      DatabaseSchema schema = createShortNamedSchema(admin, p, cleanup);
      Table parentTable = createTable(admin, p + "_tp", schema, parent, cleanup);
      Table childTable = createTable(admin, p + "_tc", schema, child, cleanup);
      Table foreignTable = createTable(admin, p + "_tf", schema, foreign, cleanup);
      Map<String, String> tableByTableFqn = new HashMap<>();
      Map<String, String> tableByTestCaseFqn = new HashMap<>();
      for (Table table : List.of(parentTable, childTable, foreignTable)) {
        String testCaseFqn =
            createIncident(admin, table, table.getName() + "_dq", "columnValuesToBeNotNull");
        tableByTableFqn.put(table.getFullyQualifiedName(), table.getFullyQualifiedName());
        tableByTestCaseFqn.put(testCaseFqn, table.getFullyQualifiedName());
      }
      OpenMetadataClient parentUser = createRestrictedUserClient(admin, p, parent, cleanup);
      OpenMetadataClient childUser = createRestrictedUserClient(admin, p + "c", child, cleanup);

      // Sub-domain coverage in search is applied through search RBAC, which is gated on the search
      // toggle
      // of RBAC preferences.
      boolean originalAccessControl = enableSearchAccessControl(admin);
      cleanup.push(() -> restoreSearchAccessControl(admin, originalAccessControl));

      Set<String> parentAndChild =
          Set.of(parentTable.getFullyQualifiedName(), childTable.getFullyQualifiedName());
      Set<String> childOnly = Set.of(childTable.getFullyQualifiedName());
      String schemaFqn = schema.getFullyQualifiedName();
      Awaitility.await("A parent-domain user sees its sub-domain; a sub-domain user not the parent")
          .atMost(Duration.ofSeconds(90))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                assertEquals(parentAndChild, tableSearchFqns(parentUser, p), "search, parent");
                assertEquals(parentAndChild, tableListFqns(parentUser, schemaFqn), "list, parent");
                assertEquals(
                    parentAndChild,
                    reportedTableFqns(parentUser, TEST_CASE_REPORT, tableByTableFqn, null),
                    "DQ report, parent");
                assertEquals(
                    parentAndChild,
                    reportedTableFqns(
                        admin, TEST_CASE_REPORT, tableByTableFqn, parent.getFullyQualifiedName()),
                    "DQ report, admin, parent domain filter");
                assertEquals(
                    childOnly,
                    reportedTableFqns(
                        admin, TEST_CASE_REPORT, tableByTableFqn, child.getFullyQualifiedName()),
                    "DQ report, admin, child domain filter");
                assertEquals(
                    parentAndChild,
                    reportedTableFqns(
                        admin, INCIDENT_REPORT, tableByTestCaseFqn, parent.getFullyQualifiedName()),
                    "incident DQ report, admin, parent domain filter");
                Set<String> parentUserDomains = domainSearchFqns(parentUser);
                assertTrue(
                    parentUserDomains.contains(child.getFullyQualifiedName()),
                    "sub-domain visible in domain search. Saw: " + parentUserDomains);
                assertFalse(
                    parentUserDomains.contains(foreign.getFullyQualifiedName()),
                    "foreign domain hidden in domain search. Saw: " + parentUserDomains);

                assertEquals(childOnly, tableSearchFqns(childUser, p), "search, child");
                assertEquals(childOnly, tableListFqns(childUser, schemaFqn), "list, child");
                assertEquals(
                    childOnly,
                    reportedTableFqns(childUser, TEST_CASE_REPORT, tableByTableFqn, null),
                    "DQ report, child");
                assertFalse(
                    domainSearchFqns(childUser).contains(parent.getFullyQualifiedName()),
                    "a sub-domain user must not see the parent domain in search");
              });
    } finally {
      drain(cleanup);
    }
  }

  private Domain createDomain(OpenMetadataClient admin, String name, Deque<Runnable> cleanup) {
    CreateDomain create =
        new CreateDomain()
            .withName(name)
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withDescription("Domain isolation test domain");
    Domain domain = admin.domains().create(create);
    cleanup.push(() -> admin.domains().delete(domain.getId().toString()));
    return domain;
  }

  private Domain createSubDomain(
      OpenMetadataClient admin, String name, Domain parent, Deque<Runnable> cleanup) {
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withParent(parent.getFullyQualifiedName())
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Domain isolation test sub-domain"));
    cleanup.push(() -> admin.domains().delete(domain.getId().toString()));
    return domain;
  }

  private record ReportShape(String index, String field) {}

  private static final ReportShape TEST_CASE_REPORT =
      new ReportShape("testCase", "originEntityFQN");
  private static final ReportShape INCIDENT_REPORT =
      new ReportShape("testCaseResolutionStatus", "testCase.fullyQualifiedName.keyword");

  /**
   * Tables the Data Quality summary aggregation counts, as {@code client} sees it, optionally
   * narrowed by the dashboard's {@code domain} filter. {@code tableByKey} maps each value of the
   * report's {@code field} (a table or test case FQN) to its table.
   */
  private Set<String> reportedTableFqns(
      OpenMetadataClient client, ReportShape shape, Map<String, String> tableByKey, String domain)
      throws Exception {
    String scope =
        MAPPER.writeValueAsString(
            Map.of(
                "query",
                Map.of(
                    "bool",
                    Map.of(
                        "filter", Map.of("terms", Map.of(shape.field(), tableByKey.keySet()))))));
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("q", scope)
            .queryParam("index", shape.index())
            .queryParam("aggregationQuery", "bucketName=rows:aggType=terms:field=" + shape.field());
    if (domain != null) {
      options.queryParam("domain", domain);
    }
    DataQualityReport report =
        client
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/dataQuality/testSuites/dataQualityReport",
                null,
                DataQualityReport.class,
                options.build());
    Set<String> counted = new HashSet<>();
    for (Datum row : report.getData()) {
      // Normalized keyword fields bucket by their lowercased value.
      for (Object value : row.getAdditionalProperties().values()) {
        tableByKey.entrySet().stream()
            .filter(entry -> entry.getKey().equalsIgnoreCase(String.valueOf(value)))
            .forEach(entry -> counted.add(entry.getValue()));
      }
    }
    return counted;
  }

  private Set<String> tableListFqns(OpenMetadataClient client, String schemaFqn) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/tables",
                null,
                RequestOptions.builder()
                    .queryParam("databaseSchema", schemaFqn)
                    .queryParam("limit", "100")
                    .build());
    Set<String> fqns = new HashSet<>();
    for (JsonNode table : MAPPER.readTree(response).path("data")) {
      fqns.add(table.path("fullyQualifiedName").asText());
    }
    return fqns;
  }

  /**
   * Creating a test case implicitly creates a test suite whose name is the table's FQN plus a
   * suffix. {@link #createSchema} derives its service, database and schema names from the
   * namespace, which embeds the test method name at every level, and the resulting test suite name
   * overflows its column. Short names keep the FQN well inside the limit.
   */
  private DatabaseSchema createShortNamedSchema(
      OpenMetadataClient admin, String prefix, Deque<Runnable> cleanup) {
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(prefix + "_db")
                    .withService(SharedEntities.get().MYSQL_SERVICE.getFullyQualifiedName()));
    cleanup.push(
        () ->
            admin
                .databases()
                .delete(
                    database.getId().toString(),
                    Map.of("recursive", "true", "hardDelete", "true")));
    return admin
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(prefix + "_sch")
                .withDatabase(database.getFullyQualifiedName()));
  }

  private DatabaseSchema createSchemaInDomain(
      OpenMetadataClient admin, String prefix, Domain domain, Deque<Runnable> cleanup) {
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName(prefix + "_db")
                    .withService(SharedEntities.get().MYSQL_SERVICE.getFullyQualifiedName()));
    cleanup.push(
        () ->
            admin
                .databases()
                .delete(
                    database.getId().toString(),
                    Map.of("recursive", "true", "hardDelete", "true")));
    return admin
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(prefix + "_sch")
                .withDatabase(database.getFullyQualifiedName())
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private DatabaseSchema createSchema(TestNamespace ns, Deque<Runnable> cleanup) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    cleanup.push(
        () ->
            SdkClients.adminClient()
                .databaseServices()
                .delete(
                    service.getId().toString(), Map.of("recursive", "true", "hardDelete", "true")));
    return DatabaseSchemaTestFactory.createSimple(ns, service);
  }

  private Table createTable(
      OpenMetadataClient admin,
      String name,
      DatabaseSchema schema,
      Domain domain,
      Deque<Runnable> cleanup) {
    CreateTable create =
        new CreateTable()
            .withName(name)
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(COLUMN));
    if (domain != null) {
      create.withDomains(List.of(domain.getFullyQualifiedName()));
    }
    Table table = admin.tables().create(create);
    cleanup.push(() -> admin.tables().delete(table.getId()));
    return table;
  }

  private void addLineage(OpenMetadataClient admin, Table from, Table to) {
    AddLineage addLineage =
        new AddLineage()
            .withEdge(
                new EntitiesEdge()
                    .withFromEntity(from.getEntityReference())
                    .withToEntity(to.getEntityReference()));
    Awaitility.await("Add lineage edge")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .until(
            () -> {
              admin.lineage().addLineage(addLineage);
              return true;
            });
  }

  private OpenMetadataClient createRestrictedUserClient(
      OpenMetadataClient admin, String prefix, Domain allowedDomain, Deque<Runnable> cleanup) {
    return createDomainOnlyUserClient(
        admin, prefix + "_restricted", List.of(allowedDomain.getFullyQualifiedName()), cleanup);
  }

  /** A user holding the seeded {@code DomainOnlyAccessRole} with exactly {@code domainFqns}. */
  private OpenMetadataClient createDomainOnlyUserClient(
      OpenMetadataClient admin, String name, List<String> domainFqns, Deque<Runnable> cleanup) {
    Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
    String email = name + "@test.openmetadata.org";
    CreateUser request =
        new CreateUser()
            .withName(name)
            .withEmail(email)
            .withDomains(domainFqns)
            .withRoles(List.of(domainOnlyRole.getId()));
    org.openmetadata.schema.entity.teams.User user = admin.users().create(request);
    cleanup.push(() -> admin.users().delete(user.getId()));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private OpenMetadataClient createRestrictedBotClient(
      OpenMetadataClient admin, String prefix, Domain allowedDomain, Deque<Runnable> cleanup) {
    Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
    return createBotClient(
        admin, prefix + "_restricted", allowedDomain, List.of(domainOnlyRole.getId()), cleanup);
  }

  /**
   * Creates a bot user and a client for it. Roles are assigned directly to the bot rather than
   * through a team, because {@code SubjectCache#loadPoliciesForUser} skips team policies for bots,
   * so a team-inherited role would never reach the compiled search query.
   */
  private OpenMetadataClient createBotClient(
      OpenMetadataClient admin,
      String prefix,
      Domain allowedDomain,
      List<UUID> roleIds,
      Deque<Runnable> cleanup) {
    String name = prefix + "_bot";
    String email = name + "@test.openmetadata.org";
    CreateUser request =
        new CreateUser()
            .withName(name)
            .withEmail(email)
            .withIsBot(true)
            .withAuthenticationMechanism(
                new AuthenticationMechanism()
                    .withAuthType(AuthenticationMechanism.AuthType.JWT)
                    .withConfig(
                        new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited)))
            .withDomains(
                allowedDomain == null ? List.of() : List.of(allowedDomain.getFullyQualifiedName()))
            .withRoles(roleIds);
    org.openmetadata.schema.entity.teams.User bot = admin.users().create(request);
    cleanup.push(() -> admin.users().delete(bot.getId()));
    return SdkClients.createClient(email, email, new String[] {});
  }

  /** Reads the ingestion bot's stored token; generating one would rotate it under other tests. */
  private OpenMetadataClient storedIngestionBotClient(OpenMetadataClient admin) throws Exception {
    User botUser = admin.users().getByName("ingestion-bot");
    JsonNode auth =
        admin
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/users/auth-mechanism/" + botUser.getId(),
                null,
                JsonNode.class);
    return new OpenMetadataClient(
        OpenMetadataConfig.builder()
            .serverUrl(SdkClients.baseUrl())
            .accessToken(auth.at("/config/JWTToken").asText())
            .build());
  }

  /**
   * A role that denies ViewAll on one resource. A deny is used rather than a narrow allow because
   * every bot inherits DefaultBotRole's unconditioned ViewAll, which makes its allow side match_all.
   */
  private Role createResourceDenyRole(
      OpenMetadataClient admin, String prefix, String resource, Deque<Runnable> cleanup) {
    Rule rule =
        new Rule()
            .withName("denyViewOneResource")
            .withDescription("Deny viewing a single resource type")
            .withEffect(Rule.Effect.DENY)
            .withOperations(List.of(MetadataOperation.VIEW_ALL))
            .withResources(List.of(resource));
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(prefix + "_" + resource + "DenyPolicy")
                    .withDescription("Resource-deny policy for search RBAC coverage")
                    .withRules(List.of(rule)));
    cleanup.push(() -> admin.policies().delete(policy.getId()));

    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_" + resource + "DenyRole")
                    .withDescription("Resource-deny role for search RBAC coverage")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    cleanup.push(() -> admin.roles().delete(role.getId()));
    return role;
  }

  private OpenMetadataClient createPlainUserClient(
      OpenMetadataClient admin, String prefix, Deque<Runnable> cleanup) {
    String name = prefix + "_plain";
    String email = name + "@test.openmetadata.org";
    CreateUser request = new CreateUser().withName(name).withEmail(email);
    org.openmetadata.schema.entity.teams.User user = admin.users().create(request);
    cleanup.push(() -> admin.users().delete(user.getId()));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private JsonNode searchLineage(OpenMetadataClient client, String fqn) throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fqn", fqn)
            .queryParam("upstreamDepth", "3")
            .queryParam("downstreamDepth", "3")
            .queryParam("includeDeleted", "false")
            .build();
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/lineage/getLineage", null, options);
    return MAPPER.readTree(response);
  }

  private Set<String> nodeFqns(JsonNode lineage) {
    Set<String> fqns = new HashSet<>();
    JsonNode nodes = lineage.get("nodes");
    if (nodes != null) {
      nodes.fieldNames().forEachRemaining(fqns::add);
    }
    return fqns;
  }

  private Set<String> dbGraphNodeFqns(OpenMetadataClient client, String type, String id)
      throws Exception {
    String response = client.lineage().getEntityLineage(type, id, "3", "3");
    JsonNode lineage = MAPPER.readTree(response);
    Set<String> fqns = new HashSet<>();
    for (JsonNode node : lineage.path("nodes")) {
      if (node.hasNonNull("fullyQualifiedName")) {
        fqns.add(node.get("fullyQualifiedName").asText());
      }
    }
    return fqns;
  }

  private Set<String> domainNames(OpenMetadataClient client, String path) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, path, null, RequestOptions.builder().build());
    JsonNode root = MAPPER.readTree(response);
    Set<String> names = new HashSet<>();
    for (JsonNode domain : root.path("data")) {
      if (domain.hasNonNull("fullyQualifiedName")) {
        names.add(domain.get("fullyQualifiedName").asText());
      }
    }
    return names;
  }

  private Set<String> countKeys(OpenMetadataClient client, String path) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, path, null, RequestOptions.builder().build());
    Set<String> keys = new HashSet<>();
    MAPPER.readTree(response).fieldNames().forEachRemaining(keys::add);
    return keys;
  }

  private Set<String> hierarchyNames(OpenMetadataClient client) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/domains/hierarchy?limit=1000",
                null,
                RequestOptions.builder().build());
    JsonNode root = MAPPER.readTree(response);
    Set<String> names = new HashSet<>();
    for (JsonNode domain : root.path("data")) {
      if (domain.hasNonNull("name")) {
        names.add(domain.get("name").asText());
      }
    }
    return names;
  }

  /**
   * Asset-index search, scoped to this test's namespace. Unlike the domain index, table search is
   * narrowed by search RBAC alone, so it is the right probe for the bot policy injection in #30023.
   */
  private Set<String> tableSearchFqns(OpenMetadataClient client, String prefix) throws Exception {
    String response =
        client.search().query(prefix + "*").index("table_search_index").size(1000).execute();
    JsonNode hits = MAPPER.readTree(response).path("hits").path("hits");
    Set<String> fqns = new HashSet<>();
    for (JsonNode hit : hits) {
      JsonNode source = hit.path("_source");
      if (source.hasNonNull("fullyQualifiedName")) {
        fqns.add(source.get("fullyQualifiedName").asText());
      }
    }
    return fqns;
  }

  private Set<String> domainSearchFqns(OpenMetadataClient client) throws Exception {
    String response = client.search().query("*").index("domain_search_index").size(1000).execute();
    JsonNode hits = MAPPER.readTree(response).path("hits").path("hits");
    Set<String> fqns = new HashSet<>();
    for (JsonNode hit : hits) {
      JsonNode source = hit.path("_source");
      if (source.hasNonNull("fullyQualifiedName")) {
        fqns.add(source.get("fullyQualifiedName").asText());
      }
    }
    return fqns;
  }

  private boolean enableSearchAccessControl(OpenMetadataClient admin) {
    return RbacPreferencesFixture.enforce(admin, RbacPreferencesFixture.Surface.SEARCH, true);
  }

  private void restoreSearchAccessControl(OpenMetadataClient admin, boolean original) {
    RbacPreferencesFixture.enforce(admin, RbacPreferencesFixture.Surface.SEARCH, original);
  }

  private void drain(Deque<Runnable> cleanup) {
    while (!cleanup.isEmpty()) {
      try {
        cleanup.pop().run();
      } catch (Exception ignored) {
        // Best-effort teardown; concurrent namespaces keep tests isolated regardless.
      }
    }
  }
}
