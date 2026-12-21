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

package org.openmetadata.service.resources.activity;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.feed.CreatePost;
import org.openmetadata.schema.entity.activity.ActivityEvent;
import org.openmetadata.schema.entity.feed.ConversationReply;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.ReactionType;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.ActivityStreamRepository;
import org.openmetadata.service.jdbi3.ActivityStreamRepository.ActivityPage;
import org.openmetadata.service.jdbi3.ActivityStreamRepository.FeedWindow;
import org.openmetadata.service.jdbi3.ConversationRepository;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.RestUtil;

/**
 * Resource for the lightweight activity stream API.
 *
 * <p>This provides access to the activity_stream table for:
 * <ul>
 *   <li>Homepage activity feed</li>
 *   <li>Entity page activity</li>
 *   <li>User profile activity</li>
 *   <li>Reactions on activity events</li>
 * </ul>
 *
 * <p>Domain-based filtering is automatically applied for users with domain-only access.
 */
@Path("/v1/activity")
@Tag(
    name = "Activity Stream",
    description = "Lightweight activity notifications for dashboards and feeds.")
@Produces(MediaType.APPLICATION_JSON)
@Collection(name = "activity")
public class ActivityResource {
  private static final String START_TS_DESCRIPTION =
      "Absolute lower bound in epoch millis, used instead of `days` when set. "
          + "Floored at "
          + ActivityStreamRepository.MAX_START_TS_DAYS
          + " days ago.";
  private static final String PAGE_START_TS_DESCRIPTION =
      "Absolute lower bound in epoch millis, inclusive, used instead of `days` when set. "
          + "Floored at "
          + ActivityStreamRepository.MAX_PAGE_START_TS_DAYS
          + " days ago.";
  private static final String END_TS_DESCRIPTION =
      "Exclusive upper bound in epoch millis: only events strictly older are returned. To load "
          + "the next older page, pass the previous page's `paging.after` and skip the ids already "
          + "shown; the last page has no `paging.after`.";

  private final ActivityStreamRepository activityStreamRepository;
  private final ConversationRepository conversationRepository;
  private final Authorizer authorizer;
  private final ViewPermissionFilter viewFilter;

  public ActivityResource(Authorizer authorizer) {
    this.authorizer = authorizer;
    this.viewFilter = new ViewPermissionFilter(authorizer);
    this.activityStreamRepository = new ActivityStreamRepository();
    this.conversationRepository = Entity.getConversationRepository();
  }

  /**
   * Feeds that span entities - by actor, type, domain, follows or ownership - carry each event's old
   * and new values, so every event must concern an entity the caller may view (issue #18158). A
   * hidden event is dropped rather than the request refused, the same way domain filtering already
   * shortens these feeds.
   */
  private ResultList<ActivityEvent> viewableOnly(
      SecurityContext securityContext, ResultList<ActivityEvent> feed) {
    if (DefaultAuthorizer.getSubjectContext(securityContext).isAdmin()) {
      return feed;
    }
    List<EntityReference> entities =
        feed.getData().stream().map(ActivityEvent::getEntity).filter(Objects::nonNull).toList();
    Set<UUID> viewable = viewFilter.viewableIds(securityContext, entities);
    List<ActivityEvent> visible =
        feed.getData().stream()
            .filter(event -> event.getEntity() != null)
            .filter(event -> viewable.contains(event.getEntity().getId()))
            .toList();
    ResultList<ActivityEvent> page = new ResultList<>(visible, null, null, visible.size());
    page.getPaging().setAfter(feed.getPaging().getAfter());
    return page;
  }

  /**
   * Activity events embed the old and new values of the fields they report on, so reading an
   * entity's activity discloses that entity's contents. Entity-addressed reads therefore require
   * the same ViewBasic the entity itself requires — otherwise a policy denying a user access to a
   * table still leaves its full change history readable through this API (issue #18158).
   */
  private void authorizeTargetView(
      SecurityContext securityContext, ResourceContextInterface target) {
    authorizer.authorize(
        securityContext,
        new OperationContext(target.getResource(), MetadataOperation.VIEW_BASIC),
        target);
  }

