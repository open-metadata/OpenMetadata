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
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.Announcement;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.AnnouncementColor;
import org.openmetadata.schema.type.AnnouncementStatus;
import org.openmetadata.schema.type.AnnouncementType;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.DatabaseSchemas;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.service.Entity;

@Execution(ExecutionMode.CONCURRENT)
public class AnnouncementResourceIT extends BaseEntityIT<Announcement, CreateAnnouncement> {

  public AnnouncementResourceIT() {
    supportsEntityStatus = false;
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
  void testAnnouncementTypeDefaultsToNotice(TestNamespace ns) {
    Announcement created = createEntity(createMinimalRequest(ns));
    assertEquals(AnnouncementType.Notice, created.getType());

    Announcement fetched = getEntity(created.getId().toString());
    assertEquals(AnnouncementType.Notice, fetched.getType());
  }

  @Test
  void testAnnouncementTypeRoundTrips(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("warning-ann"))
            .withDescription("Schema change coming")
            .withType(AnnouncementType.Warning)
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    Announcement created = createEntity(request);
    assertEquals(AnnouncementType.Warning, created.getType());

    Announcement fetched = getEntity(created.getId().toString());
    assertEquals(AnnouncementType.Warning, fetched.getType());
  }

  @Test
  void testAnnouncementExplicitNullTypeBackfillsNotice(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("null-type-ann"))
            .withDescription("Type omitted explicitly")
            .withType(null)
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    Announcement created = createEntity(request);
    assertEquals(AnnouncementType.Notice, created.getType());

