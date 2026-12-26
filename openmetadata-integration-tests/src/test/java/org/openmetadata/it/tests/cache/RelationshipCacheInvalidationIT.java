/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */
package org.openmetadata.it.tests.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * End-to-end coverage for the cache invalidation in the relationship mutation path.
 *
 * <p>The first test covers the inline mutation path (Bug B in the cache audit): assign a domain to
 * a table via PATCH, read it back, remove the domain, read it back. The PATCH path goes through
 * {@code addRelationship} / {@code deleteRelationship}; the assertion is on the *table* side (the
 * cacheable entity) — without the fix the inline mutation path wouldn't drop the table's bundle /
 * domains relationship cache, and a cache read would surface the previous {@code domains} field.
 * Domain itself is in {@code UNCACHED_ENTITY_TYPES}, so its cached refs aren't the variable being
 * tested here.
 *
 * <p>The reverse-fan-out tests cover the owner/domain-side → owned-entities invalidation (stale
 * snapshot bug): when a Domain or a User/Team owner is renamed, soft- or hard-deleted, the cached
 * {@code owners}/{@code domains} snapshots on every owned asset must be evicted so the NON_DELETED
 * cache-hit path stops serving a frozen reference (including a deleted owner) until the entity
 * TTL. The asset is the cacheable entity; the owner/domain change is the trigger.
 *
 * <p>Tests are skipped without a Redis cache provider.
 */
@ExtendWith(TestNamespaceExtension.class)
class RelationshipCacheInvalidationIT {

  @BeforeAll
  static void requireRedis() {
    Assumptions.assumeTrue(
        TestSuiteBootstrap.isRedisEnabled(),
        "Relationship cache invalidation tests require cacheProvider=redis (set by -Pcache-tests"
            + " or -Ppostgres-os-redis, or pass -DcacheProvider=redis directly)");
  }

