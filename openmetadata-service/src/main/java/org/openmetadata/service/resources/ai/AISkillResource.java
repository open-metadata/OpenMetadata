package org.openmetadata.service.resources.ai;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonPatch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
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
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.AISkillRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;

@Path("/v1/aiSkills")
@Tag(name = "AI Skills", description = "Catalog reusable agent instructions and supporting files.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "aiSkills")
public class AISkillResource extends EntityResource<AISkill, AISkillRepository> {
  public static final String COLLECTION_PATH = "/v1/aiSkills/";
  private final AISkillMapper mapper = new AISkillMapper();

  public AISkillResource(Authorizer authorizer, Limits limits) {
    super(Entity.AI_SKILL, authorizer, limits);
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    addViewOperation(
        String.join(",", AISkillVisibility.INSTRUCTIONS, AISkillVisibility.FILES),
        MetadataOperation.VIEW_ALL);
    addViewOperation(
        String.join(
            ",",
            AISkillVisibility.USED_BY_AGENTS,
            AISkillVisibility.DATA_SOURCES,
            "trigger",
            "runtime",
            "allowedTools",
            "source"),
        MetadataOperation.VIEW_BASIC);
    return List.of();
  }

  @Override
  protected List<ReferenceListField<AISkill>> viewFilteredReferenceFields() {
    return AISkillVisibility.REFERENCE_FIELDS;
  }

  @Override
  protected Optional<UnaryOperator<AISkill>> snapshotRedaction(SecurityContext caller) {
    return Optional.of(skill -> AISkillVisibility.visibleCopy(skill, viewPermissionFilter, caller));
  }

  private Response visibleResponse(SecurityContext caller, Response response) {
    return withRedactedEntity(
        response, skill -> AISkillVisibility.visibleCopy(skill, viewPermissionFilter, caller));
  }

  @GET
  @Operation(operationId = "listAISkills", summary = "List AI skills")
  public ResultList<AISkill> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @QueryParam("fields") String fields,
      @QueryParam("limit") @DefaultValue("10") @Min(0) @Max(1000000) int limit,
      @QueryParam("before") String before,
      @QueryParam("after") String after,
      @QueryParam("include") @DefaultValue("non-deleted") Include include,
      @QueryParam("entityStatus") String entityStatus) {
    final ListFilter filter = new ListFilter(include);
    if (entityStatus != null) {
      filter.addQueryParam(Entity.FIELD_ENTITY_STATUS, entityStatus);
    }
    final var page = listInternal(uriInfo, securityContext, fields, filter, limit, before, after);
    AISkillVisibility.redactRead(page.getData(), viewPermissionFilter, securityContext);
    return page;
  }

  @GET
  @Path("/{id}")
  @Operation(operationId = "getAISkillByID", summary = "Get an AI skill by ID")
  public AISkill get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("fields") String fields,
      @QueryParam("include") @DefaultValue("non-deleted") Include include,
      @QueryParam("includeRelations") String includeRelations) {
    final AISkill skill =
        getInternal(uriInfo, securityContext, id, fields, include, includeRelations);
    AISkillVisibility.redactRead(List.of(skill), viewPermissionFilter, securityContext);
    return skill;
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(operationId = "getAISkillByFQN", summary = "Get an AI skill by fully qualified name")
  public AISkill getByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("fqn") String fqn,
      @QueryParam("fields") String fields,
      @QueryParam("include") @DefaultValue("non-deleted") Include include,
      @QueryParam("includeRelations") String includeRelations) {
    final AISkill skill =
        getByNameInternal(uriInfo, securityContext, fqn, fields, include, includeRelations);
    AISkillVisibility.redactRead(List.of(skill), viewPermissionFilter, securityContext);
    return skill;
  }

  @POST
  @Operation(
      operationId = "createAISkill",
      summary = "Create an AI skill",
      responses = {
        @ApiResponse(
            responseCode = "201",
            description = "Created skill",
            content = @Content(schema = @Schema(implementation = AISkill.class)))
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateAISkill request) {
    return visibleResponse(
        securityContext,
        create(
            uriInfo,
            securityContext,
            mapper.createToEntity(request, securityContext.getUserPrincipal().getName())));
  }

  @PUT
  @Operation(operationId = "createOrUpdateAISkill", summary = "Create or update an AI skill")
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateAISkill request) {
    return visibleResponse(
        securityContext,
        createOrUpdate(
            uriInfo,
            securityContext,
            mapper.createToEntity(request, securityContext.getUserPrincipal().getName())));
  }

  @PATCH
  @Path("/{id}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(operationId = "patchAISkill", summary = "Update an AI skill by ID")
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      JsonPatch patch) {
    return visibleResponse(securityContext, patchInternal(uriInfo, securityContext, id, patch));
  }

  @PATCH
  @Path("/name/{fqn}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(
      operationId = "patchAISkillByFQN",
      summary = "Update an AI skill by fully qualified name")
  public Response patchByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("fqn") String fqn,
      JsonPatch patch) {
    return visibleResponse(securityContext, patchInternal(uriInfo, securityContext, fqn, patch));
  }

  @GET
  @Path("/{id}/published")
  @Operation(operationId = "getPublishedAISkill", summary = "Get the last approved skill package")
  public AISkill getPublished(@Context SecurityContext securityContext, @PathParam("id") UUID id) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.AI_SKILL, MetadataOperation.VIEW_ALL),
        getResourceContextById(id));
    return repository.getPublishedSkill(id);
  }

  @GET
  @Path("/{id}/versions")
  @Operation(operationId = "listAISkillVersions", summary = "List AI skill versions")
  public EntityHistory listVersions(
      @Context SecurityContext securityContext, @PathParam("id") UUID id) {
    return listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(operationId = "getAISkillVersion", summary = "Get an AI skill version")
  public AISkill getVersion(
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @PathParam("version") String version) {
    return getVersionInternal(securityContext, id, version);
  }

  @DELETE
  @Path("/{id}")
  @Operation(operationId = "deleteAISkill", summary = "Delete an AI skill by ID")
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @QueryParam("hardDelete") @DefaultValue("false") boolean hardDelete) {
    return visibleResponse(
        securityContext, delete(uriInfo, securityContext, id, false, hardDelete));
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteAISkillByFQN",
      summary = "Delete an AI skill by fully qualified name")
  public Response deleteByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("fqn") String fqn,
      @QueryParam("hardDelete") @DefaultValue("false") boolean hardDelete) {
    return visibleResponse(
        securityContext, deleteByName(uriInfo, securityContext, fqn, false, hardDelete));
  }

  @PUT
  @Path("/restore")
  @Operation(operationId = "restoreAISkill", summary = "Restore a soft-deleted AI skill")
  public Response restore(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity request) {
    return visibleResponse(
        securityContext, restoreEntity(uriInfo, securityContext, request.getId()));
  }

  @PUT
  @Path("/{id}/followers")
  @Operation(operationId = "addAISkillFollower", summary = "Follow an AI skill")
  public Response addFollower(
      @Context SecurityContext securityContext, @PathParam("id") UUID id, UUID userId) {
    return visibleResponse(securityContext, addFollowerInternal(securityContext, id, userId));
  }

  @DELETE
  @Path("/{id}/followers/{userId}")
  @Operation(operationId = "deleteAISkillFollower", summary = "Unfollow an AI skill")
  public Response deleteFollower(
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @PathParam("userId") UUID userId) {
    return visibleResponse(securityContext, deleteFollowerInternal(securityContext, id, userId));
  }

  @PUT
  @Path("/{id}/vote")
  @Operation(
      operationId = "updateVoteForAISkill",
      summary = "Update the caller's vote on an AI skill")
  public Response updateVote(
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @Valid VoteRequest request) {
    return visibleResponse(securityContext, updateVoteInternal(securityContext, id, request));
  }
}
