/*
 *  Copyright 2024 Collate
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

import static org.junit.jupiter.api.Assertions.*;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.feed.CreateAnnouncement;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.Announcement;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.AnnouncementStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.fluent.DatabaseSchemas;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;

@Execution(ExecutionMode.CONCURRENT)
public class AnnouncementResourceIT extends BaseEntityIT<Announcement, CreateAnnouncement> {

  public AnnouncementResourceIT() {
    supportsFollowers = false;
    supportsTags = false;
    supportsDomains = true;
    supportsDataProducts = false;
    supportsSoftDelete = true;
    supportsPatch = true;
    supportsOwners = true;
    supportsSearchIndex = false;
    supportsVersionHistory = false;
    supportsGetByVersion = false;
  }

  @Override
  protected CreateAnnouncement createMinimalRequest(TestNamespace ns) {
    long now = System.currentTimeMillis();
    return new CreateAnnouncement()
        .withName(ns.prefix("announcement"))
        .withDescription("Test announcement")
        .withStartTime(now)
        .withEndTime(now + 86400000L);
  }

  @Override
  protected CreateAnnouncement createRequest(String name, TestNamespace ns) {
    long now = System.currentTimeMillis();
    return new CreateAnnouncement()
        .withName(name)
        .withDescription("Test announcement")
        .withStartTime(now)
        .withEndTime(now + 86400000L);
  }

  @Override
  protected Announcement createEntity(CreateAnnouncement createRequest) {
    return SdkClients.adminClient().announcements().create(createRequest);
  }

  @Override
  protected Announcement getEntity(String id) {
    return SdkClients.adminClient().announcements().get(id);
  }

  @Override
  protected Announcement getEntityByName(String fqn) {
    return SdkClients.adminClient().announcements().getByName(fqn);
  }

  @Override
  protected Announcement patchEntity(String id, Announcement entity) {
    return SdkClients.adminClient().announcements().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().announcements().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().announcements().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    SdkClients.adminClient()
        .announcements()
        .delete(id, Map.of("hardDelete", "true", "recursive", "true"));
  }

  @Override
  protected String getEntityType() {
    return "announcement";
  }

  @Override
  protected ListResponse<Announcement> listEntities(ListParams params) {
    return SdkClients.adminClient().announcements().list(params);
  }

  @Override
  protected Announcement getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().announcements().get(id, fields);
  }

  @Override
  protected Announcement getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().announcements().getByName(fqn, fields);
  }

  @Override
  protected Announcement getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().announcements().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().announcements().getVersionList(id);
  }

  @Override
  protected Announcement getVersion(UUID id, Double version) {
    return SdkClients.adminClient().announcements().getVersion(id.toString(), version);
  }

  @Override
  protected void validateCreatedEntity(Announcement created, CreateAnnouncement request) {
    assertEquals(request.getName(), created.getName());
    assertEquals(request.getDescription(), created.getDescription());
    assertNotNull(created.getStartTime());
    assertNotNull(created.getEndTime());
    assertNotNull(created.getStatus());
  }

  @Test
  void testActiveAnnouncementGetsActiveStatus(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("active-ann"))
            .withDescription("Active announcement")
            .withStartTime(now - 3600000L)
            .withEndTime(now + 3600000L);

    Announcement created = createEntity(request);
    assertEquals(AnnouncementStatus.Active, created.getStatus());
  }

  @Test
  void testScheduledAnnouncementGetsScheduledStatus(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("scheduled-ann"))
            .withDescription("Scheduled announcement")
            .withStartTime(now + 86400000L)
            .withEndTime(now + 172800000L);

    Announcement created = createEntity(request);
    assertEquals(AnnouncementStatus.Scheduled, created.getStatus());
  }

  @Test
  void testExpiredAnnouncementGetsExpiredStatus(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("expired-ann"))
            .withDescription("Expired announcement")
            .withStartTime(now - 172800000L)
            .withEndTime(now - 86400000L);

    Announcement created = createEntity(request);
    assertEquals(AnnouncementStatus.Expired, created.getStatus());
  }

  @Test
  void testCreateAnnouncementWithDisplayName(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("display-ann"))
            .withDisplayName("Important Maintenance Window")
            .withDescription("System maintenance scheduled")
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    Announcement created = createEntity(request);
    assertEquals("Important Maintenance Window", created.getDisplayName());
  }

  @Test
  void testUpdateAnnouncementDescription(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("update-ann"))
            .withDescription("Original description")
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    Announcement created = createEntity(request);
    assertEquals("Original description", created.getDescription());

    created.setDescription("Updated description");
    Announcement updated = patchEntity(created.getId().toString(), created);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void testListAnnouncements(TestNamespace ns) {
    long now = System.currentTimeMillis();
    for (int i = 0; i < 3; i++) {
      CreateAnnouncement request =
          new CreateAnnouncement()
              .withName(ns.prefix("list-ann-" + i))
              .withDescription("Announcement " + i)
              .withStartTime(now)
              .withEndTime(now + 86400000L);
      createEntity(request);
    }

    ListResponse<Announcement> list = listEntities(new ListParams().setLimit(100));
    assertNotNull(list);
    assertNotNull(list.getData());
    assertTrue(list.getData().size() >= 3);
  }

  @Test
  void testListAnnouncementsByEntityLink(TestNamespace ns) {
    long now = System.currentTimeMillis();
    String entityLink = "<#E::table::" + ns.prefix("service.db.schema.table") + ">";
    CreateAnnouncement matching =
        new CreateAnnouncement()
            .withName(ns.prefix("entity-link-match"))
            .withDescription("Entity scoped announcement")
            .withEntityLink(entityLink)
            .withStartTime(now)
            .withEndTime(now + 86400000L);
    CreateAnnouncement nonMatching =
        new CreateAnnouncement()
            .withName(ns.prefix("entity-link-other"))
            .withDescription("Other entity announcement")
            .withEntityLink("<#E::table::" + ns.prefix("service.db.schema.other") + ">")
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    Announcement createdMatching = createEntity(matching);
    createEntity(nonMatching);

    ListResponse<Announcement> list =
        listEntities(new ListParams().addQueryParam("entityLink", entityLink).setLimit(100));

    assertEquals(1, list.getData().size());
    assertEquals(createdMatching.getId(), list.getData().get(0).getId());
  }

  @Test
  void testListActiveAnnouncements(TestNamespace ns) {
    long now = System.currentTimeMillis();
    String entityLink = "<#E::table::" + ns.prefix("service.db.schema.active") + ">";
    CreateAnnouncement activeAnnouncement =
        new CreateAnnouncement()
            .withName(ns.prefix("active-filter-match"))
            .withDescription("Active announcement")
            .withEntityLink(entityLink)
            .withStartTime(now - 3600000L)
            .withEndTime(now + 3600000L);
    CreateAnnouncement inactiveAnnouncement =
        new CreateAnnouncement()
            .withName(ns.prefix("active-filter-miss"))
            .withDescription("Inactive announcement")
            .withEntityLink(entityLink)
            .withStartTime(now + 86400000L)
            .withEndTime(now + 172800000L);

    Announcement createdActive = createEntity(activeAnnouncement);
    createEntity(inactiveAnnouncement);

    ListResponse<Announcement> list =
        listEntities(
            new ListParams()
                .addQueryParam("active", "true")
                .addQueryParam("entityLink", entityLink)
                .setLimit(100));

    assertTrue(list.getData().stream().anyMatch(a -> a.getId().equals(createdActive.getId())));
    assertTrue(
        list.getData().stream().noneMatch(a -> a.getName().equals(inactiveAnnouncement.getName())));
  }

  @Test
  void testGetAnnouncementById(TestNamespace ns) {
    CreateAnnouncement request = createMinimalRequest(ns);
    Announcement created = createEntity(request);

    Announcement fetched = getEntity(created.getId().toString());
    assertEquals(created.getId(), fetched.getId());
    assertEquals(created.getName(), fetched.getName());
  }

  @Test
  void testGetAnnouncementByName(TestNamespace ns) {
    CreateAnnouncement request = createMinimalRequest(ns);
    Announcement created = createEntity(request);

    Announcement fetched = getEntityByName(created.getFullyQualifiedName());
    assertEquals(created.getId(), fetched.getId());
  }

  @Test
  void testSoftDeleteAndRestore(TestNamespace ns) {
    CreateAnnouncement request = createMinimalRequest(ns);
    Announcement created = createEntity(request);

    deleteEntity(created.getId().toString());

    Announcement deleted = getEntityIncludeDeleted(created.getId().toString());
    assertTrue(deleted.getDeleted());

    restoreEntity(created.getId().toString());
    Announcement restored = getEntity(created.getId().toString());
    assertFalse(restored.getDeleted());
  }

  @Test
  void testVersionHistory(TestNamespace ns) {
    CreateAnnouncement request = createMinimalRequest(ns);
    Announcement created = createEntity(request);

    created.setDescription("Updated for version test");
    patchEntity(created.getId().toString(), created);

    EntityHistory history = getVersionHistory(created.getId());
    assertNotNull(history);
    assertTrue(history.getVersions().size() >= 2);
  }

  @Test
  void testAnnouncementInheritsTargetOwnersAndDomains(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns);
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("entity-ann"))
            .withDescription("Entity-linked announcement")
            .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    Announcement created = createEntity(request);
    Announcement fetched = getEntityWithFields(created.getId().toString(), "owners,domains");

    assertNotNull(fetched.getOwners());
    assertFalse(fetched.getOwners().isEmpty());
    assertNotNull(fetched.getDomains());
    assertFalse(fetched.getDomains().isEmpty());
  }

  /**
   * An asset's owners may announce on it with no role that grants announcement writes: the
   * organization's owner rule decides the create against the asset's owners.
   */
  @Test
  void testAssetOwnerCanAnnounceOnTheirAsset(TestNamespace ns) {
    User owner = UserTestFactory.createUser(ns, "ann_owner");
    String entityLink = tableLink(createTableOwnedBy(ns, owner));
    OpenMetadataClient ownerClient = clientFor(owner);
    long now = System.currentTimeMillis();

    Announcement posted =
        ownerClient
            .announcements()
            .create(windowed(ns.prefix("owner-post"), now).withEntityLink(entityLink));
    Announcement put =
        ownerClient
            .announcements()
            .createOrUpdate(windowed(ns.prefix("owner-put"), now).withEntityLink(entityLink));

    assertEquals(
        Set.of(posted.getId(), put.getId()),
        Set.copyOf(announcementIdsOn(entityLink)),
        "Both the POST and the PUT create should land on the owner's asset");
  }

  /**
   * Only the asset's stored owners count. Naming yourself as the announcement's owner in the request
   * must not stand in for owning the asset.
   */
  @Test
  void testNonOwnerCannotAnnounceOnSomeoneElsesAsset(TestNamespace ns) {
    User owner = UserTestFactory.createUser(ns, "ann_owner");
    User outsider = UserTestFactory.createUser(ns, "ann_outsider");
    String entityLink = tableLink(createTableOwnedBy(ns, owner));
    OpenMetadataClient outsiderClient = clientFor(outsider);
    long now = System.currentTimeMillis();

    assertThrows(
        ForbiddenException.class,
        () ->
            outsiderClient
                .announcements()
                .create(windowed(ns.prefix("outsider-post"), now).withEntityLink(entityLink)));
    assertThrows(
        ForbiddenException.class,
        () ->
            outsiderClient
                .announcements()
                .create(
                    windowed(ns.prefix("outsider-self-owned"), now)
                        .withEntityLink(entityLink)
                        .withOwners(List.of(outsider.getName()))));
    assertThrows(
        ForbiddenException.class,
        () ->
            outsiderClient
                .announcements()
                .createOrUpdate(
                    windowed(ns.prefix("outsider-put"), now).withEntityLink(entityLink)));
    assertTrue(announcementIdsOn(entityLink).isEmpty());
  }

  /** A domain has owners but no domains of its own, so it is read with only what it supports. */
  @Test
  void testDomainOwnerCanAnnounceOnTheirDomain(TestNamespace ns) {
    User owner = UserTestFactory.createUser(ns, "ann_domain_owner");
    Domain domain =
        createDomain(
            domainRequest(ns, "ann_domain").withOwners(List.of(owner.getEntityReference())));
    String entityLink = "<#E::domain::" + domain.getFullyQualifiedName() + ">";

    Announcement posted =
        clientFor(owner)
            .announcements()
            .create(
                windowed(ns.prefix("domain-post"), System.currentTimeMillis())
                    .withEntityLink(entityLink));

    assertEquals(entityLink, posted.getEntityLink());
  }

  /**
   * The asset is the container a create is checked against, so a user confined to a domain posts
   * only on that domain's assets. With no container, a POST on another domain's asset passed.
   */
  @Test
  void testDomainConfinedUserAnnouncesOnlyOnTheirDomainsAssets(TestNamespace ns) {
    Domain ownDomain = createDomain(domainRequest(ns, "ann_own_domain"));
    Domain otherDomain = createDomain(domainRequest(ns, "ann_other_domain"));
    DatabaseSchema schema = createShortSchema(ns);
    String ownLink = tableLink(createTableInDomain(ns, schema, "own_domain_table", ownDomain));
    String otherLink =
        tableLink(createTableInDomain(ns, schema, "other_domain_table", otherDomain));
    OpenMetadataClient confined = domainConfinedClient(ns, ownDomain);
    long now = System.currentTimeMillis();

    assertThrows(
        ForbiddenException.class,
        () ->
            confined
                .announcements()
                .create(windowed(ns.prefix("other-domain-post"), now).withEntityLink(otherLink)));
    Announcement posted =
        confined
            .announcements()
            .create(windowed(ns.prefix("own-domain-post"), now).withEntityLink(ownLink));

    assertEquals(ownLink, posted.getEntityLink());
    assertTrue(announcementIdsOn(otherLink).isEmpty());
  }

  /**
   * A read takes the domains stored on the announcement and never resolves its entityLink: after a
   * rename, the old name in the link can belong to another asset.
   */
  @Test
  void testReadNeverInheritsFromAnAssetThatTookTheOldName(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String glossaryName = ns.prefix("ann_glossary");
    Glossary glossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(glossaryName)
                    .withDescription("Renamed after its announcement"));
    Announcement announcement =
        createEntity(
            windowed(ns.prefix("renamed-asset"), System.currentTimeMillis())
                .withEntityLink("<#E::glossary::" + glossary.getFullyQualifiedName() + ">"));
    admin
        .glossaries()
        .patch(
            glossary.getId().toString(),
            patchOp("replace", "/name", "\"" + ns.prefix("ann_glossary_moved") + "\""));
    admin
        .glossaries()
        .create(
            new CreateGlossary()
                .withName(glossaryName)
                .withDescription("Took the renamed glossary's name")
                .withDomains(List.of(testDomain().getFullyQualifiedName())));

    Announcement read = getEntityWithFields(announcement.getId().toString(), "domains");

    assertTrue(
        listOrEmpty(read.getDomains()).isEmpty(),
        "The announcement must not show the domains of the glossary that took the old name");
  }

  private Table createTestTable(TestNamespace ns) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database =
        Databases.create().name(ns.prefix("db")).in(service.getFullyQualifiedName()).execute();
    DatabaseSchema schema =
        DatabaseSchemas.create()
            .name(ns.prefix("schema"))
            .in(database.getFullyQualifiedName())
            .execute();
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    table = SdkClients.adminClient().tables().get(table.getId().toString(), "owners,domains");
    table
        .withOwners(List.of(testUser1().getEntityReference()))
        .withDomains(List.of(testDomain().getEntityReference()));
    Table updated = SdkClients.adminClient().tables().update(table.getId().toString(), table);

    return SdkClients.adminClient().tables().get(updated.getId().toString(), "owners,domains");
  }

  private static CreateAnnouncement windowed(String name, long now) {
    return new CreateAnnouncement()
        .withName(name)
        .withDescription("System announcement test")
        .withStartTime(now)
        .withEndTime(now + 86400000L);
  }

  private static JsonNode patchOp(String op, String path, String jsonValue) {
    String value = jsonValue == null ? "" : ",\"value\":" + jsonValue;
    return JsonUtils.readTree("[{\"op\":\"" + op + "\",\"path\":\"" + path + "\"" + value + "}]");
  }

  private List<UUID> announcementIdsOn(String entityLink) {
    return listEntities(new ListParams().addQueryParam("entityLink", entityLink).setLimit(1000))
        .getData()
        .stream()
        .map(Announcement::getId)
        .toList();
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static String tableLink(Table table) {
    return "<#E::table::" + table.getFullyQualifiedName() + ">";
  }

  private static Table createTableOwnedBy(TestNamespace ns, User owner) {
    return createTable(
        tableRequest(ns, createShortSchema(ns), "owned_table")
            .withOwners(List.of(owner.getEntityReference())));
  }

  private static Table createTableInDomain(
      TestNamespace ns, DatabaseSchema schema, String baseName, Domain domain) {
    return createTable(
        tableRequest(ns, schema, baseName).withDomains(List.of(domain.getFullyQualifiedName())));
  }

  /**
   * Short names: the full table name goes into the entityLink, which the announcement table stores
   * in a bounded column.
   */
  private static DatabaseSchema createShortSchema(TestNamespace ns) {
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("svc"), ns);
    return DatabaseSchemaTestFactory.createSimpleWithName(ns.shortPrefix("sch"), ns, service);
  }

  private static CreateTable tableRequest(
      TestNamespace ns, DatabaseSchema schema, String baseName) {
    return new CreateTable()
        .withName(ns.shortPrefix(baseName))
        .withDatabaseSchema(schema.getFullyQualifiedName())
        .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
  }

  private static Table createTable(CreateTable request) {
    return SdkClients.adminClient().tables().create(request);
  }

  private static CreateDomain domainRequest(TestNamespace ns, String baseName) {
    return new CreateDomain()
        .withName(ns.prefix(baseName))
        .withDomainType(DomainType.AGGREGATE)
        .withDescription("Domain for announcement authorization tests");
  }

  private static Domain createDomain(CreateDomain request) {
    return SdkClients.adminClient().domains().create(request);
  }

  /** A user whose only role, the seeded DomainOnlyAccessRole, confines them to {@code domain}. */
  private static OpenMetadataClient domainConfinedClient(TestNamespace ns, Domain domain) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = "ann_confined_" + ns.uniqueShortId();
    String email = name + "@test.openmetadata.org";
    admin
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(email)
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withRoles(List.of(admin.roles().getByName("DomainOnlyAccessRole").getId())));
    return SdkClients.createClient(email, email, new String[] {});
  }
}