  /**
   * Unlike the id- and fqn-addressed endpoints, {@code /about} takes a free-form EntityLink that
   * may point at a column or field, and its documented contract is to return an empty list for a
   * link that matches nothing. A link that resolves to no entity has no permissions to honour —
   * it can only match events about entities that no longer exist — so skip the check rather than
   * turn an unknown link into a 404. A table column written in dot notation under an existing
   * table is a malformed link, not an unknown one, so it gets a 400 naming the column link to use.
   */
  private void authorizeEntityLinkView(SecurityContext securityContext, String entityLink) {
    EntityReference target;
    try {
      target = EntityUtil.validateEntityLink(EntityLink.parse(entityLink));
    } catch (EntityNotFoundException exception) {
      return;
    }
    authorizeTargetView(
        securityContext,
        new ResourceContext<>(target.getType(), target.getId(), null, Include.ALL));
  }

  /**
   * The user a personal feed is computed for: the caller, or {@code userId} when another user's
   * feed is requested. Reading someone else's feed needs the same ViewBasic as reading that user;
   * the events themselves are still filtered to what the caller may view.
   */
  private User feedSubject(SecurityContext securityContext, UUID userId) {
    String callerName = securityContext.getUserPrincipal().getName();
    // A requested user may be soft-deleted: their profile (and its Activity tab) stays readable
    // until restored or purged, as /activity/user/{userId} already allows.
    User subject =
        userId == null
            ? Entity.getEntityByName(Entity.USER, callerName, "teams", Include.NON_DELETED)
            : Entity.getEntity(Entity.USER, userId, "teams", Include.ALL);
    // The principal name comes from the token unmodified while user names are stored lower case.
    if (!SecurityUtil.sameIdentifier(subject.getName(), callerName)) {
      authorizeTargetView(
          securityContext, new ResourceContext<>(Entity.USER, subject.getId(), null, Include.ALL));
    }
    return subject;
  }

  @GET
  @Path("/{id}/replies")
  @Operation(operationId = "listActivityReplies", summary = "List replies to an activity")
  public ResultList<ConversationReply> listReplies(
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("before") String before,
      @QueryParam("after") String after,
      @DefaultValue("20") @Min(1) @Max(100) @QueryParam("limit") int limit) {
    return conversationRepository.listActivityReplies(
        securityContext, authorizer, id, before, after, limit);
  }

  @POST
  @Path("/{id}/replies")
  @Consumes(MediaType.APPLICATION_JSON)
  @Operation(operationId = "createActivityReply", summary = "Reply to an activity")
  public Response addReply(
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @Valid CreatePost request) {
    ConversationReply reply =
        conversationRepository.addActivityReply(securityContext, authorizer, id, request);
    return Response.status(Response.Status.CREATED)
        .entity(reply)
        .header(RestUtil.CHANGE_CUSTOM_HEADER, EventType.POST_CREATED.value())
        .build();
  }

