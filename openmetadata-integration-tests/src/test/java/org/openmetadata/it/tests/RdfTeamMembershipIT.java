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
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openmetadata.it.util.RdfGraphAssertions.BASE_URI;
import static org.openmetadata.it.util.RdfGraphAssertions.awaitCount;
import static org.openmetadata.it.util.RdfGraphAssertions.awaitPresent;
import static org.openmetadata.it.util.RdfGraphAssertions.count;
import static org.openmetadata.it.util.RdfGraphAssertions.iri;
import static org.openmetadata.it.util.RdfGraphAssertions.om;
import static org.openmetadata.it.util.RdfGraphAssertions.values;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateTeam.TeamType;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.security.listaccess.ListAccess;

/**
 * The graph's team membership ({@code <team> om:has <user>}) follows the database through the APIs
 * below that change it. The Fuseki extension reads members from that edge to check the digest
 * OpenMetadata sends for a team referred to by id
 * (ADR:2026-12-14-graph-reads-refer-to-large-teams-by-id), so an edge left behind, or one missing,
 * hides member-owned rows from the team's members until the next reindex. Where a test checks
 * {@link #awaitMembers}, the graph's members, the team's live users and the two digests must all
 * agree.
 */
@Tag(TestLane.RDF)
@ExtendWith(TestNamespaceExtension.class)
public class RdfTeamMembershipIT {
  private static final Duration CONVERGENCE_WAIT = Duration.ofSeconds(90);
  private static final String USER_IRI_PREFIX = BASE_URI + "entity/user/";

  private final OpenMetadataClient client = SdkClients.adminClient();

  @BeforeAll
  static void enableLiveProjection() {
    assumeTrue(RdfTestUtils.isRdfEnabled(), "Run with the RDF integration-test profile");
    if (!RdfUpdater.isEnabled()) {
      RdfUpdater.initialize(
          new RdfConfiguration()
              .withEnabled(true)
              .withBaseUri(URI.create(BASE_URI))
              .withStorageType(RdfConfiguration.StorageType.FUSEKI)
              .withRemoteEndpoint(URI.create(TestSuiteBootstrap.getFusekiEndpoint()))
              .withDataset("openmetadata")
              .withUsername("admin")
              .withPassword("test-admin"));
    }
  }

  @Test
  void movingAUserToAnotherTeamThroughTheUserMovesItsMembershipEdge(final TestNamespace namespace) {
    final Team left = group(namespace, "leftByUser");
    final Team joined = group(namespace, "joinedByUser");
    final User user = UserTestFactory.createUser(namespace, "mover");
    final User withTeam = client.users().get(user.getId().toString(), "teams");
    withTeam.setTeams(List.of(left.getEntityReference()));
    client.users().update(user.getId().toString(), withTeam);
    awaitPresent(has(left, user));

    final User moved = client.users().get(user.getId().toString(), "teams");
    moved.setTeams(List.of(joined.getEntityReference()));
    client.users().update(user.getId().toString(), moved);

    awaitPresent(has(joined, user));
    awaitCount(has(left, user), 0);
    awaitMembers(joined, user);
    awaitMembers(left);
  }

  @Test
  void removingAMemberThroughTheTeamRemovesItsMembershipEdge(final TestNamespace namespace) {
    final User stays = UserTestFactory.createUser(namespace, "stays");
    final User leaves = UserTestFactory.createUser(namespace, "leaves");
    final Team team =
        client
            .teams()
            .create(
                new CreateTeam()
                    .withName(namespace.prefix("removedByTeam"))
                    .withTeamType(TeamType.GROUP)
                    .withUsers(List.of(stays.getId(), leaves.getId())));
    awaitPresent(has(team, leaves));

    final Team withoutOne = client.teams().get(team.getId().toString(), "users");
    withoutOne.setUsers(List.of(stays.getEntityReference()));
    client.teams().update(team.getId().toString(), withoutOne);

    awaitCount(has(team, leaves), 0);
    awaitPresent(has(team, stays));
    awaitMembers(team, stays);
  }

  /** A team's own {@code om:hasMember} list is replaced on its write even when it becomes empty. */
  @Test
  void emptyingATeamRemovesEveryMembershipTriple(final TestNamespace namespace) {
    final User member = UserTestFactory.createUser(namespace, "lastMember");
    final Team team =
        client
            .teams()
            .create(
                new CreateTeam()
                    .withName(namespace.prefix("emptied"))
                    .withTeamType(TeamType.GROUP)
                    .withUsers(List.of(member.getId())));
    awaitPresent(has(team, member));
    awaitPresent(iri("team", team) + " " + om("hasMember") + " " + iri("user", member));

    final Team emptied = client.teams().get(team.getId().toString(), "users");
    emptied.setUsers(List.of());
    client.teams().update(team.getId().toString(), emptied);

    awaitCount(iri("team", team) + " " + om("has") + " ?member", 0);
    awaitCount(iri("team", team) + " " + om("hasMember") + " ?member", 0);
    awaitMembers(team);
  }

