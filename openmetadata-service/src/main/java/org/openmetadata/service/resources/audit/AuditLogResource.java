package org.openmetadata.service.resources.audit;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.StreamingOutput;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.audit.AuditLogEntry;
import org.openmetadata.service.audit.AuditLogRepository;
import org.openmetadata.service.audit.AuditLogRepository.AuditLogFilter;
import org.openmetadata.service.audit.AuditLogRepository.PageRequest;
import org.openmetadata.service.csv.CsvAsyncJob;
import org.openmetadata.service.csv.CsvAsyncJobArgs;
import org.openmetadata.service.csv.CsvAsyncJobManager;
import org.openmetadata.service.csv.CsvExportPayload;
import org.openmetadata.service.csv.CsvExportSpool;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.glossary.GlossaryTermPropertyVisibility;
import org.openmetadata.service.ontology.OntologyChangeSetReadAccess;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.CSVExportResponse;

@Path("/v1/audit/logs")
@Tag(
    name = "Audit Logs",
    description = "APIs for listing user initiated change events persisted for auditing")
@Produces(MediaType.APPLICATION_JSON)
@Collection(name = "auditLogs")
@RequiredArgsConstructor
@Slf4j
public class AuditLogResource {

  private final Authorizer authorizer;
  private final AuditLogRepository repository;

