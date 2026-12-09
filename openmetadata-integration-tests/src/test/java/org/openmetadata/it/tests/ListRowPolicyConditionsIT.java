package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * A listing whose caller's policies decide rows by owner, domain or team returns the rows the item
 * endpoint lets that caller read, and counts only those
 * (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies). Each test
 * builds its own users, teams, domains and policies, and its deny rules name only the type it
 * lists.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.RBAC_PREFERENCES, mode = ResourceAccessMode.READ_WRITE)
public class ListRowPolicyConditionsIT {
  private static Runnable restoreListApis;

  @BeforeAll
  static void enforceListApis() {
    restoreListApis =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.LIST_APIS);
  }

  @AfterAll
  static void restoreListApisEnforcement() {
    restoreListApis.run();
  }

  // A policy change bumps the policy generation as the writing request returns, so the snapshot of
  // team policies is replaced before the next listing; the bound only absorbs a read that races
  // the change.
  private static final Duration TEAM_POLICY_REFRESH = Duration.ofSeconds(30);

  private record Member(User user, OpenMetadataClient client) {
    EntityReference reference() {
      return user.getEntityReference();
    }
  }

  private record Listing(List<String> names, int total, String after) {}

  /** Tables owned directly, through their schema or through their database, by a caller. */
  private record OwnedTables(Member caller, DatabaseSchema inOwnedDatabase, List<Table> tables) {}

  /**
   * A listing within a parent is authorized on that parent as if it were a listed row, so the
   * caller lists the schema they own through its database; their tables elsewhere are read singly.
   */
  @Test
  void anOwnerConditionListsTheTablesTheCallerOrTheirTeamOwnsDirectlyOrThroughAParent(
      TestNamespace ns) throws Exception {
    OwnedTables owned = ownedTables(ns);

    Listing inOwnedDatabase = listTables(owned.caller(), owned.inOwnedDatabase());

    assertEquals(List.of("a_inherits_owner", "b_owned_by_team"), inOwnedDatabase.names());
    assertEquals(2, inOwnedDatabase.total());
    assertEquals(
        List.of("a_inherits_owner", "b_owned_by_team", "e_owned_by_caller"),
        readable(owned.caller(), owned.tables()));
  }

  @Test
  void aListingOfEveryTableReturnsAndCountsOnlyTheOwnedOnesPageByPage(TestNamespace ns)
      throws Exception {
    OwnedTables owned = ownedTables(ns);

    Listing first = list(owned.caller(), "/v1/tables?limit=2");
    Listing second =
        list(
            owned.caller(),
            "/v1/tables?limit=2&after=" + URLEncoder.encode(first.after(), StandardCharsets.UTF_8));

    assertEquals(List.of("a_inherits_owner", "b_owned_by_team"), first.names());
    assertEquals(3, first.total());
    assertNotNull(first.after());
    assertEquals(List.of("e_owned_by_caller"), second.names());
    assertEquals(3, second.total());
    assertNull(second.after());
  }

  @Test
  void aDomainConditionListsTablesWithoutADomainOrUnderTheCallersDomain(TestNamespace ns)
      throws Exception {
    Domain finance = domain(ns, "finance", null);
    Domain payroll = domain(ns, "payroll", finance);
    Domain sales = domain(ns, "sales", null);
    Role role = denyRole(ns, "outsideDomain", Entity.TABLE, "!hasDomain()");
    Member caller =
        member(
            ns,
            "domain",
            List.of(role.getId()),
            List.of(),
            List.of(finance.getFullyQualifiedName()));
    Database database = database(ns, "domainDb", List.of());
    DatabaseSchema financeSchema =
        schema(database, "finance_schema", List.of(), List.of(finance.getFullyQualifiedName()));
    DatabaseSchema plainSchema = schema(database, "plain_schema", List.of(), List.of());
    List<Table> tables =
        List.of(
            table(financeSchema, "a_inherits_domain", List.of(), List.of()),
            table(
                financeSchema,
                "b_in_sub_domain",
                List.of(),
                List.of(payroll.getFullyQualifiedName())),
            table(
                financeSchema,
                "c_in_other_domain",
                List.of(),
                List.of(sales.getFullyQualifiedName())),
            table(plainSchema, "d_without_domain", List.of(), List.of()),
            table(
                plainSchema,
                "e_in_other_domain",
                List.of(),
                List.of(sales.getFullyQualifiedName())));

    Listing inFinance = listTables(caller, financeSchema);
    Listing plain = listTables(caller, plainSchema);

    assertEquals(List.of("a_inherits_domain", "b_in_sub_domain"), inFinance.names());
    assertEquals(2, inFinance.total());
    assertEquals(List.of("d_without_domain"), plain.names());
    assertEquals(1, plain.total());
    assertEquals(
        List.of("a_inherits_domain", "b_in_sub_domain", "d_without_domain"),
        readable(caller, tables));
  }

  @Test
  void matchAnyDomainListsOnlyTablesInTheExactDomainAndExcludesSubDomains(TestNamespace ns)
      throws Exception {
    Domain finance = domain(ns, "exactFinance", null);
    Domain payroll = domain(ns, "exactPayroll", finance);
    Domain sales = domain(ns, "exactSales", null);
    Role role =
        denyRole(
            ns,
            "notExactFinance",
            Entity.TABLE,
            "!matchAnyDomain('" + finance.getFullyQualifiedName() + "')");
    Member caller = member(ns, "exactDomain", List.of(role.getId()), List.of(), List.of());
    Database database = database(ns, "exactDomainDb", List.of());
    DatabaseSchema financeSchema =
        schema(
            database, "exact_finance_schema", List.of(), List.of(finance.getFullyQualifiedName()));
    DatabaseSchema plainSchema = schema(database, "exact_plain_schema", List.of(), List.of());
    List<Table> tables =
        List.of(
            table(financeSchema, "a_inherits_exact_domain", List.of(), List.of()),
            table(
                financeSchema,
                "b_in_sub_domain",
                List.of(),
                List.of(payroll.getFullyQualifiedName())),
            table(
                financeSchema,
                "c_in_other_domain",
                List.of(),
                List.of(sales.getFullyQualifiedName())),
            table(
                plainSchema,
                "d_direct_exact_domain",
                List.of(),
                List.of(finance.getFullyQualifiedName())),
            table(plainSchema, "e_without_domain", List.of(), List.of()));

    Listing inFinance = listTables(caller, financeSchema);
    Listing everyTable = list(caller, "/v1/tables?limit=100");

    assertEquals(List.of("a_inherits_exact_domain"), inFinance.names());
    assertEquals(1, inFinance.total());
    assertEquals(List.of("a_inherits_exact_domain", "d_direct_exact_domain"), everyTable.names());
    assertEquals(2, everyTable.total());
    assertEquals(
        List.of("a_inherits_exact_domain", "d_direct_exact_domain"), readable(caller, tables));
  }

  /**
   * The rule reaches members of the department through their group, and reaches rows owned by a
   * group under the department for every caller outside it. A department cannot own rows, so a
   * sibling group stands for the rest of the department. Each caller lists a schema whose owner
   * passes the rule.
   */
  @Test
  void aTeamRuleListsTablesOwnedUnderItsTeamAndHidesThemFromCallersOutsideIt(TestNamespace ns)
      throws Exception {
    Team department = team(ns, "department", CreateTeam.TeamType.DEPARTMENT, null);
    Team group = team(ns, "group", CreateTeam.TeamType.GROUP, department.getId());
    Team sibling = team(ns, "sibling", CreateTeam.TeamType.GROUP, department.getId());
    attachTeamOnlyPolicy(ns, department, Entity.TABLE);
    Member member = member(ns, "member", List.of(), List.of(group.getId()), List.of());
    Member colleague = member(ns, "colleague", List.of(), List.of(group.getId()), List.of());
    Member outsider = member(ns, "outsider", List.of(), List.of(), List.of());
    Database database = database(ns, "teamDb", List.of());
    DatabaseSchema groupSchema =
        schema(database, "group_schema", List.of(group.getEntityReference()), List.of());
    DatabaseSchema outsiderSchema =
        schema(database, "outsider_schema", List.of(outsider.reference()), List.of());
    List<Table> tables =
        List.of(
            table(
                groupSchema,
                "a_owned_by_sibling",
                List.of(sibling.getEntityReference()),
                List.of()),
            table(groupSchema, "b_owned_by_group", List.of(group.getEntityReference()), List.of()),
            table(groupSchema, "c_owned_by_colleague", List.of(colleague.reference()), List.of()),
            table(groupSchema, "d_inherits_group", List.of(), List.of()),
            table(groupSchema, "e_owned_by_outsider", List.of(outsider.reference()), List.of()),
            table(
                outsiderSchema,
                "g_owned_by_sibling",
                List.of(sibling.getEntityReference()),
                List.of()),
            table(
                outsiderSchema, "h_owned_by_colleague", List.of(colleague.reference()), List.of()),
            table(outsiderSchema, "i_inherits_outsider", List.of(), List.of()));
    List<String> underDepartment =
        List.of(
            "a_owned_by_sibling",
            "b_owned_by_group",
            "c_owned_by_colleague",
            "d_inherits_group",
            "g_owned_by_sibling",
            "h_owned_by_colleague");

    Listing everyTable = list(member, "/v1/tables?limit=100");

    assertEquals(
        List.of(
            "a_owned_by_sibling", "b_owned_by_group", "c_owned_by_colleague", "d_inherits_group"),
        listTables(member, groupSchema).names());
    assertEquals(underDepartment, everyTable.names());
    assertEquals(underDepartment.size(), everyTable.total());
    assertEquals(underDepartment, readable(member, tables));
    Awaitility.await()
        .atMost(TEAM_POLICY_REFRESH)
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              assertEquals(
                  List.of("h_owned_by_colleague", "i_inherits_outsider"),
                  listTables(outsider, outsiderSchema).names());
              assertEquals(
                  List.of(
                      "c_owned_by_colleague",
                      "e_owned_by_outsider",
                      "h_owned_by_colleague",
                      "i_inherits_outsider"),
                  readable(outsider, tables));
            });
  }

  @Test
  void compoundIsOwnerAndMatchTeamListsOnlyTablesOwnedByCallerOrDirectTeamUnderDepartment(
      TestNamespace ns) throws Exception {
    Team department = team(ns, "cdept", CreateTeam.TeamType.DEPARTMENT, null);
    Team group = team(ns, "cgroup", CreateTeam.TeamType.GROUP, department.getId());
    Team sibling = team(ns, "csibling", CreateTeam.TeamType.GROUP, department.getId());
    attachTeamPolicy(ns, department, "ownerAndTeam", Entity.TABLE, "!(isOwner() && matchTeam())");
    Member member = member(ns, "cmember", List.of(), List.of(group.getId()), List.of());
    Member colleague = member(ns, "ccolleague", List.of(), List.of(group.getId()), List.of());
    Database database = database(ns, "compoundTeamDb", List.of());
    DatabaseSchema plainSchema = schema(database, "compound_plain_schema", List.of(), List.of());
    List<Table> tables =
        List.of(
            table(plainSchema, "a_owned_by_member", List.of(member.reference()), List.of()),
            table(plainSchema, "b_owned_by_group", List.of(group.getEntityReference()), List.of()),
            table(
                plainSchema,
                "c_owned_by_sibling",
                List.of(sibling.getEntityReference()),
                List.of()),
            table(plainSchema, "d_owned_by_colleague", List.of(colleague.reference()), List.of()),
            table(plainSchema, "e_unowned", List.of(), List.of()));

    Listing everyTable = list(member, "/v1/tables?limit=100");

    assertEquals(List.of("a_owned_by_member", "b_owned_by_group"), everyTable.names());
    assertEquals(2, everyTable.total());
    assertEquals(List.of("a_owned_by_member", "b_owned_by_group"), readable(member, tables));
  }

  @Test
  void spelBareIdentifiersInlineListsAndTernaryFilterTablesInSql(TestNamespace ns)
      throws Exception {
    Domain finance = domain(ns, "spelFinance", null);
    Domain other = domain(ns, "spelOther", null);
    Role role =
        denyRole(
            ns,
            "spelCompound",
            Entity.TABLE,
            "!matchAnyDomain({'"
                + finance.getFullyQualifiedName()
                + "'}) && (!isOwner ? true : false)");
    Member caller = member(ns, "spelCaller", List.of(role.getId()), List.of(), List.of());
    Database database = database(ns, "spelDb", List.of());
    DatabaseSchema plainSchema = schema(database, "spel_plain_schema", List.of(), List.of());
    List<Table> tables =
        List.of(
            table(plainSchema, "a_in_finance", List.of(), List.of(finance.getFullyQualifiedName())),
            table(
                plainSchema,
                "b_owned_in_other",
                List.of(caller.reference()),
                List.of(other.getFullyQualifiedName())),
            table(
                plainSchema,
                "c_unowned_in_other",
                List.of(),
                List.of(other.getFullyQualifiedName())));

    Listing everyTable = list(caller, "/v1/tables?limit=100");

    assertEquals(List.of("a_in_finance", "b_owned_in_other"), everyTable.names());
    assertEquals(2, everyTable.total());
    assertEquals(List.of("a_in_finance", "b_owned_in_other"), readable(caller, tables));
  }

  @Test
  void isBotUserAndIsAdminUserFilterUserListingsInSql(TestNamespace ns) throws Exception {
    User regular = createPlainUser(ns, "sqlHuman", false, false);
    User adminUser = createPlainUser(ns, "sqlAdmin", true, false);
    User botUser = createPlainUser(ns, "sqlBot", false, true);
    Role denyBots = denyRole(ns, "denySqlBots", Entity.USER, "isBotUser()");
    Role denyAdminsAndBots =
        denyRole(ns, "denySqlAdminsAndBots", Entity.USER, "isAdminUser() || isBotUser()");
    Member noBots = member(ns, "noBotsCaller", List.of(denyBots.getId()), List.of(), List.of());
    Member noAdminsOrBots =
        member(ns, "noAdminBotCaller", List.of(denyAdminsAndBots.getId()), List.of(), List.of());

    Listing withoutBots = list(noBots, "/v1/users?limit=1000");
    Listing withoutAdminsOrBots = list(noAdminsOrBots, "/v1/users?limit=1000");

    assertTrue(withoutBots.names().contains(regular.getName()));
    assertTrue(withoutBots.names().contains(adminUser.getName()));
    assertTrue(!withoutBots.names().contains(botUser.getName()));
    assertTrue(withoutAdminsOrBots.names().contains(regular.getName()));
    assertTrue(!withoutAdminsOrBots.names().contains(adminUser.getName()));
    assertTrue(!withoutAdminsOrBots.names().contains(botUser.getName()));
  }

  /** Root containers come from a query of their own, which applies the condition as well. */
  @Test
  void aRootContainerListingReturnsAndCountsOnlyTheContainersTheCallerOwns(TestNamespace ns)
      throws Exception {
    Role role = denyRole(ns, "notContainerOwner", Entity.CONTAINER, "!isOwner()");
    Member caller = member(ns, "containerOwner", List.of(role.getId()), List.of(), List.of());
    StorageService service = StorageServiceTestFactory.createS3(ns);
    Container owned = container(service, "a_owned_by_caller", null, List.of(caller.reference()));
    container(service, "b_without_owner", null, List.of());
    container(service, "c_child_owned_by_caller", owned, List.of(caller.reference()));

    Listing roots = list(caller, "/v1/containers?root=true&limit=100");
    Listing everyContainer = list(caller, "/v1/containers?limit=100");

    assertEquals(List.of("a_owned_by_caller"), roots.names());
    assertEquals(1, roots.total());
    assertEquals(List.of("a_owned_by_caller", "c_child_owned_by_caller"), everyContainer.names());
    assertEquals(2, everyContainer.total());
  }

  /**
   * A deleted user keeps its membership rows, yet the item endpoint cannot resolve it, so it sits
   * under no team there. The listing must leave it out as well.
   */
  @Test
  void aTeamRuleLeavesOutSoftDeletedMembersOfItsTeamWhenListingUsers(TestNamespace ns)
      throws Exception {
    Team group = team(ns, "members", CreateTeam.TeamType.GROUP, null);
    attachTeamOnlyPolicy(ns, group, Entity.USER);
    Member caller = member(ns, "live", List.of(), List.of(group.getId()), List.of());
    Member colleague = member(ns, "colleague", List.of(), List.of(group.getId()), List.of());
    Member leaver = member(ns, "leaver", List.of(), List.of(group.getId()), List.of());
    SdkClients.adminClient().users().delete(leaver.user().getId());
    List<String> live = List.of(caller.user().getName(), colleague.user().getName());

    Listing everyUser = list(caller, "/v1/users?include=all&limit=100", "fullyQualifiedName");
    Listing deletedUsers =
        list(caller, "/v1/users?include=deleted&limit=100", "fullyQualifiedName");

    assertEquals(live.stream().sorted().toList(), everyUser.names().stream().sorted().toList());
    assertEquals(2, everyUser.total());
    assertEquals(List.of(), deletedUsers.names());
    assertEquals(0, deletedUsers.total());
    assertThrows(
        ForbiddenException.class,
        () -> caller.client().users().get(leaver.user().getId().toString(), null, "deleted"));
  }

  /**
   * A policy keeps listing a deleted team, and the item endpoint never resolves a deleted team as an
   * owner's parent. A group restored under a deleted department is therefore under no department.
   */
  @Test
  void aRowOwnedByAGroupUnderADeletedDepartmentIsListedWhereItsItemEndpointReadsIt(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Team department = team(ns, "gone", CreateTeam.TeamType.DEPARTMENT, null);
    Team group = team(ns, "kept", CreateTeam.TeamType.GROUP, department.getId());
    attachTeamOnlyPolicy(ns, department, Entity.TABLE);
    Member outsider = member(ns, "outsider", List.of(), List.of(), List.of());
    DatabaseSchema schema = schema(database(ns, "goneDb", List.of()), "gone", List.of(), List.of());
    Table owned = table(schema, "owned_by_group", List.of(group.getEntityReference()), List.of());
    admin.teams().delete(department.getId().toString(), Map.of("recursive", "true"));
    admin.teams().restore(group.getId());

    Awaitility.await()
        .atMost(TEAM_POLICY_REFRESH)
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () -> {
              assertEquals(List.of("owned_by_group"), readable(outsider, List.of(owned)));
              Listing listed = listTables(outsider, schema);
              assertEquals(List.of("owned_by_group"), listed.names());
              assertEquals(1, listed.total());
            });
  }

  /**
   * A listing through a parent is authorized on that parent before any row is read, so a schema
   * the caller's rules refuse answers 403 although it holds a table the caller owns and may read.
   */
  @Test
  void aListingThroughASchemaTheRulesRefuseIsRefusedThoughItHoldsATableTheCallerOwns(
      TestNamespace ns) throws Exception {
    Role role =
        denyRole(ns, "notOwner", List.of(Entity.DATABASE_SCHEMA, Entity.TABLE), "!isOwner()");
    Member caller = member(ns, "schemaOwner", List.of(role.getId()), List.of(), List.of());
    Database database = database(ns, "unownedDb", List.of());
    DatabaseSchema unowned = schema(database, "unowned", List.of(), List.of());
    DatabaseSchema owned = schema(database, "owned", List.of(caller.reference()), List.of());
    Table ownedInUnowned =
        table(unowned, "a_owned_by_caller", List.of(caller.reference()), List.of());
    table(owned, "b_inherits_owner", List.of(), List.of());

    assertThrows(ForbiddenException.class, () -> listTables(caller, unowned));
    assertTrue(canRead(caller, ownedInUnowned));
    assertEquals(List.of("b_inherits_owner"), listTables(caller, owned).names());
  }

  /**
   * SQL does not compute the owners of a data contract, so a listing by name checks each row after
   * the query: a caller under an owner rule gets the contracts they own rather than a 403.
   */
  @Test
  void aSearchListingReturnsOnlyTheDataContractsTheCallerOwns(TestNamespace ns) throws Exception {
    Role role = denyRole(ns, "notContractOwner", Entity.DATA_CONTRACT, "!isOwner()");
    Member caller = member(ns, "contractOwner", List.of(role.getId()), List.of(), List.of());
    Member other = member(ns, "contractOther", List.of(), List.of(), List.of());
    DatabaseSchema schema =
        schema(database(ns, "contractDb", List.of()), "contracts", List.of(), List.of());
    String token = "lrpdc" + UUID.randomUUID().toString().substring(0, 8);
    dataContract(table(schema, "a", List.of(), List.of()), token + "_a_owned", caller);
    dataContract(table(schema, "b", List.of(), List.of()), token + "_b_other", other);
    dataContract(table(schema, "c", List.of(), List.of()), token + "_c_unowned", null);

    Listing found = list(caller, "/v1/dataContracts/search?limit=50&q=" + token);

    assertEquals(List.of(token + "_a_owned"), found.names());
  }

  /**
   * A reviewer needs no allow rule on what they review, but deny rules still apply to them
   * (PolicyEvaluator.hasPermission), so a denied glossary they review is left out of the listing
   * as its item endpoint refuses it.
   */
  @Test
  void aDenyRuleHidesAGlossaryFromItsReviewerInTheListingAsTheItemEndpointDoes(TestNamespace ns)
      throws Exception {
    Role role = denyRole(ns, "notOwnerGlossary", Entity.GLOSSARY, "!isOwner()");
    Member caller = member(ns, "glossaryReviewer", List.of(role.getId()), List.of(), List.of());
    Glossary reviewed = glossary(ns, "a_reviewed", List.of(), List.of(caller.reference()));
    Glossary owned = glossary(ns, "b_owned", List.of(caller.reference()), List.of());

    Listing listed = list(caller, "/v1/glossaries?limit=1000");

    assertEquals(
        List.of(owned.getName()),
        listed.names().stream().filter(name -> name.endsWith(ns.prefix(""))).toList());
    assertThrows(
        ForbiddenException.class,
        () -> caller.client().glossaries().get(reviewed.getId().toString()));
    assertEquals(owned.getId(), caller.client().glossaries().get(owned.getId().toString()).getId());
  }

  private static OwnedTables ownedTables(TestNamespace ns) {
    Team team = team(ns, "owners", CreateTeam.TeamType.GROUP, null);
    Role role = denyRole(ns, "notOwner", Entity.TABLE, "!isOwner()");
    Member caller = member(ns, "owner", List.of(role.getId()), List.of(team.getId()), List.of());
    Member other = member(ns, "other", List.of(), List.of(), List.of());
    Database ownedDatabase = database(ns, "ownedDb", List.of(caller.reference()));
    Database plainDatabase = database(ns, "plainDb", List.of());
    DatabaseSchema inOwnedDatabase = schema(ownedDatabase, "inherits", List.of(), List.of());
    DatabaseSchema plain = schema(plainDatabase, "plain", List.of(), List.of());
    List<Table> tables =
        List.of(
            table(inOwnedDatabase, "a_inherits_owner", List.of(), List.of()),
            table(
                inOwnedDatabase, "b_owned_by_team", List.of(team.getEntityReference()), List.of()),
            table(inOwnedDatabase, "c_owned_by_other", List.of(other.reference()), List.of()),
            table(plain, "d_without_owner", List.of(), List.of()),
            table(plain, "e_owned_by_caller", List.of(caller.reference()), List.of()));
    return new OwnedTables(caller, inOwnedDatabase, tables);
  }

  private static Role denyRole(TestNamespace ns, String name, String resource, String condition) {
    return denyRole(ns, name, List.of(resource), condition);
  }

  private static Role denyRole(
      TestNamespace ns, String name, List<String> resources, String condition) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.prefix(name))
                        .withDescription("Hides the rows the condition refuses")
                        .withRules(List.of(deny(resources, condition)))));
    return ns.trackRoot(
        Entity.ROLE,
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix(name + "Role"))
                    .withDescription("Role hiding the rows the condition refuses")
                    .withPolicies(List.of(policy.getFullyQualifiedName()))));
  }

  /**
   * Attaches a policy shaped like the seeded TeamOnlyPolicy to {@code team} through a team update,
   * which replaces the snapshot of team policies that callers outside the team are checked against.
   */
  private static void attachTeamOnlyPolicy(TestNamespace ns, Team team, String resource)
      throws Exception {
    attachTeamPolicy(ns, team, "teamOnly", resource, "!matchTeam()");
  }

  private static void attachTeamPolicy(
      TestNamespace ns, Team team, String policyName, String resource, String condition)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.prefix(policyName))
                        .withDescription("Hides rows matching " + condition)
                        .withRules(List.of(deny(List.of(resource), condition)))));
    admin
        .teams()
        .patch(
            team.getId(),
            JsonUtils.readTree(
                "[{\"op\":\"add\",\"path\":\"/policies\",\"value\":[{\"id\":\"%s\",\"type\":\"policy\"}]}]"
                    .formatted(policy.getId())));
  }

  private static Rule deny(List<String> resources, String condition) {
    return new Rule()
        .withName("deny")
        .withResources(resources)
        .withOperations(List.of(MetadataOperation.ALL))
        .withEffect(Rule.Effect.DENY)
        .withCondition(condition);
  }

  private static Team team(TestNamespace ns, String name, CreateTeam.TeamType type, UUID parent) {
    CreateTeam create =
        new CreateTeam()
            .withName(ns.prefix(name))
            .withTeamType(type)
            .withParents(parent == null ? null : List.of(parent));
    return ns.trackRoot(Entity.TEAM, SdkClients.adminClient().teams().create(create));
  }

  private static User createPlainUser(
      TestNamespace ns, String name, boolean isAdmin, boolean isBot) {
    String userName = "lrp_" + name + "_" + UUID.randomUUID().toString().substring(0, 8);
    CreateUser create =
        new CreateUser()
            .withName(userName)
            .withEmail(userName + "@test.openmetadata.org")
            .withIsAdmin(isAdmin)
            .withIsBot(isBot);
    if (isBot) {
      create.withAuthenticationMechanism(
          new AuthenticationMechanism()
              .withAuthType(AuthenticationMechanism.AuthType.JWT)
              .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited)));
    }
    return ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(create));
  }

  private static Member member(
      TestNamespace ns, String name, List<UUID> roles, List<UUID> teams, List<String> domains) {
    String userName = "lrp_" + name + "_" + UUID.randomUUID().toString().substring(0, 8);
    String email = userName + "@test.openmetadata.org";
    User user =
        ns.trackRoot(
            Entity.USER,
            SdkClients.adminClient()
                .users()
                .create(
                    new CreateUser()
                        .withName(userName)
                        .withEmail(email)
                        .withRoles(roles)
                        .withTeams(teams)
                        .withDomains(domains)));
    return new Member(user, SdkClients.createClient(email, email, new String[] {}));
  }

  private static Glossary glossary(
      TestNamespace ns,
      String name,
      List<EntityReference> owners,
      List<EntityReference> reviewers) {
    return ns.trackRoot(
        Entity.GLOSSARY,
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix(name))
                    .withDescription("Glossary for reviewer row authorization tests")
                    .withOwners(owners)
                    .withReviewers(reviewers)));
  }

  private static Domain domain(TestNamespace ns, String name, Domain parent) {
    CreateDomain create =
        new CreateDomain()
            .withName(ns.prefix(name))
            .withDescription("Domain for row authorization tests")
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withParent(parent == null ? null : parent.getFullyQualifiedName());
    return ns.trackRoot(Entity.DOMAIN, SdkClients.adminClient().domains().create(create));
  }

  private static Database database(TestNamespace ns, String name, List<EntityReference> owners) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    return SdkClients.adminClient()
        .databases()
        .create(
            new CreateDatabase()
                .withName(name)
                .withService(service.getFullyQualifiedName())
                .withOwners(owners));
  }

  private static DatabaseSchema schema(
      Database database, String name, List<EntityReference> owners, List<String> domains) {
    return SdkClients.adminClient()
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(name)
                .withDatabase(database.getFullyQualifiedName())
                .withOwners(owners)
                .withDomains(domains));
  }

  private static Table table(
      DatabaseSchema schema, String name, List<EntityReference> owners, List<String> domains) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withOwners(owners)
                .withDomains(domains)
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
  }

  private static Container container(
      StorageService service, String name, Container parent, List<EntityReference> owners) {
    return SdkClients.adminClient()
        .containers()
        .create(
            new CreateContainer()
                .withName(name)
                .withService(service.getFullyQualifiedName())
                .withParent(parent == null ? null : parent.getEntityReference())
                .withOwners(owners));
  }

  private static void dataContract(Table table, String name, Member owner) {
    SdkClients.adminClient()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(name)
                .withEntity(table.getEntityReference())
                .withOwners(owner == null ? List.of() : List.of(owner.reference())));
  }

  /** The names of {@code tables} the caller's GET returns, in listing order. */
  private static List<String> readable(Member caller, List<Table> tables) {
    return tables.stream()
        .filter(table -> canRead(caller, table))
        .map(Table::getName)
        .sorted()
        .toList();
  }

  private static boolean canRead(Member caller, Table table) {
    try {
      caller.client().tables().get(table.getId().toString());
      return true;
    } catch (ForbiddenException refused) {
      return false;
    }
  }

  private static Listing listTables(Member caller, DatabaseSchema schema) throws Exception {
    return list(
        caller,
        "/v1/tables?limit=100&databaseSchema="
            + URLEncoder.encode(schema.getFullyQualifiedName(), StandardCharsets.UTF_8));
  }

  private static Listing list(Member caller, String path) throws Exception {
    return list(caller, path, "name");
  }

  private static Listing list(Member caller, String path, String nameField) throws Exception {
    JsonNode page =
        JsonUtils.readTree(
            caller.client().getHttpClient().executeForString(HttpMethod.GET, path, null));
    List<String> names = new ArrayList<>();
    page.path("data").forEach(row -> names.add(row.path(nameField).asText()));
    JsonNode paging = page.path("paging");
    return new Listing(names, paging.path("total").asInt(-1), paging.path("after").asText(null));
  }
}