  @Test
  void replacingATeamsUsersMirrorsTheAddedAndRemovedMembers(final TestNamespace namespace) {
    final User first = UserTestFactory.createUser(namespace, "first");
    final User second = UserTestFactory.createUser(namespace, "second");
    final Team team = group(namespace, "replacedUsers");

    putUsers(team, first);
    awaitPresent(has(team, first));

    putUsers(team, second);
    awaitPresent(has(team, second));
    awaitCount(has(team, first), 0);
    awaitMembers(team, second);
  }

  /**
   * A soft delete removes every edge of the user and OpenMetadata stops counting it as a live
   * member; a restore puts the edge back and counts it again.
   */
  @Test
  void softDeletingAndRestoringAMemberRemovesAndRestoresItsMembership(
      final TestNamespace namespace) {
    final User stays = UserTestFactory.createUser(namespace, "softStays");
    final User member = UserTestFactory.createUser(namespace, "softDeleted");
    final Team team = groupWith(namespace, "softDeleteMember", stays, member);
    awaitMembers(team, stays, member);

    client.users().delete(member.getId().toString());
    awaitMembers(team, stays);

    client.users().restore(member.getId().toString());
    awaitMembers(team, stays, member);
  }

  @Test
  void hardDeletingAMemberRemovesItsMembership(final TestNamespace namespace) {
    final User stays = UserTestFactory.createUser(namespace, "hardStays");
    final User member = UserTestFactory.createUser(namespace, "hardDeleted");
    final Team team = groupWith(namespace, "hardDeleteMember", stays, member);
    awaitMembers(team, stays, member);

    client
        .users()
        .delete(member.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    awaitMembers(team, stays);
  }

  @Test
  void removingOneUserFromATeamRemovesItsMembership(final TestNamespace namespace) {
    final User stays = UserTestFactory.createUser(namespace, "removedStays");
    final User member = UserTestFactory.createUser(namespace, "removedOne");
    final Team team = groupWith(namespace, "removeOneUser", stays, member);
    awaitMembers(team, stays, member);

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/teams/" + team.getId() + "/users/" + member.getId(),
            null,
            null);

    awaitMembers(team, stays);
  }

  /**
   * A user CSV import rewrites the user's team rows in bulk: it deletes them all, then adds the
   * row's teams back. The team the user left must lose its edge in the graph too.
   */
  @Test
  void movingAUserToAnotherTeamThroughTheUserCsvImportMovesItsMembership(
      final TestNamespace namespace) {
    final User user = UserTestFactory.createUser(namespace, "csvmover");
    final Team left = groupWith(namespace, "leftByCsv", user);
    final Team joined = group(namespace, "joinedByCsv");
    awaitMembers(left, user);

    importIntoTeam(joined, user);

    awaitMembers(joined, user);
    awaitMembers(left);
  }

  /**
   * The batch update of a CSV import ({@code updateManyEntitiesForImport}) clears a user's team
   * rows with {@code deleteToMany} and stores the row's teams again. The user CSV endpoint writes
   * each row through {@code createOrUpdate} instead (the case above), so this drives the batch
   * path directly.
   */
  @Test
  void movingAUserToAnotherTeamThroughTheBatchImportUpdateMovesItsMembership(
      final TestNamespace namespace) {
    final User user = UserTestFactory.createUser(namespace, "batchmover");
    final Team left = groupWith(namespace, "leftByBatch", user);
    final Team joined = group(namespace, "joinedByBatch");
    awaitMembers(left, user);

    importUpdate(
        Entity.USER,
        user.getId(),
        (final User moved) ->
            moved.setTeams(new ArrayList<>(List.of(joined.getEntityReference()))));

    awaitMembers(joined, user);
    awaitMembers(left);
  }

  /**
   * The same batch update clears a table's schema row and stores it again through a bulk insert,
   * which queues no graph write; the cleared row must stay in the graph when it is stored again.
   */
  @Test
  void aRowTheBatchImportUpdateStoresAgainStaysInTheGraph(final TestNamespace namespace) {
    final Table table = ShortStackFactory.table(namespace);
    final String contains =
        "<"
            + BASE_URI
            + "entity/databaseSchema/"
            + table.getDatabaseSchema().getId()
            + "> "
            + om("contains")
            + " "
            + iri("table", table);
    awaitPresent(contains);

    importUpdate(
        Entity.TABLE,
        table.getId(),
        (final Table updated) -> updated.setDescription("updated by an import"));

    final User marker = UserTestFactory.createUser(namespace, "batchmarker");
    awaitMembers(groupWith(namespace, "afterBatchUpdate", marker), marker);
    assertEquals(1, count(contains), "the schema row the import stored again");
  }

