package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.UriTestUtils.encodeURIComponent;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.feed.CreatePost;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.activity.ActivityEvent;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.ConversationReply;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ActivityEventType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.ReactionType;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ApiException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.fluent.DatabaseSchemas;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.fluent.Tables;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.jdbi.OMSqlLogger;

/**
 * Integration tests for the Activity Stream API (/v1/activity).
 *
 * <p>These tests verify:
 *
 * <ul>
 *   <li>Basic listing of activity events
 *   <li>Pagination with limit and days parameters
 *   <li>Entity-specific activity retrieval
 *   <li>User-specific activity retrieval
 *   <li>Domain-based access control
 * </ul>
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class ActivityResourceIT {
  private static final Set<String> REPLY_STATEMENTS =
      Set.of("ConversationDAO.insertIfAbsent", "ConversationDAO.findByIdForUpdate");

  private static final String ACTIVITY_PATH = "/v1/activity";
  private static final String CONVERSATIONS_PATH = "/v1/conversations";
  private static final ObjectMapper MAPPER =
      new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  private static final RequestOptions PATCH_OPTIONS =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  @BeforeAll
  public static void setup() {
    SdkClients.adminClient();
  }

  // ==================== Basic API Tests ====================

  @Test
  void test_listActivityEvents_200(TestNamespace ns) throws Exception {
    // Create some test data to generate activity events
    createTestTable(ns);

    ActivityEventList events = listActivityEvents(SdkClients.adminClient(), 10, 7);

    assertNotNull(events);
    assertNotNull(events.getData());
  }

  @Test
  void test_getActivityCount_200(TestNamespace ns) throws Exception {
    int count = getActivityCount(SdkClients.adminClient(), 7);
    assertTrue(count >= 0, "Count should be non-negative");
  }

  @Test
  void test_insertActivityEventForTesting_requiresAdmin(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns);
    User admin = getAdminUser();

    ActivityEvent event =
        new ActivityEvent()
            .withId(UUID.randomUUID())
            .withEventType(ActivityEventType.ENTITY_CREATED)
            .withEntity(
                new EntityReference()
                    .withId(table.getId())
                    .withType(Entity.TABLE)
                    .withName(table.getName())
                    .withFullyQualifiedName(table.getFullyQualifiedName()))
            .withActor(
                new EntityReference()
                    .withId(admin.getId())
                    .withType(Entity.USER)
                    .withName(admin.getName())
                    .withFullyQualifiedName(admin.getName()))
            .withTimestamp(System.currentTimeMillis())
            .withSummary("Non-admin insert should be rejected");

    assertThrows(
        ForbiddenException.class, () -> insertActivityEvent(SdkClients.user1Client(), event));
  }

  @Test
  void test_activityRepliesCreateLazilyAndRemainIsolatedByEventId(TestNamespace ns)
      throws Exception {
    Table table = createTestTable(ns, "activity-replies");
    String about = "<#E::table::" + table.getFullyQualifiedName() + ">";
    ActivityEvent firstActivity = createTestActivityEventWithAbout(table, about);
    ActivityEvent secondActivity = createTestActivityEventWithAbout(table, about);

    ConversationReplyList empty =
        listActivityReplies(SdkClients.adminClient(), firstActivity.getId(), 20, null, null);
    assertTrue(empty.getData().isEmpty());
    assertEquals(0, empty.getPaging().getTotal());

    ConversationReply firstReply =
        addActivityReply(SdkClients.adminClient(), firstActivity.getId(), "First reply");
    ConversationReply secondReply =
        addActivityReply(SdkClients.adminClient(), firstActivity.getId(), "Second reply");
    assertEquals(firstActivity.getId(), firstReply.getConversationId());
    assertEquals(firstActivity.getId(), secondReply.getConversationId());

    ConversationReplyList firstReplies =
        listActivityReplies(SdkClients.adminClient(), firstActivity.getId(), 20, null, null);
    ConversationReplyList secondReplies =
        listActivityReplies(SdkClients.adminClient(), secondActivity.getId(), 20, null, null);
    assertEquals(
        List.of("First reply", "Second reply"),
        firstReplies.getData().stream().map(ConversationReply::getMessage).toList());
    assertTrue(secondReplies.getData().isEmpty(), "Activities with the same about stay isolated");
  }

  @Test
  void test_concurrentFirstActivityRepliesReuseOneContainer(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "concurrent-activity-replies");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    int replyCount = 10;
    double deadlocksBefore = conversationDeadlocks();
    List<CompletableFuture<ConversationReply>> writes =
        IntStream.range(0, replyCount)
            .mapToObj(
                index ->
                    CompletableFuture.supplyAsync(
                        () -> {
                          try {
                            return addActivityReply(
                                SdkClients.adminClient(),
                                activity.getId(),
                                "Concurrent activity reply " + index);
                          } catch (Exception exception) {
                            throw new IllegalStateException(exception);
                          }
                        }))
            .toList();
    CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).join();

    ConversationReplyList replies =
        listActivityReplies(SdkClients.adminClient(), activity.getId(), 100, null, null);
    assertEquals(replyCount, replies.getPaging().getTotal());
    assertEquals(
        replyCount, replies.getData().stream().map(ConversationReply::getId).distinct().count());
    assertEquals(
        deadlocksBefore,
        conversationDeadlocks(),
        "concurrent replies must queue on the conversation row, not deadlock and retry");
  }

  private static double conversationDeadlocks() {
    return Metrics.globalRegistry.find(OMSqlLogger.DEADLOCK_METRIC).counters().stream()
        .filter(
            counter -> REPLY_STATEMENTS.contains(counter.getId().getTag(OMSqlLogger.STATEMENT_TAG)))
        .mapToDouble(Counter::count)
        .sum();
  }

  @Test
  void test_activityReplyPaginationAndMissingActivity(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "activity-reply-cursor");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    for (int index = 0; index < 5; index++) {
      addActivityReply(SdkClients.adminClient(), activity.getId(), "Reply " + index);
    }

    ConversationReplyList firstPage =
        listActivityReplies(SdkClients.adminClient(), activity.getId(), 2, null, null);
    ConversationReplyList secondPage =
        listActivityReplies(
            SdkClients.adminClient(), activity.getId(), 2, firstPage.getPaging().getAfter(), null);

    assertEquals(2, firstPage.getData().size());
    assertEquals(2, secondPage.getData().size());
    assertTrue(
        firstPage.getData().stream()
            .map(ConversationReply::getId)
            .noneMatch(
                secondPage.getData().stream().map(ConversationReply::getId).toList()::contains));
    assertThrows(
        InvalidRequestException.class,
        () ->
            listActivityReplies(
                SdkClients.adminClient(),
                activity.getId(),
                2,
                secondPage.getPaging().getAfter(),
                secondPage.getPaging().getBefore()));

    UUID missingActivityId = UUID.randomUUID();
    ApiException listMissing =
        assertThrows(
            ApiException.class,
            () -> listActivityReplies(SdkClients.adminClient(), missingActivityId, 20, null, null));
    ApiException replyToMissing =
        assertThrows(
            ApiException.class,
            () ->
                addActivityReply(
                    SdkClients.adminClient(), missingActivityId, "Missing activity reply"));
    assertEquals(404, listMissing.getStatusCode());
    assertEquals(404, replyToMissing.getStatusCode());
  }

  @Test
  void test_activityRepliesHideInaccessibleTargets(TestNamespace ns) throws Exception {
    Domain allowedDomain = createDomain(ns, "activity-reply-allowed-domain");
    Domain blockedDomain = createDomain(ns, "activity-reply-blocked-domain");
    Table blockedTable = createTableInDomain(ns, "activity-reply-blocked-table", blockedDomain);
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            blockedTable,
            "<#E::table::" + blockedTable.getFullyQualifiedName() + ">",
            blockedDomain);
    OpenMetadataClient domainOnlyClient = createDomainOnlyActivityUserClient(allowedDomain);

    ApiException listHidden =
        assertThrows(
            ApiException.class,
            () -> listActivityReplies(domainOnlyClient, activity.getId(), 20, null, null));
    ApiException replyHidden =
        assertThrows(
            ApiException.class,
            () -> addActivityReply(domainOnlyClient, activity.getId(), "Hidden reply"));
    assertEquals(404, listHidden.getStatusCode());
    assertEquals(404, replyHidden.getStatusCode());
  }

  @Test
  void test_activityReplyContainersAreNotPublicConversationRoots(TestNamespace ns)
      throws Exception {
    Table table = createTestTable(ns, "activity-private-container");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    addActivityReply(SdkClients.adminClient(), activity.getId(), "Container reply");
    JsonNode patch =
        MAPPER
            .createArrayNode()
            .add(
                MAPPER
                    .createObjectNode()
                    .put("op", "replace")
                    .put("path", "/resolved")
                    .put("value", true));

    ApiException getContainer =
        assertThrows(
            ApiException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET,
                        CONVERSATIONS_PATH + "/" + activity.getId(),
                        null,
                        RequestOptions.builder().build()));
    ApiException patchContainer =
        assertThrows(
            ApiException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PATCH,
                        CONVERSATIONS_PATH + "/" + activity.getId(),
                        patch,
                        PATCH_OPTIONS));
    ApiException deleteContainer =
        assertThrows(
            ApiException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.DELETE,
                        CONVERSATIONS_PATH + "/" + activity.getId(),
                        null,
                        RequestOptions.builder().build()));
    assertEquals(404, getContainer.getStatusCode());
    assertEquals(404, patchContainer.getStatusCode());
    assertEquals(404, deleteContainer.getStatusCode());
  }

  @Test
  void test_nonAdminCanReplyWhenActivityAndTargetAreVisible(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "activity-reply-permission");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");

    ConversationReply reply =
        addActivityReply(SdkClients.user2Client(), activity.getId(), "Data consumer reply");
    assertEquals("shared_user2", reply.getAuthor().getName());
    assertEquals(
        1,
        listActivityReplies(SdkClients.user2Client(), activity.getId(), 20, null, null)
            .getPaging()
            .getTotal());
  }

  @Test
  void test_activityRepliesSupportEditDeleteAndReactions(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "activity-reply-mutations");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    ConversationReply reply =
        addActivityReply(SdkClients.adminClient(), activity.getId(), "Original reply");

    ConversationReply patched =
        patchConversationReply(
            SdkClients.adminClient(), activity.getId(), reply.getId(), "Edited reply");
    assertEquals("Edited reply", patched.getMessage());

    ConversationReply reacted =
        putConversationReplyReaction(
            SdkClients.adminClient(), activity.getId(), reply.getId(), ReactionType.ROCKET);
    assertEquals(1, reacted.getReactions().size());

    ConversationReply reactionRemoved =
        deleteConversationReplyReaction(
            SdkClients.adminClient(), activity.getId(), reply.getId(), ReactionType.ROCKET);
    assertTrue(reactionRemoved.getReactions().isEmpty());

    deleteConversationReply(SdkClients.adminClient(), activity.getId(), reply.getId());
    assertTrue(
        listActivityReplies(SdkClients.adminClient(), activity.getId(), 20, null, null)
            .getData()
            .isEmpty());
  }

  @Test
  void test_mentionsFeedFollowsMentionsInActivityReplies(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "activity-reply-mentions");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    ConversationReply reply =
        addActivityReply(
            SdkClients.adminClient(),
            activity.getId(),
            "<#E::user::shared_user2> can you check this change?");

    assertTrue(mentionedActivityIds(SdkClients.user2Client()).contains(activity.getId()));
    assertFalse(
        mentionedActivityIds(SdkClients.user1Client()).contains(activity.getId()),
        "Only the mentioned user sees the activity");

    patchConversationReply(
        SdkClients.adminClient(), activity.getId(), reply.getId(), "No mention any more");
    assertFalse(
        mentionedActivityIds(SdkClients.user2Client()).contains(activity.getId()),
        "Editing the mention out drops the activity");

    patchConversationReply(
        SdkClients.adminClient(), activity.getId(), reply.getId(), "<#E::user::shared_user2>");
    deleteConversationReply(SdkClients.adminClient(), activity.getId(), reply.getId());
    assertFalse(
        mentionedActivityIds(SdkClients.user2Client()).contains(activity.getId()),
        "Deleting the reply drops the activity");
  }

  @Test
  void test_mentionsFeedSupportsDomainFilter(TestNamespace ns) throws Exception {
    Domain allowedDomain = createDomain(ns, "mentions-allowed-domain");
    Domain blockedDomain = createDomain(ns, "mentions-blocked-domain");
    Table table = createTableInDomain(ns, "mentions-domain-table", allowedDomain);
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">", allowedDomain);
    addActivityReply(
        SdkClients.adminClient(),
        activity.getId(),
        "<#E::user::" + SharedEntities.get().USER2.getName() + "> please review");

    assertTrue(
        mentionedActivityIds(SdkClients.user2Client(), allowedDomain.getFullyQualifiedName())
            .contains(activity.getId()),
        "Mentions in the requested domain are returned");
    assertFalse(
        mentionedActivityIds(SdkClients.user2Client(), blockedDomain.getFullyQualifiedName())
            .contains(activity.getId()),
        "Mentions outside the requested domain are excluded");
  }

  @Test
  void test_mentionsFeedIncludesTeamMentions(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "activity-team-mentions");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    // shared_user2 belongs to TEAM21; shared_user1 does not.
    addActivityReply(
        SdkClients.adminClient(),
        activity.getId(),
        "<#E::team::" + SharedEntities.get().TEAM21.getName() + "> please review");

    assertTrue(
        mentionedActivityIds(SdkClients.user2Client()).contains(activity.getId()),
        "A member of the mentioned team sees the activity");
    assertFalse(
        mentionedActivityIds(SdkClients.user1Client()).contains(activity.getId()),
        "A user outside the mentioned team does not");
  }

  @Test
  void test_mentionsFeedFiltersByEntity(TestNamespace ns) throws Exception {
    Table mentionedTable = createTestTable(ns, "mentions-entity-target");
    Table otherTable = createTestTable(ns, "mentions-entity-other");
    String mentionedLink = "<#E::table::" + mentionedTable.getFullyQualifiedName() + ">";
    ActivityEvent onMentionedTable =
        createTestActivityEventWithAbout(mentionedTable, mentionedLink);
    ActivityEvent onOtherTable =
        createTestActivityEventWithAbout(
            otherTable, "<#E::table::" + otherTable.getFullyQualifiedName() + ">");
    String mention = "<#E::user::" + SharedEntities.get().USER2.getName() + "> please review";
    addActivityReply(SdkClients.adminClient(), onMentionedTable.getId(), mention);
    addActivityReply(SdkClients.adminClient(), onOtherTable.getId(), mention);

    List<UUID> aboutEntity = mentionedActivityIdsAbout(SdkClients.user2Client(), mentionedLink);

    assertTrue(
        aboutEntity.contains(onMentionedTable.getId()),
        "Mentions on the requested entity are returned");
    assertFalse(
        aboutEntity.contains(onOtherTable.getId()), "Mentions on another entity are excluded");
    assertTrue(
        mentionedActivityIds(SdkClients.user2Client()).contains(onOtherTable.getId()),
        "Without an entity the feed still has every mention");
  }

  @Test
  void test_activityRepliesRemainReadableButBecomeImmutableAfterTargetDeletion(TestNamespace ns)
      throws Exception {
    Table table = createTestTable(ns, "deleted-activity-target");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    ConversationReply reply =
        addActivityReply(SdkClients.adminClient(), activity.getId(), "Reply before deletion");

    SdkClients.adminClient()
        .tables()
        .delete(table.getId().toString(), Map.of("hardDelete", "true"));

    ConversationReplyList replies =
        listActivityReplies(SdkClients.adminClient(), activity.getId(), 20, null, null);
    assertEquals(
        List.of(reply.getId()), replies.getData().stream().map(ConversationReply::getId).toList());
    assertThrows(
        InvalidRequestException.class,
        () -> addActivityReply(SdkClients.adminClient(), activity.getId(), "Late reply"));
    assertThrows(
        InvalidRequestException.class,
        () ->
            patchConversationReply(
                SdkClients.adminClient(), activity.getId(), reply.getId(), "Late edit"));
    assertThrows(
        InvalidRequestException.class,
        () ->
            putConversationReplyReaction(
                SdkClients.adminClient(), activity.getId(), reply.getId(), ReactionType.HEART));
  }

  // ==================== Pagination Tests ====================

  @Test
  void test_listActivityEvents_pagination_limit(TestNamespace ns) throws Exception {
    // Create test data
    createTestTable(ns);

    // Test with different limits
    for (int limit : new int[] {1, 5, 10, 50}) {
      ActivityEventList events = listActivityEvents(SdkClients.adminClient(), limit, 30);
      assertNotNull(events);
      assertTrue(
          events.getData().size() <= limit,
          "Result size " + events.getData().size() + " should be <= limit " + limit);
    }
  }

  @Test
  void test_listActivityEvents_pagination_days(TestNamespace ns) throws Exception {
    // Create test data
    createTestTable(ns);

    // Test with different day ranges
    for (int days : new int[] {1, 7, 14, 30}) {
      ActivityEventList events = listActivityEvents(SdkClients.adminClient(), 50, days);
      assertNotNull(events);

      // All events should be within the specified day range
      long cutoffTime = System.currentTimeMillis() - (days * 24L * 60L * 60L * 1000L);
      for (ActivityEvent event : events.getData()) {
        assertTrue(
            event.getTimestamp() >= cutoffTime,
            "Event timestamp should be within " + days + " days");
      }
    }
  }

  @Test
  void test_listActivityEvents_pagination_consistency(TestNamespace ns) throws Exception {
    // Create multiple test tables to generate multiple events
    for (int i = 0; i < 3; i++) {
      createTestTable(ns, "table-pagination-" + i);
    }

    ActivityEventList smallPage = listActivityEvents(SdkClients.adminClient(), 5, 30);
    // Fetch the larger page after the smaller snapshot so any concurrently inserted events
    // still appear in the larger list and don't create false negatives in this consistency check.
    ActivityEventList allEvents = listActivityEvents(SdkClients.adminClient(), 200, 30);

    if (allEvents.getData().size() < smallPage.getData().size()) {
      // Not enough data to validate pagination consistency
      return;
    }

    for (ActivityEvent smallPageEvent : smallPage.getData()) {
      boolean found =
          allEvents.getData().stream().anyMatch(e -> e.getId().equals(smallPageEvent.getId()));
      assertTrue(found, "Small page event should be found in full list");
    }
  }

  // A window starting at the start of the day 30 days ago reaches up to ~24h past
  // now - 30d, which `days=30` cannot express; startTs must fetch that gap.
  @Test
  void test_listActivityEvents_startTsOverridesDaysToFetchCalendarAlignedGap(TestNamespace ns)
      throws Exception {
    Table table = createTestTable(ns, "startts-gap");
    User admin = getAdminUser();
    // ~2h older than now - 30d => inside the gap that days=30 cannot reach.
    long gapEventTs = System.currentTimeMillis() - 30 * 24 * 60 * 60 * 1000L - 2 * 60 * 60 * 1000L;
    // Window start just before the gap event, like the default preset's startOfDay.
    long startTs = gapEventTs - 1;

    ActivityEvent gapEvent =
        insertActivityEvent(
            SdkClients.adminClient(),
            new ActivityEvent()
                .withId(UUID.randomUUID())
                .withEventType(ActivityEventType.ENTITY_CREATED)
                .withEntity(
                    new EntityReference()
                        .withId(table.getId())
                        .withType(Entity.TABLE)
                        .withName(table.getName())
                        .withFullyQualifiedName(table.getFullyQualifiedName()))
                .withActor(
                    new EntityReference()
                        .withId(admin.getId())
                        .withType(Entity.USER)
                        .withName(admin.getName())
                        .withFullyQualifiedName(admin.getFullyQualifiedName()))
                .withTimestamp(gapEventTs)
                .withSummary("Gap event older than now-30d, inside the calendar-aligned window"));

    // With the absolute startTs, the gap event is fetched even though days=30
    // alone would filter it out (timestamp < now-30d).
    ActivityEventList withStartTs =
        listActivityEventsWithStartTs(
            SdkClients.adminClient(), "table", table.getId(), startTs, 200, 30);
    assertTrue(
        withStartTs.getData().stream().anyMatch(e -> gapEvent.getId().equals(e.getId())),
        "startTs must fetch the calendar-aligned gap event that days=30 drops");

    // Regression guard: days=30 alone still drops the gap event (the bug being
    // fixed), confirming it is startTs — not some other change — that recovers it.
    ActivityEventList daysOnly =
        listActivityEventsWithEntityFilter(
            SdkClients.adminClient(), "table", table.getId(), 200, 30);
    assertFalse(
        daysOnly.getData().stream().anyMatch(e -> gapEvent.getId().equals(e.getId())),
        "days=30 alone must not reach the gap event older than now-30d");
  }

  // Mentions are bounded by when the mention was made, which the server stamps, so a
  // mention cannot be placed in the past gap. Instead a startTs after the item must
  // exclude it on each scoped feed, which fails if startTs is ignored for `days`.
  @Test
  void test_scopedFeedsUseStartTsAsLowerBound(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns, "start-ts-scoped-domain");
    User admin = getAdminUser();
    Table table =
        createTableInDomain(
            ns, "start-ts-scoped-table", domain, List.of(admin.getEntityReference()));
    addTableFollower(table.getId(), admin.getId());
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">", domain);
    addActivityReply(
        SdkClients.adminClient(),
        activity.getId(),
        "<#E::user::" + SharedEntities.get().USER2.getName() + "> please review");

    long hour = 60 * 60 * 1000L;
    long before = System.currentTimeMillis() - hour;
    long after = System.currentTimeMillis() + hour;
    Map<String, OpenMetadataClient> feeds =
        Map.of(
            "/mentions", SdkClients.user2Client(),
            "/my-feed", SdkClients.adminClient(),
            "/following", SdkClients.adminClient());

    for (Map.Entry<String, OpenMetadataClient> feed : feeds.entrySet()) {
      assertTrue(
          feedIds(feed.getValue(), feed.getKey(), Map.of("startTs", String.valueOf(before)))
              .contains(activity.getId()),
          feed.getKey() + " must return the item when startTs is before it");
      assertFalse(
          feedIds(feed.getValue(), feed.getKey(), Map.of("startTs", String.valueOf(after)))
              .contains(activity.getId()),
          feed.getKey() + " must drop the item when startTs is after it");
    }
  }

  // ==================== Entity Activity Tests ====================

  @Test
  void test_getEntityActivity_200(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns);

    ActivityEventList events =
        getEntityActivity(SdkClients.adminClient(), "table", table.getId(), 10, 30);

    assertNotNull(events);
    assertNotNull(events.getData());

    // All events should be for the specified entity (if any exist)
    for (ActivityEvent event : events.getData()) {
      assertEquals(
          table.getId(), event.getEntity().getId(), "Event should be for the specified entity");
    }
  }

  @Test
  void test_getEntityActivity_pagination(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns);

    // Test with small limit
    ActivityEventList events =
        getEntityActivity(SdkClients.adminClient(), "table", table.getId(), 5, 30);
    assertNotNull(events);
    assertTrue(events.getData().size() <= 5, "Should respect limit parameter");
  }

  @Test
  void test_getEntityActivity_includesItsDataContractActivity(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns);
    DataContract contract =
        SdkClients.adminClient()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("contract"))
                    .withEntity(table.getEntityReference()));
    ActivityEvent contractEvent =
        insertActivityEvent(
            SdkClients.adminClient(),
            new ActivityEvent()
                .withId(UUID.randomUUID())
                .withEventType(ActivityEventType.ENTITY_UPDATED)
                .withEntity(contract.getEntityReference())
                .withActor(getAdminUser().getEntityReference())
                .withTimestamp(System.currentTimeMillis())
                .withSummary("Updated data contract"));

    ActivityEventList events =
        getEntityActivity(SdkClients.adminClient(), "table", table.getId(), 50, 30);

    assertTrue(
        events.getData().stream().anyMatch(e -> contractEvent.getId().equals(e.getId())),
        "A table's activity must include its data contract's activity");
  }

  // endTs is exclusive: the next older page, asked for with the oldest shown timestamp + 1,
  // repeats only that event and reaches the ones behind it.
  @Test
  void test_getEntityActivityByFqn_endTsPagesToOlderEvents(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "end-ts");
    User admin = getAdminUser();
    long hour = 60 * 60 * 1000L;
    long now = System.currentTimeMillis();
    ActivityEvent oldest = insertTableActivityAt(table, admin, now - 3 * hour);
    ActivityEvent middle = insertTableActivityAt(table, admin, now - 2 * hour);
    ActivityEvent newest = insertTableActivityAt(table, admin, now - hour);
    String path = "/entity/table/name/" + encodeURIComponent(table.getFullyQualifiedName());
    OpenMetadataClient client = SdkClients.adminClient();

    assertEquals(
        List.of(newest.getId(), middle.getId()),
        feedIds(client, path, Map.of("limit", "2", "endTs", endTsAfter(newest))),
        "endTs must drop the newer events, including the table's own creation");
    assertEquals(
        List.of(middle.getId(), oldest.getId()),
        feedIds(client, path, Map.of("limit", "2", "endTs", endTsAfter(middle))),
        "the next page must reach the events older than the first page");
    assertEquals(
        List.of(),
        feedIds(client, path, Map.of("endTs", String.valueOf(oldest.getTimestamp()))),
        "an event at endTs itself must be excluded");
    assertEquals(
        2,
        activityPage(client, path, Map.of("limit", "0", "endTs", endTsAfter(middle)))
            .getPaging()
            .getTotal(),
        "the count-only response must honour endTs");
    assertEquals(
        List.of(middle.getId(), oldest.getId()),
        feedIds(
            client,
            path,
            Map.of("startTs", String.valueOf(oldest.getTimestamp()), "endTs", endTsAfter(middle))),
        "startTs must keep an event at startTs itself");
    assertEquals(
        1,
        activityPage(
                client,
                path,
                Map.of(
                    "limit",
                    "0",
                    "startTs",
                    String.valueOf(middle.getTimestamp()),
                    "endTs",
                    endTsAfter(middle)))
            .getPaging()
            .getTotal(),
        "the count-only response must start at startTs, not at a whole number of days back");
  }

  // ==================== User Activity Tests ====================

  @Test
  void test_getUserActivity_200(TestNamespace ns) throws Exception {
    User adminUser = SdkClients.adminClient().users().getByName("admin");

    ActivityEventList events = getUserActivity(SdkClients.adminClient(), adminUser.getId(), 10, 30);

    assertNotNull(events);
    assertNotNull(events.getData());

    // All events should be by the specified user (if any exist)
    for (ActivityEvent event : events.getData()) {
      assertEquals(
          adminUser.getId(), event.getActor().getId(), "Event should be by the specified user");
    }
  }

  @Test
  void test_getUserActivity_pagination(TestNamespace ns) throws Exception {
    User adminUser = SdkClients.adminClient().users().getByName("admin");

    // Test with small limit
    ActivityEventList events = getUserActivity(SdkClients.adminClient(), adminUser.getId(), 5, 30);
    assertNotNull(events);
    assertTrue(events.getData().size() <= 5, "Should respect limit parameter");
  }

  @Test
  void test_getUserActivity_endTsReturnsOnlyOlderEvents(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "user-end-ts");
    User actor = UserTestFactory.createUser(ns, "end-ts-actor");
    long hour = 60 * 60 * 1000L;
    long now = System.currentTimeMillis();
    ActivityEvent older = insertTableActivityAt(table, actor, now - 2 * hour);
    ActivityEvent newer = insertTableActivityAt(table, actor, now - hour);

    assertEquals(
        List.of(newer.getId(), older.getId()),
        feedIds(SdkClients.adminClient(), "/user/" + actor.getId(), Map.of()));
    assertEquals(
        List.of(older.getId()),
        feedIds(
            SdkClients.adminClient(),
            "/user/" + actor.getId(),
            Map.of("endTs", String.valueOf(newer.getTimestamp()))));
  }

  @Test
  void test_getUserActivity_pagesPastEventsTheCallerCannotView(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns, "user-hidden-page");
    User actor = UserTestFactory.createUser(ns, "hidden-page-actor");
    long hour = 60 * 60 * 1000L;
    long now = System.currentTimeMillis();
    ActivityEvent visible = insertActivityAt(table.getDatabaseSchema(), actor, now - 3 * hour);
    ActivityEvent hiddenOlder = insertTableActivityAt(table, actor, now - 2 * hour);
    insertTableActivityAt(table, actor, now - hour);
    OpenMetadataClient tableDenied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("hiddenpage"), Entity.TABLE, MetadataOperation.VIEW_BASIC);
    String path = "/user/" + actor.getId();

    ActivityEventList first = activityPage(tableDenied, path, Map.of("limit", "2"));
    assertEquals(List.of(), first.getData(), "both newest events are on the hidden table");
    assertEquals(
        endTsAfter(hiddenOlder),
        first.getPaging().getAfter(),
        "a page the caller sees none of must still name the next page");

    ActivityEventList last =
        activityPage(tableDenied, path, Map.of("limit", "2", "endTs", endTsAfter(visible)));
    assertEquals(
        List.of(visible.getId()), last.getData().stream().map(ActivityEvent::getId).toList());
    assertNull(last.getPaging().getAfter(), "a short page must be the last");
  }

  // ==================== Permission Tests ====================

  @Test
  void test_listActivityEvents_asRegularUser(TestNamespace ns) throws Exception {
    // Regular users should be able to list activity events
    ActivityEventList events = listActivityEvents(SdkClients.testUserClient(), 10, 7);
    assertNotNull(events);
  }

  @Test
  void test_getEntityActivity_regularUser(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns);

    // Regular users should be able to view entity activity
    ActivityEventList events =
        getEntityActivity(SdkClients.testUserClient(), "table", table.getId(), 10, 30);
    assertNotNull(events);
  }

  @Test
  void test_getUserActivity_selfAccess(TestNamespace ns) throws Exception {
    User testUser = SdkClients.testUserClient().users().getByName("test");

    // Users should be able to view their own activity
    ActivityEventList events =
        getUserActivity(SdkClients.testUserClient(), testUser.getId(), 10, 30);
    assertNotNull(events);
  }

  @Test
  void test_getUserActivity_otherUserAccess(TestNamespace ns) throws Exception {
    User adminUser = SdkClients.adminClient().users().getByName("admin");

    // Users should be able to view other users' activity (public information)
    ActivityEventList events =
        getUserActivity(SdkClients.testUserClient(), adminUser.getId(), 10, 30);
    assertNotNull(events);
  }

  // ==================== Filter Tests ====================

  @Test
  void test_listActivityEvents_filterByEntityType(TestNamespace ns) throws Exception {
    createTestTable(ns);

    ActivityEventList events =
        listActivityEventsWithEntityFilter(SdkClients.adminClient(), "table", null, 50, 30);
    assertNotNull(events);

    // All events should be for tables
    for (ActivityEvent event : events.getData()) {
      assertEquals("table", event.getEntity().getType(), "Event should be for a table");
    }
  }

  @Test
  void test_listActivityEvents_filterByEntityTypeAndId(TestNamespace ns) throws Exception {
    Table table = createTestTable(ns);

    ActivityEventList events =
        listActivityEventsWithEntityFilter(
            SdkClients.adminClient(), "table", table.getId(), 50, 30);
    assertNotNull(events);

    // All events should be for the specific entity
    for (ActivityEvent event : events.getData()) {
      assertEquals("table", event.getEntity().getType());
      assertEquals(table.getId(), event.getEntity().getId());
    }
  }

  @Test
  void test_listActivityEvents_filterByActor(TestNamespace ns) throws Exception {
    User adminUser = SdkClients.adminClient().users().getByName("admin");

    ActivityEventList events =
        listActivityEventsWithActorFilter(SdkClients.adminClient(), adminUser.getId(), 50, 30);
    assertNotNull(events);

    // All events should be by the specified actor
    for (ActivityEvent event : events.getData()) {
      assertEquals(
          adminUser.getId(), event.getActor().getId(), "Event should be by the specified actor");
    }
  }

  // ==================== Domain Filter Tests ====================

  @Test
  void test_listActivityEvents_withDomainsFilter(TestNamespace ns) throws Exception {
    // Create a domain
    CreateDomain createDomain =
        new CreateDomain()
            .withName(ns.prefix("activity-test-domain"))
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withDescription("Test domain for activity stream");
    Domain domain = SdkClients.adminClient().domains().create(createDomain);

    // Create a table in that domain by setting domain on the service
    CreateDatabaseService createService =
        new CreateDatabaseService()
            .withName(ns.prefix("domain-db-service"))
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Postgres)
            .withDomains(List.of(domain.getFullyQualifiedName()));
    DatabaseService service = SdkClients.adminClient().databaseServices().create(createService);
    Database database =
        Databases.create()
            .name(ns.prefix("db-domain"))
            .in(service.getFullyQualifiedName())
            .execute();
    DatabaseSchema schema =
        DatabaseSchemas.create()
            .name(ns.prefix("schema-domain"))
            .in(database.getFullyQualifiedName())
            .execute();
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    // Filter by domain
    ActivityEventList events =
        listActivityEventsWithDomains(SdkClients.adminClient(), domain.getId().toString(), 50, 30);
    assertNotNull(events);
  }

  @Test
  void test_domainOnlyUserOnlySeesAllowedDomainActivity(TestNamespace ns) throws Exception {
    Domain allowedDomain = createDomain(ns, "activity-allowed-domain");
    Domain blockedDomain = createDomain(ns, "activity-blocked-domain");

    Table allowedTable = createTableInDomain(ns, "allowed-activity-table", allowedDomain);
    Table blockedTable = createTableInDomain(ns, "blocked-activity-table", blockedDomain);

    ActivityEvent allowedEvent = createTestActivityEvent(allowedTable, allowedDomain);
    ActivityEvent blockedEvent = createTestActivityEvent(blockedTable, blockedDomain);

    OpenMetadataClient domainOnlyClient = createDomainOnlyActivityUserClient(allowedDomain);
    ActivityEventList events = listActivityEvents(domainOnlyClient, 200, 30);

    assertNotNull(events);
    assertTrue(
        events.getData().stream().anyMatch(e -> allowedEvent.getId().equals(e.getId())),
        "Domain-only user should see activity from allowed domain");
    assertFalse(
        events.getData().stream().anyMatch(e -> blockedEvent.getId().equals(e.getId())),
        "Domain-only user should not see activity from blocked domain");
  }

  @Test
  void test_domainOnlyUserWithoutDomainsSeesNoActivity(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns, "activity-no-access-domain");
    Table table = createTableInDomain(ns, "no-access-activity-table", domain);
    ActivityEvent event = createTestActivityEvent(table, domain);

    ActivityEventList events =
        listActivityEvents(createDomainOnlyActivityUserClient(null), 200, 30);

    assertFalse(
        events.getData().stream().anyMatch(value -> event.getId().equals(value.getId())),
        "A domain-only user with no assigned domains must not fall back to an unfiltered feed");
  }

  @Test
  void test_listActivityEvents_withEntityFilter_honorsDomainOnlyAccess(TestNamespace ns)
      throws Exception {
    Domain allowedDomain = createDomain(ns, "entity-filter-allowed-domain");
    Domain blockedDomain = createDomain(ns, "entity-filter-blocked-domain");

    Table allowedTable = createTableInDomain(ns, "entity-filter-allowed-table", allowedDomain);
    Table blockedTable = createTableInDomain(ns, "entity-filter-blocked-table", blockedDomain);

    ActivityEvent allowedEvent = createTestActivityEvent(allowedTable, allowedDomain);
    ActivityEvent blockedEvent = createTestActivityEvent(blockedTable, blockedDomain);

    OpenMetadataClient domainOnlyClient = createDomainOnlyActivityUserClient(allowedDomain);

    ActivityEventList allowedEvents =
        listActivityEventsWithEntityFilter(
            domainOnlyClient, Entity.TABLE, allowedTable.getId(), 50, 30);
    ActivityEventList blockedEvents =
        listActivityEventsWithEntityFilter(
            domainOnlyClient, Entity.TABLE, blockedTable.getId(), 50, 30);

    assertTrue(
        allowedEvents.getData().stream().anyMatch(e -> allowedEvent.getId().equals(e.getId())),
        "Domain-only user should see entity activity from the allowed domain");
    assertFalse(
        blockedEvents.getData().stream().anyMatch(e -> blockedEvent.getId().equals(e.getId())),
        "Domain-only user should not see entity activity from a blocked domain");
  }

  @Test
  void test_getUserActivity_supportsDomainFilter(TestNamespace ns) throws Exception {
    Domain allowedDomain = createDomain(ns, "user-activity-allowed-domain");
    Domain blockedDomain = createDomain(ns, "user-activity-blocked-domain");

    Table allowedTable = createTableInDomain(ns, "user-activity-allowed-table", allowedDomain);
    Table blockedTable = createTableInDomain(ns, "user-activity-blocked-table", blockedDomain);

    ActivityEvent allowedEvent = createTestActivityEvent(allowedTable, allowedDomain);
    ActivityEvent blockedEvent = createTestActivityEvent(blockedTable, blockedDomain);
    User adminUser = getAdminUser();

    ActivityEventList events =
        getUserActivity(
            SdkClients.adminClient(),
            adminUser.getId(),
            200,
            30,
            allowedDomain.getFullyQualifiedName());

    assertTrue(
        events.getData().stream().anyMatch(e -> allowedEvent.getId().equals(e.getId())),
        "User activity should include events from the requested domain");
    assertFalse(
        events.getData().stream().anyMatch(e -> blockedEvent.getId().equals(e.getId())),
        "User activity should exclude events outside the requested domain");
  }

  @Test
  void test_getMyFeed_supportsDomainFilter(TestNamespace ns) throws Exception {
    Domain allowedDomain = createDomain(ns, "my-feed-allowed-domain");
    Domain blockedDomain = createDomain(ns, "my-feed-blocked-domain");
    User adminUser = getAdminUser();

    Table allowedTable =
        createTableInDomain(
            ns, "my-feed-allowed-table", allowedDomain, List.of(adminUser.getEntityReference()));
    Table blockedTable =
        createTableInDomain(
            ns, "my-feed-blocked-table", blockedDomain, List.of(adminUser.getEntityReference()));

    ActivityEvent allowedEvent = createTestActivityEvent(allowedTable, allowedDomain);
    ActivityEvent blockedEvent = createTestActivityEvent(blockedTable, blockedDomain);

    ActivityEventList events =
        getMyFeed(SdkClients.adminClient(), 200, 30, allowedDomain.getFullyQualifiedName());

    assertTrue(
        events.getData().stream().anyMatch(e -> allowedEvent.getId().equals(e.getId())),
        "My feed should include activity from owned entities in the requested domain");
    assertFalse(
        events.getData().stream().anyMatch(e -> blockedEvent.getId().equals(e.getId())),
        "My feed should exclude activity outside the requested domain");
  }

  @Test
  void test_getEntityActivity_supportsDomainFilter(TestNamespace ns) throws Exception {
    Domain allowedDomain = createDomain(ns, "entity-activity-allowed-domain");
    Domain blockedDomain = createDomain(ns, "entity-activity-blocked-domain");

    Table allowedTable = createTableInDomain(ns, "entity-activity-allowed-table", allowedDomain);
    ActivityEvent allowedEvent = createTestActivityEvent(allowedTable, allowedDomain);

    ActivityEventList allowedEvents =
        getEntityActivity(
            SdkClients.adminClient(),
            Entity.TABLE,
            allowedTable.getId(),
            200,
            30,
            allowedDomain.getFullyQualifiedName());
    ActivityEventList blockedEvents =
        getEntityActivity(
            SdkClients.adminClient(),
            Entity.TABLE,
            allowedTable.getId(),
            200,
            30,
            blockedDomain.getFullyQualifiedName());

    assertTrue(
        allowedEvents.getData().stream().anyMatch(e -> allowedEvent.getId().equals(e.getId())),
        "Entity activity should include events from the requested domain");
    assertTrue(
        blockedEvents.getData().isEmpty(),
        "Entity activity should exclude events outside the requested domain");
  }

  // ==================== Count Tests ====================

  @Test
  void test_getActivityCount_differentDays(TestNamespace ns) throws Exception {
    // Create test data
    createTestTable(ns);

    int count1Day = getActivityCount(SdkClients.adminClient(), 1);
    // Count should not decrease when we widen the time range. Query the broader window second so
    // concurrently-created activity in the suite cannot invert the assertion.
    int count7Days = getActivityCount(SdkClients.adminClient(), 7);

    assertTrue(count7Days >= count1Day, "7-day count should be >= 1-day count");
  }

  @Test
  void test_getActivityCount_supportsDomainFilter(TestNamespace ns) throws Exception {
    Domain domain = createDomain(ns, "activity-count-domain");
    createTableInDomain(ns, "activity-count-table", domain);

    ActivityEventList filteredEvents =
        listActivityEventsWithDomains(SdkClients.adminClient(), domain.getId().toString(), 200, 30);
    int filteredCount =
        getActivityCount(SdkClients.adminClient(), 30, domain.getFullyQualifiedName());

    assertEquals(
        filteredEvents.getData().size(),
        filteredCount,
        "Activity count should match the filtered domain activity result size");
  }

  // ==================== Concurrent Access Tests ====================

  @Test
  void test_listActivityEvents_concurrentAccess(TestNamespace ns) throws Exception {
    // Create test data
    createTestTable(ns);

    // Execute multiple concurrent requests
    List<ActivityEventList> results =
        IntStream.range(0, 10)
            .parallel()
            .mapToObj(
                i -> {
                  try {
                    return listActivityEvents(SdkClients.adminClient(), 10, 7);
                  } catch (Exception e) {
                    throw new RuntimeException(e);
                  }
                })
            .toList();

    // All requests should succeed
    assertEquals(10, results.size());
    for (ActivityEventList result : results) {
      assertNotNull(result);
      assertNotNull(result.getData());
    }
  }

  // ==================== Reaction Tests ====================

  @Test
  void test_addReaction_200(TestNamespace ns) throws Exception {
    // Create test data and activity event
    Table table = createTestTable(ns);
    ActivityEvent event = createTestActivityEvent(table);

    // Add a reaction
    ActivityEvent updatedEvent =
        addReaction(SdkClients.adminClient(), event.getId(), ReactionType.THUMBS_UP);

    assertNotNull(updatedEvent);
    assertNotNull(updatedEvent.getReactions());
    assertTrue(updatedEvent.getReactions().size() > 0, "Should have at least one reaction");
    assertEquals(
        ReactionType.THUMBS_UP,
        updatedEvent.getReactions().getFirst().getReactionType(),
        "Reaction type should match");
  }

  @Test
  void test_addReaction_multipleTypes(TestNamespace ns) throws Exception {
    // Create test data and activity event
    Table table = createTestTable(ns);
    ActivityEvent event = createTestActivityEvent(table);

    // Add multiple different reactions
    addReaction(SdkClients.adminClient(), event.getId(), ReactionType.THUMBS_UP);
    addReaction(SdkClients.adminClient(), event.getId(), ReactionType.HEART);
    ActivityEvent updatedEvent =
        addReaction(SdkClients.adminClient(), event.getId(), ReactionType.ROCKET);

    assertNotNull(updatedEvent.getReactions());
    assertEquals(3, updatedEvent.getReactions().size(), "Should have 3 reactions");
  }

  @Test
  void test_addReaction_duplicate(TestNamespace ns) throws Exception {
    // Create test data and activity event
    Table table = createTestTable(ns);
    ActivityEvent event = createTestActivityEvent(table);

    // Add the same reaction twice (should not duplicate)
    addReaction(SdkClients.adminClient(), event.getId(), ReactionType.THUMBS_UP);
    ActivityEvent updatedEvent =
        addReaction(SdkClients.adminClient(), event.getId(), ReactionType.THUMBS_UP);

    long thumbsUpCount =
        updatedEvent.getReactions().stream()
            .filter(r -> r.getReactionType() == ReactionType.THUMBS_UP)
            .count();
    assertEquals(1, thumbsUpCount, "Should not duplicate same reaction from same user");
  }

  @Test
  void test_removeReaction_200(TestNamespace ns) throws Exception {
    // Create test data and activity event
    Table table = createTestTable(ns);
    ActivityEvent event = createTestActivityEvent(table);

    // Add a reaction
    addReaction(SdkClients.adminClient(), event.getId(), ReactionType.THUMBS_UP);

    // Remove the reaction
    ActivityEvent updatedEvent =
        removeReaction(SdkClients.adminClient(), event.getId(), ReactionType.THUMBS_UP);

    assertTrue(
        updatedEvent.getReactions() == null || updatedEvent.getReactions().isEmpty(),
        "Reactions should be empty after removal");
  }

  @Test
  void test_reaction_byDifferentUsers(TestNamespace ns) throws Exception {
    // Create test data and activity event
    Table table = createTestTable(ns);
    ActivityEvent event = createTestActivityEvent(table);

    // Admin adds a reaction
    addReaction(SdkClients.adminClient(), event.getId(), ReactionType.THUMBS_UP);

    // Test user adds the same reaction type (should be allowed - different user)
    ActivityEvent updatedEvent =
        addReaction(SdkClients.testUserClient(), event.getId(), ReactionType.THUMBS_UP);

    long thumbsUpCount =
        updatedEvent.getReactions().stream()
            .filter(r -> r.getReactionType() == ReactionType.THUMBS_UP)
            .count();
    assertEquals(2, thumbsUpCount, "Two different users should be able to add same reaction");
  }

  @Test
  void test_concurrentReactionsDoNotOverwriteOtherUsers(TestNamespace ns) throws Exception {
    ActivityEvent event = createTestActivityEvent(createTestTable(ns, "reaction-concurrency"));
    List<Map.Entry<OpenMetadataClient, ReactionType>> reactionsByUser =
        List.of(
            Map.entry(SdkClients.adminClient(), ReactionType.HEART),
            Map.entry(SdkClients.user2Client(), ReactionType.ROCKET),
            Map.entry(SdkClients.testUserClient(), ReactionType.THUMBS_UP));

    List<CompletableFuture<ActivityEvent>> writes =
        reactionsByUser.stream()
            .map(
                reaction ->
                    CompletableFuture.supplyAsync(
                        () -> {
                          try {
                            return addReaction(
                                reaction.getKey(), event.getId(), reaction.getValue());
                          } catch (Exception exception) {
                            throw new IllegalStateException(exception);
                          }
                        }))
            .toList();
    CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).join();

    ActivityEvent updated =
        addReaction(SdkClients.adminClient(), event.getId(), ReactionType.HEART);
    assertEquals(
        reactionsByUser.size(),
        updated.getReactions().size(),
        "Concurrent activity reactions must be serialized without lost updates");
  }

  @Test
  void test_reactionHidesActivityOutsideUsersDomains(TestNamespace ns) throws Exception {
    Domain allowedDomain = createDomain(ns, "reaction-allowed-domain");
    Domain blockedDomain = createDomain(ns, "reaction-blocked-domain");
    Table blockedTable = createTableInDomain(ns, "reaction-blocked-activity-table", blockedDomain);
    ActivityEvent blockedEvent = createTestActivityEvent(blockedTable, blockedDomain);
    OpenMetadataClient domainOnlyClient = createDomainOnlyActivityUserClient(allowedDomain);

    ApiException hidden =
        assertThrows(
            ApiException.class,
            () -> addReaction(domainOnlyClient, blockedEvent.getId(), ReactionType.HEART));
    assertEquals(404, hidden.getStatusCode());
  }

  // ==================== My Feed Tests ====================

  @Test
  void test_getMyFeed_200(TestNamespace ns) throws Exception {
    // Get my feed
    ActivityEventList events = getMyFeed(SdkClients.adminClient(), 50, 7);

    assertNotNull(events);
    assertNotNull(events.getData());
  }

  @Test
  void test_getMyFeed_asTestUser(TestNamespace ns) throws Exception {
    // Test user should be able to get their feed
    ActivityEventList events = getMyFeed(SdkClients.testUserClient(), 50, 7);

    assertNotNull(events);
    assertNotNull(events.getData());
  }

  private static final List<String> PERSONAL_FEEDS = List.of("/my-feed", "/following", "/mentions");

  @Test
  void test_personalFeedsCanBeScopedToAnotherUser(TestNamespace ns) throws Exception {
    User member = UserTestFactory.createUser(ns, "scopedfeed");
    ActivityEvent activity = seedPersonalFeedActivity(ns, member);

    for (String feed : PERSONAL_FEEDS) {
      assertTrue(
          feedIds(SdkClients.adminClient(), feed, userIdParam(member.getId()))
              .contains(activity.getId()),
          feed + " scoped to the member must return the member's activity");
      assertFalse(
          feedIds(SdkClients.adminClient(), feed, Map.of()).contains(activity.getId()),
          feed + " without userId must stay scoped to the caller");
    }
  }

  @Test
  void test_personalFeedsOfAnotherUserAreFilteredToWhatTheCallerMayView(TestNamespace ns)
      throws Exception {
    User member = UserTestFactory.createUser(ns, "viewfeed");
    ActivityEvent activity = seedPersonalFeedActivity(ns, member);
    OpenMetadataClient tableDenied =
        DenyPolicyPrincipals.clientDenied(
            ns.shortPrefix("tableview"), Entity.TABLE, MetadataOperation.VIEW_BASIC);

    for (String feed : PERSONAL_FEEDS) {
      assertTrue(
          feedIds(SdkClients.user2Client(), feed, userIdParam(member.getId()))
              .contains(activity.getId()),
          feed + " must show a non-admin caller the member's activity they may view");
      assertFalse(
          feedIds(tableDenied, feed, userIdParam(member.getId())).contains(activity.getId()),
          feed + " must hide the member's activity on a table the caller may not view");
    }
  }

  @Test
  void test_personalFeedsForAnotherUserRequireViewOnThatUser(TestNamespace ns) throws Exception {
    String prefix = ns.shortPrefix("feedview");
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDenied(prefix, Entity.USER, MetadataOperation.VIEW_BASIC);
    UUID ownId = SdkClients.adminClient().users().getByName(prefix + "_user").getId();
    UUID otherUserId = UserTestFactory.createUser(ns, "feedother").getId();

    for (String feed : PERSONAL_FEEDS) {
      assertThrows(
          ForbiddenException.class,
          () -> feedIds(denied, feed, userIdParam(otherUserId)),
          feed + " for another user must need ViewBasic on that user");
      assertDoesNotThrow(
          () -> feedIds(denied, feed, Map.of()), feed + " for the caller needs no user grant");
      assertDoesNotThrow(
          () -> feedIds(denied, feed, userIdParam(ownId)),
          feed + " for the caller's own id needs no user grant");
    }
  }

  @Test
  void test_personalFeedsOfSoftDeletedUserStayReadable(TestNamespace ns) throws Exception {
    User member = UserTestFactory.createUser(ns, "deletedfeed");
    Table table = createTestTable(ns, "deleted-user-feed-table");
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    addActivityReply(
        SdkClients.adminClient(),
        activity.getId(),
        "<#E::user::" + member.getName() + "> please review");
    SdkClients.adminClient()
        .users()
        .delete(member.getId().toString(), Map.of("hardDelete", "false"));

    // The user detail keeps a soft-deleted user's Activity tab, so their feeds must not 404.
    assertTrue(
        feedIds(SdkClients.adminClient(), "/mentions", userIdParam(member.getId()))
            .contains(activity.getId()),
        "/mentions for a soft-deleted user must still return their activity");
    for (String feed : List.of("/my-feed", "/following")) {
      assertDoesNotThrow(
          () -> feedIds(SdkClients.adminClient(), feed, userIdParam(member.getId())),
          feed + " for a soft-deleted user must not 404");
    }
  }

  /** An admin-authored event on a table {@code member} owns, follows and is mentioned on. */
  private ActivityEvent seedPersonalFeedActivity(TestNamespace ns, User member) throws Exception {
    Table table = createTestTable(ns, "personal-feed-table");
    Tables.findByName(table.getFullyQualifiedName())
        .fetch()
        .withOwners(List.of(member.getEntityReference()))
        .save();
    addTableFollower(table.getId(), member.getId());
    ActivityEvent activity =
        createTestActivityEventWithAbout(
            table, "<#E::table::" + table.getFullyQualifiedName() + ">");
    addActivityReply(
        SdkClients.adminClient(),
        activity.getId(),
        "<#E::user::" + member.getName() + "> please review");
    return activity;
  }

  private static Map<String, String> userIdParam(UUID userId) {
    return Map.of("userId", userId.toString());
  }

  // ==================== EntityLink (About) Tests ====================

  @Test
  void test_getActivityByEntityLink_200(TestNamespace ns) throws Exception {
    // Create a table and activity event with about field
    Table table = createTestTable(ns);
    String entityLink = "<#E::table::" + table.getFullyQualifiedName() + ">";

    ActivityEvent event = createTestActivityEventWithAbout(table, entityLink);
    assertNotNull(event.getAbout(), "Activity event should have about field set");

    // Query by entityLink
    ActivityEventList events =
        getActivityByEntityLink(SdkClients.adminClient(), entityLink, 50, 30);

    assertNotNull(events);
    assertNotNull(events.getData());
  }

  @Test
  void test_getActivityByEntityLink_columnLevel(TestNamespace ns) throws Exception {
    // Create a table
    Table table = createTestTable(ns);

    // Create activity for a specific column
    String columnEntityLink = "<#E::table::" + table.getFullyQualifiedName() + "::columns::id>";
    ActivityEvent event = createTestActivityEventWithAbout(table, columnEntityLink);

    // Query by column-level entityLink
    ActivityEventList events =
        getActivityByEntityLink(SdkClients.adminClient(), columnEntityLink, 50, 30);

    assertNotNull(events);
    assertNotNull(events.getData());
    assertTrue(events.getData().size() > 0, "Should find activity for the column");
    assertEquals(columnEntityLink, events.getData().getFirst().getAbout());
  }

  @Test
  void test_getActivityByEntityLink_fieldLevel(TestNamespace ns) throws Exception {
    // Create a table
    Table table = createTestTable(ns);

    // Create activity for description field
    String fieldEntityLink = "<#E::table::" + table.getFullyQualifiedName() + "::description>";
    ActivityEvent event = createTestActivityEventWithAbout(table, fieldEntityLink);

    // Query by field-level entityLink
    ActivityEventList events =
        getActivityByEntityLink(SdkClients.adminClient(), fieldEntityLink, 50, 30);

    assertNotNull(events);
    assertNotNull(events.getData());
    assertTrue(events.getData().size() > 0, "Should find activity for the field");
  }

  @Test
  void test_getActivityByEntityLink_supportsDomainFilter(TestNamespace ns) throws Exception {
    Domain allowedDomain = createDomain(ns, "about-allowed-domain");
    Domain blockedDomain = createDomain(ns, "about-blocked-domain");

    Table table = createTableInDomain(ns, "about-domain-table", allowedDomain);
    String entityLink = "<#E::table::phase2-about-domain-table::description>";
    ActivityEvent event = createTestActivityEventWithAbout(table, entityLink, allowedDomain);

    ActivityEventList allowedEvents =
        getActivityByEntityLink(
            SdkClients.adminClient(), entityLink, 50, 30, allowedDomain.getFullyQualifiedName());
    ActivityEventList blockedEvents =
        getActivityByEntityLink(
            SdkClients.adminClient(), entityLink, 50, 30, blockedDomain.getFullyQualifiedName());

    assertTrue(
        allowedEvents.getData().stream().anyMatch(e -> event.getId().equals(e.getId())),
        "EntityLink activity should include events from the requested domain");
    assertTrue(
        blockedEvents.getData().isEmpty(),
        "EntityLink activity should exclude events outside the requested domain");
  }

  @Test
  void test_getActivityByEntityLink_noResults(TestNamespace ns) throws Exception {
    // Query with non-existent entityLink
    String nonExistentLink = "<#E::table::nonexistent.schema.table>";
    ActivityEventList events =
        getActivityByEntityLink(SdkClients.adminClient(), nonExistentLink, 50, 30);

    assertNotNull(events);
    assertNotNull(events.getData());
    assertEquals(
        0, events.getData().size(), "Should return empty list for non-existent entityLink");
  }

  // ==================== Error Case Tests ====================

  @Test
  void test_addReaction_invalidActivityId(TestNamespace ns) throws Exception {
    UUID nonExistentId = UUID.randomUUID();
    try {
      addReaction(SdkClients.adminClient(), nonExistentId, ReactionType.THUMBS_UP);
      // Should throw exception
      assertTrue(false, "Should have thrown exception for non-existent activity");
    } catch (Exception e) {
      assertTrue(
          e.getMessage().contains("404") || e.getMessage().contains("not found"),
          "Should return 404 for non-existent activity");
    }
  }

  @Test
  void test_removeReaction_nonExistent(TestNamespace ns) throws Exception {
    // Create activity event without any reactions
    Table table = createTestTable(ns);
    ActivityEvent event = createTestActivityEvent(table);

    // Try to remove a reaction that doesn't exist - should succeed gracefully
    ActivityEvent result =
        removeReaction(SdkClients.adminClient(), event.getId(), ReactionType.HEART);

    assertNotNull(result);
    assertTrue(
        result.getReactions() == null || result.getReactions().isEmpty(),
        "Should return event with no reactions");
  }

  // ==================== Helper Methods ====================

  private ActivityEvent createTestActivityEvent(Table table) throws Exception {
    return createTestActivityEvent(table, null);
  }

  private ActivityEvent createTestActivityEvent(Table table, Domain domain) throws Exception {
    EntityReference entityRef =
        new EntityReference()
            .withId(table.getId())
            .withType(Entity.TABLE)
            .withName(table.getName())
            .withFullyQualifiedName(table.getFullyQualifiedName());

    User admin = getAdminUser();
    EntityReference actorRef =
        new EntityReference()
            .withId(admin.getId())
            .withType(Entity.USER)
            .withName(admin.getName())
            .withFullyQualifiedName(admin.getFullyQualifiedName());

    ActivityEvent event =
        new ActivityEvent()
            .withId(UUID.randomUUID())
            .withEventType(ActivityEventType.ENTITY_CREATED)
            .withEntity(entityRef)
            .withActor(actorRef)
            .withTimestamp(System.currentTimeMillis())
            .withSummary("Created table for domain activity visibility test");

    if (domain != null) {
      event.withDomains(
          List.of(
              new EntityReference()
                  .withId(domain.getId())
                  .withType(Entity.DOMAIN)
                  .withName(domain.getName())
                  .withFullyQualifiedName(domain.getFullyQualifiedName())));
    } else if (table.getDomains() != null && !table.getDomains().isEmpty()) {
      event.withDomains(table.getDomains());
    }

    return insertActivityEvent(SdkClients.adminClient(), event);
  }

  private User getAdminUser() throws Exception {
    String path = "/v1/users/name/admin";
    String response =
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null, null);
    return MAPPER.readValue(response, User.class);
  }

  private ActivityEvent insertActivityEvent(OpenMetadataClient client, ActivityEvent event)
      throws Exception {
    String path = ACTIVITY_PATH + "/test-insert";
    String body = MAPPER.writeValueAsString(event);
    String response = client.getHttpClient().executeForString(HttpMethod.POST, path, body, null);
    return MAPPER.readValue(response, ActivityEvent.class);
  }

  private Table createTestTable(TestNamespace ns) throws Exception {
    return createTestTable(ns, "table");
  }

  private Table createTestTable(TestNamespace ns, String name) throws Exception {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database =
        Databases.create().name(ns.prefix("db")).in(service.getFullyQualifiedName()).execute();
    DatabaseSchema schema =
        DatabaseSchemas.create()
            .name(ns.prefix("schema"))
            .in(database.getFullyQualifiedName())
            .execute();
    return TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), name);
  }

  private Table createTableInDomain(TestNamespace ns, String tableName, Domain domain)
      throws Exception {
    return createTableInDomain(ns, tableName, domain, null);
  }

  private Table createTableInDomain(
      TestNamespace ns, String tableName, Domain domain, List<EntityReference> owners)
      throws Exception {
    CreateDatabaseService createService =
        new CreateDatabaseService()
            .withName(ns.prefix(tableName + "-service"))
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Postgres)
            .withDomains(List.of(domain.getFullyQualifiedName()));

    DatabaseService service = SdkClients.adminClient().databaseServices().create(createService);
    Database database =
        Databases.create()
            .name(ns.prefix(tableName + "-db"))
            .in(service.getFullyQualifiedName())
            .execute();
    DatabaseSchema schema =
        DatabaseSchemas.create()
            .name(ns.prefix(tableName + "-schema"))
            .in(database.getFullyQualifiedName())
            .execute();
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), tableName);
    if (owners == null) {
      return table;
    }

    return Tables.findByName(table.getFullyQualifiedName()).fetch().withOwners(owners).save().get();
  }

  private Domain createDomain(TestNamespace ns, String baseName) {
    CreateDomain createDomain =
        new CreateDomain()
            .withName(ns.prefix(baseName))
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withDescription("Activity test domain " + baseName);
    return SdkClients.adminClient().domains().create(createDomain);
  }

  private OpenMetadataClient createDomainOnlyActivityUserClient(Domain allowedDomain) {
    Role domainOnlyRole = SdkClients.adminClient().roles().getByName("DomainOnlyAccessRole");
    Role elevatedRole = getElevatedRoleForActivityTests();
    String userName = "domactivity_" + UUID.randomUUID().toString().substring(0, 8);
    String email = userName + "@test.om.org";

    CreateUser request =
        new CreateUser()
            .withName(userName)
            .withEmail(email)
            .withDescription("Domain-only activity test user")
            .withRoles(List.of(domainOnlyRole.getId(), elevatedRole.getId()));
    if (allowedDomain != null) {
      request.withDomains(List.of(allowedDomain.getFullyQualifiedName()));
    }

    SdkClients.adminClient().users().create(request);
    return SdkClients.createClient(email, email, new String[] {});
  }

  private Role getElevatedRoleForActivityTests() {
    try {
      return SdkClients.adminClient().roles().getByName("shared_test_admin_role");
    } catch (Exception ignored) {
      return SdkClients.adminClient().roles().getByName("DataSteward");
    }
  }

  private ActivityEventList listActivityEvents(OpenMetadataClient client, int limit, int days)
      throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("limit", String.valueOf(limit))
            .queryParam("days", String.valueOf(days))
            .build();

    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, ACTIVITY_PATH, null, options);
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  private ActivityEventList listActivityEventsWithDomains(
      OpenMetadataClient client, String domains, int limit, int days) throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("limit", String.valueOf(limit))
            .queryParam("days", String.valueOf(days))
            .queryParam("domains", domains)
            .build();

    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, ACTIVITY_PATH, null, options);
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  private ActivityEventList listActivityEventsWithEntityFilter(
      OpenMetadataClient client, String entityType, UUID entityId, int limit, int days)
      throws Exception {
    RequestOptions.Builder builder =
        RequestOptions.builder()
            .queryParam("limit", String.valueOf(limit))
            .queryParam("days", String.valueOf(days));

    if (entityType != null) {
      builder.queryParam("entityType", entityType);
    }
    if (entityId != null) {
      builder.queryParam("entityId", entityId.toString());
    }

    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, ACTIVITY_PATH, null, builder.build());
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  // Lists activity events with an absolute startTs lower bound that overrides
  // the relative `days` bound (see test_listActivityEvents_startTsOverridesDays...).
  private ActivityEventList listActivityEventsWithStartTs(
      OpenMetadataClient client,
      String entityType,
      UUID entityId,
      long startTs,
      int limit,
      int days)
      throws Exception {
    RequestOptions.Builder builder =
        RequestOptions.builder()
            .queryParam("limit", String.valueOf(limit))
            .queryParam("days", String.valueOf(days))
            .queryParam("startTs", String.valueOf(startTs));

    if (entityType != null) {
      builder.queryParam("entityType", entityType);
    }
    if (entityId != null) {
      builder.queryParam("entityId", entityId.toString());
    }

    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, ACTIVITY_PATH, null, builder.build());
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  private List<UUID> feedIds(OpenMetadataClient client, String feed, Map<String, String> params)
      throws Exception {
    return activityPage(client, feed, params).getData().stream().map(ActivityEvent::getId).toList();
  }

  private ActivityEventList activityPage(
      OpenMetadataClient client, String feed, Map<String, String> params) throws Exception {
    RequestOptions.Builder options =
        RequestOptions.builder().queryParam("days", "30").queryParam("limit", "200");
    params.forEach(options::queryParam);
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, ACTIVITY_PATH + feed, null, options.build());
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  private static String endTsAfter(ActivityEvent event) {
    return String.valueOf(event.getTimestamp() + 1);
  }

  private ActivityEvent insertTableActivityAt(Table table, User actor, long timestamp)
      throws Exception {
    return insertActivityAt(table.getEntityReference(), actor, timestamp);
  }

  private ActivityEvent insertActivityAt(EntityReference entity, User actor, long timestamp)
      throws Exception {
    return insertActivityEvent(
        SdkClients.adminClient(),
        new ActivityEvent()
            .withId(UUID.randomUUID())
            .withEventType(ActivityEventType.ENTITY_UPDATED)
            .withEntity(entity)
            .withActor(actor.getEntityReference())
            .withTimestamp(timestamp)
            .withSummary("Activity at " + timestamp));
  }

  private static void addTableFollower(UUID tableId, UUID userId) throws Exception {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/tables/" + tableId + "/followers", userId, ChangeEvent.class);
  }

  private ActivityEventList listActivityEventsWithActorFilter(
      OpenMetadataClient client, UUID actorId, int limit, int days) throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("limit", String.valueOf(limit))
            .queryParam("days", String.valueOf(days))
            .queryParam("actorId", actorId.toString())
            .build();

    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, ACTIVITY_PATH, null, options);
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  private ActivityEventList getEntityActivity(
      OpenMetadataClient client, String entityType, UUID entityId, int limit, int days)
      throws Exception {
    return getEntityActivity(client, entityType, entityId, limit, days, null);
  }

  private ActivityEventList getEntityActivity(
      OpenMetadataClient client,
      String entityType,
      UUID entityId,
      int limit,
      int days,
      String domainFqn)
      throws Exception {
    RequestOptions options = buildActivityRequestOptions(limit, days, domainFqn);

    String path = ACTIVITY_PATH + "/entity/" + entityType + "/" + entityId;
    String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null, options);
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  private ActivityEventList getUserActivity(
      OpenMetadataClient client, UUID userId, int limit, int days) throws Exception {
    return getUserActivity(client, userId, limit, days, null);
  }

  private ActivityEventList getUserActivity(
      OpenMetadataClient client, UUID userId, int limit, int days, String domainFqn)
      throws Exception {
    RequestOptions options = buildActivityRequestOptions(limit, days, domainFqn);

    String path = ACTIVITY_PATH + "/user/" + userId;
    String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null, options);
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  private int getActivityCount(OpenMetadataClient client, int days) throws Exception {
    return getActivityCount(client, days, null);
  }

  private int getActivityCount(OpenMetadataClient client, int days, String domainFqn)
      throws Exception {
    RequestOptions options = buildActivityRequestOptions(0, days, domainFqn);

    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, ACTIVITY_PATH + "/count", null, options);
    return MAPPER.readValue(response, Integer.class);
  }

  private ActivityEvent addReaction(
      OpenMetadataClient client, UUID activityId, ReactionType reactionType) throws Exception {
    String path = ACTIVITY_PATH + "/" + activityId + "/reaction/" + reactionType.value();
    String response = client.getHttpClient().executeForString(HttpMethod.PUT, path, null, null);
    return MAPPER.readValue(response, ActivityEvent.class);
  }

  private ActivityEvent removeReaction(
      OpenMetadataClient client, UUID activityId, ReactionType reactionType) throws Exception {
    String path = ACTIVITY_PATH + "/" + activityId + "/reaction/" + reactionType.value();
    String response = client.getHttpClient().executeForString(HttpMethod.DELETE, path, null, null);
    return MAPPER.readValue(response, ActivityEvent.class);
  }

  private ConversationReply addActivityReply(
      OpenMetadataClient client, UUID activityId, String message) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                ACTIVITY_PATH + "/" + activityId + "/replies",
                new CreatePost().withMessage(message),
                RequestOptions.builder().build());
    return MAPPER.readValue(response, ConversationReply.class);
  }

  private ConversationReply patchConversationReply(
      OpenMetadataClient client, UUID conversationId, UUID replyId, String message)
      throws Exception {
    JsonNode patch =
        MAPPER
            .createArrayNode()
            .add(
                MAPPER
                    .createObjectNode()
                    .put("op", "replace")
                    .put("path", "/message")
                    .put("value", message));
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.PATCH,
                CONVERSATIONS_PATH + "/" + conversationId + "/replies/" + replyId,
                patch,
                PATCH_OPTIONS);
    return MAPPER.readValue(response, ConversationReply.class);
  }

  private ConversationReply putConversationReplyReaction(
      OpenMetadataClient client, UUID conversationId, UUID replyId, ReactionType reactionType)
      throws Exception {
    return mutateConversationReplyReaction(
        client, HttpMethod.PUT, conversationId, replyId, reactionType);
  }

  private ConversationReply deleteConversationReplyReaction(
      OpenMetadataClient client, UUID conversationId, UUID replyId, ReactionType reactionType)
      throws Exception {
    return mutateConversationReplyReaction(
        client, HttpMethod.DELETE, conversationId, replyId, reactionType);
  }

  private ConversationReply mutateConversationReplyReaction(
      OpenMetadataClient client,
      HttpMethod method,
      UUID conversationId,
      UUID replyId,
      ReactionType reactionType)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                method,
                CONVERSATIONS_PATH
                    + "/"
                    + conversationId
                    + "/replies/"
                    + replyId
                    + "/reaction/"
                    + reactionType.value(),
                null,
                RequestOptions.builder().build());
    return MAPPER.readValue(response, ConversationReply.class);
  }

  private void deleteConversationReply(OpenMetadataClient client, UUID conversationId, UUID replyId)
      throws Exception {
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            CONVERSATIONS_PATH + "/" + conversationId + "/replies/" + replyId,
            null,
            RequestOptions.builder().build());
  }

  private ConversationReplyList listActivityReplies(
      OpenMetadataClient client, UUID activityId, int limit, String after, String before)
      throws Exception {
    RequestOptions.Builder options =
        RequestOptions.builder().queryParam("limit", String.valueOf(limit));
    if (after != null) {
      options.queryParam("after", after);
    }
    if (before != null) {
      options.queryParam("before", before);
    }
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                ACTIVITY_PATH + "/" + activityId + "/replies",
                null,
                options.build());
    return MAPPER.readValue(response, ConversationReplyList.class);
  }

  private List<UUID> mentionedActivityIds(OpenMetadataClient client) throws Exception {
    return mentionedActivityIds(client, null);
  }

  private List<UUID> mentionedActivityIds(OpenMetadataClient client, String domainFqn)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                ACTIVITY_PATH + "/mentions",
                null,
                buildActivityRequestOptions(200, 1, domainFqn));
    return MAPPER.readValue(response, ActivityEventList.class).getData().stream()
        .map(ActivityEvent::getId)
        .toList();
  }

  private List<UUID> mentionedActivityIdsAbout(OpenMetadataClient client, String entityLink)
      throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("days", "1")
            .queryParam("limit", "200")
            .queryParam("entityLink", entityLink)
            .build();
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, ACTIVITY_PATH + "/mentions", null, options);
    return MAPPER.readValue(response, ActivityEventList.class).getData().stream()
        .map(ActivityEvent::getId)
        .toList();
  }

  private ActivityEventList getMyFeed(OpenMetadataClient client, int limit, int days)
      throws Exception {
    return getMyFeed(client, limit, days, null);
  }

  private ActivityEventList getMyFeed(
      OpenMetadataClient client, int limit, int days, String domainFqn) throws Exception {
    RequestOptions options = buildActivityRequestOptions(limit, days, domainFqn);
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, ACTIVITY_PATH + "/my-feed", null, options);
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  private RequestOptions buildActivityRequestOptions(int limit, int days, String domainFqn) {
    RequestOptions.Builder optionsBuilder =
        RequestOptions.builder().queryParam("days", String.valueOf(days));

    if (limit > 0) {
      optionsBuilder.queryParam("limit", String.valueOf(limit));
    }

    if (domainFqn != null) {
      optionsBuilder.queryParam("domain", domainFqn);
    }

    return optionsBuilder.build();
  }

  private ActivityEvent createTestActivityEventWithAbout(Table table, String about)
      throws Exception {
    return createTestActivityEventWithAbout(table, about, null);
  }

  private ActivityEvent createTestActivityEventWithAbout(Table table, String about, Domain domain)
      throws Exception {
    EntityReference entityRef =
        new EntityReference()
            .withId(table.getId())
            .withType(Entity.TABLE)
            .withName(table.getName())
            .withFullyQualifiedName(table.getFullyQualifiedName());

    User admin = getAdminUser();
    EntityReference actorRef =
        new EntityReference()
            .withId(admin.getId())
            .withType(Entity.USER)
            .withName(admin.getName())
            .withFullyQualifiedName(admin.getFullyQualifiedName());

    ActivityEvent event =
        new ActivityEvent()
            .withId(UUID.randomUUID())
            .withEventType(ActivityEventType.DESCRIPTION_UPDATED)
            .withEntity(entityRef)
            .withAbout(about)
            .withActor(actorRef)
            .withTimestamp(System.currentTimeMillis())
            .withSummary("Updated description for entity-link domain filter test");

    if (domain != null) {
      event.withDomains(
          List.of(
              new EntityReference()
                  .withId(domain.getId())
                  .withType(Entity.DOMAIN)
                  .withName(domain.getName())
                  .withFullyQualifiedName(domain.getFullyQualifiedName())));
    } else if (table.getDomains() != null && !table.getDomains().isEmpty()) {
      event.withDomains(table.getDomains());
    }

    return insertActivityEvent(SdkClients.adminClient(), event);
  }

  private ActivityEventList getActivityByEntityLink(
      OpenMetadataClient client, String entityLink, int limit, int days) throws Exception {
    return getActivityByEntityLink(client, entityLink, limit, days, null);
  }

  private ActivityEventList getActivityByEntityLink(
      OpenMetadataClient client, String entityLink, int limit, int days, String domainFqn)
      throws Exception {
    RequestOptions.Builder optionsBuilder =
        RequestOptions.builder()
            .queryParam("entityLink", entityLink)
            .queryParam("limit", String.valueOf(limit))
            .queryParam("days", String.valueOf(days));
    if (domainFqn != null) {
      optionsBuilder.queryParam("domain", domainFqn);
    }

    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, ACTIVITY_PATH + "/about", null, optionsBuilder.build());
    return MAPPER.readValue(response, ActivityEventList.class);
  }

  /** Response class for activity event list. */
  public static class ActivityEventList {
    @JsonProperty("data")
    private List<ActivityEvent> data;

    @JsonProperty("paging")
    private Paging paging;

    public List<ActivityEvent> getData() {
      return data;
    }

    public void setData(List<ActivityEvent> data) {
      this.data = data;
    }

    public Paging getPaging() {
      return paging;
    }

    public void setPaging(Paging paging) {
      this.paging = paging;
    }
  }

  public static class ConversationReplyList {
    @JsonProperty("data")
    private List<ConversationReply> data;

    @JsonProperty("paging")
    private Paging paging;

    public List<ConversationReply> getData() {
      return data;
    }

    public void setData(List<ConversationReply> data) {
      this.data = data;
    }

    public Paging getPaging() {
      return paging;
    }

    public void setPaging(Paging paging) {
      this.paging = paging;
    }
  }
}
