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

package org.openmetadata.service.resources.authoring;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.Consumes;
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
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.api.feed.CreateInlineReview;
import org.openmetadata.schema.api.feed.CreateInlineReviewReply;
import org.openmetadata.schema.api.feed.DecideInlineReviews;
import org.openmetadata.schema.api.feed.InlineReviewDecision;
import org.openmetadata.schema.api.feed.OpenReviewCount;
import org.openmetadata.schema.api.feed.ReviewAgent;
import org.openmetadata.schema.entity.feed.InlineReview;
import org.openmetadata.schema.entity.feed.InlineReviewKind;
import org.openmetadata.service.Entity;
import org.openmetadata.service.authoring.AgentEditor;
import org.openmetadata.service.authoring.AuthoringAccess;
import org.openmetadata.service.authoring.ContentDraftService;
import org.openmetadata.service.authoring.InlineReviewService;
import org.openmetadata.service.authoring.Reviewer;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.llm.LLMClientHolder;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;

@Path("/v1/inlineReviews")
@Tag(
    name = "Inline Reviews",
    description =
        "Comments on, and suggested changes to, the text of an entity. Articles (`page`) have them.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "inlineReviews")
public class InlineReviewResource {
  private static final String ENTITY_PATH = "/{entityType}/{entityId}";
  private static final int MAX_LISTED = 1000;
  private static final int MAX_COUNTED = 100;
  private static final String DEFAULT_LISTED = "500";

  private final AuthoringAccess access;
  private final InlineReviewService reviews;

  public InlineReviewResource(Authorizer authorizer) {
    CollectionDAO daoCollection = Entity.getCollectionDAO();
    Clock clock = Clock.systemUTC();
    this.access = new AuthoringAccess(authorizer);
    this.reviews =
        new InlineReviewService(
            daoCollection, new ContentDraftService(daoCollection, clock), clock);
  }

  @GET
  @Path(ENTITY_PATH)
  @Operation(
      operationId = "listInlineReviews",
      summary = "List comments and suggestions",
      description =
          "Open ones first, then the latest decided ones. One about words that only the draft has"
              + " is left out for a caller who cannot edit the text.")
  public List<InlineReview> list(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId,
      @Parameter(description = "Most items to return")
          @QueryParam("limit")
          @DefaultValue(DEFAULT_LISTED)
          @Min(1)
          @Max(MAX_LISTED)
          int limit) {
    var reader = access.requireReader(securityContext, entityType, entityId);
    return reviews.list(entityType, entityId, limit, reader);
  }

  @POST
  @Path(ENTITY_PATH)
  @Operation(
      operationId = "createInlineReview",
      summary = "Comment or suggest a change",
      description =
          "Needs `Comment` for a comment and `Suggest` for a suggestion, besides being able to read"
              + " the entity. `CollaborateAll` gives both. Agents can have them too.")
  public Response create(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId,
      @Valid CreateInlineReview request) {
    var author =
        request.getKind() == InlineReviewKind.SUGGESTION
            ? access.requireSuggester(securityContext, entityType, entityId)
            : access.requireCommenter(securityContext, entityType, entityId);
    InlineReview review = reviews.create(entityType, entityId, request, author);
    return Response.status(Response.Status.CREATED).entity(review).build();
  }

  @POST
  @Path(ENTITY_PATH + "/{reviewId}/replies")
  @Operation(
      operationId = "replyToInlineReview",
      summary = "Reply to a comment or suggestion",
      description = "Needs `Comment`.")
  public InlineReview reply(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId,
      @PathParam("reviewId") UUID reviewId,
      @Valid CreateInlineReviewReply request) {
    var author = access.requireCommenter(securityContext, entityType, entityId);
    return reviews.reply(entityType, entityId, reviewId, request.getMessage(), author);
  }

  @GET
  @Path("/{entityType}/openCounts")
  @Operation(
      operationId = "countOpenInlineReviews",
      summary = "Count open comments and suggestions",
      description =
          "For a list of entities. One with nothing open, or that the caller cannot read, is left"
              + " out.")
  public List<OpenReviewCount> countOpen(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @Parameter(description = "The entities to count for")
          @QueryParam("entityId")
          @Size(max = MAX_COUNTED)
          List<UUID> entityIds) {
    return reviews.countOpen(
        entityType,
        access.readable(securityContext, entityType, entityIds),
        id -> access.isEditor(securityContext, entityType, id));
  }

  @GET
  @Path("/agent")
  @Operation(
      operationId = "getReviewAgent",
      summary = "Get the agent that answers comments",
      description = "Unavailable while no AI model is configured.")
  public ReviewAgent getAgent() {
    boolean isAvailable = LLMClientHolder.isEnabled();
    return new ReviewAgent()
        .withAvailable(isAvailable)
        .withAgent(isAvailable ? Reviewer.agentReference() : null);
  }

  @POST
  @Path(ENTITY_PATH + "/{reviewId}/agentSuggestion")
  @Operation(
      operationId = "askAgentForSuggestion",
      summary = "Give your comment to the agent",
      description =
          "The agent reads the comment as a request. It answers a comment on words with a suggested"
              + " change to them, and one on the whole text with up to 10 comments and suggestions."
              + " It never changes the text. Needs `Comment` and `Suggest`.")
  public Response askAgent(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId,
      @PathParam("reviewId") UUID reviewId) {
    var asker = access.requireAgentAsker(securityContext, entityType, entityId);
    List<InlineReview> answers =
        reviews.answerAsAgent(entityType, entityId, reviewId, asker, AgentEditor.configured());
    return Response.status(Response.Status.CREATED).entity(answers).build();
  }

  @PUT
  @Path(ENTITY_PATH + "/decisions")
  @Operation(
      operationId = "decideInlineReviews",
      summary = "Resolve, accept, reject or reopen",
      description =
          "Suggestions are decided only by an owner of the entity, or a member of a team that owns"
              + " it, who can edit the text; never by an agent. Comments are resolved by people who"
              + " can edit the text and by their author. Refused with 409 when one was decided"
              + " already, and with 412 when the text to save was changed by someone else.")
  public InlineReviewDecision decide(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId,
      @Valid DecideInlineReviews request) {
    var decider = access.requireReader(securityContext, entityType, entityId);
    return reviews.decide(entityType, entityId, request, decider);
  }
}