  @GET
  @Operation(
      operationId = "listActivityEvents",
      summary = "List activity events",
      description =
          "Get a list of recent activity events. Domain filtering is automatically applied "
              + "for users with domain-only access policies.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of activity events",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEventList.class)))
      })
  public ResultList<ActivityEvent> listActivityEvents(
      @Context SecurityContext securityContext,
      @Parameter(description = "Filter by entity type") @QueryParam("entityType") String entityType,
      @Parameter(description = "Filter by entity ID") @QueryParam("entityId") UUID entityId,
      @Parameter(description = "Filter by actor (user) ID") @QueryParam("actorId") UUID actorId,
      @Parameter(description = "Filter by domain IDs (comma-separated)") @QueryParam("domains")
          String domainsParam,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Number of days to look back (default 7, max 30)")
          @DefaultValue("7")
          @Min(1)
          @Max(30)
          @QueryParam("days")
          int days,
      @Parameter(description = START_TS_DESCRIPTION) @QueryParam("startTs") Long startTs,
      @Parameter(description = "Maximum number of events to return")
          @DefaultValue("50")
          @Min(1)
          @Max(200)
          @QueryParam("limit")
          int limit) {
    // A listing scoped to one entity returns that entity's change history (old and new field
    // values), so a caller who cannot view the entity must not read it here (issue #18158). This
    // endpoint already degrades to a permission/domain-filtered feed, so a denied target yields an
    // empty page rather than a 403 — matching the domain-only-access contract exercised by
    // ActivityResourceIT.
    if (entityType != null && entityId != null) {
      try {
        authorizeTargetView(
            securityContext, new ResourceContext<>(entityType, entityId, null, Include.ALL));
      } catch (AuthorizationException | EntityNotFoundException denied) {
        return new ResultList<>(List.of(), null, null, 0);
      }
      return activityStreamRepository.listActivityEvents(
          securityContext,
          entityType,
          entityId,
          actorId,
          domainsParam,
          domain,
          days,
          startTs,
          limit);
    }
    return viewableOnly(
        securityContext,
        activityStreamRepository.listActivityEvents(
            securityContext,
            entityType,
            entityId,
            actorId,
            domainsParam,
            domain,
            days,
            startTs,
            limit));
  }

  @GET
  @Path("/entity/{entityType}/{entityId}")
  @Operation(
      operationId = "getEntityActivityById",
      summary = "Get activity for a specific entity by ID",
      description = "Get recent activity events for a specific entity using its UUID.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of activity events for the entity",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEventList.class)))
      })
  public ResultList<ActivityEvent> getEntityActivityById(
      @Context SecurityContext securityContext,
      @Parameter(description = "Entity type", required = true) @PathParam("entityType")
          String entityType,
      @Parameter(description = "Entity ID (UUID)", required = true) @PathParam("entityId")
          UUID entityId,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Number of days to look back")
          @DefaultValue("30")
          @Min(1)
          @Max(90)
          @QueryParam("days")
          int days,
      @Parameter(description = PAGE_START_TS_DESCRIPTION) @QueryParam("startTs") Long startTs,
      @Parameter(description = END_TS_DESCRIPTION) @Min(1) @QueryParam("endTs") Long endTs,
      @Parameter(
              description =
                  "Maximum number of events to return. Pass 0 for a count-only response "
                      + "(empty data array, accurate paging.total).")
          @DefaultValue("50")
          @Min(0)
          @Max(200)
          @QueryParam("limit")
          int limit) {
    authorizeTargetView(
        securityContext, new ResourceContext<>(entityType, entityId, null, Include.ALL));
    return activityStreamRepository.getEntityActivityById(
        securityContext,
        entityType,
        entityId,
        new ActivityPage(domain, days, startTs, endTs, limit));
  }

  @GET
  @Path("/entity/{entityType}/name/{fqn}")
  @Operation(
      operationId = "getEntityActivityByFqn",
      summary = "Get activity for a specific entity by fully qualified name",
      description = "Get recent activity events for a specific entity using its FQN.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of activity events for the entity",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEventList.class)))
      })
  public ResultList<ActivityEvent> getEntityActivityByFqn(
      @Context SecurityContext securityContext,
      @Parameter(description = "Entity type", required = true) @PathParam("entityType")
          String entityType,
      @Parameter(description = "Entity fully qualified name", required = true) @PathParam("fqn")
          String fqn,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Number of days to look back")
          @DefaultValue("30")
          @Min(1)
          @Max(90)
          @QueryParam("days")
          int days,
      @Parameter(description = PAGE_START_TS_DESCRIPTION) @QueryParam("startTs") Long startTs,
      @Parameter(description = END_TS_DESCRIPTION) @Min(1) @QueryParam("endTs") Long endTs,
      @Parameter(
              description =
                  "Maximum number of events to return. Pass 0 for a count-only response "
                      + "(empty data array, accurate paging.total). Frontend tab-badge fetches "
                      + "use this path so first paint isn't blocked on a 100-row list query.")
          @DefaultValue("50")
          @Min(0)
          @Max(200)
          @QueryParam("limit")
          int limit) {
    authorizeTargetView(securityContext, new ResourceContext<>(entityType, null, fqn, Include.ALL));
    return activityStreamRepository.getEntityActivityByFqn(
        securityContext, entityType, fqn, new ActivityPage(domain, days, startTs, endTs, limit));
  }

  @GET
  @Path("/my-feed")
  @Operation(
      operationId = "getMyActivityFeed",
      summary = "Get personalized activity feed for current user",
      description = "Get activity events for entities owned by the current user or their teams.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Personalized activity feed",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEventList.class)))
      })
  public ResultList<ActivityEvent> getMyFeed(
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Compute the feed for this user instead of the caller. Requires ViewBasic on"
                      + " that user.")
          @QueryParam("userId")
          UUID userId,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Number of days to look back")
          @DefaultValue("7")
          @Min(1)
          @Max(30)
          @QueryParam("days")
          int days,
      @Parameter(description = START_TS_DESCRIPTION) @QueryParam("startTs") Long startTs,
      @Parameter(description = "Maximum number of events to return")
          @DefaultValue("50")
          @Min(1)
          @Max(200)
          @QueryParam("limit")
          int limit) {
    return viewableOnly(
        securityContext,
        activityStreamRepository.getMyFeed(
            securityContext,
            feedSubject(securityContext, userId),
            new FeedWindow(domain, days, startTs, limit)));
  }

  @GET
  @Path("/following")
  @Operation(
      operationId = "getFollowingActivityFeed",
      summary = "Get activity feed for entities the current user follows",
      description = "Get activity events for entities the current user follows.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Activity feed for followed entities",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEventList.class)))
      })
  public ResultList<ActivityEvent> getFollowingFeed(
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Compute the feed for this user instead of the caller. Requires ViewBasic on"
                      + " that user.")
          @QueryParam("userId")
          UUID userId,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Number of days to look back")
          @DefaultValue("7")
          @Min(1)
          @Max(30)
          @QueryParam("days")
          int days,
      @Parameter(description = START_TS_DESCRIPTION) @QueryParam("startTs") Long startTs,
      @Parameter(description = "Maximum number of events to return")
          @DefaultValue("50")
          @Min(1)
          @Max(200)
          @QueryParam("limit")
          int limit) {
    return viewableOnly(
        securityContext,
        activityStreamRepository.getFollowingFeed(
            securityContext,
            feedSubject(securityContext, userId),
            new FeedWindow(domain, days, startTs, limit)));
  }

  @GET
  @Path("/mentions")
  @Operation(
      operationId = "getMentionsActivityFeed",
      summary = "Get activity whose replies mention the current user",
      description =
          "Get activity events with a reply that mentions the current user or one of their teams, "
              + "optionally only those about one entity.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Activity feed of mentions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEventList.class)))
      })
  public ResultList<ActivityEvent> getMentionsFeed(
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Compute the feed for this user instead of the caller. Requires ViewBasic on"
                      + " that user.")
          @QueryParam("userId")
          UUID userId,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Only activity about this entity (EntityLink string)")
          @QueryParam("entityLink")
          String entityLink,
      @Parameter(description = "Number of days to look back")
          @DefaultValue("7")
          @Min(1)
          @Max(30)
          @QueryParam("days")
          int days,
      @Parameter(
              description = START_TS_DESCRIPTION + " Compared against when the mention was made.")
          @QueryParam("startTs")
          Long startTs,
      @Parameter(description = "Maximum number of events to return")
          @DefaultValue("50")
          @Min(1)
          @Max(200)
          @QueryParam("limit")
          int limit) {
    if (!nullOrEmpty(entityLink)) {
      authorizeEntityLinkView(securityContext, entityLink);
    }
    return viewableOnly(
        securityContext,
        activityStreamRepository.getMentionsFeed(
            securityContext,
            feedSubject(securityContext, userId),
            entityLink,
            new FeedWindow(domain, days, startTs, limit)));
  }

  @GET
  @Path("/about")
  @Operation(
      operationId = "getActivityByEntityLink",
      summary = "Get activity for a specific entity or field",
      description =
          "Get activity events for a specific entity, column, or field using EntityLink format. "
              + "Example: <#E::table::db.schema.table::columns::col1::description>",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Activity events for the EntityLink",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEventList.class)))
      })
  public ResultList<ActivityEvent> getActivityByEntityLink(
      @Context SecurityContext securityContext,
      @Parameter(description = "EntityLink string", required = true) @QueryParam("entityLink")
          String entityLink,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Number of days to look back")
          @DefaultValue("30")
          @Min(1)
          @Max(90)
          @QueryParam("days")
          int days,
      @Parameter(description = "Maximum number of events to return")
          @DefaultValue("50")
          @Min(1)
          @Max(200)
          @QueryParam("limit")
          int limit) {
    authorizeEntityLinkView(securityContext, entityLink);
    return viewableOnly(
        securityContext,
        activityStreamRepository.getActivityByEntityLink(
            securityContext, entityLink, domain, days, limit));
  }

  @GET
  @Path("/user/{userId}")
  @Operation(
      operationId = "getUserActivity",
      summary = "Get activity by a specific user",
      description = "Get recent activity events performed by a specific user.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of activity events by the user",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEventList.class)))
      })
  public ResultList<ActivityEvent> getUserActivity(
      @Context SecurityContext securityContext,
      @Parameter(description = "User ID", required = true) @PathParam("userId") UUID userId,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Number of days to look back")
          @DefaultValue("30")
          @Min(1)
          @Max(90)
          @QueryParam("days")
          int days,
      @Parameter(description = PAGE_START_TS_DESCRIPTION) @QueryParam("startTs") Long startTs,
      @Parameter(description = END_TS_DESCRIPTION) @Min(1) @QueryParam("endTs") Long endTs,
      @Parameter(description = "Maximum number of events to return")
          @DefaultValue("50")
          @Min(1)
          @Max(200)
          @QueryParam("limit")
          int limit) {
    return viewableOnly(
        securityContext,
        activityStreamRepository.getUserActivity(
            securityContext, userId, new ActivityPage(domain, days, startTs, endTs, limit)));
  }

  @GET
  @Path("/count")
  @Operation(
      operationId = "getActivityCount",
      summary = "Get activity event count",
      description = "Get the count of activity events in a time period.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Count of activity events",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Integer.class)))
      })
  public int getActivityCount(
      @Context SecurityContext securityContext,
      @Parameter(description = "Filter by domain FQN") @QueryParam("domain") String domain,
      @Parameter(description = "Number of days to look back")
          @DefaultValue("7")
          @Min(1)
          @Max(30)
          @QueryParam("days")
          int days) {
    return activityStreamRepository.getActivityCount(securityContext, domain, days);
  }

  @PUT
  @Path("/{id}/reaction/{reactionType}")
  @Operation(
      operationId = "addReactionToActivity",
      summary = "Add a reaction to an activity event",
      description = "Add a reaction (emoji) to an activity event.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Activity event with updated reactions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEvent.class))),
        @ApiResponse(responseCode = "404", description = "Activity event not found")
      })
  public ActivityEvent addReaction(
      @Context SecurityContext securityContext,
      @Parameter(description = "Activity event ID", required = true) @PathParam("id") UUID id,
      @Parameter(description = "Reaction type to add", required = true) @PathParam("reactionType")
          ReactionType reactionType) {
    return activityStreamRepository.addReaction(securityContext, authorizer, id, reactionType);
  }

  @DELETE
  @Path("/{id}/reaction/{reactionType}")
  @Operation(
      operationId = "removeReactionFromActivity",
      summary = "Remove a reaction from an activity event",
      description = "Remove a reaction (emoji) from an activity event.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Activity event with updated reactions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEvent.class))),
        @ApiResponse(responseCode = "404", description = "Activity event not found")
      })
  public ActivityEvent removeReaction(
      @Context SecurityContext securityContext,
      @Parameter(description = "Activity event ID", required = true) @PathParam("id") UUID id,
      @Parameter(description = "Reaction type to remove", required = true)
          @PathParam("reactionType")
          ReactionType reactionType) {
    return activityStreamRepository.removeReaction(securityContext, authorizer, id, reactionType);
  }

  @jakarta.ws.rs.POST
  @Path("/test-insert")
  @Consumes(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "insertActivityEventForTesting",
      summary = "Insert an activity event (for testing only)",
      description = "This endpoint is for integration tests to create activity events directly.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Created activity event",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ActivityEvent.class)))
      })
  public ActivityEvent insertForTesting(
      @Context SecurityContext securityContext, ActivityEvent event) {
    return activityStreamRepository.insertForTesting(securityContext, authorizer, event);
  }

  /** Schema class for OpenAPI documentation. */
  private static class ActivityEventList extends ResultList<ActivityEvent> {
    public ActivityEventList() {
      super();
    }
  }
}