  /**
   * Waits until the graph's members of {@code team} are exactly {@code expected}, the team's live
   * users read through the API are the same, and the digest OpenMetadata would send for the team
   * equals the digest of the graph's members, as the Fuseki extension compares them.
   */
  private void awaitMembers(final Team team, final User... expected) {
    final Set<String> expectedIds =
        Arrays.stream(expected).map(user -> canonical(user.getId())).collect(Collectors.toSet());
    Awaitility.await("members of " + team.getName())
        .atMost(CONVERGENCE_WAIT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              final Set<String> inGraph = graphMembers(team);
              assertEquals(expectedIds, inGraph, "the graph's members");
              assertEquals(expectedIds, liveUsers(team), "the team's live users");
              assertEquals(digestOf(inGraph), openMetadataDigest(team), "the member digests");
            });
  }

  private Set<String> graphMembers(final Team team) {
    return values(iri("team", team) + " " + om("has") + " ?value").stream()
        .filter(member -> member.startsWith(USER_IRI_PREFIX))
        .map(member -> member.substring(USER_IRI_PREFIX.length()).toLowerCase(Locale.ROOT))
        .collect(Collectors.toSet());
  }

  private Set<String> liveUsers(final Team team) {
    return client.teams().get(team.getId().toString(), "users").getUsers().stream()
        .map(user -> canonical(user.getId()))
        .collect(Collectors.toSet());
  }

  /** The digest the version 2 Fuseki renderer puts in the team's {@code OWNER_IN_TEAM} leaf. */
  private static String openMetadataDigest(final Team team) {
    return ListAccess.currentTeamTree()
        .withMemberDigests()
        .membersOf(Set.of(team.getId()))
        .digest();
  }

  /**
   * The Fuseki extension's digest: SHA-256 of the distinct, lowercased, sorted ids joined by a
   * newline. Written out here rather than shared, so it checks OpenMetadata's side independently.
   */
  private static String digestOf(final Set<String> userIds) {
    final String joined =
        userIds.stream()
            .map(id -> id.toLowerCase(Locale.ROOT))
            .distinct()
            .sorted()
            .collect(Collectors.joining("\n"));
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(joined.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by every Java platform", e);
    }
  }

  private static String canonical(final UUID id) {
    return id.toString().toLowerCase(Locale.ROOT);
  }

  private Team groupWith(final TestNamespace namespace, final String name, final User... users) {
    return client
        .teams()
        .create(
            new CreateTeam()
                .withName(namespace.prefix(name))
                .withTeamType(TeamType.GROUP)
                .withUsers(Arrays.stream(users).map(User::getId).toList()));
  }

  private Team group(final TestNamespace namespace, final String name) {
    return client
        .teams()
        .create(new CreateTeam().withName(namespace.prefix(name)).withTeamType(TeamType.GROUP));
  }

  private void putUsers(final Team team, final User user) {
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/teams/" + team.getId() + "/users",
            List.of(user.getEntityReference()),
            null);
  }

  /**
   * Runs the import batch update in-process on one entity, as an entity CSV import's flush does:
   * the stored entity as the original, a copy changed by {@code change} as the update.
   */
  private static <T extends EntityInterface<?>> void importUpdate(
      final String entityType, final UUID id, final Consumer<T> change) {
    @SuppressWarnings("unchecked")
    final EntityRepository<T> repository =
        (EntityRepository<T>) Entity.getEntityRepository(entityType);
    final T original =
        repository.get(null, id, repository.getFields("*"), Include.NON_DELETED, false);
    @SuppressWarnings("unchecked")
    final T updated = JsonUtils.deepCopy(original, (Class<T>) original.getClass());
    change.accept(updated);
    repository.prepareInternal(updated, true);
    assertEquals(
        1,
        repository
            .updateManyEntitiesForImport(List.of(original), List.of(updated), "admin")
            .size());
  }

  /** Imports one row for {@code user} into {@code team}, naming only that team. */
  private void importIntoTeam(final Team team, final User user) {
    final String header =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/users/export",
                null,
                RequestOptions.builder().queryParam("team", team.getName()).build())
            .lines()
            .findFirst()
            .orElseThrow();
    final Map<String, String> cells =
        Map.of(
            "name", user.getName(),
            "email", user.getEmail(),
            "teams", team.getName(),
            "isAdmin", "false");
    final String row =
        Arrays.stream(header.split(","))
            .map(column -> cells.getOrDefault(column.replace("*", "").trim(), ""))
            .collect(Collectors.joining(","));
    final CsvImportResult result =
        JsonUtils.readValue(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.PUT,
                    "/v1/users/import",
                    header + "\n" + row + "\n",
                    RequestOptions.builder()
                        .header("Content-Type", "text/plain; charset=UTF-8")
                        .queryParam("team", team.getName())
                        .queryParam("dryRun", "false")
                        .build()),
            CsvImportResult.class);
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
  }

  private static String has(final Team team, final User user) {
    return iri("team", team) + " " + om("has") + " " + iri("user", user);
  }
}