    Announcement fetched = getEntity(created.getId().toString());
    assertEquals(AnnouncementType.Notice, fetched.getType());
  }

  @Test
  void testPatchAnnouncementType(TestNamespace ns) {
    Announcement created = createEntity(createMinimalRequest(ns));
    assertEquals(AnnouncementType.Notice, created.getType());

    created.setType(AnnouncementType.Critical);
    Announcement updated = patchEntity(created.getId().toString(), created);
    assertEquals(AnnouncementType.Critical, updated.getType());

    Announcement fetched = getEntity(created.getId().toString());
    assertEquals(AnnouncementType.Critical, fetched.getType());
  }

  @Test
  void testCustomAnnouncementRoundTripsItsColourAndName(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("custom-ann"))
            .withDescription("Custom announcement")
            .withType(AnnouncementType.Custom)
            .withColor(AnnouncementColor.Pink)
            .withCustomTypeName("Release")
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    Announcement created = createEntity(request);
    assertEquals(AnnouncementColor.Pink, created.getColor());
    assertEquals("Release", created.getCustomTypeName());

    Announcement fetched = getEntity(created.getId().toString());
    assertEquals(AnnouncementColor.Pink, fetched.getColor());
    assertEquals("Release", fetched.getCustomTypeName());
  }

  /**
   * Without a {@code recordChange} for each field, a patch that touches only the colour or only the
   * custom name is silently a no-op - the same way a type-only patch was before the type field
   * recorded its change.
   */
  @Test
  void testPatchAnnouncementColourOnly(TestNamespace ns) {
    long now = System.currentTimeMillis();
    Announcement created =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("colour-patch-ann"))
                .withDescription("Custom announcement")
                .withType(AnnouncementType.Custom)
                .withColor(AnnouncementColor.Pink)
                .withCustomTypeName("Release")
                .withStartTime(now)
                .withEndTime(now + 86400000L));

    created.setColor(AnnouncementColor.Blue);
    Announcement updated = patchEntity(created.getId().toString(), created);
    assertEquals(AnnouncementColor.Blue, updated.getColor());
    assertEquals(AnnouncementColor.Blue, getEntity(created.getId().toString()).getColor());
  }

  @Test
  void testPatchAnnouncementCustomTypeNameOnly(TestNamespace ns) {
    long now = System.currentTimeMillis();
    Announcement created =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("custom-name-patch-ann"))
                .withDescription("Custom announcement")
                .withType(AnnouncementType.Custom)
                .withColor(AnnouncementColor.Pink)
                .withCustomTypeName("Release")
                .withStartTime(now)
                .withEndTime(now + 86400000L));

    created.setCustomTypeName("Rollout");
    Announcement updated = patchEntity(created.getId().toString(), created);
    assertEquals("Rollout", updated.getCustomTypeName());
    assertEquals("Rollout", getEntity(created.getId().toString()).getCustomTypeName());
  }

  /**
   * The drawer's status tabs rely on the window, not on the stored {@code status}. An announcement
   * whose window has closed since it was written still carries {@code status: Active} in its JSON,
   * so a filter reading that column would put it under the wrong tab.
   */
  @Test
  void testListAnnouncementsByStatusDerivesTheWindow(TestNamespace ns) {
    long now = System.currentTimeMillis();
    long day = 86400000L;
    String entityLink = "<#E::table::" + ns.prefix("service.db.schema.status") + ">";

    Announcement active =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("status-active"))
                .withDescription("Active announcement")
                .withEntityLink(entityLink)
                .withStartTime(now - day)
                .withEndTime(now + day));
    Announcement scheduled =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("status-scheduled"))
                .withDescription("Scheduled announcement")
                .withEntityLink(entityLink)
                .withStartTime(now + day)
                .withEndTime(now + 2 * day));
    Announcement expired =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("status-expired"))
                .withDescription("Expired announcement")
                .withEntityLink(entityLink)
                .withStartTime(now - 2 * day)
                .withEndTime(now - day));

    assertEquals(List.of(active.getId()), idsForStatus(entityLink, AnnouncementStatus.Active));
    assertEquals(
        List.of(scheduled.getId()), idsForStatus(entityLink, AnnouncementStatus.Scheduled));
    assertEquals(List.of(expired.getId()), idsForStatus(entityLink, AnnouncementStatus.Expired));
  }

  /**
   * `status` and `active` have to compose. They used to travel different paths: a custom DAO query
   * took over whenever `active` was set and read the stored `status` column, so once the resource
   * moved status onto its own filter param the predicate was silently dropped and
   * {@code ?active=true&status=Scheduled} returned every active announcement.
   */
  @Test
  void testListAnnouncementsByStatusAndActiveTogether(TestNamespace ns) {
    long now = System.currentTimeMillis();
    long day = 86400000L;
    String entityLink = "<#E::table::" + ns.prefix("service.db.schema.statusactive") + ">";

    createEntity(
        new CreateAnnouncement()
            .withName(ns.prefix("combo-active"))
            .withDescription("Active announcement")
            .withEntityLink(entityLink)
            .withStartTime(now - day)
            .withEndTime(now + day));
    Announcement scheduled =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("combo-scheduled"))
                .withDescription("Scheduled announcement")
                .withEntityLink(entityLink)
                .withStartTime(now + day)
                .withEndTime(now + 2 * day));

    // Contradictory by construction: nothing is both currently active and scheduled.
    assertEquals(List.of(), idsForStatusAndActive(entityLink, AnnouncementStatus.Active, false));
    assertEquals(List.of(), idsForStatusAndActive(entityLink, AnnouncementStatus.Scheduled, true));
    // And the agreeing combination still narrows to the one announcement.
    assertEquals(
        List.of(scheduled.getId()),
        idsForStatusAndActive(entityLink, AnnouncementStatus.Scheduled, false));
  }

  /**
   * The list filter derives status from the window, so the payload has to as well — otherwise
   * `?status=Expired` returns an announcement whose own `status` field still reads `Active`.
   */
  @Test
  void testStatusOnReadTracksTheWindowNotTheStoredValue(TestNamespace ns) {
    long now = System.currentTimeMillis();
    long day = 86400000L;

    Announcement created =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("status-on-read"))
                .withDescription("Born active")
                .withStartTime(now - day)
                .withEndTime(now + day));
    assertEquals(AnnouncementStatus.Active, created.getStatus());

    // Push the window into the past; the stored snapshot is not rewritten by a patch.
    created.setStartTime(now - 2 * day);
    created.setEndTime(now - day);
    patchEntity(created.getId().toString(), created);

    assertEquals(AnnouncementStatus.Expired, getEntity(created.getId().toString()).getStatus());

    // And on the list path, which reaches setFieldsInBulk rather than setFields. Asserting only
    // the GET above is how the two came to disagree: `?status=Expired` matched this row while the
    // payload it returned still said `Active`.
    Announcement listed =
        listEntities(
                new ListParams()
                    .addQueryParam("status", AnnouncementStatus.Expired.value())
                    .setLimit(100))
            .getData()
            .stream()
            .filter(a -> a.getId().equals(created.getId()))
            .findFirst()
            .orElseThrow();
    assertEquals(AnnouncementStatus.Expired, listed.getStatus());
  }

  /**
   * The schema requires both times, but only on the create/PUT body: PATCH binds the patched JSON
   * with no bean validation, so a remove op could leave an announcement with no window at all.
   */
  @Test
  void testPatchCannotRemoveTheTimeWindow(TestNamespace ns) {
    long now = System.currentTimeMillis();
    Announcement created =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("window-required"))
                .withDescription("Keeps its window")
                .withStartTime(now)
                .withEndTime(now + 86400000L));
    String id = created.getId().toString();

    for (String field : List.of("startTime", "endTime")) {
      assertThrows(
          InvalidRequestException.class,
          () ->
              SdkClients.adminClient()
                  .announcements()
                  .patch(
                      id, JsonUtils.readTree("[{\"op\":\"remove\",\"path\":\"/" + field + "\"}]")),
          field);
    }

    Announcement unchanged = getEntity(id);
    assertEquals(created.getStartTime(), unchanged.getStartTime());
    assertEquals(created.getEndTime(), unchanged.getEndTime());
    assertEquals(AnnouncementStatus.Active, unchanged.getStatus());
  }

  @Test
  void testCustomAnnouncementRequiresItsName(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("custom-no-name"))
            .withDescription("Custom with no label")
            .withType(AnnouncementType.Custom)
            .withColor(AnnouncementColor.Pink)
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    // InvalidRequestException is the SDK's 400 and only its 400 — a 500 surfaces as ApiException,
    // so this pins the rejection to a bad request rather than any failure at all.
    assertThrows(InvalidRequestException.class, () -> createEntity(request));
  }

  /**
   * The form marks colour required for Custom, but API, MCP and script callers do not go through
   * the form. Without the server check a Custom announcement arrives with no colour and renders in
   * the UI's pink fallback, which reads as a colour its author chose.
   */
  @Test
  void testCustomAnnouncementRequiresItsColour(TestNamespace ns) {
    long now = System.currentTimeMillis();
    CreateAnnouncement request =
        new CreateAnnouncement()
            .withName(ns.prefix("custom-no-colour"))
            .withDescription("Custom with no colour")
            .withType(AnnouncementType.Custom)
            .withCustomTypeName("Release")
            .withStartTime(now)
            .withEndTime(now + 86400000L);

    assertThrows(InvalidRequestException.class, () -> createEntity(request));
  }

  /**
   * {@code maxLength: 64} rides on {@code @Valid CreateAnnouncement}, so it runs on create and PUT
   * only. PATCH binds the patched JSON straight to the POJO with no bean validation, which let an
   * over-length name through until the repository checked it itself.
   */
  @Test
  void testPatchCannotExceedCustomTypeNameLength(TestNamespace ns) {
    long now = System.currentTimeMillis();
    Announcement created =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("custom-long-name-patch"))
                .withDescription("Custom announcement")
                .withType(AnnouncementType.Custom)
                .withColor(AnnouncementColor.Pink)
                .withCustomTypeName("Release")
                .withStartTime(now)
                .withEndTime(now + 86400000L));

    created.setCustomTypeName("x".repeat(200));

    // Asserted on the cause, not the thrown type: unlike create, the SDK's update() wraps every
    // failure in a bare OpenMetadataException, so the typed 400 only survives underneath it.
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class, () -> patchEntity(created.getId().toString(), created));
    InvalidRequestException rejected =
        assertInstanceOf(InvalidRequestException.class, error.getCause());
    assertTrue(rejected.getMessage().contains("64"));
    assertEquals("Release", getEntity(created.getId().toString()).getCustomTypeName());
  }

  /** 64 characters exactly is the limit, not one past it. */
  @Test
  void testCustomTypeNameAtTheLengthLimitIsAccepted(TestNamespace ns) {
    long now = System.currentTimeMillis();
    String name = "x".repeat(64);
    Announcement created =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("custom-limit-name"))
                .withDescription("Custom announcement")
                .withType(AnnouncementType.Custom)
                .withColor(AnnouncementColor.Pink)
                .withCustomTypeName(name)
                .withStartTime(now)
                .withEndTime(now + 86400000L));

    assertEquals(name, created.getCustomTypeName());
    assertEquals(name, getEntity(created.getId().toString()).getCustomTypeName());
  }

  /** Colour and name are Custom-only, so the server drops them rather than storing dead data. */
  @Test
  void testNonCustomAnnouncementDropsColourAndName(TestNamespace ns) {
    long now = System.currentTimeMillis();
    Announcement created =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("warning-with-colour"))
                .withDescription("Warning that tried to carry a colour")
                .withType(AnnouncementType.Warning)
                .withColor(AnnouncementColor.Pink)
                .withCustomTypeName("Ignored")
                .withStartTime(now)
                .withEndTime(now + 86400000L));

    assertNull(created.getColor());
    assertNull(created.getCustomTypeName());
  }

  private List<UUID> idsForStatusAndActive(
      String entityLink, AnnouncementStatus status, boolean active) {
    return listEntities(
            new ListParams()
                .addQueryParam("status", status.value())
                .addQueryParam("active", String.valueOf(active))
                .addQueryParam("entityLink", entityLink)
                .setLimit(100))
        .getData()
        .stream()
        .map(Announcement::getId)
        .toList();
  }

  private List<UUID> idsForStatus(String entityLink, AnnouncementStatus status) {
    return listEntities(
            new ListParams()
                .addQueryParam("status", status.value())
                .addQueryParam("entityLink", entityLink)
                .setLimit(100))
        .getData()
        .stream()
        .map(Announcement::getId)
        .toList();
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
  void testListAnnouncementsByType(TestNamespace ns) {
    long now = System.currentTimeMillis();
    String entityLink = "<#E::table::" + ns.prefix("service.db.schema.typed") + ">";
    Announcement warning =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("type-filter-warning"))
                .withDescription("Warning announcement")
                .withType(AnnouncementType.Warning)
                .withEntityLink(entityLink)
                .withStartTime(now)
                .withEndTime(now + 86400000L));
    Announcement information =
        createEntity(
            new CreateAnnouncement()
                .withName(ns.prefix("type-filter-info"))
                .withDescription("Notice announcement")
                .withEntityLink(entityLink)
                .withStartTime(now)
                .withEndTime(now + 86400000L));

    ListResponse<Announcement> warnings =
        listEntities(
            new ListParams()
                .addQueryParam("type", "Warning")
                .addQueryParam("entityLink", entityLink)
                .setLimit(100));
    assertEquals(
        List.of(warning.getId()), warnings.getData().stream().map(Announcement::getId).toList());

    ListResponse<Announcement> informational =
        listEntities(
            new ListParams()
                .addQueryParam("type", "Notice")
                .addQueryParam("entityLink", entityLink)
                .setLimit(100));
    assertEquals(
        List.of(information.getId()),
        informational.getData().stream().map(Announcement::getId).toList());

    ListResponse<Announcement> activeWarnings =
        listEntities(
            new ListParams()
                .addQueryParam("type", "Warning")
                .addQueryParam("active", "true")
                .addQueryParam("entityLink", entityLink)
                .setLimit(100));
    assertEquals(
        List.of(warning.getId()),
        activeWarnings.getData().stream().map(Announcement::getId).toList());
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

  /**
   * By default only admins and an asset's owners can write announcements, and owners only on that
   * asset, so the system announcement rule only bites when a custom role grants announcement writes
   * to non-admins. Such a user keeps entity announcements but cannot create, edit, delete or restore
   * a system announcement, or patch one into existence.
   */
  @Test
  void testSystemAnnouncementWritesAreAdminOnly(TestNamespace ns) throws Exception {
    long now = System.currentTimeMillis();
    OpenMetadataClient writer = announcementWriterClient(ns);
    Table table = createTestTable(ns);
    String entityLink = "<#E::table::" + table.getFullyQualifiedName() + ">";

    Announcement own =
        writer
            .announcements()
            .create(windowed(ns.prefix("writer-entity"), now).withEntityLink(entityLink));
    assertEquals(entityLink, own.getEntityLink());

    assertThrows(
        ForbiddenException.class,
        () -> writer.announcements().create(windowed(ns.prefix("writer-system"), now)));

    Announcement systemAnnouncement = createEntity(windowed(ns.prefix("admin-system"), now));
    String systemId = systemAnnouncement.getId().toString();
    assertThrows(
        ForbiddenException.class,
        () ->
            writer
                .announcements()
                .patch(systemId, patchOp("replace", "/description", "\"edited\"")));
    assertThrows(ForbiddenException.class, () -> writer.announcements().delete(systemId));
    Announcement unchanged = getEntity(systemId);
    assertEquals(systemAnnouncement.getDescription(), unchanged.getDescription());
    assertFalse(Boolean.TRUE.equals(unchanged.getDeleted()));

    // The target is fixed at creation, so dropping it is rejected rather than becoming a system
    // announcement.
    assertThrows(
        InvalidRequestException.class,
        () ->
            writer
                .announcements()
                .patch(own.getId().toString(), patchOp("remove", "/entityLink", null)));
    assertEquals(entityLink, getEntity(own.getId().toString()).getEntityLink());

    SdkClients.adminClient().announcements().delete(systemId);
    assertThrows(ForbiddenException.class, () -> writer.announcements().restore(systemId));

    // PUT is create-or-update: no new system announcement, and no overwriting an admin's one by
    // name
    // (the body carries an entityLink, so only the existing-announcement check can stop it).
    assertThrows(
        ForbiddenException.class,
        () -> writer.announcements().createOrUpdate(windowed(ns.prefix("writer-put"), now)));
    SdkClients.adminClient().announcements().restore(systemId);
    assertThrows(
        ForbiddenException.class,
        () ->
            writer
                .announcements()
                .createOrUpdate(
                    windowed(systemAnnouncement.getName(), now)
                        .withEntityLink(entityLink)
                        .withDescription("overwritten")));
    assertEquals(systemAnnouncement.getDescription(), getEntity(systemId).getDescription());
  }

  /** Bots with announcement write access (e.g. ingestion, applications) keep posting them. */
  @Test
  void testBotCanWriteSystemAnnouncements(TestNamespace ns) {
    Announcement posted =
        SdkClients.ingestionBotClient()
            .announcements()
            .create(windowed(ns.prefix("bot-system"), System.currentTimeMillis()));

    assertNull(posted.getEntityLink());
  }

  @Test
  void testListSystemAnnouncementFilter(TestNamespace ns) throws Exception {
    long now = System.currentTimeMillis();
    Table table = createTestTable(ns);
    Announcement systemAnnouncement = createEntity(windowed(ns.prefix("list-system"), now));
    Announcement onEntity =
        createEntity(
            windowed(ns.prefix("list-entity"), now)
                .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">"));

    List<UUID> systemIds = listIds(true);
    assertTrue(systemIds.contains(systemAnnouncement.getId()));
    assertFalse(systemIds.contains(onEntity.getId()));

    List<UUID> entityIds = listIds(false);
    assertTrue(entityIds.contains(onEntity.getId()));
    assertFalse(entityIds.contains(systemAnnouncement.getId()));

    // The landing page asks for the active system announcements.
    List<UUID> activeSystemIds =
        listIds(new ListParams().addQueryParam("system", "true").addQueryParam("active", "true"));
    assertTrue(activeSystemIds.contains(systemAnnouncement.getId()));
    assertFalse(activeSystemIds.contains(onEntity.getId()));
  }

  /** The target is fixed at creation; PATCH skips the schema pattern, so this guards it. */
  @Test
  void testEntityLinkCannotBeChangedByPatch(TestNamespace ns) throws Exception {
    long now = System.currentTimeMillis();
    Table table = createTestTable(ns);
    String entityLink = "<#E::table::" + table.getFullyQualifiedName() + ">";
    Announcement onEntity =
        createEntity(windowed(ns.prefix("fixed-target"), now).withEntityLink(entityLink));
    String id = onEntity.getId().toString();
    OpenMetadataClient admin = SdkClients.adminClient();

    assertThrows(
        InvalidRequestException.class,
        () -> admin.announcements().patch(id, patchOp("replace", "/entityLink", "\"\"")));
    assertThrows(
        InvalidRequestException.class,
        () -> admin.announcements().patch(id, patchOp("remove", "/entityLink", null)));
    assertThrows(
        InvalidRequestException.class,
        () ->
            admin
                .announcements()
                .patch(
                    id,
                    JsonUtils.readTree(
                        "[{\"op\":\"copy\",\"from\":\"/description\",\"path\":\"/entityLink\"}]")));
    assertEquals(entityLink, getEntity(id).getEntityLink());
  }

  private List<UUID> listIds(boolean systemAnnouncement) {
    return listIds(new ListParams().addQueryParam("system", String.valueOf(systemAnnouncement)));
  }

  private List<UUID> listIds(ListParams params) {
    return listEntities(params.setLimit(1000)).getData().stream().map(Announcement::getId).toList();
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
    return listIds(new ListParams().addQueryParam("entityLink", entityLink));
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

  /** A non-admin whose custom role grants announcement writes on every asset, owned or not. */
  private OpenMetadataClient announcementWriterClient(TestNamespace ns) {
    String suffix = ns.uniqueShortId();
    Rule allowAnnouncementWrites =
        new Rule()
            .withName("AllowAnnouncementWrites")
            .withResources(List.of(Entity.ANNOUNCEMENT))
            .withOperations(
                List.of(
                    MetadataOperation.CREATE,
                    MetadataOperation.VIEW_ALL,
                    MetadataOperation.EDIT_ALL,
                    MetadataOperation.DELETE))
            .withEffect(Rule.Effect.ALLOW);
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName("announcementWriter_" + suffix)
                    .withRules(List.of(allowAnnouncementWrites)));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName("announcementWriter_" + suffix)
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String email = "announcement-writer-" + suffix + "@test.openmetadata.org";
    admin
        .users()
        .create(
            new CreateUser()
                .withName("announcement-writer-" + suffix)
                .withEmail(email)
                .withRoles(List.of(role.getId())));
    return SdkClients.createClient(email, email, new String[] {});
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
}
