package org.openmetadata.it.identity.teams;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.TeamHierarchyTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.client.OpenMetadataClient;

/** What an asset shows as its owners while the owner is soft-deleted, and once it is restored. */
@ExtendWith(TestNamespaceExtension.class)
class OwnerDeleteAndRestoreIT {

  private static final Duration TIMEOUT = Duration.ofSeconds(20);
  private static final Duration POLL = Duration.ofMillis(250);
  // A write evicts the asset's cached reads again shortly after it commits. An answer that held
  // this long was read after that, so it is the one a cache keeps.
  private static final Duration SETTLED = Duration.ofSeconds(2);

  private final OpenMetadataClient client = SdkClients.adminClient();

  @ParameterizedTest(name = "hardDelete={0}")
  @ValueSource(booleans = {false, true})
  void anAssetStopsShowingAnOwnerWhoIsDeleted(final boolean hardDelete, final TestNamespace ns) {
    final User owner = UserTestFactory.createUser(ns, "deletedOwner");
    final Table table = ownedTable(ns, owner.getEntityReference());

    client
        .users()
        .delete(owner.getId().toString(), Map.of("hardDelete", String.valueOf(hardDelete)));

    awaitOwners("once the owner is deleted", table, List.of());
  }

  @Test
  void anAssetReadWhileItsOwnerWasDeletedShowsTheOwnerOnceRestored(final TestNamespace ns) {
    final User owner = UserTestFactory.createUser(ns, "restoredOwner");
    final Table table = ownedTable(ns, owner.getEntityReference());

    client.users().delete(owner.getId().toString());
    awaitOwners("while the owner is deleted", table, List.of());

    client.users().restore(owner.getId());
    awaitOwners("once the owner is restored", table, List.of(owner.getId()));
  }

  @Test
  void anAssetFollowsAnOwningTeamDeletedAndRestoredWithItsParent(final TestNamespace ns) {
    final Team parent =
        TeamHierarchyTestFactory.team(
            new CreateTeam()
                .withName(ns.prefix("ownerParent"))
                .withTeamType(CreateTeam.TeamType.DEPARTMENT));
    final Team owner = TeamHierarchyTestFactory.groupUnder(ns, "ownerChild", parent);
    final Table table = ownedTable(ns, owner.getEntityReference());

    client.teams().delete(parent.getId().toString(), Map.of("recursive", "true"));
    awaitOwners("once the parent of the owning team is deleted", table, List.of());

    client.teams().restore(parent.getId().toString());
    awaitOwners("once the parent is restored", table, List.of(owner.getId()));
  }

  private Table ownedTable(final TestNamespace ns, final EntityReference owner) {
    final var schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    final Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    final Table current = client.tables().get(table.getId().toString(), "owners");
    current.setOwners(List.of(owner));
    client.tables().update(table.getId().toString(), current);
    awaitOwners("before the delete", table, List.of(owner.getId()));
    return table;
  }

  private void awaitOwners(final String when, final Table table, final List<UUID> expected) {
    await("owners of table %s %s are %s".formatted(table.getId(), when, expected))
        .during(SETTLED)
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .until(() -> ownersOf(table), expected::equals);
  }

  private List<UUID> ownersOf(final Table table) {
    final List<EntityReference> owners =
        client.tables().get(table.getId().toString(), "owners").getOwners();
    return owners == null ? List.of() : owners.stream().map(EntityReference::getId).toList();
  }
}
