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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDashboardDataModel.DashboardServiceType;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.CreateDashboardService;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDriveService;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.dashboard.MetabaseConnection;
import org.openmetadata.schema.services.connections.drive.GoogleDriveConnection;
import org.openmetadata.schema.type.DashboardConnection;
import org.openmetadata.schema.type.DriveConnection;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Contract tests for {@code GET /v1/services/overview}.
 *
 * <p>The endpoint has no SDK method, so these drive it over raw HTTP and assert on the JSON. That is
 * deliberate for two of the cases below: {@code connectionIsNeverReturned} has to inspect the raw
 * payload rather than a deserialized POJO (a typed view would drop an unexpected field silently),
 * and the multi-value filters have to be exercised as real repeated query params.
 *
 * <p>The estate is shared with other tests running concurrently, so assertions are written as
 * deltas or as properties of this namespace's own services rather than as absolute totals.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class ServicesOverviewResourceIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String OVERVIEW_PATH = "/v1/services/overview";
  private static final String DATABASE_SERVICE = "databaseService";
  private static final String DASHBOARD_SERVICE = "dashboardService";

  private JsonNode overview(String query) throws Exception {
    return overviewAs(SdkClients.adminClient(), query);
  }

  private JsonNode overviewAs(OpenMetadataClient client, String query) throws Exception {
    String json =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                OVERVIEW_PATH + (query.isEmpty() ? "" : "?" + query),
                null,
                RequestOptions.builder().build());
    assertNotNull(json, "overview response should not be null");
    assertFalse(json.isEmpty(), "overview response should not be empty");
    return MAPPER.readTree(json);
  }

  private DatabaseService postgres(TestNamespace ns, String name) {
    return ns.trackRoot(
        Entity.DATABASE_SERVICE,
        DatabaseServices.builder()
            .name(ns.prefix(name))
            .connection(
                DatabaseServices.postgresConnection()
                    .hostPort("localhost:5432")
                    .username("test")
                    .build())
            .create());
  }

  private DatabaseService snowflake(TestNamespace ns, String name) {
    return ns.trackRoot(
        Entity.DATABASE_SERVICE,
        DatabaseServices.builder()
            .name(ns.prefix(name))
            .connection(
                DatabaseServices.snowflakeConnection()
                    .account("test-account")
                    .username("test")
                    .warehouse("test-warehouse")
                    .build())
            .create());
  }

  private DashboardService metabase(TestNamespace ns, String name) {
    return metabaseIn(ns, name, null);
  }

  private DashboardService metabaseIn(TestNamespace ns, String name, Domain domain) {
    CreateDashboardService request =
        new CreateDashboardService()
            .withName(ns.prefix(name))
            .withServiceType(DashboardServiceType.Metabase)
            .withConnection(
                new DashboardConnection()
                    .withConfig(
                        new MetabaseConnection()
                            .withHostPort(URI.create("http://localhost:3000"))
                            .withUsername("admin")))
            .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName()));
    return ns.trackRoot(
        Entity.DASHBOARD_SERVICE, SdkClients.adminClient().dashboardServices().create(request));
  }

  /** Names of {@code data} entries belonging to this namespace, in the order returned. */
  private List<String> namespacedNames(JsonNode response, TestNamespace ns) {
    List<String> names = new ArrayList<>();
    for (JsonNode service : response.get("data")) {
      String name = service.get("name").asText();
      if (name.contains(ns.prefix(""))) {
        names.add(name);
      }
    }
    return names;
  }

  /** The single {@code data} entry with this exact name; fails if the response does not carry it. */
  private JsonNode serviceNamed(JsonNode response, String name) {
    JsonNode match = null;
    for (JsonNode service : response.get("data")) {
      if (name.equals(service.get("name").asText())) {
        match = service;
      }
    }
    assertNotNull(match, "response must contain the service named " + name);
    return match;
  }

  private int countFor(JsonNode response, String entityType) {
    return response.get("counts").get(entityType).asInt();
  }

  private int sumOf(JsonNode counts) {
    int total = 0;
    for (JsonNode value : counts) {
      total += value.asInt();
    }
    return total;
  }

  @Test
  void countsCoverEveryServiceEntityTypeAndSumToTotal() throws Exception {
    JsonNode response = overview("limit=0");

    JsonNode counts = response.get("counts");
    assertEquals(
        Entity.getServiceEntityTypes().size(),
        counts.size(),
        "every service entity type should be present in counts");
    for (String entityType : Entity.getServiceEntityTypes()) {
      assertTrue(counts.has(entityType), entityType + " missing from counts");
      assertTrue(counts.get(entityType).asInt() >= 0, entityType + " count should be non-negative");
    }
    assertEquals(sumOf(counts), response.get("total").asInt(), "total should be the sum of counts");
  }

  @Test
  void creatingServicesIsReflectedInTheCounts(TestNamespace ns) throws Exception {
    // Scoped by q rather than asserted as a delta against the whole estate: these tests run
    // concurrently, so any absolute count moves under us while this one is executing.
    String scope = "countDelta_" + UUID.randomUUID().toString().substring(0, 8);
    assertEquals(0, overview("limit=0&q=" + scope).get("total").asInt());

    postgres(ns, scope + "_db");
    metabase(ns, scope + "_dash");

    JsonNode after = overview("limit=0&q=" + scope);
    assertEquals(1, countFor(after, DATABASE_SERVICE));
    assertEquals(1, countFor(after, DASHBOARD_SERVICE));
    assertEquals(2, after.get("total").asInt());
  }

  @Test
  void dataIsNameSortedAcrossServiceTypes(TestNamespace ns) throws Exception {
    postgres(ns, "zzz_sorted");
    metabase(ns, "aaa_sorted");
    postgres(ns, "mmm_sorted");

    List<String> names = namespacedNames(overview("limit=1000&q=_sorted"), ns);

    assertEquals(3, names.size(), "all three namespaced services should be returned");
    List<String> sorted = new ArrayList<>(names);
    sorted.sort(String::compareToIgnoreCase);
    assertEquals(sorted, names, "data should be globally name-sorted across entity types");
  }

  @Test
  void descendingSortReversesTheOrder(TestNamespace ns) throws Exception {
    postgres(ns, "zzz_desc");
    metabase(ns, "aaa_desc");

    List<String> ascending = namespacedNames(overview("limit=1000&q=_desc"), ns);
    List<String> descending = namespacedNames(overview("limit=1000&q=_desc&sortOrder=desc"), ns);

    assertEquals(2, ascending.size());
    assertEquals(ascending.reversed(), descending);
  }

  @Test
  void pagingTheMergedListIsGaplessAndDuplicateFree(TestNamespace ns) throws Exception {
    for (int i = 0; i < 3; i++) {
      postgres(ns, String.format("page_db_%d", i));
      metabase(ns, String.format("page_dash_%d", i));
    }
    List<String> singlePage = namespacedNames(overview("limit=1000&q=page_"), ns);
    assertEquals(6, singlePage.size());

    List<String> walked = new ArrayList<>();
    for (int offset = 0; offset < 6; offset += 2) {
      walked.addAll(namespacedNames(overview("limit=2&offset=" + offset + "&q=page_"), ns));
    }
    assertEquals(singlePage, walked, "walking pages should reproduce the single-page result");
  }

  @Test
  void connectionIsNeverReturned(TestNamespace ns) throws Exception {
    postgres(ns, "noConnection");

    JsonNode response = overview("limit=1000&q=noConnection");
    JsonNode data = response.get("data");
    assertTrue(data.size() >= 1, "the created service should be listed");
    for (JsonNode service : data) {
      assertFalse(service.has("connection"), "overview must never expose connection config");
      assertTrue(service.has("id"));
      assertTrue(service.has("entityType"));
      assertTrue(service.has("name"));
      assertTrue(service.has("serviceType"));
    }
  }

  @Test
  void qNarrowsBothTheCountsAndTheList(TestNamespace ns) throws Exception {
    postgres(ns, "qFilter_one");
    postgres(ns, "qFilter_two");

    JsonNode response = overview("limit=1000&q=qFilter_");

    assertEquals(2, countFor(response, DATABASE_SERVICE), "q should narrow counts, not just data");
    assertEquals(2, response.get("total").asInt());
    assertEquals(2, response.get("paging").get("total").asInt());
    assertEquals(2, namespacedNames(response, ns).size());
  }

  @Test
  void listEntityTypeNarrowsTheListButNotTheCounts(TestNamespace ns) throws Exception {
    postgres(ns, "tabFilter_db");
    metabase(ns, "tabFilter_dash");

    JsonNode unscoped = overview("limit=1000&q=tabFilter_");
    JsonNode scoped = overview("limit=1000&q=tabFilter_&listEntityType=" + DATABASE_SERVICE);

    assertEquals(unscoped.get("counts"), scoped.get("counts"), "the tab must not move the badges");
    assertEquals(unscoped.get("total").asInt(), scoped.get("total").asInt());
    assertEquals(1, scoped.get("paging").get("total").asInt());
    for (JsonNode service : scoped.get("data")) {
      assertEquals(DATABASE_SERVICE, service.get("entityType").asText());
    }
  }

  @Test
  void entityTypeNarrowsTheCountedUniverse() throws Exception {
    JsonNode response =
        overview("limit=0&entityType=" + DATABASE_SERVICE + "&entityType=" + DASHBOARD_SERVICE);

    assertEquals(2, response.get("counts").size());
    assertTrue(response.get("counts").has(DATABASE_SERVICE));
    assertTrue(response.get("counts").has(DASHBOARD_SERVICE));
  }

  @Test
  void serviceTypeCountsSumToCountsAndListOnlyConnectorsThatExist(TestNamespace ns)
      throws Exception {
    postgres(ns, "connectorBreakdown_pg");
    snowflake(ns, "connectorBreakdown_sf");

    JsonNode response = overview("limit=1000&q=connectorBreakdown_");
    JsonNode breakdown = response.get("serviceTypeCounts").get(DATABASE_SERVICE);

    assertEquals(
        countFor(response, DATABASE_SERVICE),
        sumOf(breakdown),
        "serviceTypeCounts must sum to counts for that entity type");
    assertEquals(1, breakdown.get("Postgres").asInt());
    assertEquals(1, breakdown.get("Snowflake").asInt());
  }

  @Test
  void connectorFilterNarrowsTheListWithoutEatingItsOwnMenu(TestNamespace ns) throws Exception {
    postgres(ns, "connectorFilter_pg");
    snowflake(ns, "connectorFilter_sf");

    JsonNode unfiltered = overview("limit=1000&q=connectorFilter_");
    JsonNode filtered = overview("limit=1000&q=connectorFilter_&serviceType=Postgres");

    assertEquals(
        unfiltered.get("serviceTypeCounts"),
        filtered.get("serviceTypeCounts"),
        "selecting a connector must leave the connector options intact");
    assertEquals(unfiltered.get("counts"), filtered.get("counts"));
    assertEquals(1, filtered.get("paging").get("total").asInt());
    assertEquals(1, namespacedNames(filtered, ns).size());
  }

  @Test
  void repeatedConnectorFilterReturnsTheUnion(TestNamespace ns) throws Exception {
    postgres(ns, "connectorUnion_pg");
    snowflake(ns, "connectorUnion_sf");

    JsonNode union =
        overview("limit=1000&q=connectorUnion_&serviceType=Postgres&serviceType=Snowflake");

    assertEquals(2, union.get("paging").get("total").asInt());
    assertEquals(2, namespacedNames(union, ns).size());
  }

  @Test
  void repeatingTheSameConnectorDoesNotDoubleCount(TestNamespace ns) throws Exception {
    postgres(ns, "connectorDedupe_pg");

    JsonNode response =
        overview("limit=1000&q=connectorDedupe_&serviceType=Postgres&serviceType=Postgres");

    assertEquals(1, response.get("paging").get("total").asInt());
    assertEquals(1, namespacedNames(response, ns).size());
  }

  @Test
  void emptySelectionMeansNoFilterRatherThanMatchNothing(TestNamespace ns) throws Exception {
    postgres(ns, "emptySelection");

    JsonNode omitted = overview("limit=1000&q=emptySelection");
    JsonNode empty = overview("limit=1000&q=emptySelection&serviceType=&health=");

    assertEquals(1, namespacedNames(omitted, ns).size());
    assertEquals(
        omitted.get("paging").get("total").asInt(), empty.get("paging").get("total").asInt());
  }

  @Test
  void healthIsOptInAndTalliesEveryServiceInTheUniverse(TestNamespace ns) throws Exception {
    postgres(ns, "healthOptIn");

    JsonNode without = overview("limit=1000&q=healthOptIn");
    for (JsonNode service : without.get("data")) {
      assertFalse(service.has("health"), "health should be absent unless requested");
    }

    JsonNode with = overview("limit=1000&q=healthOptIn&includeHealth=true");
    for (JsonNode service : with.get("data")) {
      assertTrue(service.has("health"), "health should be present when requested");
    }
    JsonNode healthCounts = with.get("healthCounts").get(DATABASE_SERVICE);
    assertEquals(
        countFor(with, DATABASE_SERVICE),
        sumOf(healthCounts),
        "healthCounts must account for every service in the universe");
  }

  @Test
  void aServiceWithNoPipelinesIsNotRun(TestNamespace ns) throws Exception {
    postgres(ns, "healthNotRun");

    JsonNode response = overview("limit=1000&q=healthNotRun&includeHealth=true");

    assertEquals(1, response.get("data").size());
    assertEquals("notRun", response.get("data").get(0).get("health").asText());
  }

  @Test
  void healthFilterNarrowsTheListWithoutEatingItsOwnMenu(TestNamespace ns) throws Exception {
    postgres(ns, "healthFilter_a");
    postgres(ns, "healthFilter_b");

    JsonNode unfiltered = overview("limit=1000&q=healthFilter_&includeHealth=true");
    JsonNode filtered = overview("limit=1000&q=healthFilter_&health=notRun");

    assertEquals(
        unfiltered.get("healthCounts"),
        filtered.get("healthCounts"),
        "selecting a health state must leave the health options intact");
    assertEquals(2, filtered.get("paging").get("total").asInt());

    JsonNode none = overview("limit=1000&q=healthFilter_&health=failed");
    assertEquals(0, none.get("paging").get("total").asInt());
    assertEquals(0, namespacedNames(none, ns).size());
  }

  @Test
  void combinedConnectorAndHealthFilterAgreeWithTheReturnedRows(TestNamespace ns) throws Exception {
    postgres(ns, "combined_pg");
    snowflake(ns, "combined_sf");

    JsonNode response = overview("limit=1000&q=combined_&serviceType=Postgres&health=notRun");

    assertEquals(1, response.get("paging").get("total").asInt());
    assertEquals(1, namespacedNames(response, ns).size());
  }

  @Test
  void excludeProviderHidesSystemServicesFromBothCountsAndData() throws Exception {
    JsonNode all = overview("limit=1000&entityType=metadataService");
    JsonNode userOnly = overview("limit=1000&entityType=metadataService&excludeProvider=system");

    int systemServices = all.get("total").asInt() - userOnly.get("total").asInt();
    assertTrue(systemServices >= 1, "the built-in OpenMetadata service should be excluded");
    assertEquals(
        all.get("counts").get("metadataService").asInt() - systemServices,
        userOnly.get("counts").get("metadataService").asInt(),
        "excludeProvider must move counts and total together");
  }

  @Test
  void deletedServicesFollowTheIncludeParameter(TestNamespace ns) throws Exception {
    DatabaseService service = postgres(ns, "softDeleted");
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/services/databaseServices/" + service.getId() + "?hardDelete=false&recursive=true",
            null,
            RequestOptions.builder().build());

    assertTrue(
        namespacedNames(overview("limit=1000&q=softDeleted"), ns).isEmpty(),
        "a soft-deleted service must be absent without include=all");

    JsonNode withDeleted = overview("limit=1000&q=softDeleted&include=all");
    assertEquals(
        List.of(service.getName()),
        namespacedNames(withDeleted, ns),
        "include=all must return this namespace's soft-deleted service");
    assertTrue(
        serviceNamed(withDeleted, service.getName()).get("deleted").asBoolean(),
        "the service returned under include=all must be flagged deleted");
  }

  @Test
  void healthFilterIsScopedToTheListedTypesNotTheWholeUniverse(TestNamespace ns) throws Exception {
    postgres(ns, "healthScope_db");

    // The health selector only narrows `data`, which is scoped to listEntityType. Gating it on the
    // whole universe would refuse a small, perfectly resolvable list because some unrelated service
    // type is large — and the only escape would be shrinking the universe, which changes the count
    // maps the caller drives their filter controls from.
    JsonNode response =
        overview("limit=1000&q=healthScope_&listEntityType=" + DATABASE_SERVICE + "&health=notRun");

    assertEquals(1, namespacedNames(response, ns).size());
    assertEquals(1, response.get("paging").get("total").asInt());
    // The universe still spans every service type, so the caller's badges are unchanged.
    assertEquals(Entity.getServiceEntityTypes().size(), response.get("counts").size());
  }

  @Test
  void healthFilteredPagingTotalMatchesTheRowsReturned(TestNamespace ns) throws Exception {
    postgres(ns, "healthTotal_one");
    postgres(ns, "healthTotal_two");

    JsonNode response = overview("limit=1000&q=healthTotal_&health=notRun");

    // paging.total must agree with what is actually in data. Deriving it from healthCounts would
    // report zero whenever that map is omitted, telling a client there is nothing to page through
    // while handing it rows.
    assertEquals(2, namespacedNames(response, ns).size());
    assertEquals(2, response.get("paging").get("total").asInt());
  }

  @Test
  void anUnresolvableDomainIsRejectedRatherThanIgnored(TestNamespace ns) throws Exception {
    postgres(ns, "domainGuard");

    // The failure mode this guards is not an error code but the opposite of one: dropping an
    // unmatched domain predicate would answer "show me this domain" with the entire estate.
    assertThrows(
        Exception.class, () -> overview("limit=1000&domain=" + ns.prefix("no-such-domain")));
  }

  /**
   * The endpoint evaluates VIEW_BASIC per service entity type and drops the ones the caller cannot
   * see, so a non-admin has to still get a coherent answer rather than an empty one or a 403. The
   * per-type loop is the piece that regressed once already, by consulting the policy evaluator
   * directly instead of the injected authorizer.
   */
  @Test
  void aNonAdminSeesTheServiceTypesTheyArePermitted(TestNamespace ns) throws Exception {
    postgres(ns, "authz-postgres");

    UserTestFactory.getDataConsumer(null);
    JsonNode asConsumer =
        overviewAs(SdkClients.dataConsumerClient(), "limit=500&excludeProvider=system");

    JsonNode counts = asConsumer.get("counts");
    assertTrue(counts.has(DATABASE_SERVICE), "a data consumer should still see database services");
    assertTrue(
        counts.get(DATABASE_SERVICE).asInt() > 0,
        "the service just created should be counted for a permitted caller");
    assertEquals(
        sumOf(counts),
        asConsumer.get("total").asInt(),
        "total must stay consistent with the authorized counts");
  }

  /**
   * Builds a client for a user whose team carries a DENY rule on the given service resources.
   * Nothing is torn down explicitly — the namespace prefix keeps these out of other tests' way and
   * the deny only ever narrows what this one user can see.
   */
  private OpenMetadataClient clientDeniedOn(TestNamespace ns, String... deniedResources)
      throws Exception {
    Rule deny =
        new Rule()
            .withName("DenyServiceTypes")
            .withResources(List.of(deniedResources))
            .withOperations(List.of(MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC))
            .withEffect(Rule.Effect.DENY);
    return clientWithDeny(ns, "denysvc", deny, List.of());
  }

  /**
   * A client for a user in {@code domain} whose role hides the given services outside their domains,
   * the way a domain-scoped role is usually written on top of the organization's default view grant.
   */
  private OpenMetadataClient domainScopedClient(
      TestNamespace ns, String label, Domain domain, String... resources) throws Exception {
    return clientWithDeny(
        ns, label, denyOutsideDomain(resources), List.of(domain.getFullyQualifiedName()));
  }

  private OpenMetadataClient clientWithDeny(
      TestNamespace ns, String label, Rule deny, List<String> userDomains) throws Exception {
    Role role = roleWith(ns, label, deny);

    CreateTeam createTeam = new CreateTeam();
    createTeam.setName(ns.shortPrefix() + "_" + label + "_team");
    createTeam.setTeamType(CreateTeam.TeamType.GROUP);
    createTeam.setDefaultRoles(List.of(role.getId()));
    Team team = SdkClients.adminClient().teams().create(createTeam);

    return userClient(ns, label, List.of(team.getId()), List.of(), userDomains);
  }

  private Role roleWith(TestNamespace ns, String label, Rule... rules) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String prefix = ns.shortPrefix() + "_" + label;

    CreatePolicy createPolicy = new CreatePolicy();
    createPolicy.setName(prefix + "_pol");
    createPolicy.setRules(List.of(rules));
    Policy policy = admin.policies().create(createPolicy);

    CreateRole createRole = new CreateRole();
    createRole.setName(prefix + "_role");
    createRole.setPolicies(List.of(policy.getFullyQualifiedName()));
    return admin.roles().create(createRole);
  }

  private OpenMetadataClient userClient(
      TestNamespace ns, String label, List<UUID> teams, List<UUID> roles, List<String> domains) {
    String prefix = ns.shortPrefix() + "_" + label;
    String email = prefix + "@test.openmetadata.org";
    CreateUser createUser = new CreateUser();
    createUser.setName(prefix);
    createUser.setEmail(email);
    createUser.setTeams(teams);
    createUser.setRoles(roles);
    createUser.setDomains(domains);
    User user = SdkClients.adminClient().users().create(createUser);
    assertNotNull(user, "the user should be created");

    return SdkClients.createClient(email, email, new String[] {});
  }

  private static Rule denyOutsideDomain(String... resources) {
    return new Rule()
        .withName("DenyOutsideDomain")
        .withResources(List.of(resources))
        .withOperations(List.of(MetadataOperation.ALL))
        .withEffect(Rule.Effect.DENY)
        .withCondition("!hasDomain()");
  }

  private static Rule allowView(String... resources) {
    return new Rule()
        .withName("AllowView")
        .withResources(List.of(resources))
        .withOperations(List.of(MetadataOperation.VIEW_ALL))
        .withEffect(Rule.Effect.ALLOW);
  }

  private static final String POSTGRES = "Postgres";
  private static final String SNOWFLAKE = "Snowflake";
  private static final String PII_SENSITIVE = "PII.Sensitive";
  private static final int PAGE_OF_TWO = 2;

  /** A database service of an estate, with what the overview's filters select it by. */
  private record Svc(DatabaseService service, String connector, Domain domain, boolean deleted) {
    String name() {
      return service.getName();
    }
  }

  /**
   * Database services sharing one search scope, one for each case the roles tell apart: in the home
   * domain, in its sub-domain, in another domain, in none, owned by a team, tagged, and soft-deleted.
   * They are listed in name order.
   */
  private record Estate(
      String scope, Domain home, Domain homeChild, Domain other, List<Svc> services) {
    Svc named(String suffix) {
      return services.stream()
          .filter(svc -> svc.name().startsWith(scope + "_" + suffix))
          .findFirst()
          .orElseThrow();
    }
  }

  private Estate estate(TestNamespace ns) throws Exception {
    Domain home = domain(ns, "ovHome", null);
    Domain homeChild = domain(ns, "ovHomeChild", home);
    Domain other = domain(ns, "ovOther", null);
    Team owners = groupTeam(ns, "ovOwners");
    String scope = "ovScope" + UUID.randomUUID().toString().substring(0, 8);
    EntityReference ownerTeam = new EntityReference().withId(owners.getId()).withType(Entity.TEAM);
    TagLabel sensitive =
        new TagLabel()
            .withTagFQN(PII_SENSITIVE)
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    List<Svc> services =
        List.of(
            service(ns, new CreateDatabaseService().withName(scope + "_a_home"), POSTGRES, home),
            service(
                ns, new CreateDatabaseService().withName(scope + "_b_child"), POSTGRES, homeChild),
            service(ns, new CreateDatabaseService().withName(scope + "_c_other"), SNOWFLAKE, other),
            service(ns, new CreateDatabaseService().withName(scope + "_d_none"), POSTGRES, null),
            service(
                ns,
                new CreateDatabaseService()
                    .withName(scope + "_e_owned")
                    .withOwners(List.of(ownerTeam)),
                SNOWFLAKE,
                null),
            service(
                ns,
                new CreateDatabaseService()
                    .withName(scope + "_f_tagged")
                    .withTags(List.of(sensitive)),
                POSTGRES,
                home),
            softDeleted(
                service(
                    ns,
                    new CreateDatabaseService().withName(scope + "_g_deleted"),
                    POSTGRES,
                    home)),
            softDeleted(
                service(
                    ns,
                    new CreateDatabaseService().withName(scope + "_h_deleted"),
                    SNOWFLAKE,
                    other)));
    return new Estate(scope, home, homeChild, other, services);
  }

  private Svc service(
      TestNamespace ns, CreateDatabaseService request, String connector, Domain domain) {
    request
        .withName(ns.prefix(request.getName()))
        .withServiceType(CreateDatabaseService.DatabaseServiceType.fromValue(connector))
        .withConnection(new DatabaseConnection().withConfig(connectionFor(connector)))
        .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName()));
    DatabaseService created =
        ns.trackRoot(
            Entity.DATABASE_SERVICE, SdkClients.adminClient().databaseServices().create(request));
    return new Svc(created, connector, domain, false);
  }

  private Object connectionFor(String connector) {
    return POSTGRES.equals(connector)
        ? DatabaseServices.postgresConnection().hostPort("localhost:5432").username("test").build()
        : DatabaseServices.snowflakeConnection()
            .account("test-account")
            .username("test")
            .warehouse("test-warehouse")
            .build();
  }

  private Svc softDeleted(Svc svc) {
    SdkClients.adminClient().databaseServices().delete(svc.service().getId().toString());
    return new Svc(svc.service(), svc.connector(), svc.domain(), true);
  }

  private Domain domain(TestNamespace ns, String name, Domain parent) {
    CreateDomain create =
        new CreateDomain()
            .withName(ns.prefix(name))
            .withDescription("Domain for services overview access tests")
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withParent(parent == null ? null : parent.getFullyQualifiedName());
    Domain created = SdkClients.adminClient().domains().create(create);
    return parent == null ? ns.trackRoot(Entity.DOMAIN, created) : created;
  }

  private Team groupTeam(TestNamespace ns, String name) {
    CreateTeam createTeam = new CreateTeam();
    createTeam.setName(ns.shortPrefix() + "_" + name);
    createTeam.setTeamType(CreateTeam.TeamType.GROUP);
    return SdkClients.adminClient().teams().create(createTeam);
  }

  private static List<String> fqns(Domain... domains) {
    return List.of(domains).stream().map(Domain::getFullyQualifiedName).toList();
  }

  /** Whether the caller's GET of the service, deleted ones included, succeeds. */
  private boolean canRead(OpenMetadataClient caller, Svc svc) throws Exception {
    boolean readable = true;
    try {
      caller
          .getHttpClient()
          .executeForString(
              HttpMethod.GET,
              "/v1/services/databaseServices/" + svc.service().getId() + "?include=all",
              null,
              RequestOptions.builder().build());
    } catch (OpenMetadataException refused) {
      assertEquals(403, refused.getStatusCode(), "a GET is either read or refused");
      readable = false;
    }
    return readable;
  }

  /**
   * The overview shows the caller exactly the services of the estate that the caller's item GETs
   * read, and every number it returns agrees with them, under each filter, sort and page it offers.
   */
  private void assertOverviewMatchesItemReads(OpenMetadataClient caller, Estate estate)
      throws Exception {
    assertOverviewMatchesItemReads(caller, estate, false);
  }

  /**
   * As above. With {@code roleReplacesDomain}, the caller's domain-only role replaces a requested
   * domain with the role's own domains, as it does on every listing, so {@code domain=} narrows
   * nothing for that caller.
   */
  private void assertOverviewMatchesItemReads(
      OpenMetadataClient caller, Estate estate, boolean roleReplacesDomain) throws Exception {
    List<Svc> readable = new ArrayList<>();
    for (Svc svc : estate.services()) {
      if (canRead(caller, svc)) {
        readable.add(svc);
      }
    }
    List<Svc> live = readable.stream().filter(svc -> !svc.deleted()).toList();
    List<Svc> deleted = readable.stream().filter(Svc::deleted).toList();
    List<Svc> inOther =
        roleReplacesDomain
            ? live
            : live.stream().filter(svc -> estate.other().equals(svc.domain())).toList();
    List<Svc> snowflake = live.stream().filter(svc -> SNOWFLAKE.equals(svc.connector())).toList();
    String query =
        "q=" + estate.scope() + "&entityType=" + DATABASE_SERVICE + "&includeHealth=true";
    String all = query + "&limit=1000";
    String otherDomain =
        URLEncoder.encode(estate.other().getFullyQualifiedName(), StandardCharsets.UTF_8);

    assertVariant(caller, all, live, live);
    assertVariant(caller, all + "&serviceType=" + SNOWFLAKE, live, snowflake);
    assertVariant(caller, all + "&health=notRun", live, live);
    assertVariant(caller, all + "&domain=" + otherDomain, inOther, inOther);
    assertVariant(caller, all + "&include=deleted", deleted, deleted);
    assertVariant(caller, all + "&include=all", readable, readable);
    assertEquals(
        names(live).reversed(), listedNames(overviewAs(caller, all + "&sortOrder=desc")), "desc");
    assertEquals(names(live), pagedNames(caller, query, live.size()), "offset paging");
  }

  /** The response counts {@code counted}, its universe, and lists {@code listed}, in name order. */
  private void assertVariant(
      OpenMetadataClient caller, String query, List<Svc> counted, List<Svc> listed)
      throws Exception {
    JsonNode response = overviewAs(caller, query);

    assertEquals(names(listed), listedNames(response), query);
    assertEquals(listed.size(), response.get("paging").get("total").asInt(), query);
    assertEquals(counted.size(), countFor(response, DATABASE_SERVICE), query + " counts");
    assertEquals(counted.size(), response.get("total").asInt(), query + " total");
    assertEquals(
        byConnector(counted),
        MAPPER.convertValue(
            response.get("serviceTypeCounts").get(DATABASE_SERVICE),
            new TypeReference<Map<String, Integer>>() {}),
        query + " serviceTypeCounts");
    assertEquals(
        counted.size(),
        sumOf(response.path("healthCounts").path(DATABASE_SERVICE)),
        query + " healthCounts");
  }

  private List<String> pagedNames(OpenMetadataClient caller, String query, int total)
      throws Exception {
    List<String> names = new ArrayList<>();
    for (int offset = 0; offset < total; offset += PAGE_OF_TWO) {
      JsonNode page = overviewAs(caller, query + "&limit=" + PAGE_OF_TWO + "&offset=" + offset);
      assertEquals(total, page.get("paging").get("total").asInt(), "paging.total at " + offset);
      names.addAll(listedNames(page));
    }
    return names;
  }

  private static List<String> names(List<Svc> services) {
    return services.stream().map(Svc::name).toList();
  }

  private static List<String> listedNames(JsonNode response) {
    List<String> names = new ArrayList<>();
    response.get("data").forEach(service -> names.add(service.get("name").asText()));
    return names;
  }

  private static Map<String, Integer> byConnector(List<Svc> services) {
    Map<String, Integer> counts = new TreeMap<>();
    services.forEach(svc -> counts.merge(svc.connector(), 1, Integer::sum));
    return counts;
  }

  private void assertRefused(OpenMetadataClient caller, Svc svc) throws Exception {
    assertFalse(canRead(caller, svc), "the caller must not open " + svc.name());
  }

  private DriveService googleDriveIn(TestNamespace ns, String name, Domain domain)
      throws Exception {
    CreateDriveService request =
        new CreateDriveService()
            .withName(ns.prefix(name))
            .withServiceType(CreateDriveService.DriveServiceType.GoogleDrive)
            .withConnection(new DriveConnection().withConfig(new GoogleDriveConnection()))
            .withDomains(List.of(domain.getFullyQualifiedName()));
    return ns.trackRoot(
        Entity.DRIVE_SERVICE,
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.POST, "/v1/services/driveServices", request, DriveService.class));
  }

  @Test
  void anAdminSeesEveryService(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);

    assertOverviewMatchesItemReads(SdkClients.adminClient(), estate);
  }

  /** The organization's default view grant has no condition, so it reaches every service. */
  @Test
  void aCallerWithTheUnconditionalViewGrantSeesEveryService(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    OpenMetadataClient caller =
        userClient(ns, "viewall", List.of(), List.of(), fqns(estate.home()));

    assertOverviewMatchesItemReads(caller, estate);
  }

  /**
   * Database services have their domains in SQL, so the caller's scope decides counts, the list and
   * health in the queries themselves. A domain covers its sub-domains, and a service with no domain
   * stays visible under {@code !hasDomain()}.
   */
  @Test
  void aDomainScopedCallerSeesTheirDomainItsSubDomainAndServicesWithNoDomain(TestNamespace ns)
      throws Exception {
    Estate estate = estate(ns);
    OpenMetadataClient caller =
        clientWithDeny(ns, "dbdom", denyOutsideDomain(DATABASE_SERVICE), fqns(estate.home()));
    assertTrue(canRead(caller, estate.named("b_child")), "a domain covers its sub-domain");
    assertTrue(canRead(caller, estate.named("d_none")), "a service with no domain is readable");
    assertRefused(caller, estate.named("c_other"));

    assertOverviewMatchesItemReads(caller, estate);
  }

  @Test
  void aSubDomainCallerDoesNotSeeTheParentDomainsServices(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    OpenMetadataClient caller =
        clientWithDeny(
            ns, "childdom", denyOutsideDomain(DATABASE_SERVICE), fqns(estate.homeChild()));
    assertRefused(caller, estate.named("a_home"));
    assertTrue(canRead(caller, estate.named("b_child")));

    assertOverviewMatchesItemReads(caller, estate);
  }

  @Test
  void aCallerInTwoDomainsSeesTheServicesOfBoth(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    OpenMetadataClient caller =
        clientWithDeny(
            ns,
            "twodoms",
            denyOutsideDomain(DATABASE_SERVICE),
            fqns(estate.home(), estate.other()));
    assertTrue(canRead(caller, estate.named("c_other")));

    assertOverviewMatchesItemReads(caller, estate);
  }

  @Test
  void aCallerWithNoDomainSeesOnlyServicesWithNoDomain(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    OpenMetadataClient caller =
        clientWithDeny(ns, "nodom", denyOutsideDomain(DATABASE_SERVICE), List.of());
    assertRefused(caller, estate.named("a_home"));
    assertTrue(canRead(caller, estate.named("d_none")));

    assertOverviewMatchesItemReads(caller, estate);
  }

  @Test
  void aDomainOnlyAccessRoleCallerSeesTheirDomainsServices(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    Role domainOnly = SdkClients.adminClient().roles().getByName("DomainOnlyAccessRole");
    OpenMetadataClient caller =
        userClient(ns, "domonly", List.of(), List.of(domainOnly.getId()), fqns(estate.home()));
    assertRefused(caller, estate.named("c_other"));

    assertOverviewMatchesItemReads(caller, estate, true);
  }

  /** A Deny on rows outside the caller's domain wins over an Allow that names every row. */
  @Test
  void anExplicitDenyOverridesAnAllowOnTheSameServices(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    Role role =
        roleWith(ns, "denywins", allowView(DATABASE_SERVICE), denyOutsideDomain(DATABASE_SERVICE));
    OpenMetadataClient caller =
        userClient(ns, "denywins", List.of(), List.of(role.getId()), fqns(estate.home()));
    assertRefused(caller, estate.named("c_other"));

    assertOverviewMatchesItemReads(caller, estate);
  }

  /**
   * A Deny on {@code noOwner()} is true for the type itself, which has no owner, so a check on the
   * type alone would hide every service; the type is admitted on its rows instead.
   */
  @Test
  void aDenyOnServicesWithNoOwnerLeavesTheOwnedOnes(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    Rule denyUnowned =
        new Rule()
            .withName("DenyUnowned")
            .withResources(List.of(DATABASE_SERVICE))
            .withOperations(List.of(MetadataOperation.ALL))
            .withEffect(Rule.Effect.DENY)
            .withCondition("noOwner()");
    OpenMetadataClient caller = clientWithDeny(ns, "noowner", denyUnowned, List.of());
    assertTrue(canRead(caller, estate.named("e_owned")));
    assertRefused(caller, estate.named("a_home"));

    assertOverviewMatchesItemReads(caller, estate);
  }

  /** SQL cannot decide a tag condition, so each candidate service is checked as its GET is. */
  @Test
  void aDenyOnATagHidesTheTaggedServiceAndItsCounts(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    Rule denyTagged =
        new Rule()
            .withName("DenyTagged")
            .withResources(List.of(DATABASE_SERVICE))
            .withOperations(List.of(MetadataOperation.ALL))
            .withEffect(Rule.Effect.DENY)
            .withCondition("matchAnyTag('" + PII_SENSITIVE + "')");
    OpenMetadataClient caller = clientWithDeny(ns, "tagdeny", denyTagged, fqns(estate.home()));
    assertRefused(caller, estate.named("f_tagged"));

    assertOverviewMatchesItemReads(caller, estate);
  }

  /**
   * Two roles each scope their own service type: the domain condition narrows database services
   * and leaves the dashboard services the other role grants untouched.
   */
  @Test
  void eachOfTwoRolesNarrowsOnlyTheServiceTypeItNames(TestNamespace ns) throws Exception {
    Estate estate = estate(ns);
    DashboardService otherDomainDashboard =
        metabaseIn(ns, estate.scope() + "_z_dash", estate.other());
    Role databaseRole = roleWith(ns, "dbrole", denyOutsideDomain(DATABASE_SERVICE));
    Role dashboardRole = roleWith(ns, "dashrole", allowView(DASHBOARD_SERVICE));
    OpenMetadataClient caller =
        userClient(
            ns,
            "tworoles",
            List.of(),
            List.of(databaseRole.getId(), dashboardRole.getId()),
            fqns(estate.home()));
    assertRefused(caller, estate.named("c_other"));
    assertNotNull(caller.dashboardServices().get(otherDomainDashboard.getId().toString()));

    JsonNode response = overviewAs(caller, "limit=1000&q=" + estate.scope());

    assertTrue(listedNames(response).contains(otherDomainDashboard.getName()));
    assertEquals(1, countFor(response, DASHBOARD_SERVICE));
    assertEquals(
        countFor(response, DATABASE_SERVICE) + 1, response.get("paging").get("total").asInt());
    assertOverviewMatchesItemReads(caller, estate);
  }

  /**
   * Drive services have no declared row storage, so a domain condition cannot be decided in SQL and
   * each candidate is checked as its item endpoint checks it, counts included.
   */
  @Test
  void aDomainScopedCallerSeesOnlyTheDriveServicesTheirDomainAllows(TestNamespace ns)
      throws Exception {
    Domain finance = domain(ns, "ovDriveFinance", null);
    Domain sales = domain(ns, "ovDriveSales", null);
    OpenMetadataClient caller = domainScopedClient(ns, "drivedom", finance, Entity.DRIVE_SERVICE);
    String scope = "driveScope" + UUID.randomUUID().toString().substring(0, 8);
    DriveService inDomain = googleDriveIn(ns, scope + "_a_in", finance);
    googleDriveIn(ns, scope + "_b_out", sales);

    JsonNode response =
        overviewAs(
            caller,
            "limit=1000&includeHealth=true&q=" + scope + "&entityType=" + Entity.DRIVE_SERVICE);

    assertEquals(List.of(inDomain.getName()), namespacedNames(response, ns));
    assertEquals(1, countFor(response, Entity.DRIVE_SERVICE));
    assertEquals(1, response.get("paging").get("total").asInt());
    assertEquals(
        1, response.get("serviceTypeCounts").get(Entity.DRIVE_SERVICE).get("GoogleDrive").asInt());
    assertEquals(1, sumOf(response.get("healthCounts").get(Entity.DRIVE_SERVICE)));
  }

  @Test
  void aCallerWhoMayViewNoServiceTypeIsRefused(TestNamespace ns) throws Exception {
    OpenMetadataClient refused =
        clientDeniedOn(ns, Entity.getServiceEntityTypes().toArray(String[]::new));

    OpenMetadataException refusal =
        assertThrows(
            OpenMetadataException.class,
            () -> overviewAs(refused, "limit=500"),
            "a caller with no view grant on any service type is refused, not shown an empty estate");
    assertEquals(403, refusal.getStatusCode());
  }

  /**
   * The endpoint evaluates VIEW_BASIC per service entity type and drops the ones the caller cannot
   * see, rather than failing the whole request. Without this the count maps a client drives its
   * filter controls from would advertise service types the user cannot open.
   */
  @Test
  void anUnauthorizedServiceTypeIsAbsentRatherThanEmpty(TestNamespace ns) throws Exception {
    postgres(ns, "authz-visible");
    metabase(ns, "authz-hidden");

    JsonNode asAdmin = overview("limit=500");
    assertTrue(
        asAdmin.get("counts").has(DASHBOARD_SERVICE),
        "precondition: an admin sees dashboard services");

    JsonNode restricted =
        overviewAs(clientDeniedOn(ns, DASHBOARD_SERVICE), "limit=500&excludeProvider=system");
    JsonNode counts = restricted.get("counts");

    assertFalse(
        counts.has(DASHBOARD_SERVICE),
        "a denied service type must be dropped from the counted universe, not returned as zero");
    assertTrue(counts.has(DATABASE_SERVICE), "a permitted service type must still be counted");
    assertEquals(
        sumOf(counts),
        restricted.get("total").asInt(),
        "total must be consistent with the authorized counts");
    for (JsonNode row : restricted.get("data")) {
      assertNotEquals(
          DASHBOARD_SERVICE,
          row.get("entityType").asText(),
          "no row of a denied service type may be listed");
    }
  }

  /**
   * Asking explicitly for only a denied type is a different case from asking broadly: there is
   * nothing left to answer with, so it is rejected rather than answered with an empty page that
   * looks like "no such services exist".
   */
  @Test
  void requestingOnlyDeniedServiceTypesIsRejected(TestNamespace ns) throws Exception {
    OpenMetadataClient restricted = clientDeniedOn(ns, DASHBOARD_SERVICE);

    assertThrows(
        Exception.class,
        () -> overviewAs(restricted, "entityType=" + DASHBOARD_SERVICE),
        "a universe consisting only of denied types should be rejected");
  }

  @Test
  void invalidParametersAreRejected() {
    assertThrows(Exception.class, () -> overview("offset=10000&limit=500"), "deep paging");
    assertThrows(Exception.class, () -> overview("limit=5000"), "limit above the maximum");
    assertThrows(Exception.class, () -> overview("limit=-1"), "negative limit");
    assertThrows(Exception.class, () -> overview("health=bogus"), "unknown health state");
    assertThrows(
        Exception.class, () -> overview("entityType=" + UUID.randomUUID()), "unknown entity type");
  }
}
