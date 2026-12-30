package org.openmetadata.service.resources.automations;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.Entity.FIELD_OWNERS;

import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Hidden;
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
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ServiceConnectionEntityInterface;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.automations.CreateWorkflow;
import org.openmetadata.schema.entity.automations.QueryRunnerRequest;
import org.openmetadata.schema.entity.automations.TestServiceConnectionRequest;
import org.openmetadata.schema.entity.automations.TestSparkEngineConnectionRequest;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.automations.WorkflowStatus;
import org.openmetadata.schema.entity.automations.WorkflowType;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.metadataIngestion.ReverseIngestionPipeline;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.WorkflowRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.converter.ClassConverterFactory;
import org.openmetadata.service.secrets.masker.ConnectionSecretsGuard;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;
import org.openmetadata.service.util.RestUtil.DeleteResponse;

@Slf4j
@Path("/v1/automations/workflows")
@Tag(
    name = "Workflows",
    description = "APIs related to creating and managing Automation workflows.")
@Hidden
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "Workflow")
public class WorkflowResource extends EntityResource<Workflow, WorkflowRepository> {
  public static final String COLLECTION_PATH = "/v1/automations/workflows";
  static final String FIELDS = "owners";
  private static final Double INITIAL_VERSION = 0.1;
  private WorkflowMapper mapper;
  private PipelineServiceClientInterface pipelineServiceClient;
  private OpenMetadataApplicationConfig openMetadataApplicationConfig;

  public WorkflowResource(Authorizer authorizer, Limits limits) {
    super(Entity.WORKFLOW, authorizer, limits);
  }

  @Override
  public void initialize(OpenMetadataApplicationConfig config) {
    this.openMetadataApplicationConfig = config;
    this.mapper = new WorkflowMapper();
    this.pipelineServiceClient =
        PipelineServiceClientFactory.createPipelineServiceClient(
            config.getPipelineServiceClientConfiguration());
  }

  public static class WorkflowList extends ResultList<Workflow> {
    /* Required for serde */
  }

