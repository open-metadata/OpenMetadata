package org.openmetadata.service.resources.apps;

import static org.openmetadata.common.utils.CommonUtil.listOf;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.Entity.ADMIN_USER_NAME;
import static org.openmetadata.service.Entity.APPLICATION;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.jdbi3.EntityRepository.getEntitiesFromSeedData;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.InternalServerErrorException;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.AppType;
import org.openmetadata.schema.entity.app.CreateApp;
import org.openmetadata.schema.entity.app.ScheduleType;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.apps.AppConfigurationSecrets;
import org.openmetadata.service.apps.AppException;
import org.openmetadata.service.apps.AppTrigger;
import org.openmetadata.service.apps.ApplicationContext;
import org.openmetadata.service.apps.ApplicationHandler;
import org.openmetadata.service.apps.NativeApplication;
import org.openmetadata.service.apps.bundles.rdf.RdfInitialIndexRun;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.clients.pipeline.PipelineServiceClientFactory;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.AppRepository;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.masker.ConnectionSecretsGuard;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.DeleteEntityResponse;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.JsonPatchUtils;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;
import org.openmetadata.service.util.PipelineStatusUtils;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.TimezoneUtil;
import org.openmetadata.service.util.WebsocketNotificationHandler;
import org.quartz.SchedulerException;

