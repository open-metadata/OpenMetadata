package org.openmetadata.service.resources.businessprocesses;

import static org.openmetadata.common.utils.CommonUtil.listOf;

import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonPatch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.data.BusinessProcessDraft;
import org.openmetadata.schema.api.data.BusinessProcessLinkChange;
import org.openmetadata.schema.api.data.BusinessProcessLinks;
import org.openmetadata.schema.api.data.BusinessProcessUsage;
import org.openmetadata.schema.api.data.BusinessProcessUsageList;
import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.businessprocess.BpmnDocumentReader;
import org.openmetadata.service.businessprocess.ElementLinks;
import org.openmetadata.service.businessprocess.ElementLinks.Scope;
import org.openmetadata.service.config.web.ContentTypeOptionsHeaderFactory;
import org.openmetadata.service.config.web.CspHeaderFactory;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.BusinessProcessLifecycle.DraftLinks;
import org.openmetadata.service.jdbi3.BusinessProcessLifecycle.Publication;
import org.openmetadata.service.jdbi3.BusinessProcessRepository;
import org.openmetadata.service.jdbi3.BusinessProcessRepository.PublishedDocument;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.resources.drive.ContextFileUploadSupport;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

@Path("/v1/businessProcesses")
@Tag(
    name = "Business Processes",
    description =
        "A `Business Process` is a BPMN 2.0 business process diagram whose elements link to data assets, teams and users.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "businessProcesses")
public class BusinessProcessResource
    extends EntityResource<BusinessProcess, BusinessProcessRepository> {
  public static final String COLLECTION_PATH = "/v1/businessProcesses/";
  private final BusinessProcessMapper mapper = new BusinessProcessMapper();
  static final String FIELDS =
      "owners,followers,tags,extension,domains,dataProducts,votes,document,draft,publicationStatus";
  private static final String DOCUMENT_STATE_FIELDS = "document,draft,publicationStatus";
  private static final String BPMN_FILE_EXTENSION = ".bpmn";
  private static final Pattern WEAK_PREFIX_AND_QUOTES = Pattern.compile("^W/|\"");
  private static final String NO_SNIFF = "nosniff";
  private static final String SANDBOX = "sandbox";
  private static final int MEBIBYTE = 1024 * 1024;

  public BusinessProcessResource(Authorizer authorizer, Limits limits) {
    super(Entity.BUSINESS_PROCESS, authorizer, limits);
    addViewOperation(DOCUMENT_STATE_FIELDS, MetadataOperation.VIEW_BASIC);
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    return listOf(MetadataOperation.EDIT_LINEAGE);
  }

  public static class BusinessProcessList extends ResultList<BusinessProcess> {
    /* Required for serde */
  }

  @GET
  @Valid
  @Operation(
      operationId = "listBusinessProcesses",
      summary = "List business processes",
      description =
          "Get a list of business processes. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of models",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcessList.class)))
      })
  public ResultList<BusinessProcess> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(description = "Limit the number models returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(
              description = "Returns list of models before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of models after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "`true` lists the business processes that have a published document, with or "
                      + "without unpublished changes. `false` lists the ones never published.",
              schema = @Schema(type = "boolean"))
          @QueryParam("published")
          Boolean published) {
    ListFilter filter = new ListFilter(include);
    if (published != null) {
      filter.addQueryParam(ListFilter.BUSINESS_PROCESS_PUBLISHED, published.toString());
    }
    ResultList<BusinessProcess> processes =
        super.listInternal(
            uriInfo, securityContext, fieldsParam, filter, limitParam, before, after);
    processes.getData().forEach(process -> withDraftForEditors(securityContext, process));
    return processes;
  }

  @GET
  @Path("/{id}")
  @Operation(
      operationId = "getBusinessProcessByID",
      summary = "Get a business process by Id",
      description = "Get a business process by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The model",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcess.class))),
        @ApiResponse(responseCode = "404", description = "Model for instance {id} is not found")
      })
  public BusinessProcess get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "Per-relation include control. Format: field:value,field2:value2. "
                      + "Example: owners:non-deleted,followers:all. "
                      + "Valid values: all, deleted, non-deleted. "
                      + "If not specified for a field, uses the entity's include value.",
              schema = @Schema(type = "string", example = "owners:non-deleted,followers:all"))
          @QueryParam("includeRelations")
          String includeRelations) {
    return withDraftForEditors(
        securityContext,
        getInternal(uriInfo, securityContext, id, fieldsParam, include, includeRelations));
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(
      operationId = "getBusinessProcessByFQN",
      summary = "Get a business process by fully qualified name",
      description = "Get a business process by fully qualified name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The model",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcess.class))),
        @ApiResponse(responseCode = "404", description = "Model for instance {fqn} is not found")
      })
  public BusinessProcess getByName(
      @Context UriInfo uriInfo,
      @Parameter(
              description = "Fully qualified name of Business Process",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "Per-relation include control. Format: field:value,field2:value2. "
                      + "Example: owners:non-deleted,followers:all. "
                      + "Valid values: all, deleted, non-deleted. "
                      + "If not specified for a field, uses the entity's include value.",
              schema = @Schema(type = "string", example = "owners:non-deleted,followers:all"))
          @QueryParam("includeRelations")
          String includeRelations) {
    return withDraftForEditors(
        securityContext,
        getByNameInternal(uriInfo, securityContext, fqn, fieldsParam, include, includeRelations));
  }

  @POST
  @Operation(
      operationId = "createBusinessProcess",
      summary = "Create a business process",
      description = "Create a new business process.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Business Process",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcess.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateBusinessProcess create) {
    BusinessProcess businessProcess =
        mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, businessProcess);
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchBusinessProcess",
      summary = "Update a business process",
      description = "Update an existing business process using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    return patchInternal(uriInfo, securityContext, id, patch);
  }

  @PATCH
  @Path("/name/{fqn}")
  @Operation(
      operationId = "patchBusinessProcess",
      summary = "Update a business process by name.",
      description = "Update an existing business process using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the Business Process", schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    return patchInternal(uriInfo, securityContext, fqn, patch);
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateBusinessProcess",
      summary = "Create or update a business process",
      description =
          "Create a new business process, if it does not exist or update an existing model.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The model",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcess.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateBusinessProcess create) {
    BusinessProcess businessProcess =
        mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, businessProcess);
  }

  @PUT
  @Path("/{id}/followers")
  @Operation(
      operationId = "addFollower",
      summary = "Add a follower",
      description = "Add a user identified by `userId` as follower of this model",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
        @ApiResponse(responseCode = "404", description = "model for instance {id} is not found")
      })
  public Response addFollower(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user to be added as follower",
              schema = @Schema(type = "UUID"))
          UUID userId) {
    return addFollowerInternal(securityContext, id, userId);
  }

  @DELETE
  @Path("/{id}/followers/{userId}")
  @Operation(
      operationId = "deleteFollower",
      summary = "Remove a follower",
      description = "Remove the user identified `userId` as a follower of the model.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
      })
  public Response deleteFollower(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user being removed as follower",
              schema = @Schema(type = "UUID"))
          @PathParam("userId")
          UUID userId) {
    return deleteFollowerInternal(securityContext, id, userId);
  }

  @PUT
  @Path("/{id}/vote")
  @Operation(
      operationId = "updateVoteForBusinessProcess",
      summary = "Update vote for a business process",
      description = "Update vote for a business process",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
        @ApiResponse(responseCode = "404", description = "model for instance {id} is not found")
      })
  public Response updateVote(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Valid VoteRequest request) {
    return updateVoteInternal(securityContext, id, request);
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllBusinessProcessVersion",
      summary = "List business process versions",
      description = "Get a list of all the versions of a Business Process identified by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Business Process versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificBusinessProcessVersion",
      summary = "Get a version of the business process",
      description = "Get a version of the business process by given `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "BusinessProcess",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcess.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Business Process for instance {id} and version {version} is not found")
      })
  public BusinessProcess getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Business Process version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteBusinessProcess",
      summary = "Delete a business process by Id",
      description = "Delete a business process by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "model for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return delete(uriInfo, securityContext, id, false, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteBusinessProcessByFQN",
      summary = "Delete a business process by fully qualified name",
      description = "Delete a business process by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "model for instance {fqn} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(description = "Name of the Business Process", schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    return deleteByName(uriInfo, securityContext, fqn, false, hardDelete);
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteAsyncBusinessProcess",
      summary = "Delete a business process asynchronously by Id",
      description = "Delete a business process by `Id` asynchronously.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "model for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return deleteByIdAsync(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restoreBusinessProcess",
      summary = "Restore a soft deleted business process",
      description = "Restore a soft deleted Business Process.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the BusinessProcess ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcess.class)))
      })
  public Response restoreBusinessProcess(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }

  // A business process can be named "draft", "links" or "document". The id of these three paths
  // is a UUID, so that /name/{fqn} still reaches a business process that has such a name.
  @GET
  @Path("/{id:[0-9a-fA-F\\-]{36}}/draft")
  @Operation(
      operationId = "getBusinessProcessDraft",
      summary = "Get the draft of a business process",
      description =
          "The working draft with its validation issues and its XML. Needs EditAll. A business "
              + "process that was published and has no saved draft answers with its published "
              + "document.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The draft",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcessDraft.class))),
        @ApiResponse(responseCode = "404", description = "The business process has no draft")
      })
  public BusinessProcessDraft getDraft(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    authorize(securityContext, id, MetadataOperation.EDIT_ALL);
    return repository.getLifecycle().draft(id);
  }

  @PUT
  @Path("/{id:[0-9a-fA-F\\-]{36}}/draft")
  @Consumes({MediaType.APPLICATION_XML, MediaType.TEXT_XML, MediaType.APPLICATION_OCTET_STREAM})
  @Operation(
      operationId = "saveBusinessProcessDraft",
      summary = "Save the draft of a business process",
      description =
          "Stores the body, a BPMN 2.0 document of at most 5 MiB, as the working draft. Needs "
              + "EditAll. The business process keeps its version. `If-Match` carries the sha256 of "
              + "the draft the save replaces.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The saved draft with its validation issues",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcessDraft.class))),
        @ApiResponse(responseCode = "400", description = "The body is not a readable BPMN model"),
        @ApiResponse(responseCode = "412", description = "`If-Match` names another draft"),
        @ApiResponse(responseCode = "413", description = "The body is larger than 5 MiB"),
        @ApiResponse(responseCode = "428", description = "A draft exists and `If-Match` is missing")
      })
  public BusinessProcessDraft saveDraft(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(description = "sha256 of the draft the save replaces")
          @HeaderParam(HttpHeaders.IF_MATCH)
          String ifMatch,
      @RequestBody(description = "The BPMN 2.0 document", required = true) InputStream body)
      throws IOException {
    authorize(securityContext, id, MetadataOperation.EDIT_ALL);
    return repository
        .getLifecycle()
        .saveDraft(id, readDocument(body), sha256(ifMatch), userName(securityContext));
  }

  @PUT
  @Path("/{id}/publish")
  @Operation(
      operationId = "publishBusinessProcess",
      summary = "Publish the draft of a business process",
      description =
          "Makes the draft and its links what viewers, agents and asset pages see, as one new "
              + "version of the business process. Only an admin, an owner of the business process, "
              + "a member of a team that owns it, or an owner of one of its domains can publish. "
              + "`If-Match` carries the sha256 of the draft. `linksRevision`, when sent, is the "
              + "revision of the draft's links the caller saw. A draft with validation errors is "
              + "refused, and a draft that is already public changes nothing.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The business process",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcess.class))),
        @ApiResponse(responseCode = "400", description = "The draft has validation errors"),
        @ApiResponse(responseCode = "403", description = "The caller may not publish"),
        @ApiResponse(
            responseCode = "412",
            description =
                "`If-Match` names another draft, or the draft's links changed after `linksRevision`"),
        @ApiResponse(responseCode = "428", description = "`If-Match` is missing")
      })
  public Response publish(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(description = "sha256 of the draft to publish") @HeaderParam(HttpHeaders.IF_MATCH)
          String ifMatch,
      @Parameter(
              description =
                  "The `linksRevision` of the draft's links the caller saw. When it is sent and the "
                      + "links have changed since, nothing is published and the answer is 412.")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @QueryParam("linksRevision")
          Integer linksRevision) {
    ResourceContext<BusinessProcess> process = getResourceContextById(id);
    authorizer.authorize(
        securityContext, new OperationContext(entityType, MetadataOperation.VIEW_BASIC), process);
    BusinessProcessAccess.requirePublisher(securityContext, process);
    Publication publication =
        new Publication(
            uriInfo,
            id,
            sha256(ifMatch),
            linksRevision,
            userName(securityContext),
            ImpersonationContext.getImpersonatedBy());
    return repository.getLifecycle().publish(publication).toResponse();
  }

  @GET
  @Path("/{id:[0-9a-fA-F\\-]{36}}/document")
  @Produces(MediaType.APPLICATION_XML)
  @Operation(
      operationId = "getBusinessProcessDocument",
      summary = "Get the published BPMN document of a business process",
      description =
          "The bytes of the published BPMN 2.0 document, or of the document a version of the "
              + "business process had. The `ETag` is the sha256 of the bytes.",
      responses = {
        @ApiResponse(responseCode = "200", description = "The document"),
        @ApiResponse(responseCode = "404", description = "Nothing was published")
      })
  public Response getDocument(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Business Process version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @QueryParam("version")
          String version) {
    authorize(securityContext, id, MetadataOperation.VIEW_BASIC);
    BusinessProcess process = repository.find(id, Include.ALL);
    PublishedDocument document =
        repository
            .document(id, version)
            .orElseThrow(
                () ->
                    EntityNotFoundException.byMessage(
                        "Business process '%s' has no published document"
                            .formatted(process.getFullyQualifiedName())));
    return Response.ok(document.bytes())
        .tag(document.sha256())
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContextFileUploadSupport.buildContentDisposition(
                process.getName() + BPMN_FILE_EXTENSION))
        .header(ContentTypeOptionsHeaderFactory.CONTENT_TYPE_OPTIONS_HEADER, NO_SNIFF)
        .header(CspHeaderFactory.CSP_HEADER, SANDBOX)
        .build();
  }

  @GET
  @Path("/{id:[0-9a-fA-F\\-]{36}}/links")
  @Operation(
      operationId = "getBusinessProcessLinks",
      summary = "Get the links of a business process",
      description =
          "Links from the elements of the diagram to catalog entities. A link to an entity the "
              + "caller may not view is only counted against its element. The links of the draft "
              + "carry the `linksRevision` a publish can name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The links",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcessLinks.class)))
      })
  public BusinessProcessLinks getLinks(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description =
                  "`published` for the links viewers see, `draft` for the links of the draft, "
                      + "which needs EditAll",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"published", "draft"}))
          @QueryParam("scope")
          @DefaultValue("published")
          String scopeParam) {
    Scope scope = Scope.of(scopeParam);
    authorize(
        securityContext,
        id,
        scope == Scope.DRAFT ? MetadataOperation.EDIT_ALL : MetadataOperation.VIEW_BASIC);
    if (scope == Scope.PUBLISHED) {
      return shown(securityContext, repository.getLifecycle().links(id, scope));
    }
    return shown(securityContext, repository.getLifecycle().draftLinks(id));
  }

  @PATCH
  @Path("/{id:[0-9a-fA-F\\-]{36}}/links")
  @Operation(
      operationId = "changeBusinessProcessLinks",
      summary = "Add and remove links in the draft of a business process",
      description =
          "Changes the links of the draft and returns them with the draft's `linksRevision`, "
              + "which counts one more for a change that changes a link. Needs EditAll on the "
              + "business process and EditLineage on every entity named. A change adds and removes "
              + "at most 1000 links in total; send a larger edit as several changes. The links "
              + "become public with the next publish.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The links of the draft",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcessLinks.class))),
        @ApiResponse(
            responseCode = "400",
            description =
                "No draft, an unknown element, an entity type the element cannot use, or more than "
                    + "1000 links in one change"),
        @ApiResponse(responseCode = "404", description = "A linked entity does not exist")
      })
  public BusinessProcessLinks changeLinks(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Business Process", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @NotNull @Valid BusinessProcessLinkChange change) {
    authorize(securityContext, id, MetadataOperation.EDIT_ALL);
    BusinessProcessAccess.requireEditLineage(authorizer, securityContext, change);
    return shown(
        securityContext,
        repository.getLifecycle().changeLinks(id, change, userName(securityContext)));
  }

  @GET
  @Path("/linkedTo/{entityType}/{id}")
  @Operation(
      operationId = "listBusinessProcessesLinkedTo",
      summary = "List the business processes that use an entity",
      description =
          "The business processes whose published links point at the entity and that the "
              + "caller may view, sorted by name, with the steps that use it.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The business processes",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BusinessProcessUsageList.class)))
      })
  public BusinessProcessUsageList getLinkedTo(
      @Context SecurityContext securityContext,
      @Parameter(description = "Type of the linked entity", schema = @Schema(type = "string"))
          @PathParam("entityType")
          String linkedType,
      @Parameter(description = "Id of the linked entity", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID linkedId,
      @Parameter(description = "Limit the number of business processes returned (default = 25)")
          @DefaultValue("25")
          @Min(value = 1, message = "must be greater than or equal to 1")
          @Max(value = 1000, message = "must be less than or equal to 1000")
          @QueryParam("limit")
          int limit) {
    authorizer.authorize(
        securityContext,
        new OperationContext(linkedType, MetadataOperation.VIEW_BASIC),
        new ResourceContext<>(linkedType, linkedId, null));
    List<BusinessProcessUsage> usages =
        repository.usages(Entity.getEntityReferenceById(linkedType, linkedId, Include.ALL));
    Set<UUID> hidden =
        viewPermissionFilter.hiddenIds(
            securityContext,
            usages.stream().map(BusinessProcessUsage::getBusinessProcess).toList());
    return ElementLinks.shownUsages(usages, hidden, limit);
  }

  /**
   * The draft summary names who saved it and how many steps it has, which a viewer is not shown
   * (ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall).
   * It is left out, not refused, so a viewer can still ask for it among other fields.
   */
  private BusinessProcess withDraftForEditors(
      SecurityContext securityContext, BusinessProcess process) {
    boolean mayReadDraft =
        process.getDraft() == null
            || viewPermissionFilter.isPermitted(
                securityContext,
                entityType,
                List.of(MetadataOperation.EDIT_ALL),
                getResourceContextById(process.getId()));
    return mayReadDraft ? process : process.withDraft(null);
  }

  private void authorize(SecurityContext securityContext, UUID id, MetadataOperation operation) {
    authorizer.authorize(
        securityContext, new OperationContext(entityType, operation), getResourceContextById(id));
  }

  private BusinessProcessLinks shown(SecurityContext securityContext, DraftLinks draft) {
    return shown(securityContext, draft.links()).withLinksRevision(draft.revision());
  }

  private BusinessProcessLinks shown(
      SecurityContext securityContext, List<BusinessProcessElementLink> links) {
    Set<UUID> hidden =
        viewPermissionFilter.hiddenIds(
            securityContext, links.stream().map(BusinessProcessElementLink::getEntity).toList());
    return ElementLinks.shown(links, hidden);
  }

  private static String userName(SecurityContext securityContext) {
    return securityContext.getUserPrincipal().getName();
  }

  /** Reads one byte past the limit at most, so an oversized upload is refused without buffering it. */
  private static byte[] readDocument(InputStream body) throws IOException {
    byte[] bytes = body.readNBytes(BpmnDocumentReader.MAX_BYTES + 1);
    if (bytes.length > BpmnDocumentReader.MAX_BYTES) {
      throw new ClientErrorException(
          "A BPMN document can be at most %d MiB"
              .formatted(BpmnDocumentReader.MAX_BYTES / MEBIBYTE),
          Response.Status.REQUEST_ENTITY_TOO_LARGE);
    }
    return bytes;
  }

  /** The sha256 an If-Match header names: an entity tag without its weak prefix and quotes. */
  private static String sha256(String ifMatch) {
    return ifMatch == null ? null : WEAK_PREFIX_AND_QUOTES.matcher(ifMatch.strip()).replaceAll("");
  }
}