  @GET
  @Operation(
      operationId = "listWorkflows",
      summary = "List automations workflows",
      description =
          "Get a list of automations workflows. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of automations workflows",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = WorkflowList.class)))
      })
  public ResultList<Workflow> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description =
                  "Limit the number automations workflows returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limitParam,
      @Parameter(
              description = "Returns list of automations workflows before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of automations workflows after this cursor",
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
              description = "Filter by workflowType.",
              schema = @Schema(implementation = WorkflowType.class))
          @QueryParam("workflowType")
          String workflowType,
      @Parameter(
              description = "Filter by status",
              schema = @Schema(implementation = WorkflowStatus.class))
          @QueryParam("workflowStatus")
          String status) {
    ListFilter filter = new ListFilter(include);
    if (workflowType != null) {
      filter.addQueryParam("workflowType", workflowType);
    }
    if (status != null) {
      filter.addQueryParam("workflowStatus", status);
    }
    if (!isAdminOrBot(securityContext)) {
      filter.addQueryParam(
          ListFilter.QUERY_RUNNER_REQUESTER_ID, callerId(securityContext).toString());
    }
    ResultList<Workflow> workflows =
        super.listInternal(
            uriInfo, securityContext, fieldsParam, filter, limitParam, before, after);
    workflows.setData(
        listOrEmpty(workflows.getData()).stream()
            .map(service -> decryptOrNullify(securityContext, service))
            .collect(Collectors.toList()));
    return workflows;
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllWorkflowVersion",
      summary = "List Workflow versions",
      description = "Get a list of all the versions of a Workflow identified by `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Workflow versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Workflow", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}")
  @Operation(
      summary = "Get a Workflow by Id",
      description = "Get a Workflow by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Workflow",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Workflow.class))),
        @ApiResponse(responseCode = "404", description = "Workflow for instance {id} is not found")
      })
  public Workflow get(
      @Context UriInfo uriInfo,
      @Parameter(description = "Id of the Workflow", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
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
    return decryptOrNullify(
        securityContext,
        requireReadable(
            securityContext,
            getInternal(uriInfo, securityContext, id, fieldsParam, include, includeRelations)));
  }

  @GET
  @Path("/name/{name}")
  @Operation(
      operationId = "getWorkflowByName",
      summary = "Get a Workflow by name",
      description = "Get a Workflow by `name`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Workflow",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Workflow.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Workflow for instance {name} is not found")
      })
  public Workflow getByName(
      @Context UriInfo uriInfo,
      @Parameter(description = "Name of the Workflow", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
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
    return decryptOrNullify(
        securityContext,
        requireReadable(
            securityContext,
            getByNameInternal(
                uriInfo, securityContext, name, fieldsParam, include, includeRelations)));
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificWorkflowVersion",
      summary = "Get a version of the Workflow",
      description = "Get a version of the Workflow by given `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Workflow",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Workflow.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Workflow for instance {id} and version {version} is not found")
      })
  public Workflow getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Workflow", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Workflow version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @POST
  @Operation(
      operationId = "createWorkflow",
      summary = "Create a Workflow",
      description = "Create a Workflow.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Workflow",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Workflow.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateWorkflow create) {
    Workflow workflow = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    Response response = create(uriInfo, securityContext, unmask(securityContext, workflow));
    return Response.fromResponse(response)
        .entity(decryptOrNullify(securityContext, (Workflow) response.getEntity()))
        .build();
  }

  @POST
  @Path("/trigger/{id}")
  @Operation(
      operationId = "triggerWorkflow",
      summary = "Trigger an workflow run",
      description = "Trigger a workflow run by id.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Workflow trigger status code",
            content = @Content(mediaType = "application/json")),
        @ApiResponse(responseCode = "404", description = "Workflow for instance {id} is not found")
      })
  public PipelineServiceClientResponse runAutomationsWorkflow(
      @Context UriInfo uriInfo,
      @Parameter(description = "Id of the Workflow", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Context SecurityContext securityContext) {
    EntityUtil.Fields fields = getFields(FIELD_OWNERS);
    Workflow workflow = repository.get(uriInfo, id, fields);
    authorizeWorkflowTrigger(securityContext, workflow);
    workflow.setOpenMetadataServerConnection(
        new OpenMetadataConnectionBuilder(openMetadataApplicationConfig).build());
    /*
     We will send the encrypted Workflow to the Pipeline Service Client
     It will be fetched from the API from there, since we are
     decrypting on GET based on user auth. The ingestion-bot will then
     be able to pick up the right data.
    */
    return pipelineServiceClient.runAutomationsWorkflow(workflow);
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchWorkflow",
      summary = "Update a Workflow",
      description = "Update an existing Workflow using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response updateDescription(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Workflow", schema = @Schema(type = "UUID"))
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
    requireReadableStored(securityContext, id);
    Response response = patchInternal(uriInfo, securityContext, id, patch);
    return Response.fromResponse(response)
        .entity(decryptOrNullify(securityContext, (Workflow) response.getEntity()))
        .build();
  }

  @PATCH
  @Path("/name/{fqn}")
  @Operation(
      operationId = "patchWorkflow",
      summary = "Update a Workflow by name.",
      description = "Update an existing Workflow using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response updateDescription(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the Workflow", schema = @Schema(type = "string"))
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
    requireReadable(securityContext, repository.findByName(fqn, Include.ALL));
    Response response = patchInternal(uriInfo, securityContext, fqn, patch);
    return Response.fromResponse(response)
        .entity(decryptOrNullify(securityContext, (Workflow) response.getEntity()))
        .build();
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateWorkflow",
      summary = "Update Workflow",
      description = "Create a Workflow, if it does not exist, or update an existing Workflow.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The updated Workflow ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Workflow.class)))
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateWorkflow create) {
    Workflow workflow = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    repository.setFullyQualifiedName(workflow);
    requireReadableIfStored(securityContext, workflow.getFullyQualifiedName());
    workflow = unmask(securityContext, workflow);
    Response response = createOrUpdate(uriInfo, securityContext, workflow);
    return Response.fromResponse(response)
        .entity(decryptOrNullify(securityContext, (Workflow) response.getEntity()))
        .build();
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteWorkflow",
      summary = "Delete a Workflow",
      description = "Delete a Workflow by `id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Workflow for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the Workflow", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    final Workflow stored = requireReadable(securityContext, repository.find(id, Include.ALL));
    Response response =
        isRequester(securityContext, stored)
            ? deleteOwnQueryRun(uriInfo, securityContext, stored, hardDelete)
            : delete(uriInfo, securityContext, id, false, hardDelete);
    return Response.fromResponse(response)
        .entity(decryptOrNullify(securityContext, (Workflow) response.getEntity()))
        .build();
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteWorkflowAsync",
      summary = "Asynchronously delete a Workflow",
      description = "Asynchronously delete a Workflow by `id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Workflow for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the Workflow", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {

    requireReadableStored(securityContext, id);
    return deleteByIdAsync(uriInfo, securityContext, id, false, hardDelete);
  }

  @DELETE
  @Path("/name/{name}")
  @Operation(
      operationId = "deleteWorkflowByName",
      summary = "Delete a Workflow",
      description = "Delete a Workflow by `name`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "Workflow for instance {name} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Name of the Workflow", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    final Workflow stored =
        requireReadable(securityContext, repository.findByName(name, Include.ALL));
    Response response =
        isRequester(securityContext, stored)
            ? deleteOwnQueryRun(uriInfo, securityContext, stored, hardDelete)
            : deleteByName(uriInfo, securityContext, name, false, hardDelete);
    return Response.fromResponse(response)
        .entity(decryptOrNullify(securityContext, (Workflow) response.getEntity()))
        .build();
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted Workflow",
      description = "Restore a soft deleted Workflow.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the Workflow. ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Workflow.class)))
      })
  public Response restoreWorkflow(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    requireReadableStored(securityContext, restore.getId());
    Response response = restoreEntity(uriInfo, securityContext, restore.getId());
    return Response.fromResponse(response)
        .entity(decryptOrNullify(securityContext, (Workflow) response.getEntity()))
        .build();
  }

  /**
   * Every workflow type runs something on the caller's behalf, so each one is authorized against
   * what it acts on. A type without a rule cannot compile, and a request that cannot be resolved
   * to its type's class is denied rather than run unauthorized.
   */
  private void authorizeWorkflowTrigger(SecurityContext securityContext, Workflow workflow) {
    switch (workflow.getWorkflowType()) {
      case TEST_CONNECTION -> authorizeTestConnectionTrigger(securityContext, workflow);
      case REVERSE_INGESTION -> authorizeReverseIngestionTrigger(securityContext, workflow);
      case QUERY_RUNNER -> authorizeQueryRunnerTrigger(securityContext, workflow);
      case TEST_SPARK_ENGINE_CONNECTION -> authorizeSparkEngineTrigger(securityContext, workflow);
      case null -> throw unauthorizableTrigger(workflow, "it has no workflow type");
    }
  }

  private static Object typedRequest(Workflow workflow) {
    return ((Workflow) ClassConverterFactory.getConverter(Workflow.class).convert(workflow))
        .getRequest();
  }

  @Override
  protected void authorizeCreateOperation(
      SecurityContext securityContext,
      OperationContext operation,
      CreateResourceContext<Workflow> resource) {
    final Workflow workflow = (Workflow) resource.getEntity();
    if (workflow.getWorkflowType() == WorkflowType.TEST_CONNECTION
        && typedRequest(workflow) instanceof TestServiceConnectionRequest request
        && canCreateDraftService(securityContext, request)) {
      authorizer.authorizeRequests(
          securityContext,
          List.of(new AuthRequest(operation, resource), serviceCreateRequest(request)),
          AuthorizationLogic.ANY);
    } else {
      super.authorizeCreateOperation(securityContext, operation, resource);
    }
  }

  // Select the service Create path only for creators. Existing workflow authors and
  // service editors keep their original checks, including EditAll on a proposed name.
  private boolean canCreateDraftService(
      SecurityContext securityContext, TestServiceConnectionRequest request) {
    boolean allowed = false;
    if (request.getServiceType() != null && request.getConnection() != null) {
      final var services = Entity.getServiceEntityRepository(request.getServiceType());
      if (request.getServiceName() == null
          || services.findByNameOrNull(request.getServiceName(), Include.ALL) == null) {
        final ResourceContext<?> resource = new ResourceContext<>(services.getEntityType());
        allowed =
            authorizer.getPermission(securityContext, null, resource).getPermissions().stream()
                .anyMatch(
                    permission ->
                        permission.getOperation() == MetadataOperation.CREATE
                            && permission.getAccess() == Permission.Access.ALLOW);
      }
    }
    return allowed;
  }

  private static AuthRequest serviceCreateRequest(TestServiceConnectionRequest request) {
    final String service =
        Entity.getServiceEntityRepository(request.getServiceType()).getEntityType();
    return new AuthRequest(
        new OperationContext(service, MetadataOperation.CREATE), new ResourceContext<>(service));
  }

  private void authorizeTestConnectionTrigger(SecurityContext securityContext, Workflow workflow) {
    if (!(typedRequest(workflow) instanceof TestServiceConnectionRequest testRequest)) {
      throw unauthorizableTrigger(workflow, "request is not a valid TestServiceConnectionRequest");
    }
    // Only the initial version's updatedBy identifies the submitter. A later editor must
    // never acquire the right to run another user's stored connection by changing its status.
    if (INITIAL_VERSION.equals(workflow.getVersion())
        && securityContext.getUserPrincipal().getName().equals(workflow.getUpdatedBy())
        && canCreateDraftService(securityContext, testRequest)) {
      authorizer.authorizeRequests(
          securityContext,
          List.of(serviceCreateRequest(testRequest), pipelineCreateRequest()),
          AuthorizationLogic.ANY);
    } else {
      authorizeTestConnection(securityContext, testRequest);
    }
  }

  /** Reverse ingestion writes back to the source system, so it needs EditAll on that service. */
  private void authorizeReverseIngestionTrigger(
      SecurityContext securityContext, Workflow workflow) {
    if (!(typedRequest(workflow) instanceof ReverseIngestionPipeline reverseIngestion)
        || !isResolvableService(reverseIngestion.getService())) {
      throw unauthorizableTrigger(workflow, "request does not name the service it writes to");
    }
    // Resolve the reference from the store rather than trusting the type, id and FQN the request
    // carries: a mismatched trio would otherwise authorize a different entity than the one written.
    EntityReference service;
    try {
      service = Entity.getEntityReference(reverseIngestion.getService(), Include.NON_DELETED);
    } catch (EntityNotFoundException e) {
      throw unauthorizableTrigger(workflow, "the service it writes to does not exist");
    }
    if (!Entity.getServiceEntityTypes().contains(service.getType())) {
      throw unauthorizableTrigger(workflow, "it does not write to a service");
    }
    authorizer.authorize(
        securityContext,
        new OperationContext(service.getType(), MetadataOperation.EDIT_ALL),
        new ResourceContext<>(service.getType(), service.getId(), null));
  }

  private static boolean isResolvableService(EntityReference service) {
    return service != null
        && service.getType() != null
        && Entity.hasEntityRepository(service.getType())
        && (service.getId() != null || service.getFullyQualifiedName() != null);
  }

  /**
   * A query runner workflow runs a stored query with its requester's credentials, so only that
   * requester may trigger it again. Admins and bots dispatch these on users' behalf.
   */
  private void authorizeQueryRunnerTrigger(SecurityContext securityContext, Workflow workflow) {
    if (!isRequester(securityContext, workflow)) {
      authorizer.authorizeAdminOrBot(securityContext);
    }
  }

  /**
   * A query runner workflow carries its requester's SQL, so only that requester, an admin or a bot
   * may read it, as with its results. Every other workflow is readable as its policies decide.
   */
  private static Workflow requireReadable(SecurityContext securityContext, Workflow workflow) {
    if (!isReadable(securityContext, workflow)) {
      throw new AuthorizationException(
          String.format(
              "Query runner workflow [%s] is only available to the user who ran it",
              workflow.getId()));
    }
    return workflow;
  }

  /**
   * SQL Studio deletes a query run once its results are read or the query is stopped, as the user
   * who ran it. That user holds no Delete on workflows unless they are an admin, so every other
   * user's runs used to stay stored. The requester may therefore delete their own run; anyone else
   * still needs Delete.
   */
  private Response deleteOwnQueryRun(
      UriInfo uriInfo, SecurityContext securityContext, Workflow workflow, boolean hardDelete) {
    final DeleteResponse<Workflow> response =
        repository.delete(
            securityContext.getUserPrincipal().getName(), workflow.getId(), false, hardDelete);
    if (hardDelete) {
      limits.invalidateCache(entityType);
    }
    addHref(uriInfo, response.entity());
    return response.toResponse();
  }

  /**
   * A write returns the workflow it changed, and a PATCH or PUT could rewrite its requester, so a
   * query runner workflow is written only by those who may read it.
   */
  private void requireReadableStored(SecurityContext securityContext, UUID id) {
    requireReadable(securityContext, repository.find(id, Include.ALL));
  }

  private void requireReadableIfStored(SecurityContext securityContext, String fqn) {
    final Workflow stored = repository.findByNameOrNull(fqn, Include.ALL);
    if (stored != null) {
      requireReadable(securityContext, stored);
    }
  }

  private static boolean isReadable(SecurityContext securityContext, Workflow workflow) {
    return workflow.getWorkflowType() != WorkflowType.QUERY_RUNNER
        || isAdminOrBot(securityContext)
        || isRequester(securityContext, workflow);
  }

  /** The history listing leaves out other users' query runs instead of refusing the page. */
  @Override
  protected List<Workflow> retainReadableHistory(
      SecurityContext securityContext, List<Workflow> snapshots) {
    return snapshots.stream().filter(workflow -> isReadable(securityContext, workflow)).toList();
  }

  private static boolean isRequester(SecurityContext securityContext, Workflow workflow) {
    return typedRequest(workflow) instanceof QueryRunnerRequest queryRequest
        && callerId(securityContext).equals(queryRequest.getUserId());
  }

  /** Admins and bots dispatch and clean up every user's query runs. */
  private static boolean isAdminOrBot(SecurityContext securityContext) {
    final SubjectContext subject = DefaultAuthorizer.getSubjectContext(securityContext);
    return subject.isAdmin() || subject.isBot();
  }

  private static UUID callerId(SecurityContext securityContext) {
    return DefaultAuthorizer.getSubjectContext(securityContext).user().getId();
  }

  private static AuthorizationException unauthorizableTrigger(Workflow workflow, String reason) {
    return new AuthorizationException(
        String.format(
            "Cannot authorize the %s trigger for workflow [%s]: %s",
            workflow.getWorkflowType(), workflow.getId(), reason));
  }

  private void authorizeTestConnection(
      SecurityContext securityContext, TestServiceConnectionRequest testRequest) {
    if (testRequest.getServiceName() != null && testRequest.getServiceType() != null) {
      final String service =
          Entity.getServiceEntityRepository(testRequest.getServiceType()).getEntityType();
      final AuthRequest edit =
          new AuthRequest(
              new OperationContext(service, MetadataOperation.EDIT_ALL),
              new ResourceContext<>(service, null, testRequest.getServiceName()));
      authorizer.authorizeRequests(
          securityContext, List.of(edit, pipelineCreateRequest()), AuthorizationLogic.ANY);
    } else {
      authorizeIngestionPipelineCreate(securityContext);
    }
  }

  private static AuthRequest pipelineCreateRequest() {
    return new AuthRequest(
        new OperationContext(Entity.INGESTION_PIPELINE, MetadataOperation.CREATE),
        new ResourceContext<>(Entity.INGESTION_PIPELINE));
  }

  /**
   * A Spark engine test authorizes only an ingestion-pipeline create, the lightest of the trigger
   * checks. A workflow stored before the converter was made type-strict could carry a reverse
   * ingestion or test-connection request under this label, so confirm the stored request really is
   * a Spark one before applying the lighter check.
   */
  private void authorizeSparkEngineTrigger(SecurityContext securityContext, Workflow workflow) {
    if (!(typedRequest(workflow) instanceof TestSparkEngineConnectionRequest)) {
      throw unauthorizableTrigger(workflow, "request is not a TestSparkEngineConnectionRequest");
    }
    authorizeIngestionPipelineCreate(securityContext);
  }

  private void authorizeIngestionPipelineCreate(SecurityContext securityContext) {
    final AuthRequest request = pipelineCreateRequest();
    authorizer.authorize(securityContext, request.operationContext(), request.resourceContext());
  }

  private Workflow unmask(SecurityContext securityContext, Workflow workflow) {
    repository.setFullyQualifiedName(workflow);
    Workflow originalWorkflow;
    if (WorkflowType.TEST_CONNECTION.equals(workflow.getWorkflowType())) {
      // in case of test connection type, we get the original connection values from the service
      // name
      originalWorkflow = buildFromOriginalServiceConnection(securityContext, workflow);
      if (originalWorkflow != null && !ConnectionSecretsGuard.readsStoredSecrets(securityContext)) {
        requireSecretsReenteredOnRetarget(workflow, originalWorkflow);
      }
    } else {
      originalWorkflow =
          repository.findByNameOrNull(workflow.getFullyQualifiedName(), Include.NON_DELETED);
    }
    return EntityMaskerFactory.getEntityMasker().unmaskWorkflow(workflow, originalWorkflow);
  }

  /** A test against another endpoint may not borrow the stored secrets it would be sent. */
  private static void requireSecretsReenteredOnRetarget(Workflow workflow, Workflow original) {
    Workflow converted =
        (Workflow) ClassConverterFactory.getConverter(Workflow.class).convert(workflow);
    if (converted.getRequest() instanceof TestServiceConnectionRequest request
        && original.getRequest() instanceof TestServiceConnectionRequest stored
        && request.getConnection() instanceof ServiceConnectionEntityInterface connection
        && stored.getConnection() instanceof ServiceConnectionEntityInterface storedConnection) {
      ConnectionSecretsGuard.requireSecretsReenteredOnRetarget(
          connection.getConfig(),
          storedConnection.getConfig(),
          request.getConnectionType(),
          request.getServiceType());
    }
  }

  @Override
  protected Optional<UnaryOperator<Workflow>> snapshotRedaction(SecurityContext securityContext) {
    return Optional.of(
        workflow -> decryptOrNullify(securityContext, requireReadable(securityContext, workflow)));
  }

  private Workflow decryptOrNullify(SecurityContext securityContext, Workflow workflow) {
    SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
    try {
      authorizer.authorize(
          securityContext,
          new OperationContext(entityType, MetadataOperation.VIEW_ALL),
          getResourceContextById(workflow.getId()));
    } catch (AuthorizationException e) {
      Workflow workflowConverted =
          (Workflow) ClassConverterFactory.getConverter(Workflow.class).convert(workflow);
      if (workflowConverted.getRequest() instanceof TestServiceConnectionRequest) {
        ((ServiceConnectionEntityInterface)
                ((TestServiceConnectionRequest) workflowConverted.getRequest()).getConnection())
            .setConfig(null);
      }
      return workflowConverted;
    }
    Workflow workflowDecrypted = secretsManager.decryptWorkflow(workflow);
    workflowDecrypted.setOpenMetadataServerConnection(null);
    if (authorizer.shouldMaskPasswords(securityContext)) {
      workflowDecrypted = EntityMaskerFactory.getEntityMasker().maskWorkflow(workflowDecrypted);
    }
    return workflowDecrypted;
  }

  /**
   * The stored workflow, with the connection of the service its request names when that service
   * has one. Null when neither is stored, so nothing the request sends counts as stored.
   */
  private Workflow buildFromOriginalServiceConnection(
      SecurityContext securityContext, Workflow workflow) {
    Workflow storedWorkflow =
        repository.findByNameOrNull(workflow.getFullyQualifiedName(), Include.NON_DELETED);
    Workflow originalWorkflow =
        storedWorkflow == null
            ? (Workflow) ClassConverterFactory.getConverter(Workflow.class).convert(workflow)
            : storedWorkflow;
    boolean fromService = useStoredServiceConnection(securityContext, originalWorkflow);
    return storedWorkflow == null && !fromService ? null : originalWorkflow;
  }

  private boolean useStoredServiceConnection(
      SecurityContext securityContext, Workflow originalWorkflow) {
    boolean used = false;
    if (originalWorkflow.getRequest()
        instanceof TestServiceConnectionRequest testServiceConnection) {
      EntityRepository<? extends EntityInterface<?>> serviceRepository =
          Entity.getServiceEntityRepository(testServiceConnection.getServiceType());
      ServiceEntityInterface originalService =
          (ServiceEntityInterface)
              serviceRepository.findByNameOrNull(
                  testServiceConnection.getServiceName(), Include.NON_DELETED);
      if (originalService != null && originalService.getConnection() != null) {
        // ADR:2026-11-03-test-connection-workflows-check-service-edit-permission
        final String serviceEntityType = serviceRepository.getEntityType();
        authorizer.authorize(
            securityContext,
            new OperationContext(serviceEntityType, MetadataOperation.EDIT_ALL),
            new ResourceContext<>(serviceEntityType, originalService.getId(), null));
        testServiceConnection.setConnection(originalService.getConnection());
        originalWorkflow.setRequest(testServiceConnection);
        used = true;
      }
    }
    return used;
  }
}