  @GET
  @Operation(
      operationId = "listAuditLogs",
      summary = "List audit log events",
      description =
          "Entity and service filters allow access through ViewBasic on that entity or service. "
              + "Skill packages require ViewAll on the recorded skill and references follow target view permissions. "
              + "Callers with the global AuditLogs permission can read recorded skill evidence.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of audit log events",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = ResultList.class)))
      })
  public ResultList<AuditLogEntry> listAuditLogs(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Limit the number of results returned. (1 to 200)",
              schema = @Schema(type = "integer"))
          @QueryParam("limit")
          @DefaultValue("25")
          @Min(1)
          @Max(200)
          int limit,
      @Parameter(
              description = "Returns results after this cursor (for forward pagination)",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after,
      @Parameter(
              description = "Returns results before this cursor (for backward pagination)",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(description = "Filter by username", schema = @Schema(type = "string"))
          @QueryParam("userName")
          String userName,
      @Parameter(
              description = "Filter by actor type (USER, BOT, AGENT)",
              schema = @Schema(type = "string"))
          @QueryParam("actorType")
          String actorType,
      @Parameter(description = "Filter by service name", schema = @Schema(type = "string"))
          @QueryParam("serviceName")
          String serviceName,
      @Parameter(description = "Filter by entity type", schema = @Schema(type = "string"))
          @QueryParam("entityType")
          String entityType,
      @Parameter(
              description = "Filter by entity fully qualified name",
              schema = @Schema(type = "string"))
          @QueryParam("entityFQN")
          String entityFqn,
      @Parameter(description = "Filter by event type", schema = @Schema(type = "string"))
          @QueryParam("eventType")
          String eventType,
      @Parameter(
              description = "Filter events after this timestamp (ms)",
              schema = @Schema(type = "integer"))
          @QueryParam("startTs")
          Long startTs,
      @Parameter(
              description = "Filter events before this timestamp (ms)",
              schema = @Schema(type = "integer"))
          @QueryParam("endTs")
          Long endTs,
      @Parameter(
              description =
                  "Search the actor, entity, service, event type and changed fields. When access is "
                      + "granted by skill permissions, every query word must occur in visible audit evidence.",
              schema = @Schema(type = "string"))
          @QueryParam("q")
          String searchTerm) {

    // Authorization: service-level, entity-level, or global based on filters provided
    UUID changeSetId = authorizeAuditLogAccess(securityContext, serviceName, entityType, entityFqn);

    final boolean globalAudit = holdsAuditLogPermission(securityContext);
    final AuditLogFilter filters =
        new AuditLogFilter(
            userName,
            actorType,
            serviceName,
            entityType,
            entityFqn,
            eventType,
            startTs,
            endTs,
            changeSetId);
    final PageRequest page = new PageRequest(limit, before, after);
    final ResultList<AuditLogEntry> entries =
        !globalAudit && Entity.AI_SKILL.equalsIgnoreCase(entityType)
            ? repository.listSkillEvents(
                filters, page, searchTerm, new ViewPermissionFilter(authorizer), securityContext)
            : repository.list(filters, page, searchTerm, readsUserEmails(securityContext));
    if (!globalAudit) {
      GlossaryTermPropertyVisibility.eventRedaction(authorizer, securityContext)
          .ifPresent(
              redaction ->
                  entries.getData().forEach(entry -> repository.showThrough(entry, redaction)));
    }
    return entries;
  }

  private static boolean readsUserEmails(SecurityContext securityContext) {
    SubjectContext subject = DefaultAuthorizer.getSubjectContext(securityContext);
    return subject.isAdmin() || subject.isBot();
  }

  private static final int EXPORT_MAX_LIMIT = 100000;
  private static final int EXPORT_DEFAULT_LIMIT = 10000;

  @GET
  @Path("/export")
  @Operation(
      operationId = "exportAuditLogs",
      summary = "Export audit log events as JSON (async)",
      description =
          "Requires the global AuditLogs permission, including when filters select a single entity type or service. "
              + "Initiates an asynchronous export of audit log events. "
              + "Returns a job ID immediately. When the export is complete, "
              + "the data will be sent via WebSocket on the csvExportChannel.",
      responses = {
        @ApiResponse(
            responseCode = "202",
            description = "Export job initiated",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = CSVExportResponse.class))),
        @ApiResponse(responseCode = "400", description = "Invalid parameters")
      })
  @Produces(MediaType.APPLICATION_JSON)
  public Response exportAuditLogs(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Start timestamp in milliseconds (required)",
              schema = @Schema(type = "integer"),
              required = true)
          @QueryParam("startTs")
          Long startTs,
      @Parameter(
              description = "End timestamp in milliseconds (required)",
              schema = @Schema(type = "integer"),
              required = true)
          @QueryParam("endTs")
          Long endTs,
      @Parameter(
              description = "Maximum number of records to export (default 10000, max 100000)",
              schema = @Schema(type = "integer"))
          @QueryParam("limit")
          @DefaultValue("10000")
          @Min(1)
          @Max(100000)
          int limit,
      @Parameter(description = "Filter by username", schema = @Schema(type = "string"))
          @QueryParam("userName")
          String userName,
      @Parameter(
              description = "Filter by actor type (USER, BOT, AGENT)",
              schema = @Schema(type = "string"))
          @QueryParam("actorType")
          String actorType,
      @Parameter(description = "Filter by service name", schema = @Schema(type = "string"))
          @QueryParam("serviceName")
          String serviceName,
      @Parameter(description = "Filter by entity type", schema = @Schema(type = "string"))
          @QueryParam("entityType")
          String entityType,
      @Parameter(description = "Filter by event type", schema = @Schema(type = "string"))
          @QueryParam("eventType")
          String eventType,
      @Parameter(
              description =
                  "Search term to filter audit logs (searches across user_name, entity_fqn, "
                      + "service_name, entity_type)",
              schema = @Schema(type = "string"))
          @QueryParam("q")
          String searchTerm) {

    OperationContext operationContext =
        new OperationContext(Entity.AUDIT_LOG, MetadataOperation.AUDIT_LOGS);
    authorizer.authorize(securityContext, operationContext, AuditLogResourceContext.INSTANCE);

    // Validate required parameters
    if (startTs == null || endTs == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("Both startTs and endTs are required for export")
          .build();
    }

    if (startTs > endTs) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("startTs must be less than or equal to endTs")
          .build();
    }

    // Apply limit constraints
    int effectiveLimit = Math.min(Math.max(limit, 1), EXPORT_MAX_LIMIT);

    // Queued on the shared job table rather than a local pool, so the result is
    // downloadable from any server and survives a restart of the one that ran it.
    CsvAsyncJobArgs.AuditExportArgs args =
        new CsvAsyncJobArgs.AuditExportArgs()
            .setUserName(userName)
            .setActorType(actorType)
            .setServiceName(serviceName)
            .setEntityType(entityType)
            .setEventType(eventType)
            .setStartTs(startTs)
            .setEndTs(endTs)
            .setSearchTerm(searchTerm)
            .setLimit(effectiveLimit)
            .setReadsUserEmails(readsUserEmails(securityContext));
    CsvAsyncJob job =
        CsvAsyncJobManager.getInstance()
            .createAuditExportJob(securityContext.getUserPrincipal().getName(), args);

    CSVExportResponse response =
        new CSVExportResponse(job.getJobId(), "Export initiated successfully.");
    return Response.accepted().entity(response).type(MediaType.APPLICATION_JSON).build();
  }

  @GET
  @Path("/export/{jobId}")
  @Operation(
      operationId = "getAuditExportJob",
      summary = "Get the status of an audit log export job",
      description =
          "Reports progress and terminal state for an export. Clients poll this when the "
              + "completion event does not arrive on the websocket, which happens whenever the job "
              + "ran on a different server than the one holding the client's socket.",
      responses = {
        @ApiResponse(responseCode = "200", description = "Export job status"),
        @ApiResponse(responseCode = "403", description = "Export belongs to another user"),
        @ApiResponse(responseCode = "404", description = "Export job not found")
      })
  @Produces(MediaType.APPLICATION_JSON)
  public CsvAsyncJob getAuditExportJob(
      @Context SecurityContext securityContext, @PathParam("jobId") String jobId) {
    OperationContext operationContext =
        new OperationContext(Entity.AUDIT_LOG, MetadataOperation.AUDIT_LOGS);
    authorizer.authorize(securityContext, operationContext, AuditLogResourceContext.INSTANCE);
    CsvAsyncJob job = CsvAsyncJobManager.getInstance().getAuditExportJob(jobId);
    if (job == null) {
      throw new NotFoundException("Audit export job not found: " + jobId);
    }
    validateOwnership(securityContext, job);
    return job;
  }

  @GET
  @Path("/export/{jobId}/result")
  @Operation(
      operationId = "downloadAuditExportResult",
      summary = "Download a completed audit log export",
      description =
          "Streams the result of a completed audit-log export job. The payload is stored on the "
              + "background job row, so any server in the cluster can serve the download. Clients "
              + "call this after receiving the COMPLETED event on the csvExportChannel websocket.",
      responses = {
        @ApiResponse(responseCode = "200", description = "Export result stream"),
        @ApiResponse(responseCode = "403", description = "Export belongs to another user"),
        @ApiResponse(responseCode = "404", description = "Export result not found or expired")
      })
  @Produces(MediaType.APPLICATION_JSON)
  public Response downloadAuditExportResult(
      @Context SecurityContext securityContext, @PathParam("jobId") String jobId) {
    OperationContext operationContext =
        new OperationContext(Entity.AUDIT_LOG, MetadataOperation.AUDIT_LOGS);
    authorizer.authorize(securityContext, operationContext, AuditLogResourceContext.INSTANCE);
    Response response;
    if (isLegacySpoolJobId(jobId)) {
      response = streamLegacySpoolFile(jobId);
    } else {
      response = streamExportResult(securityContext, jobId);
    }
    return response;
  }

  private Response streamExportResult(SecurityContext securityContext, String jobId) {
    CsvAsyncJob job = CsvAsyncJobManager.getInstance().getAuditExportJob(jobId);
    if (job != null) {
      validateOwnership(securityContext, job);
    }
    String result =
        job == null ? null : CsvAsyncJobManager.getInstance().getExportResult(job.getJobId());
    Response response;
    if (job == null || job.getStatus() != CsvAsyncJob.Status.COMPLETED || nullOrEmpty(result)) {
      response = exportNotFound(jobId);
    } else {
      response =
          attachment(jobId, CsvExportPayload.streamOf(() -> CsvExportPayload.decompress(result)));
    }
    return response;
  }

  /**
   * Audit exports produced before results moved onto the job row used a random UUID and wrote to the
   * local spool. Serving those for one release keeps an upgrade from stranding an export that has
   * already completed. Only the server holding the file can answer, which is the limitation this
   * change removes for new exports.
   */
  private Response streamLegacySpoolFile(String jobId) {
    Response response;
    if (CsvExportSpool.exists(jobId)) {
      response =
          attachment(jobId, CsvExportPayload.streamOf(() -> CsvExportSpool.openForRead(jobId)));
    } else {
      response = exportNotFound(jobId);
    }
    return response;
  }

  /**
   * The job row records who requested the export, so downloads are restricted to that user the way
   * CSV export downloads are. Admins and bots may read any job.
   */
  private void validateOwnership(SecurityContext securityContext, CsvAsyncJob job) {
    SubjectContext subjectContext = DefaultAuthorizer.getSubjectContext(securityContext);
    boolean canAccessAny = subjectContext.isAdmin() || subjectContext.isBot();
    if (!canAccessAny && !subjectContext.user().getName().equals(job.getCreatedBy())) {
      throw new ForbiddenException("Audit export job belongs to another user.");
    }
  }

  private static Response attachment(String jobId, StreamingOutput stream) {
    return Response.ok(stream, MediaType.APPLICATION_JSON)
        .header("Content-Disposition", "attachment; filename=\"audit-export-" + jobId + ".json\"")
        .build();
  }

  private static Response exportNotFound(String jobId) {
    return Response.status(Response.Status.NOT_FOUND)
        .entity("Export result not found or expired for job " + jobId)
        .build();
  }

  // Pre-upgrade audit exports were keyed by a random UUID; current ones use the
  // numeric background_jobs id.
  private static boolean isLegacySpoolJobId(String jobId) {
    boolean legacy;
    try {
      UUID.fromString(jobId);
      legacy = true;
    } catch (IllegalArgumentException e) {
      legacy = false;
    }
    return legacy;
  }

  /**
   * Authorize audit log access based on service-level, entity-level, or global permissions.
   *
   * <p>Authorization model (checked in order):
   *
   * <ul>
   *   <li>If entityFQN AND a registered entityType are provided: Check VIEW_BASIC on the specific
   *       entity
   *   <li>If serviceName AND a registered entityType are provided: Check VIEW_BASIC on the service
   *   <li>Otherwise, including an entityType that is not an entity such as {@code
   *       mcpConfiguration}: Require the global AUDIT_LOGS permission
   * </ul>
   *
   * @return the id of the change set whose rows the caller may read through the draft read right,
   *     or null when the audit-log permission or another entity's right decided the request. Only
   *     the rows of that change set may be returned, because the name can have been used by a
   *     change set that no longer exists.
   */
  private UUID authorizeAuditLogAccess(
      SecurityContext securityContext, String serviceName, String entityType, String entityFqn) {
    UUID changeSetId = null;
    boolean registeredEntity =
        !nullOrEmpty(entityType) && Entity.getEntityClassFromType(entityType) != null;
    if (!nullOrEmpty(entityFqn) && registeredEntity) {
      // Entity-level authorization: user needs VIEW_BASIC on the specific entity
      ResourceContext<?> entityContext = new ResourceContext<>(entityType, null, entityFqn);
      OperationContext viewOp = new OperationContext(entityType, MetadataOperation.VIEW_BASIC);
      authorizer.authorize(securityContext, viewOp, entityContext);
      if (Entity.ONTOLOGY_CHANGE_SET.equals(entityType)) {
        changeSetId = authorizeChangeSetOperations(securityContext, entityFqn);
      }
    } else if (!nullOrEmpty(serviceName) && registeredEntity) {
      // Service-level authorization: user needs VIEW_BASIC on the service
      String serviceType = Entity.getServiceType(entityType);
      ResourceContext<?> serviceContext = new ResourceContext<>(serviceType, null, serviceName);
      OperationContext viewOp = new OperationContext(serviceType, MetadataOperation.VIEW_BASIC);
      authorizer.authorize(securityContext, viewOp, serviceContext);
      if (Entity.ONTOLOGY_CHANGE_SET.equals(entityType)) {
        // A change set has no service, so its events carry its own name as the service name.
        changeSetId = authorizeChangeSetOperations(securityContext, serviceName);
      }
    } else {
      OperationContext operationContext =
          new OperationContext(Entity.AUDIT_LOG, MetadataOperation.AUDIT_LOGS);
      authorizer.authorize(securityContext, operationContext, AuditLogResourceContext.INSTANCE);
    }
    return changeSetId;
  }

  /**
   * The events of a change set hold its operations, which a draft read returns only to the right
   * that edits its scope. Whoever holds the audit-log permission reads every event, so that
   * permission decides first and the request is not narrowed. Otherwise the draft read right of
   * the change set that holds the name now decides, and the audit-log permission alone decides when
   * no change set can be loaded, such as a deleted one.
   *
   * @return the id of the change set the rows are limited to, which is set only when the draft
   *     read right decided. A name can have been held by a change set that no longer exists, and
   *     its rows are not the reader's to see.
   */
  private UUID authorizeChangeSetOperations(SecurityContext securityContext, String entityFqn) {
    if (holdsAuditLogPermission(securityContext)) {
      return null;
    }
    OntologyChangeSet changeSet = null;
    try {
      changeSet =
          Entity.getEntityByName(
              Entity.ONTOLOGY_CHANGE_SET,
              entityFqn,
              OntologyChangeSetReadAccess.SCOPE_FIELDS,
              Include.ALL);
    } catch (EntityNotFoundException e) {
      LOG.debug("Change set {} cannot be loaded; the audit-log permission applies", entityFqn);
    }
    if (changeSet == null) {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.AUDIT_LOG, MetadataOperation.AUDIT_LOGS),
          AuditLogResourceContext.INSTANCE);
      return null;
    }
    OntologyChangeSetReadAccess.requireRead(authorizer, securityContext, changeSet);
    return changeSet.getId();
  }

  private boolean holdsAuditLogPermission(SecurityContext securityContext) {
    try {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.AUDIT_LOG, MetadataOperation.AUDIT_LOGS),
          AuditLogResourceContext.INSTANCE);
      return true;
    } catch (AuthorizationException e) {
      return false;
    }
  }

  /**
   * Resource context for audit log permission checks. Uses singleton pattern since audit logs have
   * no owners, tags, or domains - just a resource type for policy evaluation.
   */
  private enum AuditLogResourceContext implements ResourceContextInterface {
    INSTANCE;

    @Override
    public String getResource() {
      return Entity.AUDIT_LOG;
    }

    @Override
    public List<EntityReference> getOwners() {
      return List.of();
    }

    @Override
    public List<TagLabel> getTags() {
      return List.of();
    }

    @Override
    public EntityInterface<?> getEntity() {
      return null;
    }

    @Override
    public List<EntityReference> getDomains() {
      return List.of();
    }
  }
}