  @Test
  void addThenRemoveDomain_tableDomainsFieldReflectsLatest(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns, "rel_cache_dom");
    DatabaseService dbService = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, dbService);

    // Create table without a domain — domains field will be empty.
    Table table = createTable(ns, schema, "rel_cache_tbl");

    // Warm the cache with a no-domain read.
    Table beforeAdd = SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    assertTrue(
        beforeAdd.getDomains() == null || beforeAdd.getDomains().isEmpty(),
        "table should start with no domain");

    // PATCH to add domain — this triggers addRelationship(domain.id, table.id, ...) under the
    // hood. Without the bug B fix the cached bundle on the table side wouldn't be touched.
    String addPatch =
        "[{\"op\":\"add\",\"path\":\"/domains\",\"value\":[{\"id\":\""
            + domain.getId()
            + "\",\"type\":\"domain\"}]}]";
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/tables/" + table.getId(),
            addPatch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    Table afterAdd = SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    List<EntityReference> domainsAfterAdd = afterAdd.getDomains();
    assertNotNull(domainsAfterAdd, "domains field must hydrate after PATCH");
    assertEquals(1, domainsAfterAdd.size());
    assertEquals(domain.getId(), domainsAfterAdd.get(0).getId());

    // PATCH to remove the domain by replacing the field with an empty array.
    String removePatch = "[{\"op\":\"replace\",\"path\":\"/domains\",\"value\":[]}]";
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/tables/" + table.getId(),
            removePatch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    Table afterRemove = SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    assertTrue(
        afterRemove.getDomains() == null || afterRemove.getDomains().isEmpty(),
        "domains field must reflect removal — bundle cache should be invalidated by the inline"
            + " deleteRelationship path");
  }

  @Test
  void softDeleteOwner_assetOwnersCacheEvicted(TestNamespace ns) throws Exception {
    User owner = createUser(ns, "soft_del_owner");
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    Table table = createTable(ns, schema, "soft_del_owner_tbl");
    assignOwner(table, owner);

    // Warm the cache: this GET populates the table's owners relationship cache + read bundle.
    Table warmed = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    assertOwnerPresent(warmed, owner.getId());

    // Soft-delete the owner. The cache must be fanned out to the table (NOT kept serving the
    // deleted owner until TTL). The DB path filters the soft-deleted owner from NON_DELETED reads.
    SdkClients.adminClient().users().delete(owner.getId());

    Table afterDelete = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    assertOwnerAbsent(afterDelete, owner.getId());
  }

  @Test
  void hardDeleteOwner_assetOwnersCacheEvicted(TestNamespace ns) throws Exception {
    User owner = createUser(ns, "hard_del_owner");
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    Table table = createTable(ns, schema, "hard_del_owner_tbl");
    assignOwner(table, owner);

    Table warmed = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    assertOwnerPresent(warmed, owner.getId());

    // Hard delete removes the OWNS edge in cleanup()/deleteAll. The fan-out runs in
    // beginDeleteLifecycle, before the edges are gone, so the table cache is evicted and the next
    // read rebuilds from the DB (where the owner no longer resolves).
    SdkClients.adminClient().users().delete(owner.getId().toString(), Map.of("hardDelete", "true"));

    Table afterDelete = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    assertOwnerAbsent(afterDelete, owner.getId());
  }

  @Test
  void hardDeleteDomain_assetDomainsCacheEvicted(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns, "hard_del_domain");
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    Table table = createTable(ns, schema, "hard_del_domain_tbl");
    assignDomain(table, domain);

    Table warmed = SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    assertDomainPresent(warmed, domain.getId());

    // Hard delete the domain (recursive, as it owns children/data products). The fan-out runs in
    // beginDeleteLifecycle before the HAS edges are removed, evicting the table's cached domains.
    SdkClients.adminClient()
        .domains()
        .delete(domain.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    Table afterDelete = SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    assertDomainAbsent(afterDelete, domain.getId());
  }

  @Test
  void renameOwnerDisplayName_assetOwnersCacheReflectsNewName(TestNamespace ns) throws Exception {
    User owner = createUser(ns, "rename_owner");
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    Table table = createTable(ns, schema, "rename_owner_tbl");
    assignOwner(table, owner);

    Table warmed = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    assertOwnerPresent(warmed, owner.getId());

    // Change the owner's displayName. The cached owner ref on the table embeds the old displayName;
    // the fan-out evicts the table cache so the next read re-resolves the owner with the new value.
    String newDisplayName = "Renamed Owner Display";
    String patch =
        "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"" + newDisplayName + "\"}]";
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/users/" + owner.getId(),
            patch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    Table afterRename = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    EntityReference ownerRef =
        afterRename.getOwners().stream()
            .filter(o -> o.getId().equals(owner.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(ownerRef, "owner must still be present after a displayName rename");
    assertEquals(newDisplayName, ownerRef.getDisplayName());
  }

  // Regression test for the session-consolidation hole greptile flagged on PR #41090: when the same
  // actor patches a user's displayName from A to B and back to A within the consolidation window,
  // revert() rebases `original` onto the pre-session version A, so a `postUpdate` guard comparing
  // `original` vs `updated` (A == A) skips the cache fan-out — leaving a table that read the
  // intermediate B serving it until the entity TTL. The fix complements that guard with a check of
  // the request's incremental change description (captured before the revert, so it still records
  // displayName B -> A). Exercises that path end-to-end.
  @Test
  void undoOwnerDisplayNameRenameWithinSession_assetOwnersCacheEvicted(TestNamespace ns)
      throws Exception {
    User owner = createUser(ns, "undo_rename_owner");
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    Table table = createTable(ns, schema, "undo_rename_owner_tbl");
    assignOwner(table, owner);

    String displayNameA = owner.getDisplayName();
    String displayNameB = "Renamed Then Reverted Owner";

    // Warm the cache with the original displayName (A). The cached owner ref on the table embeds
    // it.
    Table warmed = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    assertOwnerPresent(warmed, owner.getId());
    assertEquals(displayNameA, ownerDisplayName(warmed, owner.getId()));

    // First PATCH A -> B. A normal (non-consolidated) update: postUpdate sees A != B and evicts the
    // table cache. The GET below repopulates it with B.
    patchUserDisplayName(owner, displayNameB);
    Table afterFirstRename =
        SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    assertEquals(displayNameB, ownerDisplayName(afterFirstRename, owner.getId()));

    // Second PATCH B -> A in the same session (within the 10-min consolidation window). Without
    // the fix: consolidation produces a net-zero diff, postUpdate(A, A) skips the fan-out, and the
    // cached owners field stays at B until the entity TTL. With the fix: the incremental B -> A is
    // detected and the table cache is evicted, so the next read picks up the reverted A.
    patchUserDisplayName(owner, displayNameA);
    Table afterUndo = SdkClients.adminClient().tables().get(table.getId().toString(), "owners");
    EntityReference ownerRef =
        afterUndo.getOwners().stream()
            .filter(o -> o.getId().equals(owner.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(ownerRef, "owner must still be present after a displayName undo");
    assertEquals(
        displayNameA,
        ownerRef.getDisplayName(),
        "cached owners must reflect the reverted displayName, not the intermediate value");
  }

  private static void patchUserDisplayName(User user, String displayName) {
    String patch =
        "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"" + displayName + "\"}]";
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/users/" + user.getId(),
            patch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }

  private static String ownerDisplayName(Table table, UUID ownerId) {
    if (table.getOwners() == null) {
      return null;
    }
    return table.getOwners().stream()
        .filter(o -> o.getId().equals(ownerId))
        .map(EntityReference::getDisplayName)
        .findFirst()
        .orElse(null);
  }

  @Test
  void renameDomainDisplayName_assetDomainsCacheReflectsNewName(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns, "rename_domain");
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    Table table = createTable(ns, schema, "rename_domain_tbl");
    assignDomain(table, domain);

    Table warmed = SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    assertDomainPresent(warmed, domain.getId());

    // Change the domain's displayName. The cached domain ref on the table embeds the old value; the
    // fan-out evicts the table cache so the next read re-resolves the domain with the new one.
    String newDisplayName = "Renamed Domain Display";
    String patch =
        "[{\"op\":\"replace\",\"path\":\"/displayName\",\"value\":\"" + newDisplayName + "\"}]";
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/domains/" + domain.getId(),
            patch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    Table afterRename = SdkClients.adminClient().tables().get(table.getId().toString(), "domains");
    EntityReference domainRef =
        afterRename.getDomains().stream()
            .filter(d -> d.getId().equals(domain.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(domainRef, "domain must still be present after a displayName rename");
    assertEquals(newDisplayName, domainRef.getDisplayName());
  }

  // -------------------------- Helpers --------------------------

  private static Domain createDomain(TestNamespace ns, String suffix) {
    CreateDomain request =
        new CreateDomain()
            .withName(ns.prefix(suffix))
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withDescription("Domain for relationship cache IT");
    return SdkClients.adminClient().domains().create(request);
  }

  private static Table createTable(TestNamespace ns, DatabaseSchema schema, String suffix) {
    Column column = new Column();
    column.setName("id");
    column.setDataType(ColumnDataType.INT);

    CreateTable createTable = new CreateTable();
    createTable.setName(ns.shortPrefix(suffix));
    createTable.setDatabaseSchema(schema.getFullyQualifiedName());
    createTable.setColumns(List.of(column));
    return SdkClients.adminClient().tables().create(createTable);
  }

  private static User createUser(TestNamespace ns, String suffix) {
    String name = ns.shortPrefix(suffix);
    // Email local-part must stay short and valid (the prefixed name can exceed the 127-char limit).
    String emailLocal = name.replaceAll("[^A-Za-z0-9]", "_");
    CreateUser request =
        new CreateUser()
            .withName(name)
            .withEmail(emailLocal + "@test.openmetadata.org")
            .withDisplayName(suffix);
    return SdkClients.adminClient().users().create(request);
  }

  private static void assignOwner(Table table, User owner) {
    String patch =
        "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\""
            + owner.getId()
            + "\",\"type\":\"user\"}]}]";
    patchEntity("/v1/tables/" + table.getId(), patch);
  }

  private static void assignDomain(Table table, Domain domain) {
    String patch =
        "[{\"op\":\"add\",\"path\":\"/domains\",\"value\":[{\"id\":\""
            + domain.getId()
            + "\",\"type\":\"domain\"}]}]";
    patchEntity("/v1/tables/" + table.getId(), patch);
  }

  private static void patchEntity(String path, String jsonPatch) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            path,
            jsonPatch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }

  private static void assertOwnerPresent(Table table, UUID ownerId) {
    List<EntityReference> owners = table.getOwners();
    assertNotNull(owners, "owners must hydrate after PATCH");
    assertTrue(
        owners.stream().anyMatch(o -> o.getId().equals(ownerId)),
        "owner must be present after assignment (warm read)");
  }

  private static void assertOwnerAbsent(Table table, UUID ownerId) {
    List<EntityReference> owners = table.getOwners();
    boolean present = owners != null && owners.stream().anyMatch(o -> o.getId().equals(ownerId));
    assertFalse(
        present,
        "owner must be evicted from the cached owners list after deletion — cache fan-out failed");
  }

  private static void assertDomainPresent(Table table, UUID domainId) {
    List<EntityReference> domains = table.getDomains();
    assertNotNull(domains, "domains must hydrate after PATCH");
    assertTrue(
        domains.stream().anyMatch(d -> d.getId().equals(domainId)),
        "domain must be present after assignment (warm read)");
  }

  private static void assertDomainAbsent(Table table, UUID domainId) {
    List<EntityReference> domains = table.getDomains();
    boolean present = domains != null && domains.stream().anyMatch(d -> d.getId().equals(domainId));
    assertFalse(
        present,
        "domain must be evicted from the cached domains list after deletion — cache fan-out failed");
  }
}