@Path("/v1/apps")
@Tag(
    name = "Apps",
    description = "Apps are internal/external apps used to something on top of Open-metadata.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "apps", order = 8)
@Slf4j
public class AppResource extends EntityResource<App, AppRepository> {
  public static final String COLLECTION_PATH = "/v1/apps/";
  private static final String REDACTED_APP_SNAPSHOT = "{}";
  private OpenMetadataApplicationConfig openMetadataApplicationConfig;
  private PipelineServiceClientInterface pipelineServiceClient;
  static final String FIELDS = "owners";
  private SearchRepository searchRepository;
  public static final List<ScheduleType> SCHEDULED_TYPES =
      List.of(
          ScheduleType.Scheduled,
          ScheduleType.ScheduledOrManual,
          ScheduleType.NoSchedule,
          ScheduleType.OnlyManual);
  private final AppMapper mapper = new AppMapper();

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    return listOf(MetadataOperation.TRIGGER, MetadataOperation.DEPLOY);
  }

  @Override
  public void initialize(OpenMetadataApplicationConfig config) {
    try {
      this.openMetadataApplicationConfig = config;
      this.pipelineServiceClient =
          PipelineServiceClientFactory.createPipelineServiceClient(
              config.getPipelineServiceClientConfiguration());

      // Create an On Demand DAO
      CollectionDAO dao = Entity.getCollectionDAO();
      searchRepository = Entity.getSearchRepository();
      AppScheduler.initialize(config, dao, searchRepository);

      // Initialize Default Apps
      List<CreateApp> createAppsReq =
          getEntitiesFromSeedData(
              APPLICATION, String.format(".*json/data/%s/.*\\.json$", entityType), CreateApp.class);
      loadDefaultApplications(createAppsReq);
      ApplicationContext.initialize();
    } catch (Exception ex) {
      LOG.error("Failed in Create App Requests", ex);
    }
  }

  private void loadDefaultApplications(List<CreateApp> defaultAppCreateRequests) {
    // Get Create App Requests
    for (CreateApp createApp : defaultAppCreateRequests) {
      try {
        App app = getAppForInit(createApp.getName());
        if (app == null) {
          app = mapper.createToEntity(createApp, ADMIN_USER_NAME);
          scheduleAppIfNeeded(app);
          repository.initializeEntity(app);
        } else {
          scheduleAppIfNeeded(app);
        }
        RdfInitialIndexRun.enqueueIfNeverRun(app, Entity.getCollectionDAO(), searchRepository);
      } catch (AppException ex) {
        LOG.warn(
            "We could not install the application {}. Error: {}",
            createApp.getName(),
            ex.getMessage());
      } catch (Exception ex) {
        LOG.error("Failed in Creation/Initialization of Application : {}", createApp.getName(), ex);
      }
    }
  }

  private void scheduleAppIfNeeded(App app) {
    if (SCHEDULED_TYPES.contains(app.getScheduleType())) {
      ApplicationHandler.getInstance()
          .installApplication(app, Entity.getCollectionDAO(), searchRepository, ADMIN_USER_NAME);
    }
  }

  private App getAppForInit(String appName) {
    try {
      return repository.getByName(null, appName, repository.getFields("bot,pipelines"), ALL, false);
    } catch (EntityNotFoundException ex) {
      return null;
    }
  }

  public AppResource(Authorizer authorizer, Limits limits) {
    super(Entity.APPLICATION, authorizer, limits);
  }

  public static class AppList extends ResultList<App> {
    /* Required for serde */
  }

  public static class AppRefList extends ResultList<EntityReference> {
    /* Required for serde */
  }

  public static class AppRunList extends ResultList<AppRunRecord> {
    /* Required for serde */
  }

  /**
   * We don't want to store runtime information into the DB
   */
  private void unsetAppRuntimeProperties(App app) {
    app.setOpenMetadataServerConnection(null);
    app.setPrivateConfiguration(null);
  }

  /**
   * {@code app} as its reader gets it: a bot reads the configuration decrypted when {@code decrypt}
   * is set, and people read its secrets masked.
   * ADR:2026-12-03-application-configuration-secrets-are-returned-masked-to-people
   */
  private App withConfigurationForCaller(
      SecurityContext securityContext, App app, boolean decrypt) {
    App result = app;
    if (authorizer.shouldMaskPasswords(securityContext)) {
      result = AppConfigurationSecrets.masked(app);
      result.setEnabled(ApplicationHandler.getInstance().isEnabled(app.getName()));
    } else if (decrypt) {
      result =
          ApplicationHandler.getInstance()
              .appWithDecryptedAppConfiguration(app, Entity.getCollectionDAO(), searchRepository);
    }
    unsetAppRuntimeProperties(result);
    return result;
  }

  /** A write response with the returned app's secrets masked for people. */
  private Response withConfigurationForCaller(SecurityContext securityContext, Response response) {
    if (authorizer.shouldMaskPasswords(securityContext)
        && response.getEntity() instanceof App app) {
      App masked = AppConfigurationSecrets.masked(JsonUtils.deepCopy(app, App.class));
      return Response.fromResponse(response).entity(masked).build();
    }
    return response;
  }

  private App maskSecretsForPeople(SecurityContext securityContext, App app) {
    return authorizer.shouldMaskPasswords(securityContext)
        ? AppConfigurationSecrets.masked(app)
        : app;
  }

  private Object snapshotForCaller(SecurityContext securityContext, Object snapshot) {
    return authorizer.shouldMaskPasswords(securityContext) ? maskedSnapshot(snapshot) : snapshot;
  }

  /**
   * A version snapshot with its configuration secrets masked. A snapshot that is not an app's JSON
   * is returned without its body, never as stored.
   */
  static Object maskedSnapshot(Object snapshot) {
    Object result;
    try {
      App app = JsonUtils.readValue((String) snapshot, App.class);
      result = JsonUtils.pojoToJson(AppConfigurationSecrets.masked(app));
    } catch (JsonParsingException | ClassCastException e) {
      LOG.warn("Failed to read app version snapshot to mask its secrets; dropping its body", e);
      result = REDACTED_APP_SNAPSHOT;
    }
    return result;
  }

  /**
   * Keeps the stored secret wherever {@code app} sends the mask back, and asks a caller who cannot
   * read the stored secrets to enter them again with any other change to the configuration.
   */
  private void keepStoredSecrets(SecurityContext securityContext, App app, App stored) {
    if (!ConnectionSecretsGuard.readsStoredSecrets(securityContext)) {
      AppConfigurationSecrets.requireSecretsReenteredOnChange(app, stored);
    }
    AppConfigurationSecrets.restoreMasked(app, stored);
  }

  /**
   * {@link #keepStoredSecrets} for a patch, checked before anything is stored on the app as the
   * caller read it, secrets masked, with the patch applied: that is what the caller sent. People
   * read the configuration's secrets masked, so their patch cannot copy or move a value out of it:
   * placed in another field, a stored secret would be returned as stored.
   */
  private void requireAcceptedPatch(SecurityContext securityContext, App stored, JsonPatch patch) {
    if (authorizer.shouldMaskPasswords(securityContext)
        && JsonPatchUtils.readsFrom(patch, "/" + APP_CONFIGURATION_FIELD)) {
      throw new BadRequestException(CONFIGURATION_COPY_REFUSED);
    }
    if (!ConnectionSecretsGuard.readsStoredSecrets(securityContext)
        && touchesScheduleOrConfig(patch)) {
      App asRead = AppConfigurationSecrets.masked(JsonUtils.deepCopy(stored, App.class));
      AppConfigurationSecrets.requireSecretsReenteredOnChange(
          JsonUtils.applyPatch(asRead, patch, App.class), stored);
    }
  }

  private Object stripRuntimeSecretsFromSnapshot(Object snapshot) {
    Object stripped;
    try {
      App app = JsonUtils.readValue((String) snapshot, App.class);
      unsetAppRuntimeProperties(app);
      stripped = JsonUtils.pojoToJson(app);
    } catch (Exception e) {
      LOG.warn(
          "Failed to parse app version snapshot as App; redacting runtime secrets from raw JSON",
          e);
      stripped = redactRuntimeSecretsFromRawSnapshot(snapshot);
    }
    return stripped;
  }

  static Object redactRuntimeSecretsFromRawSnapshot(Object snapshot) {
    Object redacted = REDACTED_APP_SNAPSHOT;
    try {
      JsonNode node = JsonUtils.readTree(snapshot.toString());
      if (node instanceof ObjectNode objectNode) {
        objectNode.remove(AppRepository.RUNTIME_SECRET_FIELDS);
        redacted = objectNode.toString();
      }
    } catch (Exception e) {
      LOG.warn(
          "Failed to redact runtime secrets from raw app version snapshot; dropping snapshot body",
          e);
    }
    return redacted;
  }

  @GET
  @Operation(
      operationId = "listInstalledApplications",
      summary = "List installed application",
      description =
          "Get a list of applications. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Installed Applications",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = AppList.class)))
      })
  public ResultList<App> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description =
                  "Limit the number of installed applications returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limitParam,
      @Parameter(
              description = "Returns list of tests before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of tests after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after,
      @Parameter(
              description =
                  "Filter by agent type(s). Can be a single value or comma-separated values",
              schema = @Schema(type = "string"))
          @QueryParam("agentType")
          String agentTypes,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    ListFilter filter = new ListFilter(include).addQueryParam("agentType", agentTypes);
    ResultList<App> applications =
        super.listInternal(
            uriInfo, securityContext, fieldsParam, filter, limitParam, before, after);
    applications
        .getData()
        .forEach(
            app -> {
              app.setEnabled(ApplicationHandler.getInstance().isEnabled(app.getName()));
              // Defense-in-depth: the list path does not inject runtime secrets today, but strip
              // them unconditionally so a future change that decrypts here cannot leak them.
              unsetAppRuntimeProperties(app);
              maskSecretsForPeople(securityContext, app);
            });
    return applications;
  }

  @GET
  @Path("/installed")
  @Operation(
      operationId = "listInstalledAppsInformation",
      summary = "List Entity Reference for installed application",
      description = "Get a list of applications ",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Installed Applications Entity Reference",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = AppRefList.class)))
      })
  public List<EntityReference> list(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext) {
    // Enumerating every installed app is the same read as the paged list endpoint, which the base
    // class gates, so it takes the same collection-level check rather than none.
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        getResourceContext());
    return repository.listAllAppsReference();
  }

  @GET
  @Path("/name/{name}/status")
  @Operation(
      operationId = "listAppRunRecords",
      summary = "List App Run Records",
      description =
          "Get a list of applications Run Record."
              + " Use cursor-based pagination to limit the number "
              + "entries in the list using `offset` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Installed Applications Runs",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = AppRunList.class)))
      })
  public ResultList<AppRunRecord> listAppRuns(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(description = "Limit records. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(1000)
          int limitParam,
      @Parameter(description = "Offset records. (0 to 1000000, default = 0)")
          @DefaultValue("0")
          @QueryParam("offset")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(1000)
          int offset,
      @Parameter(
              description = "Filter pipeline status after the given start timestamp",
              schema = @Schema(type = "number"))
          @QueryParam("startTs")
          Long startTs,
      @Parameter(
              description = "Filter pipeline status before the given end timestamp",
              schema = @Schema(type = "number"))
          @QueryParam("endTs")
          Long endTs) {
    authorizeAppOperation(securityContext, name, MetadataOperation.VIEW_ALL);
    App installation = repository.getByName(uriInfo, name, repository.getFields("id,pipelines"));
    ResultList<AppRunRecord> appRuns;
    if (installation.getAppType().equals(AppType.Internal)) {
      appRuns = repository.listAppRuns(installation, limitParam, offset);
    } else if (!installation.getPipelines().isEmpty()) {
      EntityReference pipelineRef = installation.getPipelines().get(0);
      IngestionPipelineRepository ingestionPipelineRepository =
          (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
      IngestionPipeline ingestionPipeline =
          ingestionPipelineRepository.get(
              uriInfo, pipelineRef.getId(), ingestionPipelineRepository.getFields(FIELD_OWNERS));
      appRuns =
          ingestionPipelineRepository
              .listExternalAppStatus(ingestionPipeline.getFullyQualifiedName(), startTs, endTs)
              .map(pipelineStatus -> convertPipelineStatus(installation, pipelineStatus));
    } else {
      throw new IllegalArgumentException("App does not have a scheduled deployment");
    }
    return sortRunsByStartTime(appRuns);
  }

  protected static AppRunRecord convertPipelineStatus(App app, PipelineStatus pipelineStatus) {
    return new AppRunRecord()
        .withAppId(app.getId())
        .withAppName(app.getName())
        .withStartTime(pipelineStatus.getStartDate())
        .withExecutionTime(
            pipelineStatus.getEndDate() == null
                ? System.currentTimeMillis() - pipelineStatus.getStartDate()
                : pipelineStatus.getEndDate() - pipelineStatus.getStartDate())
        .withEndTime(pipelineStatus.getEndDate())
        .withStatus(
            switch (pipelineStatus.getPipelineState()) {
              case QUEUED -> AppRunRecord.Status.PENDING;
              case SUCCESS -> AppRunRecord.Status.SUCCESS;
              case FAILED, PARTIAL_SUCCESS -> AppRunRecord.Status.FAILED;
              case RUNNING -> AppRunRecord.Status.RUNNING;
              case STOPPED -> AppRunRecord.Status.STOPPED;
            })
        .withConfig(pipelineStatus.getConfig())
        .withTriggeredBy(pipelineStatus.getTriggeredBy())
        .withProperties(
            pipelineStatus.getRunId() != null
                ? Map.of("pipelineRunId", pipelineStatus.getRunId())
                : null);
  }

  private ResultList<AppRunRecord> sortRunsByStartTime(ResultList<AppRunRecord> runs) {
    if (runs == null || nullOrEmpty(runs.getData())) {
      return runs;
    }
    List<AppRunRecord> sortedRuns = new ArrayList<>(runs.getData());
    sortedRuns.sort(
        Comparator.comparing(
            AppRunRecord::getStartTime, Comparator.nullsLast(Comparator.reverseOrder())));
    runs.setData(sortedRuns);
    return runs;
  }

  @GET
  @Path("/name/{name}/live-indexing-queue")
  @Operation(
      operationId = "listSearchIndexRetryQueue",
      summary = "List Search Index Retry Queue",
      description =
          "Get the current live indexing retry queue entries for the SearchIndexingApplication.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of retry queue records",
            content = @Content(mediaType = "application/json"))
      })
  public Response listRetryQueue(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(description = "Limit records. (1 to 1000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(0)
          @Max(1000)
          int limitParam,
      @Parameter(description = "Offset records. (0 to 1000000, default = 0)")
          @DefaultValue("0")
          @QueryParam("offset")
          @Min(0)
          int offset) {
    authorizeAppOperation(securityContext, name, MetadataOperation.VIEW_ALL);
    App app = repository.getByName(uriInfo, name, repository.getFields("id"));
    if (!"SearchIndexingApplication".equals(app.getName())) {
      throw new BadRequestException(
          "Live indexing queue is only available for SearchIndexingApplication");
    }
    CollectionDAO.SearchIndexRetryQueueDAO retryQueueDAO =
        Entity.getCollectionDAO().searchIndexRetryQueueDAO();
    var records =
        retryQueueDAO.listAll(limitParam, offset).stream()
            .map(
                record ->
                    new CollectionDAO.SearchIndexRetryQueueDAO.SearchIndexRetryRecord(
                        record.getEntityId(),
                        record.getEntityFqn(),
                        SearchIndexRetryQueue.visibleFailureReason(record.getFailureReason()),
                        record.getStatus(),
                        record.getEntityType(),
                        record.getRetryCount(),
                        record.getClaimedAt()))
            .toList();
    int total = retryQueueDAO.countAll();
    return Response.ok(new ResultList<>(records, offset, total)).build();
  }

  @GET
  @Path("/name/{name}/extension")
  @Operation(
      operationId = "listAppExtension",
      summary = "List App Extension data",
      description =
          "Get a list of applications Extension data."
              + " Use cursor-based pagination to limit the number "
              + "entries in the list using `offset` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Installed Applications Runs",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = AppExtension.class)))
      })
  public Response listAppExtension(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(description = "Limit records. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limitParam,
      @Parameter(description = "Offset records. (0 to 1000000, default = 0)")
          @DefaultValue("0")
          @QueryParam("offset")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int offset,
      @Parameter(
              description = "Filter pipeline status after the given start timestamp",
              schema = @Schema(type = "number"))
          @QueryParam("startTs")
          Long startTs,
      @Parameter(description = "Get the extension type", schema = @Schema(type = "string"))
          @QueryParam("extensionType")
          AppExtension.ExtensionType extensionType,
      @Parameter(
              description = "List extensions by name instead of id",
              schema = @Schema(type = "boolean"))
          @QueryParam("byName")
          @DefaultValue("false")
          boolean byName) {
    authorizeAppOperation(securityContext, name, MetadataOperation.VIEW_ALL);
    App installation = repository.getByName(uriInfo, name, repository.getFields("id"));
    if (startTs != null) {
      ResultList<AppExtension> appExtensionList =
          byName
              ? repository.listAppExtensionAfterTimeByName(
                  installation, startTs, limitParam, offset, AppExtension.class, extensionType)
              : repository.listAppExtensionAfterTimeById(
                  installation, startTs, limitParam, offset, AppExtension.class, extensionType);
      return Response.status(Response.Status.OK).entity(appExtensionList).build();
    }

    ResultList<AppExtension> appExtensionList =
        byName
            ? repository.listAppExtensionByName(
                installation, limitParam, offset, AppExtension.class, extensionType)
            : repository.listAppExtensionById(
                installation, limitParam, offset, AppExtension.class, extensionType);

    return Response.status(Response.Status.OK).entity(appExtensionList).build();
  }

  @GET
  @Path("/name/{name}/logs")
  @Operation(
      summary = "Retrieve all logs from last ingestion pipeline run for the application",
      description = "Get all logs from last ingestion pipeline run by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description =
                "JSON object with the task instance name of the ingestion on each key and log in the value",
            content = @Content(mediaType = "application/json")),
        @ApiResponse(responseCode = "404", description = "Logs for instance {id} is not found")
      })
  public Response getLastLogs(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(
              description = "Returns log chunk after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          @DefaultValue("")
          String after,
      @Parameter(
              description =
                  "Pipeline run ID to fetch logs for a specific run. "
                      + "If not provided, returns logs for the latest run.",
              schema = @Schema(type = "string"))
          @QueryParam("runId")
          String runId,
      @Parameter(
              description = "Maximum number of lines to return (only applies to streamable logs)",
              schema = @Schema(type = "integer"))
          @QueryParam("limit")
          @DefaultValue("1000")
          int limit) {
    authorizeAppOperation(securityContext, name, MetadataOperation.VIEW_ALL);
    App installation = repository.getByName(uriInfo, name, repository.getFields("id,pipelines"));
    if (installation.getAppType().equals(AppType.Internal)) {
      AppRunRecord latestRun = repository.getLatestAppRunsOptional(installation).orElse(null);
      if (latestRun == null) {
        return Response.status(Response.Status.NO_CONTENT).build();
      }
      return Response.status(Response.Status.OK).entity(latestRun).build();
    } else {
      if (!installation.getPipelines().isEmpty()) {
        EntityReference pipelineRef = installation.getPipelines().get(0);
        IngestionPipelineRepository ingestionPipelineRepository =
            (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
        IngestionPipeline ingestionPipeline =
            ingestionPipelineRepository.get(
                uriInfo,
                pipelineRef.getId(),
                ingestionPipelineRepository.getFields(
                    FIELD_OWNERS + ",pipelineStatuses,ingestionRunner"));
        Map<String, String> lastLogs =
            getAppLastLogs(ingestionPipelineRepository, ingestionPipeline, after, runId, limit);
        return Response.ok(lastLogs, MediaType.APPLICATION_JSON_TYPE).build();
      }
    }
    throw new BadRequestException("Failed to Get Logs for the Installation.");
  }

  private Map<String, String> getAppLastLogs(
      IngestionPipelineRepository ingestionPipelineRepository,
      IngestionPipeline ingestionPipeline,
      String after,
      String runId,
      int limit) {
    PipelineStatus latestStatus =
        IngestionPipelineRepository.latestPipelineStatus(ingestionPipeline);
    String effectiveRunId =
        !nullOrEmpty(runId) ? runId : (latestStatus != null ? latestStatus.getRunId() : null);
    if (readsAppRunLogsFromStorage(
        ingestionPipelineRepository, ingestionPipeline, effectiveRunId, latestStatus)) {
      if (!nullOrEmpty(effectiveRunId)) {
        UUID runUuid;
        try {
          runUuid = UUID.fromString(effectiveRunId);
        } catch (IllegalArgumentException e) {
          throw new BadRequestException("Invalid runId format: " + effectiveRunId);
        }
        Map<String, Object> raw =
            ingestionPipelineRepository.getLogs(
                ingestionPipeline.getFullyQualifiedName(), runUuid, after, limit);
        Map<String, String> lastLogs =
            raw.entrySet().stream()
                .filter(e -> e.getValue() != null)
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().toString()));
        Object logs = lastLogs.remove("logs");
        if (logs != null) {
          lastLogs.put(
              PipelineServiceClientInterface.taskKeyOf(
                  ingestionPipeline.getPipelineType().toString()),
              logs.toString());
        }
        return lastLogs;
      }
    }
    return pipelineServiceClient.getIngestionLogs(ingestionPipeline, after, runId);
  }

  private static boolean readsAppRunLogsFromStorage(
      IngestionPipelineRepository ingestionPipelineRepository,
      IngestionPipeline ingestionPipeline,
      String runId,
      PipelineStatus latestStatus) {
    boolean runGoing =
        ingestionPipelineRepository.isRunGoing(
            ingestionPipeline.getFullyQualifiedName(), runId, latestStatus);
    return ingestionPipelineRepository.readsRunLogsThroughLogStorage(
        ingestionPipeline, runId, runGoing);
  }

  @GET
  @Path("/name/{name}/runs/latest")
  @Operation(
      operationId = "latestAppRunRecord",
      summary = "Get Latest App Run Record",
      description = "Get a latest applications Run Record.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Installed Applications Runs",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = AppRunRecord.class)))
      })
  public Response listLatestAppRun(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(
              description = "Returns log chunk after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          @DefaultValue("")
          String after) {
    authorizeAppOperation(securityContext, name, MetadataOperation.VIEW_ALL);
    App installation = repository.getByName(uriInfo, name, repository.getFields("id,pipelines"));
    if (installation.getAppType().equals(AppType.Internal)) {
      AppRunRecord latestRun = repository.getLatestAppRunsOptional(installation).orElse(null);
      if (latestRun == null) {
        return Response.status(Response.Status.NO_CONTENT).build();
      }
      return Response.status(Response.Status.OK).entity(latestRun).build();
    } else {
      if (!installation.getPipelines().isEmpty()) {
        EntityReference pipelineRef = installation.getPipelines().get(0);
        IngestionPipelineRepository ingestionPipelineRepository =
            (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
        IngestionPipeline ingestionPipeline =
            ingestionPipelineRepository.get(
                uriInfo, pipelineRef.getId(), ingestionPipelineRepository.getFields(FIELD_OWNERS));
        PipelineStatus latestPipelineStatus =
            ingestionPipelineRepository.getLatestPipelineStatus(ingestionPipeline);
        Map<String, String> lastIngestionLogs =
            pipelineServiceClient.getLastIngestionLogs(ingestionPipeline, after);
        Map<String, Object> appRun = new HashMap<>();
        appRun.put("pipelineStatus", latestPipelineStatus);
        appRun.put("lastIngestionLogs", lastIngestionLogs);
        return Response.ok(appRun, MediaType.APPLICATION_JSON_TYPE).build();
      }
    }
    throw new BadRequestException("Failed to Get Logs for the Installation.");
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllInstalledApplications",
      summary = "List Installed Application versions",
      description = "Get a list of all the versions of a application identified by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of installed application versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the app", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    EntityHistory entityHistory = super.listVersionsInternal(securityContext, id);
    // Defense-in-depth: version snapshots are already stripped at storage time
    // (AppRepository.getFieldsHiddenFromHistory) and by the 2.0.0 migration, but strip each
    // returned snapshot too so this path never depends on those guarantees alone.
    List<Object> versions =
        entityHistory.getVersions().stream()
            .map(this::stripRuntimeSecretsFromSnapshot)
            .map(snapshot -> snapshotForCaller(securityContext, snapshot))
            .collect(Collectors.toList());
    entityHistory.setVersions(versions);
    return entityHistory;
  }

  @GET
  @Path("/{id}")
  @Operation(
      summary = "Get a app by Id",
      description = "Get a app by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The App",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = App.class))),
        @ApiResponse(responseCode = "404", description = "App for instance {id} is not found")
      })
  public App get(
      @Context UriInfo uriInfo,
      @Parameter(description = "Id of the App", schema = @Schema(type = "UUID")) @PathParam("id")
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
          Include include) {
    App app = getInternal(uriInfo, securityContext, id, fieldsParam, include);
    return withConfigurationForCaller(
        securityContext, app, include != Include.DELETED && !Boolean.TRUE.equals(app.getDeleted()));
  }

  @GET
  @Path("/name/{name}")
  @Operation(
      operationId = "getAppByName",
      summary = "Get a App by name",
      description = "Get a App by `name`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The App",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = App.class))),
        @ApiResponse(responseCode = "404", description = "App for instance {name} is not found")
      })
  public App getByName(
      @Context UriInfo uriInfo,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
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
          Include include) {
    App app = getByNameInternal(uriInfo, securityContext, name, fieldsParam, include);
    return withConfigurationForCaller(
        securityContext, app, include != Include.DELETED && !Boolean.TRUE.equals(app.getDeleted()));
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificAppVersion",
      summary = "Get a version of the App",
      description = "Get a version of the App by given `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "App",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = App.class))),
        @ApiResponse(
            responseCode = "404",
            description = "App for instance {id} and version {version} is not found")
      })
  public App getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the App", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "App version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    App app = super.getVersionInternal(securityContext, id, version);
    // Defense-in-depth: no upstream code sets runtime secrets on the version path today, but strip
    // them so the guarantee holds structurally rather than by that assumption.
    unsetAppRuntimeProperties(app);
    return maskSecretsForPeople(securityContext, app);
  }

  @POST
  @Operation(
      operationId = "createApplication",
      summary = "Create a Application",
      description = "Create a application",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Application",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = App.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext, @Valid CreateApp create) {
    authorizeBotConfiguration(securityContext, create);
    App app = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.CREATE),
        new CreateResourceContext<>(entityType, app));
    AppConfigurationSecrets.restoreMasked(app, null);
    limits.enforceLimits(
        securityContext,
        getResourceContext(),
        new OperationContext(APPLICATION, MetadataOperation.CREATE));
    validateConfigurationBeforeSave(app);
    if (SCHEDULED_TYPES.contains(app.getScheduleType())) {
      ApplicationHandler.getInstance()
          .installApplication(
              app,
              Entity.getCollectionDAO(),
              searchRepository,
              securityContext.getUserPrincipal().getName());
    }
    // We don't want to store this information
    unsetAppRuntimeProperties(app);
    return withConfigurationForCaller(securityContext, create(uriInfo, securityContext, app));
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchApplication",
      summary = "Updates a App",
      description = "Update an existing App using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patchApplication(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the App", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch)
      throws SchedulerException {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, patch),
        getResourceContextById(id, ResourceContextInterface.Operation.PATCH));
    App app = repository.get(null, id, repository.getFields("bot,pipelines"));
    if (app.getSystem()) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.systemEntityModifyNotAllowed(app.getName(), "SystemApp"));
    }
    // Re-scheduling the app is a side effect beyond the patched field, so a patch that reaches it
    // needs EditAll, not just permission on the field. A description-only patch leaves the schedule
    // alone — otherwise it could reinstall or, if the install fails, leave the app unscheduled.
    boolean reschedules =
        SCHEDULED_TYPES.contains(app.getScheduleType()) && touchesScheduleOrConfig(patch);
    if (reschedules) {
      authorizeAppOperation(securityContext, id, MetadataOperation.EDIT_ALL);
    }
    requireAcceptedPatch(securityContext, app, patch);
    validatePatchedConfiguration(app, patch);
    Response response = patchInternal(uriInfo, securityContext, id, patch);
    App updatedApp = (App) response.getEntity();
    if (reschedules) {
      AppScheduler.getInstance().deleteScheduledApplication(app);
      ApplicationHandler.getInstance()
          .installApplication(
              updatedApp,
              Entity.getCollectionDAO(),
              searchRepository,
              securityContext.getUserPrincipal().getName());
    }
    // We don't want to store this information
    unsetAppRuntimeProperties(updatedApp);
    return withConfigurationForCaller(securityContext, response);
  }

  private static final String APP_CONFIGURATION_FIELD = "appConfiguration";
  private static final String CONFIGURATION_COPY_REFUSED =
      "A patch cannot copy or move a value out of the app configuration.";
  private static final Set<String> SCHEDULE_OR_CONFIG_FIELDS =
      Set.of("appSchedule", APP_CONFIGURATION_FIELD);

  static boolean touchesConfiguration(JsonPatch patch) {
    return JsonPatchUtils.replacesWholeDocument(patch)
        || JsonUtils.extractPatchedFields(patch).contains(APP_CONFIGURATION_FIELD);
  }

  /**
   * Check the configuration a patch would store, before the patch is applied to the stored app. A
   * mask the patch sends back is checked as the stored secret it keeps.
   */
  private void validatePatchedConfiguration(App stored, JsonPatch patch) {
    if (touchesConfiguration(patch)) {
      App patched = JsonUtils.applyPatch(stored, patch, App.class);
      AppConfigurationSecrets.restoreMasked(patched, stored);
      validateConfigurationBeforeSave(patched);
    }
  }

  private void validateConfigurationBeforeSave(App app) {
    ApplicationHandler.getInstance()
        .validateConfigurationForSave(app, Entity.getCollectionDAO(), searchRepository);
  }

  /**
   * Whether a patch changes the schedule or configuration the app is installed with. A whole-document
   * replace may change either, also when other operations in the same patch name only other fields,
   * so it must still require EditAll and reschedule.
   */
  static boolean touchesScheduleOrConfig(JsonPatch patch) {
    return JsonPatchUtils.replacesWholeDocument(patch)
        || JsonUtils.extractPatchedFields(patch).stream()
            .anyMatch(SCHEDULE_OR_CONFIG_FIELDS::contains);
  }

  @PATCH
  @Path("/name/{fqn}")
  @Operation(
      operationId = "patchApplication",
      summary = "Updates a App by name.",
      description = "Update an existing App using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patchApplication(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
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
          JsonPatch patch)
      throws SchedulerException {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, patch),
        getResourceContextByName(fqn, ResourceContextInterface.Operation.PATCH));
    App app = repository.getByName(null, fqn, repository.getFields("bot,pipelines"));
    if (app.getSystem()) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.systemEntityModifyNotAllowed(app.getName(), "SystemApp"));
    }
    boolean reschedules =
        SCHEDULED_TYPES.contains(app.getScheduleType()) && touchesScheduleOrConfig(patch);
    if (reschedules) {
      authorizeAppOperation(securityContext, fqn, MetadataOperation.EDIT_ALL);
    }
    requireAcceptedPatch(securityContext, app, patch);
    validatePatchedConfiguration(app, patch);
    Response response = patchInternal(uriInfo, securityContext, fqn, patch);
    App updatedApp = (App) response.getEntity();
    if (reschedules) {
      AppScheduler.getInstance().deleteScheduledApplication(app);
      ApplicationHandler.getInstance()
          .installApplication(
              updatedApp,
              Entity.getCollectionDAO(),
              searchRepository,
              securityContext.getUserPrincipal().getName());
    }
    // We don't want to store this information
    unsetAppRuntimeProperties(updatedApp);
    return withConfigurationForCaller(securityContext, response);
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateApp",
      summary = "Create Or Update App",
      description = "Create or Update App, it it does not exist or update an existing KPI.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The updated Application Objective ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = App.class)))
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext, @Valid CreateApp create)
      throws SchedulerException {
    authorizeBotConfiguration(securityContext, create);
    App app = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    // Evaluate exactly what the base createOrUpdate below will evaluate: Create against the
    // incoming entity when the app is new, EditAll against the stored one when it already exists.
    // A coarser check here would pass for a caller whose EditAll is owner-scoped on the stored
    // app, and the scheduler would then be torn down for a request the authoritative check goes
    // on to reject. The stored entity is looked up twice as a result, which is the cost of gating
    // the side effect instead of leaving it ahead of authorization.
    ResourceContext<App> putResourceContext =
        getResourceContextByName(app.getName(), ResourceContextInterface.Operation.PUT);
    MetadataOperation putOperation = EntityUtil.createOrUpdateOperation(putResourceContext);
    ResourceContextInterface authorizedContext =
        putOperation == MetadataOperation.CREATE
            ? new CreateResourceContext<>(entityType, app)
            : putResourceContext;
    authorizer.authorize(
        securityContext, new OperationContext(entityType, putOperation), authorizedContext);
    keepStoredSecrets(securityContext, app, repository.findByNameOrNull(app.getName(), ALL));
    validateConfigurationBeforeSave(app);
    // The job is deleted and reinstalled before the store validates the request, so a zone the
    // repository would reject has to fail here first or the stored app ends up unscheduled.
    if (app.getAppSchedule() != null) {
      app.getAppSchedule().setTimezone(TimezoneUtil.normalize(app.getAppSchedule().getTimezone()));
    }
    AppScheduler.getInstance().deleteScheduledApplication(app);
    if (SCHEDULED_TYPES.contains(app.getScheduleType())) {
      ApplicationHandler.getInstance()
          .installApplication(
              app,
              Entity.getCollectionDAO(),
              searchRepository,
              securityContext.getUserPrincipal().getName());
    }
    // We don't want to store this information
    unsetAppRuntimeProperties(app);
    return withConfigurationForCaller(
        securityContext, createOrUpdate(uriInfo, securityContext, app));
  }

  private void authorizeBotConfiguration(SecurityContext securityContext, CreateApp create) {
    if (!nullOrEmpty(create.getBot()) || Boolean.TRUE.equals(create.getAllowBotImpersonation())) {
      authorizer.authorizeAdmin(securityContext);
    }
  }

  @DELETE
  @Path("/name/{name}")
  @Operation(
      operationId = "uninstallAppByName",
      summary = "Delete a App by name",
      description = "Delete a App by `name`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "400",
            description = "System entity {name} of type SystemApp can not be deleted."),
        @ApiResponse(responseCode = "404", description = "App for instance {name} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    authorizeAppOperation(securityContext, name, MetadataOperation.DELETE);
    App app =
        repository.getByName(uriInfo, name, repository.getFields("bot,pipelines"), ALL, false);
    if (app.getSystem()) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.systemEntityDeleteNotAllowed(app.getName(), "SystemApp"));
    }

    ApplicationHandler.getInstance()
        .performCleanup(
            app,
            Entity.getCollectionDAO(),
            searchRepository,
            securityContext.getUserPrincipal().getName());

    limits.invalidateCache(entityType);
    // Remove from Pipeline Service
    deleteApp(securityContext, app);
    return withConfigurationForCaller(
        securityContext, deleteByName(uriInfo, securityContext, name, true, hardDelete));
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "uninstallAppByName",
      summary = "Delete a App by Id",
      description = "Delete a App by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "400",
            description = "System entity {name} of type SystemApp can not be deleted."),
        @ApiResponse(responseCode = "404", description = "App for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the App", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    authorizeAppOperation(securityContext, id, MetadataOperation.DELETE);
    App app = repository.get(uriInfo, id, repository.getFields("bot,pipelines"), ALL, false);
    if (app.getSystem()) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.systemEntityDeleteNotAllowed(app.getName(), "SystemApp"));
    }

    ApplicationHandler.getInstance()
        .performCleanup(
            app,
            Entity.getCollectionDAO(),
            searchRepository,
            securityContext.getUserPrincipal().getName());

    // Remove from Pipeline Service
    deleteApp(securityContext, app);
    // Remove from repository
    return withConfigurationForCaller(
        securityContext, delete(uriInfo, securityContext, id, true, hardDelete));
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "uninstallAppByNameAsync",
      summary = "Asynchronously delete a App by Id",
      description = "Asynchronously delete a App by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "400",
            description = "System entity {name} of type SystemApp can not be deleted."),
        @ApiResponse(responseCode = "404", description = "App for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the App", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    App app = repository.get(uriInfo, id, repository.getFields("bot,pipelines"), ALL, false);
    if (app.getSystem()) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.systemEntityDeleteNotAllowed(app.getName(), "SystemApp"));
    }
    return deleteAppAsync(uriInfo, securityContext, id, true, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted KPI",
      description = "Restore a soft deleted App.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the App. ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = App.class)))
      })
  public Response restoreApp(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    Response response = restoreEntity(uriInfo, securityContext, restore.getId());
    if (response.getStatus() == Response.Status.OK.getStatusCode()) {
      App app = (App) response.getEntity();
      if (SCHEDULED_TYPES.contains(app.getScheduleType())) {
        ApplicationHandler.getInstance()
            .installApplication(
                app,
                Entity.getCollectionDAO(),
                searchRepository,
                securityContext.getUserPrincipal().getName());
      }
      // We don't want to store this information
      unsetAppRuntimeProperties(app);
    }
    return withConfigurationForCaller(securityContext, response);
  }

  @POST
  @Path("/schedule/{name}")
  @Operation(
      operationId = "scheduleApplication",
      summary = "Schedule an Application",
      description = "Schedule a application to be run on demand.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Application",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Response.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Application for instance {id} is not found")
      })
  public Response scheduleApplication(
      @Context UriInfo uriInfo,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Context SecurityContext securityContext) {
    App app =
        repository.getByName(uriInfo, name, new EntityUtil.Fields(repository.getAllowedFields()));
    authorizeAppOperation(securityContext, name, MetadataOperation.EDIT_ALL);
    if (SCHEDULED_TYPES.contains(app.getScheduleType())) {
      ApplicationHandler.getInstance()
          .installApplication(
              app,
              repository.getDaoCollection(),
              searchRepository,
              securityContext.getUserPrincipal().getName());

      return Response.status(Response.Status.OK).entity("App is Scheduled.").build();
    }
    throw new IllegalArgumentException("App is not of schedule type Scheduled.");
  }

  @POST
  @Path("/configure/{name}")
  @Operation(
      operationId = "configureApplication",
      summary = "Configure an Application",
      description = "Schedule a application to be run on demand.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Application",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Response.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Application for instance {id} is not found")
      })
  public Response configureApplication(
      @Context UriInfo uriInfo,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Context SecurityContext securityContext) {
    App app =
        repository.getByName(uriInfo, name, new EntityUtil.Fields(repository.getAllowedFields()));
    authorizeAppOperation(securityContext, name, MetadataOperation.EDIT_ALL);
    // The application will have the updated appConfiguration we can use to run the `configure`
    // logic
    ApplicationHandler.getInstance()
        .configureApplication(app, repository.getDaoCollection(), searchRepository);
    return Response.status(Response.Status.OK).entity("App has been configured.").build();
  }

  static boolean overridesConfiguredValue(
      App app, Map<String, Object> configPayload, Set<String> runtimeParameters) {
    if (configPayload == null || configPayload.isEmpty()) {
      return false;
    }
    Map<String, Object> configured = JsonUtils.getMap(app.getAppConfiguration());
    return configPayload.entrySet().stream()
        .filter(entry -> !runtimeParameters.contains(entry.getKey()))
        .anyMatch(entry -> !Objects.equals(configured.get(entry.getKey()), entry.getValue()));
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Path("/trigger/{name}")
  @Operation(
      operationId = "triggerApplicationRun",
      summary = "Trigger an Application run",
      description = "Trigger a Application run by name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Application trigger status code",
            content = @Content(mediaType = "application/json")),
        @ApiResponse(
            responseCode = "404",
            description = "Application for instance {id} is not found"),
        @ApiResponse(responseCode = "409", description = "The application is already running")
      })
  public Response triggerApplicationRun(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @RequestBody(
              description =
                  "Configuration payload. Keys will be added to the current configuration. Delete keys by setting them to null.",
              content = @Content(mediaType = MediaType.APPLICATION_JSON))
          Map<String, Object> configPayload) {
    EntityUtil.Fields fields = getFields(String.format("%s,bot,pipelines", FIELD_OWNERS));
    App app = repository.getByName(uriInfo, name, fields);
    authorizeAppOperation(securityContext, name, MetadataOperation.TRIGGER);
    if (Boolean.FALSE.equals(ApplicationHandler.getInstance().isEnabled(name))) {
      throw AppException.byMessage(
          name, "NotEnabled", "App is not enabled. Enable it from the server configuration.");
    }
    String triggeredBy = securityContext.getUserPrincipal().getName();
    if (app.getAppType().equals(AppType.Internal)) {
      NativeApplication application =
          ApplicationHandler.getInstance()
              .initializeApplicationForTrigger(
                  app, Entity.getCollectionDAO(), searchRepository, triggeredBy);
      authorizeConfigurationOverride(
          securityContext, app, configPayload, application.getRuntimeTriggerParameters());
      AppTrigger trigger = application.prepareTrigger(configPayload);
      if (!trigger.authRequests().isEmpty()) {
        authorizer.authorizeRequests(
            securityContext, trigger.authRequests(), AuthorizationLogic.ALL);
      }
      trigger.run();
      return Response.status(Response.Status.OK).build();
    } else {
      authorizeConfigurationOverride(securityContext, app, configPayload, Set.of());
      if (!app.getPipelines().isEmpty()) {
        IngestionPipeline ingestionPipeline = getIngestionPipeline(uriInfo, securityContext, app);
        ServiceEntityInterface service =
            Entity.getEntity(ingestionPipeline.getService(), "", Include.NON_DELETED);

        if (app.getSupportsIngestionRunner()) {
          service.setIngestionRunner(app.getIngestionRunner());
        }

        PipelineServiceClientResponse response =
            pipelineServiceClient.runPipeline(ingestionPipeline, service, configPayload);
        ((IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE))
            .recordQueuedPipelineStatus(
                uriInfo,
                ingestionPipeline.getFullyQualifiedName(),
                response.getRunId(),
                triggeredBy);
        return Response.status(response.getCode()).entity(response).build();
      }
    }
    throw new BadRequestException("Failed to trigger application.");
  }

  @POST
  @Path("/stop/{name}")
  @Operation(
      operationId = "stopApplicationRun",
      summary = "Stop a Application run",
      description = "Stop a application run by name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Application stopped status code",
            content = @Content(mediaType = "application/json")),
        @ApiResponse(
            responseCode = "404",
            description = "Application for instance {id} is not found")
      })
  public Response stopApplicationRun(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(
              description = "Pipeline run ID to stop a specific run",
              schema = @Schema(type = "string"))
          @QueryParam("runId")
          String runId) {
    EntityUtil.Fields fields = getFields(String.format("%s,bot,pipelines", FIELD_OWNERS));
    App app = repository.getByName(uriInfo, name, fields);
    authorizeAppOperation(securityContext, name, MetadataOperation.TRIGGER);
    if (Boolean.TRUE.equals(app.getSupportsInterrupt())) {
      if (app.getAppType().equals(AppType.Internal)) {
        Thread.ofVirtual()
            .name("om-app-stop-" + name)
            .start(() -> AppScheduler.getInstance().stopApplicationRun(app));
        return Response.status(Response.Status.OK)
            .entity("Application stop in progress. Please check status via.")
            .build();
      } else {
        if (nullOrEmpty(app.getPipelines())) {
          throw new BadRequestException(
              String.format(
                  "Application [%s] supports interrupts but has no associated pipeline configured.",
                  name));
        }
        IngestionPipeline ingestionPipeline = getIngestionPipeline(uriInfo, securityContext, app);
        if (runId != null && !runId.isBlank()) {
          return stopSpecificRun(uriInfo, ingestionPipeline, runId);
        } else {
          return stopAllRuns(app, ingestionPipeline);
        }
      }
    }
    throw new BadRequestException("Application does not support Interrupts.");
  }

  private Response stopSpecificRun(
      UriInfo uriInfo, IngestionPipeline ingestionPipeline, String runId) {
    markPipelineStatusAsStopped(ingestionPipeline, runId);
    PipelineServiceClientResponse killResponse;
    try {
      killResponse = pipelineServiceClient.killIngestionRun(ingestionPipeline, runId);
    } catch (Exception e) {
      LOG.error(
          "Kill request for run [{}] on pipeline [{}] failed after DB update. Workflow may still be running.",
          runId,
          ingestionPipeline.getFullyQualifiedName(),
          e);
      return Response.status(Response.Status.BAD_GATEWAY)
          .entity(
              new PipelineServiceClientResponse()
                  .withCode(Response.Status.BAD_GATEWAY.getStatusCode())
                  .withReason(e.getMessage())
                  .withPlatform(pipelineServiceClient.getPlatform()))
          .build();
    }
    return toStopResponse(killResponse);
  }

  private Response stopAllRuns(App app, IngestionPipeline ingestionPipeline) {
    Long runStartTime =
        repository
            .getLatestAppRunsOptional(app, ingestionPipeline.getService().getId())
            .map(AppRunRecord::getStartTime)
            .orElse(null);
    markLatestPipelineStatusAsStopped(ingestionPipeline, runStartTime);
    PipelineServiceClientResponse killResponse;
    try {
      killResponse = pipelineServiceClient.killIngestion(ingestionPipeline);
    } catch (Exception e) {
      LOG.error(
          "Kill request for pipeline [{}] failed after DB update. Workflows may still be running.",
          ingestionPipeline.getFullyQualifiedName(),
          e);
      return Response.status(Response.Status.BAD_GATEWAY)
          .entity(
              new PipelineServiceClientResponse()
                  .withCode(Response.Status.BAD_GATEWAY.getStatusCode())
                  .withReason(e.getMessage())
                  .withPlatform(pipelineServiceClient.getPlatform()))
          .build();
    }
    return toStopResponse(killResponse);
  }

  private void markPipelineStatusAsStopped(IngestionPipeline ingestionPipeline, String runId) {
    IngestionPipelineRepository ingestionPipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    try {
      PipelineStatus status =
          ingestionPipelineRepository.getPipelineStatus(
              ingestionPipeline.getFullyQualifiedName(), runId);
      if (status == null) {
        LOG.warn(
            "Pipeline status not found in DB for run [{}] on pipeline [{}]. Proceeding with kill but DB state will remain inconsistent.",
            runId,
            ingestionPipeline.getFullyQualifiedName());
        return;
      }
      if (!PipelineStatusUtils.isTerminalState(status.getPipelineState())) {
        status.setPipelineState(PipelineStatusType.STOPPED);
        status.setEndDate(System.currentTimeMillis());
        // Use updatePipelineStatusByRunId instead of addPipelineStatus to avoid overwriting
        // the pipeline-level current status. When stopping a specific run, other runs may still
        // be active and their status should not be affected.
        ingestionPipelineRepository.updatePipelineStatusByRunId(
            ingestionPipeline.getFullyQualifiedName(), status);
      }
    } catch (Exception e) {
      LOG.error(
          "Failed to mark run [{}] as STOPPED in DB for pipeline [{}]. Kill will proceed but DB status may remain inconsistent.",
          runId,
          ingestionPipeline.getFullyQualifiedName(),
          e);
    }
  }

  private void markLatestPipelineStatusAsStopped(
      IngestionPipeline ingestionPipeline, Long runStartTime) {
    IngestionPipelineRepository ingestionPipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
    long now = System.currentTimeMillis();
    long startTs = runStartTime != null ? runStartTime : now - TimeUnit.HOURS.toMillis(1);
    ResultList<PipelineStatus> statuses;
    try {
      statuses =
          ingestionPipelineRepository.listPipelineStatus(
              ingestionPipeline.getFullyQualifiedName(), startTs, now);
    } catch (Exception e) {
      LOG.error(
          "Failed to list pipeline statuses for [{}]. Kill will proceed but DB statuses may remain inconsistent.",
          ingestionPipeline.getFullyQualifiedName(),
          e);
      return;
    }
    for (PipelineStatus status : statuses.getData()) {
      if (status.getRunId() == null || status.getRunId().isBlank()) {
        continue;
      }
      if (!PipelineStatusUtils.isTerminalState(status.getPipelineState())) {
        markPipelineStatusAsStopped(ingestionPipeline, status.getRunId());
      }
    }
  }

  private Response toStopResponse(PipelineServiceClientResponse killResponse) {
    int code = killResponse.getCode();
    if (code >= 200 && code < 300) {
      return Response.status(code).entity(killResponse).build();
    }
    if (code == 404) {
      LOG.warn(
          "Kill request returned 404 — workflow already completed. DB status already marked STOPPED.");
      return Response.ok(killResponse).build();
    }
    LOG.error(
        "Kill request returned unexpected code [{}]. DB status already marked STOPPED but workflow may still be running.",
        code);
    return Response.status(Response.Status.BAD_GATEWAY).entity(killResponse).build();
  }

  @POST
  @Path("/deploy/{name}")
  @Operation(
      operationId = "deployApplicationToQuartzOrIngestion",
      summary = "Deploy App to Quartz or Ingestion",
      description = "Deploy App to Quartz or Ingestion.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Application trigger status code",
            content = @Content(mediaType = "application/json")),
        @ApiResponse(
            responseCode = "404",
            description = "Application for instance {id} is not found")
      })
  public Response deployApplicationFlow(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the App", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    EntityUtil.Fields fields = getFields(String.format("%s,bot,pipelines", FIELD_OWNERS));
    App app = repository.getByName(uriInfo, name, fields);
    authorizeAppOperation(securityContext, name, MetadataOperation.DEPLOY);
    if (Boolean.FALSE.equals(ApplicationHandler.getInstance().isEnabled(name))) {
      throw AppException.byMessage(
          name, "NotEnabled", "App is not enabled. Enable it from the server configuration.");
    }
    if (app.getAppType().equals(AppType.Internal)) {
      ApplicationHandler.getInstance()
          .installApplication(
              app,
              Entity.getCollectionDAO(),
              searchRepository,
              securityContext.getUserPrincipal().getName());
      return Response.status(Response.Status.OK).entity("Application Deployed").build();
    } else {
      if (!app.getPipelines().isEmpty()) {
        IngestionPipeline ingestionPipeline = getIngestionPipeline(uriInfo, securityContext, app);
        ServiceEntityInterface service =
            Entity.getEntity(ingestionPipeline.getService(), "", Include.NON_DELETED);

        if (app.getSupportsIngestionRunner()) {
          service.setIngestionRunner(app.getIngestionRunner());
        }

        IngestionPipelineRepository ingestionPipelineRepository =
            (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);
        PipelineServiceClientResponse status =
            ingestionPipelineRepository.deployIngestionPipeline(ingestionPipeline, service);
        if (status.getCode() == 200) {
          ingestionPipelineRepository.createOrUpdate(
              uriInfo, ingestionPipeline, securityContext.getUserPrincipal().getName());
        } else {
          ingestionPipeline.setDeployed(false);
        }
        return Response.status(status.getCode()).entity(status).build();
      }
    }
    throw new InternalServerErrorException("Failed to deploy application.");
  }

  // Authorization runs at the request boundary, before any scheduler or pipeline-service call,
  // so a rejected request cannot leave the application in a changed state.
  private void authorizeAppOperation(
      SecurityContext securityContext, String name, MetadataOperation operation) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, operation),
        getResourceContextByName(name));
  }

  private void authorizeConfigurationOverride(
      SecurityContext securityContext,
      App app,
      Map<String, Object> configPayload,
      Set<String> runtimeParameters) {
    if (overridesConfiguredValue(app, configPayload, runtimeParameters)) {
      authorizeAppOperation(securityContext, app.getName(), MetadataOperation.EDIT_ALL);
    }
  }

  private void authorizeAppOperation(
      SecurityContext securityContext, UUID id, MetadataOperation operation) {
    authorizer.authorize(
        securityContext, new OperationContext(entityType, operation), getResourceContextById(id));
  }

  private void decryptOrNullify(
      SecurityContext securityContext,
      IngestionPipeline ingestionPipeline,
      String botName,
      boolean forceNotMask) {
    SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
    try {
      authorizer.authorize(
          securityContext,
          new OperationContext(entityType, MetadataOperation.VIEW_ALL),
          getResourceContextById(ingestionPipeline.getId()));
    } catch (AuthorizationException e) {
      ingestionPipeline.getSourceConfig().setConfig(null);
    }
    secretsManager.decryptIngestionPipeline(ingestionPipeline);
    OpenMetadataConnection openMetadataServerConnection =
        new OpenMetadataConnectionBuilder(openMetadataApplicationConfig, botName).build();
    ingestionPipeline.setOpenMetadataServerConnection(
        secretsManager.encryptOpenMetadataConnection(openMetadataServerConnection, false));
    if (authorizer.shouldMaskPasswords(securityContext) && !forceNotMask) {
      EntityMaskerFactory.getEntityMasker().maskIngestionPipeline(ingestionPipeline);
    }
  }

  private IngestionPipeline getIngestionPipeline(
      UriInfo uriInfo, SecurityContext securityContext, App app) {
    EntityReference pipelineRef = app.getPipelines().get(0);
    IngestionPipelineRepository ingestionPipelineRepository =
        (IngestionPipelineRepository) Entity.getEntityRepository(Entity.INGESTION_PIPELINE);

    IngestionPipeline ingestionPipeline =
        ingestionPipelineRepository.get(
            uriInfo, pipelineRef.getId(), ingestionPipelineRepository.getFields(FIELD_OWNERS));

    ingestionPipeline.setOpenMetadataServerConnection(app.getOpenMetadataServerConnection());
    decryptOrNullify(securityContext, ingestionPipeline, app.getBot().getName(), true);

    return ingestionPipeline;
  }

  private void deleteApp(SecurityContext securityContext, App installedApp) {
    ApplicationHandler.getInstance()
        .uninstallApplication(installedApp, Entity.getCollectionDAO(), searchRepository);

    if (installedApp.getAppType().equals(AppType.Internal)) {
      try {
        AppScheduler.getInstance().deleteScheduledApplication(installedApp);
      } catch (SchedulerException ex) {
        LOG.error("Failed in delete Application from Scheduler.", ex);
        throw new InternalServerErrorException("Failed in Delete App from Scheduler.");
      }
    } else {
      if (!nullOrEmpty(installedApp.getPipelines())) {
        IngestionPipeline ingestionPipeline =
            getIngestionPipeline(null, securityContext, installedApp);
        try {
          pipelineServiceClient.deletePipeline(ingestionPipeline);
        } catch (Exception ex) {
          LOG.error("Failed in Pipeline Service Client : ", ex);
        }
      }
    }
  }

  public Response deleteAppAsync(
      UriInfo uriInfo,
      SecurityContext securityContext,
      UUID id,
      boolean recursive,
      boolean hardDelete) {
    String jobId = UUID.randomUUID().toString();
    App app;
    Response response;

    OperationContext operationContext = new OperationContext(entityType, MetadataOperation.DELETE);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    app = repository.get(uriInfo, id, repository.getFields("bot,pipelines"), Include.ALL, false);
    String userName = securityContext.getUserPrincipal().getName();

    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.APP_OPERATION,
            jobId,
            ImpersonationContext.propagate(
                () -> {
                  try {
                    ApplicationHandler.getInstance()
                        .performCleanup(app, Entity.getCollectionDAO(), searchRepository, userName);

                    // Remove from Pipeline Service
                    deleteApp(securityContext, app);

                    // Remove from repository
                    RestUtil.DeleteResponse<App> deleteResponse =
                        repository.delete(userName, id, recursive, hardDelete);

                    if (hardDelete) {
                      limits.invalidateCache(entityType);
                    }

                    repository.storeChangeEventForAsyncOperation(
                        deleteResponse.entity(), deleteResponse.changeType(), recursive, userName);
                    WebsocketNotificationHandler.sendDeleteOperationCompleteNotification(
                        jobId, securityContext, deleteResponse.entity());
                  } catch (Exception e) {
                    WebsocketNotificationHandler.sendDeleteOperationFailedNotification(
                        jobId, securityContext, app, e.getMessage());
                  }
                }));

    response =
        Response.accepted()
            .entity(
                new DeleteEntityResponse(
                    jobId,
                    "Delete operation initiated for " + app.getName(),
                    app.getName(),
                    hardDelete,
                    recursive))
            .build();

    return response;
  }
}
