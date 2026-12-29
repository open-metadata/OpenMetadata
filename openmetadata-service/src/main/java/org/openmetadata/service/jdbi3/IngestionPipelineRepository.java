/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_FIELDS_CHANGED;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.Entity.INGESTION_PIPELINE;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.annotations.VisibleForTesting;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.json.JSONObject;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.configuration.LogStorageConfiguration;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.PipelineServiceClientConfiguration;
import org.openmetadata.schema.entity.applications.configuration.ApplicationConfig;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipelineCheckpoint;
import org.openmetadata.schema.entity.services.ingestionPipelines.OperationMetricsBatch;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatus;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.services.ingestionPipelines.ProgressUpdate;
import org.openmetadata.schema.entity.services.ingestionPipelines.ProgressUpdateType;
import org.openmetadata.schema.entity.services.ingestionPipelines.ServiceProgressEvent;
import org.openmetadata.schema.metadataIngestion.ApplicationPipeline;
import org.openmetadata.schema.metadataIngestion.LogLevels;
import org.openmetadata.schema.security.secrets.SecretsManagerProvider;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.ClassificationLanguage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.sdk.RunOptions;
import org.openmetadata.sdk.exception.IngestionRunnerUnavailableException;
import org.openmetadata.sdk.exception.PipelineServiceClientException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.cache.ListCountCache;
import org.openmetadata.service.clients.pipeline.MeteredPipelineServiceClient;
import org.openmetadata.service.clients.pipeline.noop.NoopClient;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ExtensionRecord;
import org.openmetadata.service.logstorage.DefaultLogStorage;
import org.openmetadata.service.logstorage.LogStorageInterface;
import org.openmetadata.service.monitoring.IngestionProgressTracker;
import org.openmetadata.service.monitoring.IngestionProgressTracker.ProgressState;
import org.openmetadata.service.monitoring.IngestionProgressTracker.ServiceProgressSnapshot;
import org.openmetadata.service.monitoring.ServiceProgressStreamer;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineResource;
import org.openmetadata.service.resources.services.ingestionpipelines.ProgressSseManager;
import org.openmetadata.service.secrets.DBSecretsManager;
import org.openmetadata.service.secrets.SecretMapOwnership;
import org.openmetadata.service.secrets.SecretMapOwnership.WriteContext;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManager.SecretInventory;
import org.openmetadata.service.secrets.SecretsManagerFactory;
import org.openmetadata.service.secrets.masker.EntityMaskerFactory;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.IngestionPipelineBuilder;
import org.openmetadata.service.util.OpenMetadataConnectionBuilder;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.TimezoneUtil;

@Slf4j
@Repository(name = "IngestionPipelineRepository")
public class IngestionPipelineRepository extends EntityRepository<IngestionPipeline> {

  private static final String UPDATE_FIELDS =
      "sourceConfig,airflowConfig,loggerLevel,enabled,deployed,processingEngine";
  private static final String PATCH_FIELDS =
      "sourceConfig,airflowConfig,loggerLevel,enabled,deployed,processingEngine";
  private static final String SOURCE_CONFIG_TYPE = "type";
  private static final String SOURCE_CONFIG_CLASSIFICATION_LANGUAGE = "classificationLanguage";
  private static final String SOURCE_CONFIG_SPACY_MODEL = "spacyModel";
  private static final int MAX_SPACY_MODEL_LENGTH = 128;
  private static final Pattern SPACY_MODEL_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*$");
  private static final String SOURCE_CONFIG_TYPE_REQUIRED = "sourceConfig.config.type is required";
  private static final String SOURCE_CONFIG_OBJECT_REQUIRED =
      "sourceConfig.config must be an object with type";
  private static final String INVALID_SPACY_MODEL =
      "sourceConfig.config.spacyModel must be an installed spaCy model package name matching"
          + " ^[A-Za-z][A-Za-z0-9_]*$ (max 128 characters)";
  private static final String SPACY_MODEL_NOT_ALLOWED_FOR_ANY_LANGUAGE =
      "sourceConfig.config.spacyModel cannot be set when"
          + " sourceConfig.config.classificationLanguage is 'any'";

  private static final String PIPELINE_STATUS_JSON_SCHEMA = "ingestionPipelineStatus";
  public static final String PIPELINE_STATUS_EXTENSION = "ingestionPipeline.pipelineStatus";
  private static final String RUN_ID_EXTENSION_KEY = "runId";
  // Each extra pass needs another delete or restore to commit while the last call was at the
  // runner; the cap keeps a pipeline flipped over and over from looping.
  static final int MAX_SCHEDULE_PASSES = 3;
  // What a delete's first pause found the schedule doing, so a restore resumes only one it paused.
  // A hard delete removes the rows; a pause still in flight when it lands can leave one.
  static final String SCHEDULE_BEFORE_DELETE_EXTENSION = "ingestionPipeline.scheduleBeforeDelete";
  private static final String SCHEDULE_BEFORE_DELETE_SCHEMA = "scheduleBeforeDelete";
  public static final Set<PipelineStatusType> FINISHED_RUN_STATES =
      Set.of(
          PipelineStatusType.SUCCESS,
          PipelineStatusType.FAILED,
          PipelineStatusType.PARTIAL_SUCCESS,
          PipelineStatusType.STOPPED);
  private static final int DEFAULT_RECENT_RUN_LIMIT = 5;
  private static final int DEFAULT_QUEUED_STATUS_TIMEOUT_SECONDS = 3600;
  private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-z0-9]+");
  private static final Pattern NON_ALPHANUMERIC_ANY_CASE = Pattern.compile("[^A-Za-z0-9]+");
  private static final String RUNNER_NAME_SEPARATOR = "-";
  private static final String RUNNER_NAME_TAKEN =
      "Ingestion pipeline '%s' cannot be sent to the ingestion runner: the runner knows it by the"
          + " same name as the deployed pipeline '%s'. Recreate one of the two under another name.";

  /**
   * Set only inside {@link #forceDelete}, which clears it in a {@code finally}: its runner teardown
   * tolerates an unreachable runner and records here whether it skipped the cleanup.
   */
  private static final ThreadLocal<ForcedRunnerCleanup> FORCED_RUNNER_CLEANUP = new ThreadLocal<>();

  private static final class ForcedRunnerCleanup {
    private final UUID pipelineId;
    private boolean wasSkipped;

    private ForcedRunnerCleanup(UUID pipelineId) {
      this.pipelineId = pipelineId;
    }
  }

  @Setter private PipelineServiceClientInterface pipelineServiceClient;
  @Setter @Getter private LogStorageInterface logStorage;
  @Setter @Getter private LogStorageConfiguration logStorageConfiguration;
  @Setter @Getter private IngestionProgressTracker progressTracker;

  // HTTP/2 metrics tracking
  private static long http2RequestCount = 0;
  private static long http1RequestCount = 0;
  private static long activeStreams = 0;

  @Getter private final OpenMetadataApplicationConfig openMetadataApplicationConfig;

  public IngestionPipelineRepository(OpenMetadataApplicationConfig config) {
    super(
        IngestionPipelineResource.COLLECTION_PATH,
        Entity.INGESTION_PIPELINE,
        IngestionPipeline.class,
        Entity.getCollectionDAO().ingestionPipelineDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS);
    this.supportsSearch = true;
    this.openMetadataApplicationConfig = config;
  }

  private static final String SORT_ORDER_DESC = "desc";

  /**
   * When the filter carries {@code sortField=displayName}, list forward ordered by the value the
   * UI's Name column renders ({@code displayName ?? name}) instead of the raw {@code name}, keeping
   * keyset pagination. Otherwise the default name-ordered listing applies.
   *
   * <p>Overriding this seam — rather than forking the resource's {@code listInternal} — keeps
   * authorization, the domain filter and cursor validation shared with the normal list, so the two
   * orderings cannot drift (collate#3919).
   */
  @Override
  public ResultList<IngestionPipeline> listAfter(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limitParam, String after) {
    ResultList<IngestionPipeline> result;
    if (nullOrEmpty(filter.getSortField())) {
      result = super.listAfter(uriInfo, fields, filter, limitParam, after);
    } else {
      result = forwardDisplayNamePage(uriInfo, fields, filter, limitParam, after);
    }
    return result;
  }

  @Override
  public ResultList<IngestionPipeline> listBefore(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limitParam, String before) {
    ResultList<IngestionPipeline> result;
    if (nullOrEmpty(filter.getSortField())) {
      result = super.listBefore(uriInfo, fields, filter, limitParam, before);
    } else {
      result = beforeDisplayNamePage(uriInfo, fields, filter, limitParam, before);
    }
    return result;
  }

  private boolean isAscending(ListFilter filter) {
    return !SORT_ORDER_DESC.equalsIgnoreCase(filter.getSortOrder());
  }

  /** First page (no {@code after}) or a forward page from an {@code after} cursor. */
  private ResultList<IngestionPipeline> forwardDisplayNamePage(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limitParam, String after) {
    int total = ListCountCache.getOrCompute(entityType, filter, () -> dao.listCount(filter));
    List<IngestionPipeline> entities = new ArrayList<>();
    String beforeCursor = null;
    String afterCursor = null;
    if (limitParam > 0) {
      EntityDAO.KeysetDirection direction = EntityDAO.KeysetDirection.of(isAscending(filter));
      entities =
          hydrateByDisplayName(
              forwardJsons(filter, direction, limitParam, after), fields, uriInfo, filter);
      beforeCursor = forwardBeforeCursor(after, entities);
      if (entities.size() > limitParam) {
        entities.remove(limitParam);
        afterCursor = displayNameCursorValue(entities.get(limitParam - 1));
      }
    }
    return getResultList(entities, beforeCursor, afterCursor, total);
  }

  private List<String> forwardJsons(
      ListFilter filter, EntityDAO.KeysetDirection direction, int limitParam, String after) {
    // getCondition registers derived bind params on the filter and the serviceType variant is a
    // join the plain ListFilter condition cannot express, so resolve the scope once.
    String condition = ingestionPipelineDAO().displayNameSortCondition(filter);
    String displayExpr = ingestionPipelineDAO().displayNameSortExpression();
    List<String> jsons;
    if (nullOrEmpty(after)) {
      jsons =
          ingestionPipelineDAO()
              .listByDisplayName(
                  filter.getQueryParams(),
                  condition,
                  displayExpr,
                  direction.order(),
                  limitParam + 1);
    } else {
      DisplayNameCursor cursor = parseDisplayNameCursor(after);
      jsons =
          ingestionPipelineDAO()
              .listAfterByDisplayName(
                  filter.getQueryParams(),
                  condition,
                  displayExpr,
                  direction.order(),
                  direction.forward(),
                  limitParam + 1,
                  cursor.displayName(),
                  cursor.id());
    }
    return jsons;
  }

  /** Backward page from a {@code before} cursor; the DAO walks reverse then re-sorts the page. */
  private ResultList<IngestionPipeline> beforeDisplayNamePage(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limitParam, String before) {
    int total = ListCountCache.getOrCompute(entityType, filter, () -> dao.listCount(filter));
    List<IngestionPipeline> entities = new ArrayList<>();
    String beforeCursor = null;
    String afterCursor = null;
    if (limitParam > 0) {
      EntityDAO.KeysetDirection direction = EntityDAO.KeysetDirection.of(isAscending(filter));
      entities =
          hydrateByDisplayName(
              beforeJsons(filter, direction, limitParam, before), fields, uriInfo, filter);
      if (entities.size() > limitParam) {
        entities.remove(0);
        beforeCursor = displayNameCursorValue(entities.get(0));
      }
      // Empty page = cursor valid but every earlier row was deleted concurrently. Echo the caller's
      // cursor rather than null, which reads as end-of-pagination. Mirrors listBefore.
      afterCursor =
          entities.isEmpty()
              ? RestUtil.decodeCursor(before)
              : displayNameCursorValue(entities.get(entities.size() - 1));
    }
    return getResultList(entities, beforeCursor, afterCursor, total);
  }

  private List<String> beforeJsons(
      ListFilter filter, EntityDAO.KeysetDirection direction, int limitParam, String before) {
    String condition = ingestionPipelineDAO().displayNameSortCondition(filter);
    String displayExpr = ingestionPipelineDAO().displayNameSortExpression();
    DisplayNameCursor cursor = parseDisplayNameCursor(before);
    return ingestionPipelineDAO()
        .listBeforeByDisplayName(
            filter.getQueryParams(),
            condition,
            displayExpr,
            direction.order(),
            direction.reverseOrder(),
            direction.backward(),
            limitParam + 1,
            cursor.displayName(),
            cursor.id());
  }

  private CollectionDAO.IngestionPipelineDAO ingestionPipelineDAO() {
    return Entity.getCollectionDAO().ingestionPipelineDAO();
  }

  /**
   * {@link ResultList} base64-encodes whatever cursor it is handed, so both branches have to yield
   * the decoded form: {@link #displayNameCursorValue} produces raw JSON, and the echoed cursor
   * arrived off the wire already encoded.
   */
  @VisibleForTesting
  String forwardBeforeCursor(String after, List<IngestionPipeline> entities) {
    String beforeCursor = null;
    if (!nullOrEmpty(after)) {
      beforeCursor =
          entities.isEmpty()
              ? RestUtil.decodeCursor(after)
              : displayNameCursorValue(entities.get(0));
    }
    return beforeCursor;
  }

  private List<IngestionPipeline> hydrateByDisplayName(
      List<String> jsons, Fields fields, UriInfo uriInfo, ListFilter filter) {
    List<IngestionPipeline> entities = JsonUtils.readObjects(jsons, IngestionPipeline.class);
    setFieldsInBulk(fields, entities, filter);
    entities.forEach(entity -> withHref(uriInfo, entity));
    return entities;
  }

  @VisibleForTesting
  DisplayNameCursor parseDisplayNameCursor(String cursor) {
    Map<String, String> cursorMap = parseCursorMap(RestUtil.decodeCursor(cursor));
    String displayName = cursorMap.get("displayNameSort");
    String id = cursorMap.get("id");
    if (displayName == null || id == null || id.isBlank()) {
      throw new BadRequestException("Invalid cursor for sortField pagination");
    }
    return new DisplayNameCursor(displayName, id);
  }

  /**
   * Reproduces the ORDER BY expression — {@code COALESCE(NULLIF(displayName,''), name)} — as the
   * cursor's sort key. The value is carried verbatim (no truncation and not case-folded), so it
   * matches the un-truncated SQL expression exactly and comparison stays inside the database.
   */
  @VisibleForTesting
  String displayNameCursorValue(IngestionPipeline pipeline) {
    String displayName = pipeline.getDisplayName();
    String sortKey = nullOrEmpty(displayName) ? pipeline.getName() : displayName;
    return JsonUtils.pojoToJson(
        Map.of(
            "displayNameSort", sortKey == null ? "" : sortKey, "id", pipeline.getId().toString()));
  }

  @VisibleForTesting
  record DisplayNameCursor(String displayName, String id) {}

  /** A display-name ordered listing pages on that key, so a cursor built from a row carries it. */
  @Override
  public String getCursorValue(IngestionPipeline pipeline, ListFilter filter) {
    return filter == null || nullOrEmpty(filter.getSortField())
        ? super.getCursorValue(pipeline, filter)
        : displayNameCursorValue(pipeline);
  }

  @Override
  public void setFullyQualifiedName(IngestionPipeline ingestionPipeline) {
    EntityReference service = resolveService(ingestionPipeline);
    ingestionPipeline.withService(service);
    ingestionPipeline.setFullyQualifiedName(
        FullyQualifiedName.add(service.getFullyQualifiedName(), ingestionPipeline.getName()));
  }

  /**
   * The pipeline's service with its name. Listing with minimal fields leaves the service unset, and
   * a write may reference it by id alone; the FQN then still finds the stored pipeline, whose
   * secrets a write sending the masks back keeps.
   */
  private EntityReference resolveService(IngestionPipeline ingestionPipeline) {
    EntityReference service = ingestionPipeline.getService();
    EntityReference stored = service == null ? getContainer(ingestionPipeline.getId()) : service;
    return namesServiceByIdOnly(service) ? Entity.getEntityReference(service, Include.ALL) : stored;
  }

  private static boolean namesServiceByIdOnly(EntityReference service) {
    return service != null
        && service.getFullyQualifiedName() == null
        && service.getId() != null
        && service.getType() != null;
  }

  @Override
  public void setFields(
      IngestionPipeline ingestionPipeline, Fields fields, RelationIncludes relationIncludes) {
    if (ingestionPipeline.getService() == null) {
      ingestionPipeline.withService(getContainer(ingestionPipeline.getId()));
    }
    ingestionPipeline.setPipelineStatuses(
        fields.contains("pipelineStatuses")
            ? getRecentPipelineStatuses(ingestionPipeline.getFullyQualifiedName())
            : ingestionPipeline.getPipelineStatuses());

    if (ingestionPipeline.getSourceConfig() != null
        && ingestionPipeline.getSourceConfig().getConfig() != null) {
      JSONObject sourceConfigJson =
          new JSONObject(JsonUtils.pojoToJson(ingestionPipeline.getSourceConfig().getConfig()));
      Optional.ofNullable(sourceConfigJson.optJSONObject("appConfig"))
          .map(appConfig -> appConfig.optString("type", null))
          .ifPresent(ingestionPipeline::setApplicationType);
    }
  }

  @Override
  public void setInheritedFields(IngestionPipeline ingestionPipeline, Fields fields) {
    EntityReference serviceRef = ingestionPipeline.getService();
    if (serviceRef == null) {
      return;
    }
    try {
      EntityInterface<?> parent = Entity.getEntity(serviceRef, "owners,domains", ALL);
      inheritOwners(ingestionPipeline, fields, parent);
      inheritDomains(ingestionPipeline, fields, parent);
    } catch (EntityNotFoundException e) {
      LOG.debug(
          "Parent service {} not found for ingestion pipeline {}; skipping owner/domain inheritance",
          serviceRef.getFullyQualifiedName(),
          ingestionPipeline.getFullyQualifiedName());
    }
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<IngestionPipeline> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    // Bulk fetch and set default fields (service) for all pipelines first
    fetchAndSetDefaultFields(entities, fields);

    // Then call parent's implementation which handles standard fields
    super.setFieldsInBulk(fields, entities);
  }

  private void fetchAndSetDefaultFields(List<IngestionPipeline> pipelines, Fields fields) {
    if (pipelines == null || pipelines.isEmpty()) {
      return;
    }

    // Batch fetch service references for all pipelines
    Map<UUID, EntityReference> serviceRefs = batchFetchServices(pipelines);

    // Batch fetch recent pipeline statuses if requested
    Map<String, List<PipelineStatus>> statusMap = Map.of();
    if (fields.contains("pipelineStatuses")) {
      statusMap = batchFetchRecentPipelineStatuses(pipelines);
    }

    for (IngestionPipeline pipeline : pipelines) {
      if (fields.contains("pipelineStatuses")) {
        String fqnHash = FullyQualifiedName.buildHash(pipeline.getFullyQualifiedName());
        pipeline.setPipelineStatuses(statusMap.get(fqnHash));
      }
      EntityReference serviceRef = serviceRefs.get(pipeline.getId());
      if (serviceRef != null) {
        pipeline.withService(serviceRef);
      } else {
        LOG.warn(
            "Service not found in batch fetch for pipeline: {} (id: {}). Fetching individually.",
            pipeline.getName(),
            pipeline.getId());
        EntityReference service = getContainer(pipeline.getId());
        if (service != null) {
          pipeline.withService(service);
        } else {
          LOG.error(
              "No service found for ingestion pipeline: {} (id: {})",
              pipeline.getName(),
              pipeline.getId());
        }
      }
    }
  }

  private Map<String, List<PipelineStatus>> batchFetchRecentPipelineStatuses(
      List<IngestionPipeline> pipelines) {
    List<String> fqnHashes =
        pipelines.stream()
            .map(p -> FullyQualifiedName.buildHash(p.getFullyQualifiedName()))
            .toList();
    Map<String, List<String>> jsonMap =
        getLatestExtensionsFromTimeSeriesBatch(
            fqnHashes, PIPELINE_STATUS_EXTENSION, DEFAULT_RECENT_RUN_LIMIT);
    Map<String, List<PipelineStatus>> result = new HashMap<>();
    for (Map.Entry<String, List<String>> entry : jsonMap.entrySet()) {
      result.put(entry.getKey(), toPipelineStatuses(entry.getValue()));
    }
    return result;
  }

  public List<PipelineStatus> getRecentPipelineStatuses(String ingestionPipelineFQN) {
    String fqnHash = FullyQualifiedName.buildHash(ingestionPipelineFQN);
    Map<String, List<String>> jsonMap =
        getLatestExtensionsFromTimeSeriesBatch(
            List.of(fqnHash), PIPELINE_STATUS_EXTENSION, DEFAULT_RECENT_RUN_LIMIT);
    return toPipelineStatuses(jsonMap.getOrDefault(fqnHash, List.of()));
  }

  /**
   * The single conversion point for the `pipelineStatuses` entity field, which both the single-entity
   * and the bulk read go through, so the stale-queued cutoff has to be applied here as well as in
   * {@link #listPipelineStatus} or the Agents page would keep showing a run that never started.
   */
  private List<PipelineStatus> toPipelineStatuses(List<String> jsonValues) {
    List<PipelineStatus> pipelineStatusList =
        jsonValues.stream()
            .map(json -> JsonUtils.readValue(json, PipelineStatus.class))
            .filter(Objects::nonNull)
            .toList();
    return dropStaleQueuedStatuses(pipelineStatusList);
  }

  public static PipelineStatus latestPipelineStatus(IngestionPipeline ingestionPipeline) {
    List<PipelineStatus> statuses = ingestionPipeline.getPipelineStatuses();
    return nullOrEmpty(statuses) ? null : statuses.getFirst();
  }

  private Map<UUID, EntityReference> batchFetchServices(List<IngestionPipeline> pipelines) {
    Map<UUID, EntityReference> serviceMap = new HashMap<>();
    if (pipelines == null || pipelines.isEmpty()) {
      return serviceMap;
    }

    // Single batch query to get all services for all pipelines
    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityListToStrings(pipelines), Relationship.CONTAINS.ordinal());

    for (CollectionDAO.EntityRelationshipObject record : records) {
      UUID pipelineId = UUID.fromString(record.getToId());
      EntityReference serviceRef =
          Entity.getEntityReferenceById(
              record.getFromEntity(), UUID.fromString(record.getFromId()), ALL);
      serviceMap.put(pipelineId, serviceRef);
    }

    return serviceMap;
  }

  @Override
  public void clearFields(IngestionPipeline ingestionPipeline, Fields fields) {
    /* Nothing to do */
  }

  @Override
  public void prepare(IngestionPipeline ingestionPipeline, boolean update) {
    var service = getCachedParentOrLoad(ingestionPipeline.getService(), "", Include.NON_DELETED);
    ingestionPipeline.setService(service.getEntityReference());
    validateSourceConfigHasType(ingestionPipeline);
    validateTestSuiteConfig(ingestionPipeline, service);
    validateAutoClassificationConfig(ingestionPipeline);
    if (ingestionPipeline.getAirflowConfig() != null
        && ingestionPipeline.getAirflowConfig().getPipelineTimezone() != null) {
      String timezone =
          TimezoneUtil.normalize(ingestionPipeline.getAirflowConfig().getPipelineTimezone());
      ingestionPipeline
          .getAirflowConfig()
          .setPipelineTimezone(timezone == null ? TimezoneUtil.UTC : timezone);
    }
  }

  static void validateTestSuiteConfig(IngestionPipeline pipeline, EntityInterface<?> parent) {
    if (!PipelineType.TEST_SUITE.equals(pipeline.getPipelineType())) {
      return;
    }
    final Map<?, ?> config = getSourceConfigMap(getRequiredSourceConfig(pipeline));
    final String configType = Objects.toString(config.get(SOURCE_CONFIG_TYPE), null);
    if (!(parent instanceof TestSuite suite)
        || !PipelineType.TEST_SUITE.value().equals(configType)) {
      throw new BadRequestException(
          "TestSuite pipeline requires a test suite and TestSuite config");
    }
    validateTestSuiteTable(suite, config.get("entityFullyQualifiedName"));
  }

  private static void validateTestSuiteTable(TestSuite suite, Object tableFqn) {
    if (Boolean.TRUE.equals(suite.getBasic())) {
      final EntityReference table = suite.getBasicEntityReference();
      final String expected = table == null ? null : table.getFullyQualifiedName();
      if (nullOrEmpty(expected) || (tableFqn != null && !expected.equals(tableFqn))) {
        throw new BadRequestException("TestSuite pipeline table must match its test suite");
      }
    } else if (tableFqn != null) {
      throw new BadRequestException(
          "Logical test suite pipelines must omit entityFullyQualifiedName");
    }
  }

  static void validateSourceConfigHasType(IngestionPipeline ingestionPipeline) {
    Object config = getRequiredSourceConfig(ingestionPipeline);
    Map<?, ?> configMap = getSourceConfigMap(config);
    if (!hasSourceConfigType(config, configMap)) {
      throw new BadRequestException(SOURCE_CONFIG_TYPE_REQUIRED);
    }
  }

  static void validateAutoClassificationConfig(IngestionPipeline pipeline) {
    if (PipelineType.AUTO_CLASSIFICATION.equals(pipeline.getPipelineType())) {
      final Object rawConfig = getRequiredSourceConfig(pipeline);
      final Map<?, ?> config = getSourceConfigMap(rawConfig);
      final Object spacyModel = config.get(SOURCE_CONFIG_SPACY_MODEL);
      if (spacyModel == null) {
        removeNullSpacyModel(pipeline, rawConfig);
      } else {
        validateConfiguredSpacyModel(config, spacyModel);
      }
    }
  }

  private static void removeNullSpacyModel(IngestionPipeline pipeline, Object rawConfig) {
    if (rawConfig instanceof Map<?, ?> rawMap && rawMap.containsKey(SOURCE_CONFIG_SPACY_MODEL)) {
      final Map<Object, Object> normalized = new LinkedHashMap<>(rawMap);
      normalized.remove(SOURCE_CONFIG_SPACY_MODEL);
      pipeline.getSourceConfig().setConfig(normalized);
    }
  }

  private static void validateConfiguredSpacyModel(Map<?, ?> config, Object spacyModel) {
    if (isAnyClassificationLanguage(config)) {
      throw new BadRequestException(SPACY_MODEL_NOT_ALLOWED_FOR_ANY_LANGUAGE);
    }
    if (!(spacyModel instanceof String modelName)
        || modelName.length() > MAX_SPACY_MODEL_LENGTH
        || !SPACY_MODEL_PATTERN.matcher(modelName).matches()) {
      throw new BadRequestException(INVALID_SPACY_MODEL);
    }
  }

  private static boolean isAnyClassificationLanguage(Map<?, ?> config) {
    final Object language = config.get(SOURCE_CONFIG_CLASSIFICATION_LANGUAGE);
    final String languageCode =
        language instanceof ClassificationLanguage enumLanguage
            ? enumLanguage.value()
            : language instanceof String stringLanguage ? stringLanguage : null;
    return languageCode != null
        && ClassificationLanguage.ANY.value().equalsIgnoreCase(languageCode.trim());
  }

  private static Object getRequiredSourceConfig(IngestionPipeline ingestionPipeline) {
    if (ingestionPipeline.getSourceConfig() == null
        || ingestionPipeline.getSourceConfig().getConfig() == null) {
      throw new BadRequestException(SOURCE_CONFIG_TYPE_REQUIRED);
    }
    return ingestionPipeline.getSourceConfig().getConfig();
  }

  private static Map<?, ?> getSourceConfigMap(Object config) {
    try {
      return config instanceof Map<?, ?> map ? map : JsonUtils.getMap(config);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException(SOURCE_CONFIG_OBJECT_REQUIRED);
    }
  }

  private static boolean hasSourceConfigType(Object config, Map<?, ?> configMap) {
    Object type = configMap.get(SOURCE_CONFIG_TYPE);
    return type instanceof String typeValue && !typeValue.isBlank()
        || !(config instanceof Map<?, ?>) && type instanceof Enum<?>;
  }

  @Override
  protected void validatePatch(
      IngestionPipeline original, IngestionPipeline updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    updated.setService(original.getService());
  }

  @Override
  protected IngestionPipeline restorePatchSecrets(
      IngestionPipeline original, IngestionPipeline updated) {
    EntityMaskerFactory.getEntityMasker().unmaskIngestionPipeline(updated, original);
    return updated;
  }

  protected boolean requiresRedeployment(IngestionPipeline original, IngestionPipeline updated) {
    if (hasScheduleChanged(original, updated)) {
      LOG.debug("Pipeline '{}' requires redeployment: schedule changed", updated.getName());
      return true;
    }

    if (!Objects.equals(original.getEnabled(), updated.getEnabled())) {
      LOG.debug(
          "Pipeline '{}' requires redeployment: enabled changed from {} to {}",
          updated.getName(),
          original.getEnabled(),
          updated.getEnabled());
      return true;
    }

    if (hasSourceConfigChanged(original, updated)) {
      LOG.debug("Pipeline '{}' requires redeployment: sourceConfig changed", updated.getName());
      return true;
    }

    if (!Objects.equals(original.getLoggerLevel(), updated.getLoggerLevel())) {
      LOG.debug(
          "Pipeline '{}' requires redeployment: loggerLevel changed from {} to {}",
          updated.getName(),
          original.getLoggerLevel(),
          updated.getLoggerLevel());
      return true;
    }

    return false;
  }

  boolean hasScheduleChanged(IngestionPipeline original, IngestionPipeline updated) {
    String originalSchedule =
        original.getAirflowConfig() != null
            ? original.getAirflowConfig().getScheduleInterval()
            : null;
    String updatedSchedule =
        updated.getAirflowConfig() != null
            ? updated.getAirflowConfig().getScheduleInterval()
            : null;
    String originalTimezone =
        original.getAirflowConfig() != null
            ? original.getAirflowConfig().getPipelineTimezone()
            : null;
    String updatedTimezone =
        updated.getAirflowConfig() != null
            ? updated.getAirflowConfig().getPipelineTimezone()
            : null;
    return !Objects.equals(originalSchedule, updatedSchedule)
        || !Objects.equals(originalTimezone, updatedTimezone);
  }

  boolean hasSourceConfigChanged(IngestionPipeline original, IngestionPipeline updated) {
    if (original.getSourceConfig() == null && updated.getSourceConfig() == null) {
      return false;
    }
    if (original.getSourceConfig() == null || updated.getSourceConfig() == null) {
      return true;
    }
    String originalJson = JsonUtils.pojoToJson(original.getSourceConfig());
    String updatedJson = JsonUtils.pojoToJson(updated.getSourceConfig());
    return !originalJson.equals(updatedJson);
  }

  protected void deployPipelineBeforeUpdate(IngestionPipeline ingestionPipeline) {
    IngestionPipeline decrypted = buildIngestionPipelineDecrypted(ingestionPipeline);

    // Restore service reference lost during JSON round-trip (service is a relationship,
    // not stored in the entity JSON). Fall back to fetching from the relationships table.
    if (decrypted.getService() == null) {
      EntityReference serviceRef =
          ingestionPipeline.getService() != null
              ? ingestionPipeline.getService()
              : getContainer(ingestionPipeline.getId());
      if (serviceRef == null) {
        throw new IllegalStateException(
            String.format(
                "Cannot deploy pipeline '%s': no service reference found. "
                    + "The pipeline may have a broken service relationship.",
                ingestionPipeline.getName()));
      }
      decrypted.setService(serviceRef);
    }

    OpenMetadataConnection openMetadataServerConnection =
        new org.openmetadata.service.util.OpenMetadataConnectionBuilder(
                openMetadataApplicationConfig, decrypted)
            .build();
    SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
    decrypted.setOpenMetadataServerConnection(
        secretsManager.encryptOpenMetadataConnection(openMetadataServerConnection, false));

    ServiceEntityInterface service =
        Entity.getEntity(decrypted.getService(), "", Include.NON_DELETED);

    PipelineServiceClientResponse deployResponse = deployIngestionPipeline(decrypted, service);

    if (deployResponse.getCode() != 200) {
      String errorContext = extractErrorContext(deployResponse.getReason());
      throw new PipelineServiceClientException(
          String.format("Deployment failed: %s. Changes not saved.", errorContext));
    }

    // The deploy hook ran on the decrypted copy. Carry its result back so the stored pipeline reads
    // its logs from where the deployed one writes them.
    ingestionPipeline.setEnableStreamableLogs(decrypted.getEnableStreamableLogs());

    LOG.info(
        "Pipeline '{}' deployed successfully to {} with response: {}",
        decrypted.getName(),
        deployResponse.getPlatform(),
        deployResponse.getReason());
  }

  String extractErrorContext(String message) {
    if (message == null || message.isEmpty()) {
      return "runner unavailable";
    }

    if (message.contains("WebSocket is inactive") || message.contains("WebSocket")) {
      return "runner not connected";
    }

    if (message.contains("Connection refused")) {
      return "connection refused";
    }

    if (message.contains("timeout") || message.contains("timed out")) {
      return "connection timeout";
    }

    if (message.contains("Failed to delete CRON")) {
      return "cannot update workflow";
    }

    if (message.length() > 50) {
      return "deployment error";
    }

    return message;
  }

  @Transaction
  public IngestionPipeline deletePipelineStatus(UUID ingestionPipelineId) {
    // Validate the request content
    IngestionPipeline ingestionPipeline = find(ingestionPipelineId, Include.NON_DELETED);
    daoCollection
        .entityExtensionTimeSeriesDao()
        .delete(ingestionPipeline.getFullyQualifiedName(), PIPELINE_STATUS_EXTENSION);
    setFieldsInternal(ingestionPipeline, Fields.EMPTY_FIELDS);
    return ingestionPipeline;
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(
        "service", "openMetadataServerConnection", "processingEngine", "pipelineStatuses");
  }

  @Override
  protected boolean isStoragePreparationSideEffecting() {
    return true;
  }

  private static final ThreadLocal<Map<UUID, WriteContext<IngestionPipeline>>> SECRET_WRITES =
      new ThreadLocal<>();

  @Override
  protected IngestionPipeline prepareForStorage(IngestionPipeline ingestionPipeline) {
    final SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();

    if (secretsManager != null) {
      Map<UUID, WriteContext<IngestionPipeline>> writes = SECRET_WRITES.get();
      WriteContext<IngestionPipeline> context =
          writes == null ? null : writes.get(ingestionPipeline.getId());
      if (context == null) {
        secretsManager.encryptIngestionPipeline(ingestionPipeline);
      } else {
        secretsManager.encryptIngestionPipelineForWrite(ingestionPipeline, context);
      }
    }
    return ingestionPipeline;
  }

  @Override
  protected IngestionPipeline prepareForVersionHistory(IngestionPipeline ingestionPipeline) {
    final IngestionPipeline snapshot =
        JsonUtils.deepCopy(ingestionPipeline, IngestionPipeline.class);
    final SecretsManager secretsManager = SecretsManagerFactory.getSecretsManager();
    if (secretsManager != null) {
      // Recording history must not overwrite credentials in an external vault.
      DBSecretsManager.getInstance(SecretsManagerProvider.DB, secretsManager.getSecretsConfig())
          .encryptIngestionPipeline(snapshot);
    }
    return snapshot;
  }

  @Override
  protected void store(IngestionPipeline pipeline, boolean update, Double expectedVersion) {
    writeWithSecretOwnership(
        List.of(pipeline),
        update,
        () -> {
          super.store(pipeline, update, expectedVersion);
        });
  }

  @Override
  protected void storeMany(List<IngestionPipeline> pipelines) {
    writeWithSecretOwnership(
        pipelines,
        false,
        () -> {
          super.storeMany(pipelines);
        });
  }

  @Override
  protected void updateMany(List<IngestionPipeline> pipelines) {
    writeWithSecretOwnership(
        pipelines,
        true,
        () -> {
          super.updateMany(pipelines);
        });
  }

  private SecretInventory secretInventory(SecretsManager manager, IngestionPipeline entity) {
    return manager.secretInventory(entity);
  }

  private void writeWithSecretOwnership(
      List<IngestionPipeline> entities, boolean update, Runnable write) {
    SecretsManager manager = SecretsManagerFactory.getSecretsManager();
    if (manager == null || manager.getSecretsManagerProvider() == SecretsManagerProvider.DB) {
      write.run();
      return;
    }
    executeInTransaction(
        () -> {
          SecretMapOwnership ownership =
              new SecretMapOwnership(daoCollection.entityExtensionDAO(), manager);
          ownership.lock();
          List<IngestionPipeline> originalEntities =
              entities.stream()
                  .map(entity -> update ? lockStoredForSecretWrite(entity) : null)
                  .toList();
          final List<String> roots = new ArrayList<>(entities.size());
          for (int i = 0; i < entities.size(); i++) {
            roots.add(
                manager.validatePipelineSecretWrite(entities.get(i), originalEntities.get(i)));
          }
          List<SecretInventory> originals =
              originalEntities.stream()
                  .map(original -> original == null ? null : secretInventory(manager, original))
                  .toList();
          SecretMapOwnership.preserveWriteInputs(daoCollection, entities);
          Map<UUID, WriteContext<IngestionPipeline>> previousWrites = SECRET_WRITES.get();
          Map<UUID, WriteContext<IngestionPipeline>> scopedWrites =
              previousWrites == null ? new HashMap<>() : new HashMap<>(previousWrites);
          for (int i = 0; i < entities.size(); i++) {
            UUID id = entities.get(i).getId();
            scopedWrites.put(
                id, ownership.forWrite(daoCollection, id, roots.get(i), originalEntities.get(i)));
          }
          SECRET_WRITES.set(scopedWrites);
          try {
            write.run();
          } finally {
            if (previousWrites == null) {
              SECRET_WRITES.remove();
            } else {
              SECRET_WRITES.set(previousWrites);
            }
          }
          for (int i = 0; i < entities.size(); i++) {
            IngestionPipeline entity = entities.get(i);
            ownership.recordWrite(
                entity.getId(),
                originals.get(i),
                secretInventory(manager, entity),
                scopedWrites.get(entity.getId()));
            String root = roots.get(i);
            PostCommitActionQueue.runOrDefer(() -> cleanOwnedSecrets(manager, root));
          }
          return null;
        });
  }

  private IngestionPipeline lockStoredForSecretWrite(IngestionPipeline entity) {
    String stored = dao.findJsonByIdForUpdate(entity.getId(), Include.ALL);
    if (stored == null) {
      throw EntityNotFoundException.byId(entity.getId().toString());
    }
    return JsonUtils.readValue(stored, IngestionPipeline.class);
  }

  private void cleanOwnedSecrets(SecretsManager manager, String root) {
    executeInTransaction(
        () -> {
          SecretMapOwnership ownership =
              new SecretMapOwnership(daoCollection.entityExtensionDAO(), manager);
          ownership.lock();
          ownership.clean(root);
          return null;
        });
  }

  private void scheduleSecretDeletion(IngestionPipeline entity) {
    SecretsManager manager = SecretsManagerFactory.getSecretsManager();
    if (manager == null || manager.getSecretsManagerProvider() == SecretsManagerProvider.DB) {
      return;
    }
    SecretInventory deleted = secretInventory(manager, entity);
    PostCommitActionQueue.runOrDefer(
        () -> {
          executeInTransaction(
              () -> {
                SecretMapOwnership ownership =
                    new SecretMapOwnership(daoCollection.entityExtensionDAO(), manager);
                ownership.lock();
                ownership.removeOwner(entity.getId(), deleted);
                return null;
              });
          cleanOwnedSecrets(manager, deleted.root());
        });
  }

  @Override
  public void storeEntity(IngestionPipeline ingestionPipeline, boolean update) {
    store(ingestionPipeline, update);
  }

  @Override
  public void storeEntities(List<IngestionPipeline> entities) {
    storeMany(entities);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<IngestionPipeline> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(IngestionPipeline::getId).toList();
    deleteToMany(ids, entityType, Relationship.CONTAINS, null);
    deleteFromMany(ids, entityType, Relationship.USES, null);
  }

  @Override
  public void storeRelationships(IngestionPipeline ingestionPipeline) {
    addServiceRelationship(ingestionPipeline, ingestionPipeline.getService());
    if (ingestionPipeline.getIngestionRunner() != null) {
      addRelationship(
          ingestionPipeline.getId(),
          ingestionPipeline.getIngestionRunner().getId(),
          entityType,
          ingestionPipeline.getIngestionRunner().getType(),
          Relationship.USES);
    }

    if (ingestionPipeline.getProcessingEngine() != null) {
      addRelationship(
          ingestionPipeline.getId(),
          ingestionPipeline.getProcessingEngine().getId(),
          entityType,
          ingestionPipeline.getProcessingEngine().getType(),
          Relationship.USES);
    }
  }

  @Override
  public EntityRepository<IngestionPipeline>.EntityUpdater getUpdater(
      IngestionPipeline original,
      IngestionPipeline updated,
      Operation operation,
      ChangeSource changeSource) {
    return new IngestionPipelineUpdater(original, updated, operation);
  }

  /**
   * Removing the DAG from the orchestrator is irreversible, so it must only happen when the entity
   * itself is going away for good. A soft delete is reversible and {@code restoreEntity} has no way
   * to redeploy, so tearing the runner down there left a restored pipeline with no backing DAG —
   * and, with {@code allowUnavailableRunner=false}, failed the whole soft delete outright whenever
   * the runner happened to be down. A soft delete pauses the schedule instead and a restore resumes
   * it (see {@link #softDeleteAdditionalChildren}).
   *
   * <p>A direct hard delete already removed the runner schedule in {@link #preDelete}, before its
   * rows went. Only a cascade's descendants are torn down here, after the commit. It is not in
   * {@link #entitySpecificCleanup} because it is a blocking remote call that must not run inside the
   * real transaction {@code cleanup()} opens.
   */
  @Override
  protected void postDelete(IngestionPipeline entity, boolean hardDelete) {
    finishDelete(entity, hardDelete);
    // Inside an ancestor's cascade the user asked to delete a service, not this DAG. Letting an
    // unreachable runner propagate here aborted the entire subtree delete and rolled the rows
    // back, so a service with any ingestion pipeline under it became undeletable whenever the
    // runner was down.
    boolean isCascadeTeardown = hardDelete && EntityRepository.isInHardDeleteCascade();
    if (isCascadeTeardown && deleteDeployedPipeline(entity, true)) {
      warnRunnerCleanupSkippedInCascade(entity);
    }
  }

  private void finishDelete(IngestionPipeline entity, boolean hardDelete) {
    if (hardDelete) {
      scheduleSecretDeletion(entity);
    }
    super.postDelete(entity, hardDelete);
    if (hardDelete) {
      // After the rows go: the survivor's deploy refuses a runner name the deleted row still holds.
      findDeployedNamesake(entity).ifPresent(namesake -> redeployNamesakeOf(entity, namesake));
    }
  }

  /**
   * The runner goes first on a direct hard delete. Its rows are committed before {@code postDelete}
   * runs, so a runner failure there left the pipeline gone and its schedule running, with nothing
   * left to retry from (ADR:2026-12-18-a-direct-pipeline-delete-removes-its-runner-schedule-first).
   * Here a failure keeps the pipeline; force delete still tolerates an unreachable runner. A
   * cascade's descendants are torn down in {@code postDelete} instead: this runs inside the cascade's
   * transaction, where a blocking remote call must not happen.
   */
  @Override
  protected void preDelete(IngestionPipeline entity, String deletedBy, boolean hardDelete) {
    super.preDelete(entity, deletedBy, hardDelete);
    if (hardDelete && !EntityRepository.isInHardDeleteCascade()) {
      // The delete hands over the stored entity, which has no service; some runners route by it.
      if (entity.getService() == null) {
        entity.setService(getContainer(entity.getId()));
      }
      ForcedRunnerCleanup forced = forcedRunnerCleanupOf(entity);
      boolean wasRunnerCleanupSkipped = deleteDeployedPipeline(entity, forced != null);
      if (forced != null) {
        forced.wasSkipped = wasRunnerCleanupSkipped;
      }
    }
  }

  /** The force delete's state, only for the pipeline that force delete targets. */
  private static ForcedRunnerCleanup forcedRunnerCleanupOf(IngestionPipeline entity) {
    ForcedRunnerCleanup forced = FORCED_RUNNER_CLEANUP.get();
    return forced != null && forced.pipelineId.equals(entity.getId()) ? forced : null;
  }

  private static void warnRunnerCleanupSkippedInCascade(IngestionPipeline entity) {
    LOG.warn(
        "Ingestion runner unreachable during cascade delete; DAG left behind [pipelineFqn={}, pipelineId={}]",
        entity.getFullyQualifiedName(),
        entity.getId());
  }

  /**
   * A soft-deleted pipeline keeps its DAG so a restore can bring it back, but its schedule is
   * paused: its service is often deleted with it, so every run would fail. Both the direct soft
   * delete and a service's cascade reach this hook, after the pipeline's delete is written; the
   * call to the runner waits for the commit when the delete runs in a transaction.
   * ADR:2026-12-18-a-soft-deleted-pipeline-pauses-its-schedule
   */
  @Override
  protected void softDeleteAdditionalChildren(UUID id, String updatedBy) {
    super.softDeleteAdditionalChildren(id, updatedBy);
    PostCommitActionQueue.runOrDefer(() -> syncSchedule(id, false));
  }

  @Override
  protected void postRestore(IngestionPipeline entity) {
    super.postRestore(entity);
    final UUID id = entity.getId();
    PostCommitActionQueue.runOrDefer(() -> syncSchedule(id, true));
  }

  /**
   * Loads the pipeline as written, so a restore that also disables it sees the new flag, and with
   * its service, which runners like Argo name the schedule after. A pause that starts after a later
   * restore, or a resume after a later delete, finds the other state and does nothing. A call sent
   * to the runner, even one reported as failed, is followed by another load: a delete or restore
   * that committed while it was at the runner may have had its own call land first, so the other
   * state is set again, up to {@link #MAX_SCHEDULE_PASSES} runner calls in all. A restore resumes
   * the schedule unless the delete's pause found it already paused. A load that fails is logged and
   * never fails the delete or the restore.
   * ADR:2026-12-18-a-soft-deleted-pipeline-pauses-its-schedule
   */
  void syncSchedule(UUID id, boolean running) {
    syncSchedule(id, running, MAX_SCHEDULE_PASSES);
  }

  private void syncSchedule(final UUID id, final boolean running, final int passesLeft) {
    if (hasRunner()) {
      try {
        final IngestionPipeline pipeline =
            get(null, id, new Fields(Set.of(Entity.FIELD_SERVICE)), Include.ALL, false);
        if (applySchedule(pipeline, running) && passesLeft > 1) {
          syncSchedule(id, !running, passesLeft - 1);
        }
      } catch (RuntimeException e) {
        // Broad on purpose: any failure here, even a bug in a runner client, must not fail the
        // delete or the restore.
        LOG.warn(
            "Could not {} the schedule of ingestion pipeline {}: {}",
            verb(running),
            id,
            e.toString());
      }
    }
  }

  /** Applies the requested state if the pipeline is still in it; returns whether it called. */
  private boolean applySchedule(final IngestionPipeline pipeline, final boolean running) {
    return running != Boolean.TRUE.equals(pipeline.getDeleted())
        && (running ? resumeUnlessPausedBefore(pipeline) : pauseAndRemember(pipeline));
  }

  /**
   * Pauses the schedule and records what the runner found, once per delete. RUNNING always wins,
   * since a schedule found running was not paused before this delete. Only the caller that
   * reserved the row records PAUSED, and only while the row is still unknown, in one statement, so
   * it never replaces a RUNNING that a concurrent pause recorded.
   * ADR:2026-12-18-a-soft-deleted-pipeline-pauses-its-schedule
   */
  private boolean pauseAndRemember(final IngestionPipeline pipeline) {
    final UUID id = pipeline.getId();
    final Double version = pipeline.getVersion();
    final boolean first = version != null && reserveScheduleBeforeDelete(id, version);
    final ScheduleCall call = callRunner(pipeline, false);
    final ScheduleState found =
        call.accepted() == null ? null : ScheduleState.of(call.accepted().getWasRunning());
    if (version != null && found == ScheduleState.RUNNING) {
      recordScheduleBeforeDelete(id, version, found);
    }
    if (first && found == ScheduleState.PAUSED) {
      recordPausedIfUnknown(id, version);
    }
    return call.called();
  }

  /** Resumes the schedule unless the latest delete's pause found it already paused. */
  private boolean resumeUnlessPausedBefore(final IngestionPipeline pipeline) {
    final boolean pausedBefore =
        latestScheduleBeforeDelete(pipeline.getId()) == ScheduleState.PAUSED;
    return !pausedBefore && setScheduleRunning(pipeline, true);
  }

  /**
   * Pauses or resumes the schedule of a deployed pipeline the user has enabled. The stored {@code
   * enabled} flag is left as it is, so a restore knows to resume; a runner that is down or does not
   * know the pipeline leaves the schedule as it was. A cascade calls this again for pipelines
   * already paused or restored; every runner sets the schedule from the flag it is given, so a
   * repeat changes nothing. Returns whether the runner was called: a call reported as failed, such
   * as a timeout, may still have been applied.
   */
  boolean setScheduleRunning(IngestionPipeline pipeline, boolean running) {
    return callRunner(pipeline, running).called();
  }

  private record ScheduleCall(boolean called, PipelineServiceClientResponse accepted) {}

  private ScheduleCall callRunner(final IngestionPipeline pipeline, final boolean running) {
    final boolean pausable = isPausable(pipeline);
    return new ScheduleCall(pausable, pausable ? toggleSchedule(pipeline, running) : null);
  }

  enum ScheduleState {
    RUNNING,
    PAUSED,
    UNKNOWN;

    static ScheduleState of(final Boolean wasRunning) {
      return wasRunning == null ? UNKNOWN : Boolean.TRUE.equals(wasRunning) ? RUNNING : PAUSED;
    }
  }

  /**
   * Reserves this delete's row as unknown and drops the rows of earlier deletes; true only for the
   * caller whose insert added it. Keyed by the entity version, which only goes up, so a late pause
   * from an earlier delete that finds a newer row reserves nothing.
   */
  @VisibleForTesting
  boolean reserveScheduleBeforeDelete(final UUID id, final double version) {
    boolean reserved = false;
    try {
      final List<CoreRelationshipDAOs.ExtensionRecord> rows =
          daoCollection.entityExtensionDAO().getExtensions(id, SCHEDULE_BEFORE_DELETE_EXTENSION);
      final boolean newerExists =
          rows.stream().anyMatch(row -> versionOf(row.extensionName()) > version);
      reserved = !newerExists && insertUnknown(id, version);
      if (reserved) {
        dropEarlierRows(id, rows, version);
      }
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not reserve the schedule state of ingestion pipeline {}: {}", id, e.toString());
    }
    return reserved;
  }

  private void dropEarlierRows(
      final UUID id, final List<CoreRelationshipDAOs.ExtensionRecord> rows, final double version) {
    rows.stream()
        .filter(row -> versionOf(row.extensionName()) < version)
        .forEach(row -> daoCollection.entityExtensionDAO().delete(id, row.extensionName()));
  }

  @VisibleForTesting
  void recordPausedIfUnknown(final UUID id, final double version) {
    try {
      daoCollection
          .entityExtensionDAO()
          .replaceIfEquals(
              id,
              scheduleBeforeDeleteKey(version),
              JsonUtils.pojoToJson(ScheduleState.UNKNOWN),
              JsonUtils.pojoToJson(ScheduleState.PAUSED));
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not record the schedule state of ingestion pipeline {}: {}", id, e.toString());
    }
  }

  private boolean insertUnknown(final UUID id, final double version) {
    return daoCollection
            .entityExtensionDAO()
            .insertIfAbsent(
                id,
                scheduleBeforeDeleteKey(version),
                SCHEDULE_BEFORE_DELETE_SCHEMA,
                JsonUtils.pojoToJson(ScheduleState.UNKNOWN))
        == 1;
  }

  @VisibleForTesting
  void recordScheduleBeforeDelete(final UUID id, final double version, final ScheduleState found) {
    try {
      daoCollection
          .entityExtensionDAO()
          .insert(
              id,
              scheduleBeforeDeleteKey(version),
              SCHEDULE_BEFORE_DELETE_SCHEMA,
              JsonUtils.pojoToJson(found));
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not record the schedule state of ingestion pipeline {}: {}", id, e.toString());
    }
  }

  /** What the latest delete's first pause found, or null when nothing can be read. */
  @VisibleForTesting
  ScheduleState latestScheduleBeforeDelete(final UUID id) {
    ScheduleState latest = null;
    try {
      latest =
          daoCollection
              .entityExtensionDAO()
              .getExtensions(id, SCHEDULE_BEFORE_DELETE_EXTENSION)
              .stream()
              .max(Comparator.comparingDouble(row -> versionOf(row.extensionName())))
              .map(row -> JsonUtils.readValue(row.extensionJson(), ScheduleState.class))
              .orElse(null);
    } catch (RuntimeException e) {
      LOG.warn("Could not read the schedule state of ingestion pipeline {}: {}", id, e.toString());
    }
    return latest;
  }

  private static String scheduleBeforeDeleteKey(final double version) {
    return SCHEDULE_BEFORE_DELETE_EXTENSION + "." + version;
  }

  /** The version a row's key names; a key without one sorts before every real version. */
  private static double versionOf(final String key) {
    double version;
    try {
      version = Double.parseDouble(key.substring(SCHEDULE_BEFORE_DELETE_EXTENSION.length() + 1));
    } catch (NumberFormatException e) {
      version = Double.NEGATIVE_INFINITY;
    }
    return version;
  }

  private boolean hasRunner() {
    // The factory wraps every client, the no-op one included, in a metered client.
    final PipelineServiceClientInterface client =
        pipelineServiceClient instanceof MeteredPipelineServiceClient metered
            ? metered.getDecoratedClient()
            : pipelineServiceClient;
    return client != null && !(client instanceof NoopClient);
  }

  private boolean isPausable(IngestionPipeline pipeline) {
    return hasRunner()
        && Boolean.TRUE.equals(pipeline.getEnabled())
        && Boolean.TRUE.equals(pipeline.getDeployed())
        && findDeployedNamesake(pipeline).isEmpty();
  }

  /** Returns the runner's reply when it took the change, else null after logging why not. */
  private PipelineServiceClientResponse toggleSchedule(
      final IngestionPipeline pipeline, final boolean running) {
    PipelineServiceClientResponse response = null;
    String failure;
    try {
      // toggleIngestion sets the schedule from the enabled flag it is given, so give it a copy.
      response =
          pipelineServiceClient.toggleIngestion(
              JsonUtils.deepCopy(pipeline, IngestionPipeline.class).withEnabled(!running));
      failure = isAccepted(response) ? null : "runner replied " + reasonOf(response);
    } catch (RuntimeException e) {
      failure = e.toString();
    }
    logScheduleFailure(pipeline, running, failure);
    return failure == null ? response : null;
  }

  private static boolean isAccepted(final PipelineServiceClientResponse response) {
    return response != null && Integer.valueOf(200).equals(response.getCode());
  }

  private static String reasonOf(final PipelineServiceClientResponse response) {
    return response == null ? null : response.getReason();
  }

  private static void logScheduleFailure(
      final IngestionPipeline pipeline, final boolean running, final String failure) {
    if (failure != null) {
      LOG.warn(
          "Could not {} the schedule of ingestion pipeline [{}]: {}",
          verb(running),
          pipeline.getFullyQualifiedName(),
          failure);
    }
  }

  private static String verb(boolean running) {
    return running ? "resume" : "pause";
  }

  /**
   * Pipeline run history is destroyed only on hard delete: {@code entitySpecificCleanup} is reached
   * exclusively from {@code cleanup()}, which the delete path runs on the hard-delete branch only.
   */
  @Override
  protected void entitySpecificCleanup(IngestionPipeline entity) {
    deletePipelineStatuses(entity);
  }

  protected boolean deleteDeployedPipeline(
      IngestionPipeline entity, boolean allowUnavailableRunner) {
    // Always ATTEMPT runner cleanup when the client is configured: a failed
    // first-deploy can leave DAG/config files on the runner even though
    // `deployed=false` (the deployer writes the files before the readiness
    // check runs; a timeout there returns 500 but does not roll back the
    // filesystem write). Skipping the runner call entirely would silently
    // orphan those files.
    //
    // Exception handling splits by caller intent (allowUnavailableRunner):
    //   * cascade / force delete: opt in to skipping unavailable runners
    //   * direct hard delete of a DEPLOYED pipeline: surface the unavailable
    //     runner; this runs before the rows go, so the pipeline stays and the
    //     delete can be retried
    //   * direct hard delete of an UNDEPLOYED pipeline: return false rather
    //     than throwing — the pipeline may never have touched Airflow at all
    //     (metadata-only intent), and requiring a live runner just to hard-
    //     delete a metadata-only entity would leave it stuck. This is a
    //     documented residual risk: a partially-deployed pipeline (files on
    //     disk, deployed=false) can still be orphaned on this path when the
    //     runner happens to be unreachable. The proper fix is a compensating
    //     cleanup at deploy-readiness-timeout time, tracked separately.
    boolean wasRunnerCleanupSkipped = false;
    Optional<EntityReference> deployedNamesake = findDeployedNamesake(entity);
    if (deployedNamesake.isPresent()) {
      LOG.warn(
          "Not deleting '{}' from the ingestion runner: it is known there by the same name as the deployed pipeline '{}'",
          entity.getFullyQualifiedName(),
          deployedNamesake.get().getFullyQualifiedName());
    } else if (pipelineServiceClient != null) {
      try {
        pipelineServiceClient.deletePipeline(entity);
      } catch (IngestionRunnerUnavailableException exception) {
        if (allowUnavailableRunner) {
          wasRunnerCleanupSkipped = true;
        } else if (Boolean.FALSE.equals(entity.getDeployed())) {
          return false;
        } else {
          throw exception;
        }
      }
    } else {
      LOG.debug(
          "Skipping pipeline service delete for '{}' because pipeline service client is not configured.",
          entity.getFullyQualifiedName());
    }
    return wasRunnerCleanupSkipped;
  }

  /**
   * Two pipelines deployed under one runner name before the namesake guard overwrote each other's
   * runner object, so it may still hold the deleted pipeline's config. Redeploying the survivor gives
   * it back its own; a failure leaves it as it was, since the delete itself has already happened.
   * {@code finishDelete} runs it on every hard delete path, after the rows go.
   */
  private void redeployNamesakeOf(IngestionPipeline deleted, EntityReference namesake) {
    IngestionPipeline survivor =
        Boolean.TRUE.equals(deleted.getDeployed())
            ? findByNameOrNull(namesake.getFullyQualifiedName(), Include.NON_DELETED)
            : null;
    if (survivor != null) {
      try {
        deployPipelineBeforeUpdate(survivor);
      } catch (PipelineServiceClientException | BadRequestException | IllegalStateException e) {
        LOG.warn(
            "Could not redeploy '{}' after deleting its namesake '{}'; redeploy it by hand: {}",
            survivor.getFullyQualifiedName(),
            deleted.getFullyQualifiedName(),
            e.getMessage());
      }
    }
  }

  /**
   * A deployed agent keeps the bot token of its last deploy (e.g. in a CronWorkflow or a ConfigMap),
   * so a token issued to its bot reaches it only through a redeploy. Runs after the token is
   * committed and off the request thread (ADR:2026-12-07-a-new-bot-token-redeploys-the-bots-agents).
   */
  public void redeployPipelinesOfBotUser(UUID botUserId) {
    if (pipelineServiceClient != null) {
      PostCommitActionQueue.runOrDefer(
          () ->
              AsyncService.getInstance()
                  .executeDatabaseTask(
                      AsyncService.DatabaseOperation.PIPELINE_REDEPLOY,
                      botUserId.toString(),
                      () -> redeployDeployedPipelinesOfBotUser(botUserId)));
    }
  }

  void redeployDeployedPipelinesOfBotUser(UUID botUserId) {
    try {
      findFrom(botUserId, Entity.USER, Relationship.CONTAINS, Entity.BOT, Include.ALL).stream()
          .findFirst()
          .ifPresent(bot -> redeployDeployedPipelinesOf(bot.getName()));
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not redeploy the agents of bot user {} with its new token: {} ({})",
          botUserId,
          extractErrorContext(e.getMessage()),
          e.getClass().getSimpleName());
    }
  }

  void redeployDeployedPipelinesOf(String botName) {
    Set<String> bots = listBotNames();
    listAll(new Fields(Set.of(Entity.FIELD_SERVICE)), new ListFilter(Include.NON_DELETED)).stream()
        .filter(pipeline -> Boolean.TRUE.equals(pipeline.getDeployed()))
        .filter(pipeline -> botName.equals(botOf(pipeline, bots)))
        .map(pipeline -> stillDeployed(pipeline.getId()))
        .flatMap(Optional::stream)
        .forEach(this::redeployWithCurrentToken);
  }

  // Re-read just before deploying: an agent deleted, undeployed or edited since the list was taken
  // must not get its old state back on the runner
  private static Optional<IngestionPipeline> stillDeployed(UUID pipelineId) {
    IngestionPipeline current =
        Entity.getEntityOrNull(
            Entity.INGESTION_PIPELINE, pipelineId, Entity.FIELD_SERVICE, Include.NON_DELETED);
    return Optional.ofNullable(current)
        .filter(pipeline -> Boolean.TRUE.equals(pipeline.getDeployed()));
  }

  private static Set<String> listBotNames() {
    return Entity.getEntityRepository(Entity.BOT)
        .listAll(Fields.EMPTY_FIELDS, new ListFilter(Include.NON_DELETED))
        .stream()
        .map(EntityInterface::getName)
        .collect(Collectors.toUnmodifiableSet());
  }

  // As OpenMetadataConnectionBuilder does, a pipeline type without a bot of its own runs as the
  // ingestion bot
  private static String botOf(IngestionPipeline pipeline, Set<String> bots) {
    String typeBot = OpenMetadataConnectionBuilder.getBotFromPipeline(pipeline);
    return bots.contains(typeBot) ? typeBot : Entity.INGESTION_BOT_NAME;
  }

  // One agent's failure must not keep the others on the old token. The reason is cut down by
  // extractErrorContext, so a runner echoing the config cannot put the token in the log.
  private void redeployWithCurrentToken(IngestionPipeline pipeline) {
    try {
      deployPipelineBeforeUpdate(pipeline);
    } catch (RuntimeException e) {
      LOG.warn(
          "Could not redeploy '{}' with the new token of its bot; redeploy it by hand: {} ({})",
          pipeline.getFullyQualifiedName(),
          extractErrorContext(e.getMessage()),
          e.getClass().getSimpleName());
    }
  }

  private void deletePipelineStatuses(IngestionPipeline entity) {
    daoCollection
        .entityExtensionTimeSeriesDao()
        .delete(entity.getFullyQualifiedName(), PIPELINE_STATUS_EXTENSION);
  }

  @Transaction
  public ForcedDeleteResult forceDelete(String deletedBy, UUID id) {
    ForcedRunnerCleanup runnerCleanup = new ForcedRunnerCleanup(id);
    RestUtil.DeleteResponse<IngestionPipeline> response;
    FORCED_RUNNER_CLEANUP.set(runnerCleanup);
    try {
      response = deleteInternal(deletedBy, id, false, true);
    } finally {
      FORCED_RUNNER_CLEANUP.remove();
    }
    finishDelete(response.entity(), true);
    deleteFromSearch(response.entity(), true);
    if (runnerCleanup.wasSkipped) {
      LOG.warn(
          "Force delete skipped ingestion runner cleanup [user={}, pipelineFqn={}, pipelineId={}]",
          deletedBy,
          response.entity().getFullyQualifiedName(),
          id);
    }
    return new ForcedDeleteResult(response, runnerCleanup.wasSkipped);
  }

  public record ForcedDeleteResult(
      RestUtil.DeleteResponse<IngestionPipeline> response, boolean wasRunnerCleanupSkipped) {}

  @Override
  protected EntityReference getParentReference(IngestionPipeline entity) {
    return entity.getService();
  }

  @Override
  protected String getInheritableFields() {
    return "owners,domains";
  }

  @Override
  protected void applyInheritance(
      IngestionPipeline entity, Fields fields, EntityInterface<?> parent) {
    inheritOwners(entity, fields, parent);
    super.applyInheritance(entity, fields, parent);
  }

  @Override
  public EntityInterface<?> getParentEntity(IngestionPipeline entity, String fields) {
    if (entity.getService() == null) {
      // Try to load the service if it's not set
      LOG.warn(
          "Service not set for ingestion pipeline: {} (id: {}). Loading it now.",
          entity.getName(),
          entity.getId());
      EntityReference service = getContainer(entity.getId());
      if (service != null) {
        entity.withService(service);
        return Entity.getEntity(service, fields, Include.ALL);
      } else {
        LOG.error(
            "No service found for ingestion pipeline: {} (id: {})",
            entity.getName(),
            entity.getId());
        return null;
      }
    }
    return Entity.getEntity(entity.getService(), fields, Include.ALL);
  }

  protected ChangeEvent getChangeEvent(
      EntityInterface<?> updated, ChangeDescription change, String entityType, Double prevVersion) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEntity(updated)
        .withChangeDescription(change)
        .withEventType(ENTITY_UPDATED)
        .withEntityType(entityType)
        .withEntityId(updated.getId())
        .withEntityFullyQualifiedName(updated.getFullyQualifiedName())
        .withUserName(updated.getUpdatedBy())
        .withTimestamp(System.currentTimeMillis())
        .withCurrentVersion(updated.getVersion())
        .withPreviousVersion(prevVersion);
  }

  private ChangeDescription addPipelineStatusChangeDescription(
      Double version, Object newValue, Object oldValue) {
    FieldChange fieldChange =
        new FieldChange().withName("pipelineStatus").withNewValue(newValue).withOldValue(oldValue);
    ChangeDescription change = new ChangeDescription().withPreviousVersion(version);
    change.getFieldsUpdated().add(fieldChange);
    return change;
  }

  private static final String CHECKPOINT_PREFIX = "ingestionPipeline.checkpoint.table.";
  private static final String CHECKPOINT_SCHEMA = "ingestionPipelineCheckpoint";
  private static final String SCHEMA_BASE = "https://open-metadata.org/schema/";
  private static final Schema CHECKPOINT_BODY_SCHEMA =
      SchemaRegistry.withDefaultDialect(
              SpecificationVersion.DRAFT_2020_12,
              builder ->
                  builder.schemaIdResolvers(
                      ids -> ids.mapPrefix(SCHEMA_BASE, "classpath:json/schema/")))
          .getSchema(
              SchemaLocation.of(
                  SCHEMA_BASE
                      + "entity/services/ingestionPipelines/"
                      + CHECKPOINT_SCHEMA
                      + ".json"));

  public IngestionPipeline getCheckpointPipeline(String fqn) {
    IngestionPipeline pipeline = getByName(null, fqn, getFields("service"));
    if (pipeline.getPipelineType() != PipelineType.AUTO_CLASSIFICATION
        || !Entity.DATABASE_SERVICE.equals(pipeline.getService().getType())) {
      throw new BadRequestException("Checkpoints require a database Auto Classification pipeline");
    }
    return pipeline;
  }

  private void validateCheckpointTableService(IngestionPipeline pipeline, Table table) {
    if (!pipeline.getService().getId().equals(table.getService().getId())) {
      throw new BadRequestException("Checkpoint table must belong to the pipeline service");
    }
  }

  private List<Table> getCheckpointTables(IngestionPipeline pipeline, List<UUID> entityIds) {
    List<EntityReference> refs =
        entityIds.stream()
            .distinct()
            .map(id -> new EntityReference().withId(id).withType(Entity.TABLE))
            .toList();
    List<Table> tables = Entity.getEntities(refs, "service", Include.NON_DELETED);
    for (Table table : tables) {
      validateCheckpointTableService(pipeline, table);
    }
    return tables;
  }

  private String checkpointKey(UUID entityId) {
    return CHECKPOINT_PREFIX + entityId;
  }

  public static IngestionPipelineCheckpoint parseCheckpoint(JsonNode body) {
    List<Error> errors =
        CHECKPOINT_BODY_SCHEMA.validate(
            body,
            context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
    if (!errors.isEmpty()) {
      throw new BadRequestException("Invalid checkpoint: " + errors.getFirst().getMessage());
    }
    // JSON Schema accepts decimal representations of integers, which Jackson can coerce to Long.
    for (JsonNode count : body.get("warnings")) {
      if (!count.isIntegralNumber()) {
        throw new BadRequestException("Checkpoint warnings must use integer JSON values");
      }
    }
    return JsonUtils.convertValue(body, IngestionPipelineCheckpoint.class);
  }

  public IngestionPipelineCheckpoint putCheckpoint(
      IngestionPipeline pipeline,
      UUID runId,
      UUID entityId,
      IngestionPipelineCheckpoint checkpoint) {
    Table table = Entity.getEntity(Entity.TABLE, entityId, "service", Include.NON_DELETED);
    validateCheckpointTableService(pipeline, table);
    if (!runId.equals(checkpoint.getRunId())) {
      throw new BadRequestException("Checkpoint runId must match the request path");
    }
    daoCollection
        .entityExtensionDAO()
        .insert(
            pipeline.getId(),
            checkpointKey(entityId),
            CHECKPOINT_SCHEMA,
            JsonUtils.pojoToJson(checkpoint));
    return checkpoint;
  }

  public Map<UUID, IngestionPipelineCheckpoint> lookupCheckpoints(
      IngestionPipeline pipeline, UUID runId, List<UUID> entityIds) {
    List<String> keys =
        getCheckpointTables(pipeline, entityIds).stream()
            .map(Table::getId)
            .map(this::checkpointKey)
            .toList();
    Map<UUID, IngestionPipelineCheckpoint> result = new HashMap<>();
    if (!keys.isEmpty()) {
      for (ExtensionRecord row :
          daoCollection.entityExtensionDAO().getExtensionsByKeys(pipeline.getId(), keys)) {
        IngestionPipelineCheckpoint checkpoint =
            JsonUtils.readValue(row.extensionJson(), IngestionPipelineCheckpoint.class);
        if (runId.equals(checkpoint.getRunId())) {
          UUID entityId =
              UUID.fromString(row.extensionName().substring(CHECKPOINT_PREFIX.length()));
          result.put(entityId, checkpoint);
        }
      }
    }
    return result;
  }

  public RestUtil.PutResponse<?> addPipelineStatus(
      UriInfo uriInfo, String fqn, PipelineStatus pipelineStatus) {
    // updateEntityIndex below can rebuild the whole search document from this entity, so load
    // every field it indexes; anything missing here gets wiped from the index on each run.
    IngestionPipeline ingestionPipeline =
        getByName(uriInfo, fqn, getFields("service,owners,domains,followers"));
    PipelineStatus storedPipelineStatus =
        JsonUtils.readValue(
            daoCollection
                .entityExtensionTimeSeriesDao()
                .getLatestExtensionByKey(
                    RUN_ID_EXTENSION_KEY,
                    pipelineStatus.getRunId(),
                    ingestionPipeline.getFullyQualifiedName(),
                    PIPELINE_STATUS_EXTENSION),
            PipelineStatus.class);
    keepRecordedTriggeredBy(pipelineStatus, storedPipelineStatus);
    if (storedPipelineStatus != null) {
      daoCollection
          .entityExtensionTimeSeriesDao()
          .updateExtensionByKey(
              RUN_ID_EXTENSION_KEY,
              pipelineStatus.getRunId(),
              ingestionPipeline.getFullyQualifiedName(),
              PIPELINE_STATUS_EXTENSION,
              JsonUtils.pojoToJson(pipelineStatus));
    } else {
      daoCollection
          .entityExtensionTimeSeriesDao()
          .insert(
              ingestionPipeline.getFullyQualifiedName(),
              PIPELINE_STATUS_EXTENSION,
              PIPELINE_STATUS_JSON_SCHEMA,
              JsonUtils.pojoToJson(pipelineStatus));
    }
    ChangeDescription change =
        addPipelineStatusChangeDescription(
            ingestionPipeline.getVersion(), pipelineStatus, storedPipelineStatus);
    ingestionPipeline.setPipelineStatuses(
        getRecentPipelineStatuses(ingestionPipeline.getFullyQualifiedName()));
    ingestionPipeline.setChangeDescription(change);

    // Ensure entity reference is set before firing lifecycle event
    setFullyQualifiedName(ingestionPipeline);

    // Update ES Indexes
    searchRepository.updateEntityIndex(ingestionPipeline);

    // Fire lifecycle event for handlers (e.g., TestSuitePipelineStatusHandler)
    EntityLifecycleEventDispatcher.getInstance().onEntityUpdated(ingestionPipeline, change, null);

    ChangeEvent changeEvent =
        getChangeEvent(
            withHref(uriInfo, ingestionPipeline),
            change,
            entityType,
            ingestionPipeline.getVersion());

    return new RestUtil.PutResponse<>(Response.Status.CREATED, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  public ResultList<PipelineStatus> listPipelineStatus(
      String ingestionPipelineFQN, Long startTs, Long endTs) {
    return listPipelineStatus(ingestionPipelineFQN, startTs, endTs, null);
  }

  public ResultList<PipelineStatus> listPipelineStatus(
      String ingestionPipelineFQN, Long startTs, Long endTs, Integer limit) {
    IngestionPipeline ingestionPipeline =
        getByName(null, ingestionPipelineFQN, getFields("service"));
    Integer effectiveLimit = resolvePipelineStatusLimit(startTs, endTs, limit);
    Long effectiveStartTs = Optional.ofNullable(startTs).orElse(Long.MIN_VALUE);
    Long effectiveEndTs = Optional.ofNullable(endTs).orElse(Long.MAX_VALUE);
    List<String> jsonResults;
    if (effectiveLimit != null) {
      jsonResults =
          getResultsFromAndToTimestampsWithLimit(
              ingestionPipeline.getFullyQualifiedName(),
              PIPELINE_STATUS_EXTENSION,
              effectiveStartTs,
              effectiveEndTs,
              EntityTimeSeriesDAO.OrderBy.DESC,
              effectiveLimit);
    } else {
      jsonResults =
          getResultsFromAndToTimestamps(
              ingestionPipeline.getFullyQualifiedName(),
              PIPELINE_STATUS_EXTENSION,
              effectiveStartTs,
              effectiveEndTs);
    }
    List<PipelineStatus> pipelineStatusList =
        dropStaleQueuedStatuses(JsonUtils.readObjects(jsonResults, PipelineStatus.class));
    List<PipelineStatus> allPipelineStatusList = new ArrayList<>();
    if (pipelineServiceClient != null) {
      allPipelineStatusList.addAll(
          pipelineServiceClient.getQueuedPipelineStatus(ingestionPipeline));
    }
    allPipelineStatusList.addAll(pipelineStatusList);
    allPipelineStatusList.sort(
        Comparator.comparing(
            PipelineStatus::getTimestamp, Comparator.nullsLast(Comparator.reverseOrder())));

    if (effectiveLimit != null && allPipelineStatusList.size() > effectiveLimit) {
      allPipelineStatusList = new ArrayList<>(allPipelineStatusList.subList(0, effectiveLimit));
    }

    return new ResultList<>(
        allPipelineStatusList,
        startTs != null ? String.valueOf(startTs) : null,
        endTs != null ? String.valueOf(endTs) : null,
        allPipelineStatusList.size());
  }

  private Integer resolvePipelineStatusLimit(Long startTs, Long endTs, Integer limit) {
    if (limit != null) {
      return limit;
    }
    return startTs == null && endTs == null ? DEFAULT_RECENT_RUN_LIMIT : null;
  }

  /**
   * Records the {@code queued} state of a run the orchestrator has just accepted, so that run
   * history can show it without polling the orchestrator. Best effort: the run is already going, so
   * failing to record its queued state must not fail the trigger.
   */
  /**
   * Once a run records who triggered it, that value is final. Both upsert paths replace the whole
   * stored record and the worker's status reports carry no principal, so without this the value is
   * lost as soon as the run starts. A non-null incoming value can only come from {@link
   * #recordQueuedPipelineStatus} (the status endpoint drops client-supplied ones); it still fills
   * the gap if the worker reported the run before the queued status was written.
   */
  static void keepRecordedTriggeredBy(PipelineStatus incoming, PipelineStatus stored) {
    if (stored != null && stored.getTriggeredBy() != null) {
      incoming.withTriggeredBy(stored.getTriggeredBy());
    }
  }

  public void recordQueuedPipelineStatus(UriInfo uriInfo, String pipelineFQN, String runId) {
    recordQueuedPipelineStatus(uriInfo, pipelineFQN, runId, null);
  }

  /**
   * @param triggeredBy principal that requested this run, or {@code null} if unknown.
   */
  public void recordQueuedPipelineStatus(
      UriInfo uriInfo, String pipelineFQN, String runId, String triggeredBy) {
    if (nullOrEmpty(runId)) {
      return;
    }
    long now = System.currentTimeMillis();
    PipelineStatus queuedStatus =
        new PipelineStatus()
            .withRunId(runId)
            .withPipelineState(PipelineStatusType.QUEUED)
            .withStartDate(now)
            .withTimestamp(now)
            .withTriggeredBy(triggeredBy);
    try {
      addPipelineStatus(uriInfo, pipelineFQN, queuedStatus);
    } catch (RuntimeException e) {
      LOG.warn(
          "Failed to record queued status for pipeline [{}] run [{}]: {}",
          pipelineFQN,
          runId,
          e.getMessage());
    }
  }

  private List<PipelineStatus> dropStaleQueuedStatuses(List<PipelineStatus> pipelineStatusList) {
    return withoutStaleQueuedStatuses(
        pipelineStatusList, System.currentTimeMillis() - queuedStatusTimeoutMillis());
  }

  /**
   * Hides {@code queued} runs recorded before {@code cutoff}. An orchestrator can accept a run and
   * never start it, and since no worker ever reports on such a run its queued status would
   * otherwise stay pending in run history forever.
   */
  static List<PipelineStatus> withoutStaleQueuedStatuses(
      List<PipelineStatus> pipelineStatusList, long cutoff) {
    return pipelineStatusList.stream()
        .filter(pipelineStatus -> !isStaleQueued(pipelineStatus, cutoff))
        .toList();
  }

  private static boolean isStaleQueued(PipelineStatus pipelineStatus, long cutoff) {
    return PipelineStatusType.QUEUED.equals(pipelineStatus.getPipelineState())
        && pipelineStatus.getTimestamp() != null
        && pipelineStatus.getTimestamp() < cutoff;
  }

  private long queuedStatusTimeoutMillis() {
    Integer configuredTimeout =
        Optional.ofNullable(openMetadataApplicationConfig)
            .map(OpenMetadataApplicationConfig::getPipelineServiceClientConfiguration)
            .map(PipelineServiceClientConfiguration::getQueuedStatusTimeoutSeconds)
            .orElse(null);
    return TimeUnit.SECONDS.toMillis(
        configuredTimeout == null ? DEFAULT_QUEUED_STATUS_TIMEOUT_SECONDS : configuredTimeout);
  }

  /* Get the status of the external application by converting the configuration so that it can be
   * served like an App configuration */
  public ResultList<PipelineStatus> listExternalAppStatus(
      String ingestionPipelineFQN, Long startTs, Long endTs) {
    return listPipelineStatus(ingestionPipelineFQN, startTs, endTs)
        .map(
            pipelineStatus ->
                pipelineStatus.withConfig(
                    Optional.ofNullable(pipelineStatus.getConfig())
                        .map(m -> m.getOrDefault("appConfig", null))
                        .map(JsonUtils::getMap)
                        .orElse(null)));
  }

  public ResultList<PipelineStatus> listExternalAppStatus(
      String ingestionPipelineFQN, String serviceName, Long startTs, Long endTs) {
    return listPipelineStatus(ingestionPipelineFQN, startTs, endTs)
        .filter(
            pipelineStatus -> {
              Map<String, Object> metadata = pipelineStatus.getMetadata();
              if (metadata == null) {
                return false;
              }
              Map<String, Object> workflowMetadata =
                  JsonUtils.readOrConvertValue(metadata.get("workflow"), Map.class);
              String pipelineStatusService = (String) workflowMetadata.get("serviceName");
              return pipelineStatusService != null && pipelineStatusService.equals(serviceName);
            })
        .map(
            pipelineStatus ->
                pipelineStatus.withConfig(
                    Optional.ofNullable(pipelineStatus.getConfig())
                        .map(m -> m.getOrDefault("appConfig", null))
                        .map(JsonUtils::getMap)
                        .orElse(null)));
  }

  public PipelineStatus getLatestPipelineStatus(IngestionPipeline ingestionPipeline) {
    return JsonUtils.readValue(
        getLatestExtensionFromTimeSeries(
            ingestionPipeline.getFullyQualifiedName(), PIPELINE_STATUS_EXTENSION),
        PipelineStatus.class);
  }

  public PipelineStatus getPipelineStatus(String ingestionPipelineFQN, UUID pipelineStatusRunId) {
    return getPipelineStatus(ingestionPipelineFQN, pipelineStatusRunId.toString());
  }

  public PipelineStatus getPipelineStatus(String ingestionPipelineFQN, String runId) {
    IngestionPipeline ingestionPipeline = findByName(ingestionPipelineFQN, Include.NON_DELETED);
    return JsonUtils.readValue(
        daoCollection
            .entityExtensionTimeSeriesDao()
            .getExtensionByKey(
                RUN_ID_EXTENSION_KEY,
                runId,
                ingestionPipeline.getFullyQualifiedName(),
                PIPELINE_STATUS_EXTENSION),
        PipelineStatus.class);
  }

  /**
   * Upsert only the time-series record for a specific run without overwriting the pipeline-level
   * current status. Use this when stopping a specific run while other runs may still be active.
   * Inserts a new record if none exists for the runId, otherwise updates the existing one.
   */
  @Transaction
  public void updatePipelineStatusByRunId(String fqn, PipelineStatus pipelineStatus) {
    IngestionPipeline ingestionPipeline = findByName(fqn, Include.NON_DELETED);
    String pipelineFqn = ingestionPipeline.getFullyQualifiedName();
    PipelineStatus storedPipelineStatus =
        JsonUtils.readValue(
            daoCollection
                .entityExtensionTimeSeriesDao()
                .getLatestExtensionByKey(
                    RUN_ID_EXTENSION_KEY,
                    pipelineStatus.getRunId(),
                    pipelineFqn,
                    PIPELINE_STATUS_EXTENSION),
            PipelineStatus.class);
    keepRecordedTriggeredBy(pipelineStatus, storedPipelineStatus);
    String json = JsonUtils.pojoToJson(pipelineStatus);
    if (storedPipelineStatus != null) {
      daoCollection
          .entityExtensionTimeSeriesDao()
          .updateExtensionByKey(
              RUN_ID_EXTENSION_KEY,
              pipelineStatus.getRunId(),
              pipelineFqn,
              PIPELINE_STATUS_EXTENSION,
              json);
    } else {
      daoCollection
          .entityExtensionTimeSeriesDao()
          .insert(pipelineFqn, PIPELINE_STATUS_EXTENSION, PIPELINE_STATUS_JSON_SCHEMA, json);
    }
  }

  @Transaction
  public IngestionPipeline deletePipelineStatusByRunId(UUID ingestionPipelineId, UUID runId) {
    IngestionPipeline ingestionPipeline = find(ingestionPipelineId, Include.NON_DELETED);
    daoCollection
        .entityExtensionTimeSeriesDao()
        .deleteExtensionByKey(
            RUN_ID_EXTENSION_KEY,
            runId.toString(),
            ingestionPipeline.getFullyQualifiedName(),
            PIPELINE_STATUS_EXTENSION);
    setFieldsInternal(ingestionPipeline, Fields.EMPTY_FIELDS);
    return ingestionPipeline;
  }

  /**
   * Handles entity updated from PUT and POST operation.
   */
  public class IngestionPipelineUpdater extends EntityUpdater {

    public IngestionPipelineUpdater(
        IngestionPipeline original, IngestionPipeline updated, Operation operation) {
      super(buildIngestionPipelineDecrypted(original), rewriteOf(original, updated), operation);
    }

    @Override
    protected IngestionPipeline getPreviousVersion(IngestionPipeline original) {
      final IngestionPipeline previous = super.getPreviousVersion(original);
      return previous == null ? null : buildIngestionPipelineDecrypted(previous);
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate("processingEngine", () -> updateProcessingEngine(original, updated));
      compareAndUpdate("sourceConfig", this::updateSourceConfig);
      compareAndUpdate(
          "airflowConfig",
          () -> updateAirflowConfig(original.getAirflowConfig(), updated.getAirflowConfig()));
      compareAndUpdate(
          "loggerLevel", () -> updateLogLevel(original.getLoggerLevel(), updated.getLoggerLevel()));
      compareAndUpdate("enabled", () -> updateEnabled(original.getEnabled(), updated.getEnabled()));
      compareAndUpdate(
          "deployed", () -> updateDeployed(original.getDeployed(), updated.getDeployed()));
      compareAndUpdate(
          "raiseOnError",
          () -> updateRaiseOnError(original.getRaiseOnError(), updated.getRaiseOnError()));

      // Before the flag is compared, because a deploy can change it
      // (ADR:2026-11-10-s3-log-storage-drives-streamable-logs).
      deployIfRequired(original, updated);

      compareAndUpdate(
          "enableStreamableLogs",
          () ->
              updateEnableStreamableLogs(
                  original.getEnableStreamableLogs(), updated.getEnableStreamableLogs()));
    }

    private void deployIfRequired(IngestionPipeline original, IngestionPipeline updated) {
      if (!requiresRedeployment(original, updated)) {
        return;
      }

      if (!Boolean.TRUE.equals(original.getDeployed())) {
        LOG.debug(
            "Pipeline '{}' requires redeployment but was never deployed. Skipping automatic redeployment.",
            updated.getName());
        return;
      }

      if (pipelineServiceClient == null) {
        LOG.warn(
            "Pipeline '{}' requires redeployment but pipeline service client is not configured. Skipping deployment.",
            updated.getName());
        return;
      }

      LOG.info(
          "Pipeline '{}' requires redeployment due to configuration changes. Deploying before DB update.",
          updated.getName());

      try {
        deployPipelineBeforeUpdate(updated);
        LOG.info(
            "Successfully deployed pipeline '{}'. Proceeding with DB update.", updated.getName());
      } catch (PipelineServiceClientException e) {
        LOG.error(
            "Failed to deploy pipeline '{}' before update. Aborting DB update to maintain consistency.",
            updated.getName(),
            e);
        throw e;
      } catch (BadRequestException e) {
        throw e;
      } catch (Exception e) {
        LOG.error(
            "Unexpected error deploying pipeline '{}' before update. Aborting DB update.",
            updated.getName(),
            e);
        throw new PipelineServiceClientException("Deployment failed. Changes not saved.");
      }
    }

    protected void updateProcessingEngine(IngestionPipeline original, IngestionPipeline updated) {
      String entityType =
          original.getProcessingEngine() != null
              ? original.getProcessingEngine().getType()
              : updated.getProcessingEngine() != null
                  ? updated.getProcessingEngine().getType()
                  : null;
      if (entityType == null) {
        return;
      }
      updateToRelationship(
          "processingEngine",
          INGESTION_PIPELINE,
          original.getId(),
          Relationship.USES,
          entityType,
          original.getProcessingEngine(),
          updated.getProcessingEngine(),
          false);
    }

    private void updateSourceConfig() {
      JSONObject origSourceConfig =
          new JSONObject(JsonUtils.pojoToJson(original.getSourceConfig().getConfig()));
      JSONObject updatedSourceConfig =
          new JSONObject(JsonUtils.pojoToJson(updated.getSourceConfig().getConfig()));

      if (!origSourceConfig.similar(updatedSourceConfig)) {
        recordChange("sourceConfig", "old-encrypted-value", "new-encrypted-value", true);
      }
    }

    private void updateAirflowConfig(
        AirflowConfig origAirflowConfig, AirflowConfig updatedAirflowConfig) {
      if (!Objects.equals(origAirflowConfig, updatedAirflowConfig)) {
        recordChange("airflowConfig", origAirflowConfig, updatedAirflowConfig);
      }
    }

    private void updateLogLevel(LogLevels origLevel, LogLevels updatedLevel) {
      if (updatedLevel != null && !Objects.equals(origLevel, updatedLevel)) {
        recordChange("loggerLevel", origLevel, updatedLevel);
      }
    }

    private void updateEnableStreamableLogs(
        Boolean origEnableStreamableLogs, Boolean updatedEnableStreamableLogs) {
      if (updatedEnableStreamableLogs != null
          && !Objects.equals(origEnableStreamableLogs, updatedEnableStreamableLogs)) {
        recordChange("enableStreamableLogs", origEnableStreamableLogs, updatedEnableStreamableLogs);
      }
    }

    private void updateDeployed(Boolean origDeployed, Boolean updatedDeployed) {
      if (updatedDeployed != null && !Objects.equals(origDeployed, updatedDeployed)) {
        recordChange("deployed", origDeployed, updatedDeployed);
      }
    }

    private void updateRaiseOnError(Boolean origRaiseOnError, Boolean updatedRaiseOnError) {
      if (updatedRaiseOnError != null && !Objects.equals(origRaiseOnError, updatedRaiseOnError)) {
        recordChange("raiseOnError", origRaiseOnError, updatedRaiseOnError);
      }
    }

    private void updateEnabled(Boolean origEnabled, Boolean updatedEnabled) {
      if (updatedEnabled != null && !Objects.equals(origEnabled, updatedEnabled)) {
        recordChange("enabled", origEnabled, updatedEnabled);
      }
    }
  }

  private static IngestionPipeline rewriteOf(IngestionPipeline stored, IngestionPipeline updated) {
    IngestionPipelineBuilder.addDefinedConfigForRewrite(stored, updated);
    return updated;
  }

  protected static IngestionPipeline buildIngestionPipelineDecrypted(IngestionPipeline original) {
    IngestionPipeline decrypted =
        JsonUtils.convertValue(JsonUtils.getMap(original), IngestionPipeline.class);
    SecretsManagerFactory.getSecretsManager().decryptIngestionPipeline(decrypted);
    return decrypted;
  }

  public static void validateProfileSample(IngestionPipeline ingestionPipeline) {
    JSONObject sourceConfigJson =
        new JSONObject(JsonUtils.pojoToJson(ingestionPipeline.getSourceConfig().getConfig()));
    JSONObject profileSampleConfig = sourceConfigJson.optJSONObject("profileSampleConfig");
    if (profileSampleConfig == null) {
      return;
    }
    JSONObject config = profileSampleConfig.optJSONObject("config");
    if (config == null) {
      return;
    }
    String profileSampleType = config.optString("profileSampleType", "");
    double profileSample = config.optDouble("profileSample", Double.NaN);
    if (!profileSampleType.isEmpty() && !Double.isNaN(profileSample)) {
      EntityUtil.validateProfileSample(profileSampleType, profileSample);
    }
  }

  /**
   * Get either the pipelineType or the application Type.
   */
  public static String getPipelineWorkflowType(IngestionPipeline ingestionPipeline) {
    if (PipelineType.APPLICATION.equals(ingestionPipeline.getPipelineType())) {
      ApplicationPipeline applicationPipeline =
          JsonUtils.convertValue(
              ingestionPipeline.getSourceConfig().getConfig(), ApplicationPipeline.class);
      ApplicationConfig appConfig =
          JsonUtils.convertValue(applicationPipeline.getAppConfig(), ApplicationConfig.class);
      return (String) appConfig.getAdditionalProperties().get("type");
    } else {
      return ingestionPipeline.getPipelineType().value();
    }
  }

  // Log Storage Methods

  /**
   * Check if log storage is enabled and properly configured
   */
  public boolean isLogStorageEnabled() {
    return logStorage != null && logStorageConfiguration != null;
  }

  /**
   * Check if we're using S3 log storage (for multi-server scenarios)
   */
  public boolean isS3LogStorageEnabled() {
    return isLogStorageEnabled()
        && logStorageConfiguration.getType() == LogStorageConfiguration.Type.S_3
        && logStorageConfiguration.getBucketName() != null
        && !logStorageConfiguration.getBucketName().isEmpty();
  }

  /**
   * Whether a run's logs are read from S3 log storage rather than from the runner. What the run did
   * decides, not the pipeline's flag, which can differ from the configuration the run was deployed
   * with: a run whose logs are stored is read from storage, and a run still going is read from
   * where its pipeline ships them (ADR:2026-11-10-s3-log-storage-drives-streamable-logs).
   */
  public boolean readsRunLogsFromStorage(
      IngestionPipeline pipeline, String runId, boolean runGoing) {
    return isS3LogStorageEnabled()
        && isStorageRunKey(runId)
        && ((runGoing && shipsLogsToStorage(pipeline))
            || runLogsStored(pipeline.getFullyQualifiedName(), UUID.fromString(runId)));
  }

  /**
   * Whether a run's logs are read through the log storage rather than straight from the runner.
   * Without S3, the default log storage asks the runner by run id, and a pipeline that ships its
   * logs keeps reading through it.
   */
  public boolean readsRunLogsThroughLogStorage(
      IngestionPipeline pipeline, String runId, boolean runGoing) {
    return isS3LogStorageEnabled()
        ? readsRunLogsFromStorage(pipeline, runId, runGoing)
        : shipsLogsToStorage(pipeline);
  }

  public boolean shipsLogsToStorage(IngestionPipeline pipeline) {
    return Boolean.TRUE.equals(pipeline.getEnableStreamableLogs())
        || (pipeline.getIngestionRunner() != null
            && isIngestionRunnerStreamableLogsEnabled(pipeline.getIngestionRunner()));
  }

  public static boolean isRunGoing(PipelineStatus run) {
    return run != null && !FINISHED_RUN_STATES.contains(run.getPipelineState());
  }

  /**
   * Whether a run is still going. Runs of one pipeline can overlap, so the latest status row speaks
   * only for the latest run, and any other run is judged by its own row. A run with no row yet has
   * just been triggered, so it counts as going.
   */
  public boolean isRunGoing(String pipelineFQN, String runId, PipelineStatus latestStatus) {
    boolean latestRun = latestStatus != null && Objects.equals(runId, latestStatus.getRunId());
    PipelineStatus run = latestRun ? latestStatus : ownRunStatus(pipelineFQN, runId);
    return run == null || isRunGoing(run);
  }

  private PipelineStatus ownRunStatus(String pipelineFQN, String runId) {
    return runId == null ? null : getPipelineStatus(pipelineFQN, runId);
  }

  /** Storage keys a run's logs by the run's UUID, so a run named any other way is not there. */
  private static boolean isStorageRunKey(String runId) {
    boolean keyed = false;
    if (runId != null) {
      try {
        UUID.fromString(runId);
        keyed = true;
      } catch (IllegalArgumentException notAUuid) {
        LOG.debug("Run '{}' is not keyed for log storage", runId);
      }
    }
    return keyed;
  }

  private boolean runLogsStored(String pipelineFQN, UUID runId) {
    boolean stored = false;
    try {
      stored = logStorage.logsExist(pipelineFQN, runId);
    } catch (IOException e) {
      LOG.warn(
          "Could not check the stored logs of {}/{}, reading them from the runner: {}",
          pipelineFQN,
          runId,
          e.getMessage());
    }
    return stored;
  }

  public void appendLogs(String pipelineFQN, UUID runId, String logContent) {
    try {
      if (isLogStorageEnabled()) {
        logStorage.appendLogs(pipelineFQN, runId, logContent);
      } else {
        throw new IllegalStateException("Log storage is not configured");
      }
    } catch (Exception e) {
      LOG.error("Failed to append logs for pipeline: {}, runId: {}", pipelineFQN, runId, e);
      throw new RuntimeException("Failed to append logs", e);
    }
  }

  public void closeStream(String pipelineFQN, UUID runId) {
    if (!isLogStorageEnabled()) {
      // Closing a stream is idempotent: if log storage isn't configured there
      // is nothing to close, so we treat this as a no-op rather than an error.
      // This lets defensive callers (e.g. exit handlers, cleanup paths) call
      // close() without first having to know whether streaming was enabled.
      LOG.debug(
          "Log storage not configured; closeStream is a no-op for pipeline: {}, runId: {}",
          pipelineFQN,
          runId);
      return;
    }
    try {
      logStorage.closeStream(pipelineFQN, runId);
    } catch (Exception e) {
      LOG.error("Failed to close stream for pipeline: {}, runId: {}", pipelineFQN, runId, e);
      throw new RuntimeException("Failed to close stream", e);
    }
  }

  public Map<String, Object> getLogs(
      String pipelineFQN, UUID runId, String afterCursor, int limit) {
    try {
      if (isS3LogStorageEnabled()) {
        // S3 storage - read directly from S3 (works across servers)
        return logStorage.getLogs(pipelineFQN, runId, afterCursor, limit);
      } else if (isLogStorageEnabled()) {
        // Default storage - use existing pipeline service client
        return logStorage.getLogs(pipelineFQN, runId, afterCursor, limit);
      } else {
        // No log storage configured - fall back to traditional Airflow/Argo logs
        return getLogsFromPipelineService(pipelineFQN, afterCursor);
      }
    } catch (Exception e) {
      LOG.error("Failed to get logs for pipeline: {}, runId: {}", pipelineFQN, runId, e);
      throw new RuntimeException("Failed to get logs", e);
    }
  }

  private Map<String, Object> getLogsFromPipelineService(String pipelineFQN, String afterCursor) {
    // Fall back to traditional pipeline service logs (Airflow/Argo). Loads the service and reads
    // the task-keyed content for the same reasons as DefaultLogStorage.getLogs.
    IngestionPipeline pipeline =
        Entity.getEntityByName(Entity.INGESTION_PIPELINE, pipelineFQN, "service", Include.ALL);
    Map<String, String> logs = pipelineServiceClient.getLastIngestionLogs(pipeline, afterCursor);

    Map<String, Object> result = new HashMap<>();
    String error = logs.get(PipelineServiceClientInterface.LOGS_ERROR_KEY);
    if (error != null) {
      result.put(PipelineServiceClientInterface.LOGS_ERROR_KEY, error);
      return result;
    }
    result.put("logs", DefaultLogStorage.extractLogContent(logs));
    result.put("after", logs.get("after"));
    result.put("total", logs.getOrDefault("total", "0"));
    return result;
  }

  public List<UUID> listRuns(String pipelineFQN, int limit) {
    try {
      if (logStorage != null) {
        return logStorage.listRuns(pipelineFQN, limit);
      } else {
        List<UUID> runIds = new ArrayList<>();
        List<PipelineStatus> statuses = getQueuedPipelineStatus(pipelineFQN, limit);
        for (PipelineStatus status : statuses) {
          if (status.getRunId() != null) {
            try {
              runIds.add(UUID.fromString(status.getRunId()));
            } catch (IllegalArgumentException e) {
              // Skip invalid UUIDs
            }
          }
        }
        return runIds;
      }
    } catch (Exception e) {
      LOG.error("Failed to list runs for pipeline: {}", pipelineFQN, e);
      throw new RuntimeException("Failed to list runs", e);
    }
  }

  public synchronized void recordHttp2Request() {
    http2RequestCount++;
    activeStreams++;
  }

  public synchronized void recordHttp1Request() {
    http1RequestCount++;
  }

  public synchronized void recordStreamClosed() {
    if (activeStreams > 0) {
      activeStreams--;
    }
  }

  public Map<String, Long> getHttp2Metrics() {
    Map<String, Long> metrics = new HashMap<>();
    metrics.put("http2_requests", http2RequestCount);
    metrics.put("http1_requests", http1RequestCount);
    metrics.put("active_streams", activeStreams);
    long total = http2RequestCount + http1RequestCount;
    if (total > 0) {
      metrics.put("http2_percentage", (http2RequestCount * 100) / total);
    }
    return metrics;
  }

  private List<PipelineStatus> getQueuedPipelineStatus(String pipelineFQN, int limit) {
    try {
      IngestionPipeline pipeline = findByName(pipelineFQN, Include.NON_DELETED);
      List<PipelineStatus> statuses = pipelineServiceClient.getQueuedPipelineStatus(pipeline);
      return statuses.size() > limit ? statuses.subList(0, limit) : statuses;
    } catch (Exception e) {
      return new ArrayList<>();
    }
  }

  public boolean isProgressTrackingEnabled() {
    return progressTracker != null;
  }

  public void streamProgress(String pipelineFQN, UUID runId, SseEventSink eventSink, Sse sse) {
    Consumer<ProgressUpdate> listener = update -> emitProgressUpdate(eventSink, sse, update);
    Runnable onClose =
        () -> progressTracker.unregisterProgressListener(pipelineFQN, runId, listener);
    if (ProgressSseManager.getInstance().register(eventSink, sse, onClose)) {
      progressTracker.registerProgressListener(pipelineFQN, runId, listener);
      ProgressUpdate snapshot = getLatestProgressUpdate(pipelineFQN, runId);
      if (snapshot != null) {
        emitProgressUpdate(eventSink, sse, snapshot);
      }
    } else {
      eventSink.close();
    }
  }

  private void emitProgressUpdate(SseEventSink eventSink, Sse sse, ProgressUpdate update) {
    CompletionStage<?> event = sendProgressEvent(eventSink, sse, update);
    if (isTerminalProgressUpdate(update)) {
      event.whenComplete((result, error) -> ProgressSseManager.getInstance().close(eventSink));
    }
  }

  public void streamServiceProgress(
      String serviceFqn,
      SseEventSink eventSink,
      Sse sse,
      Function<ServiceProgressSnapshot, Optional<ServiceProgressEvent>> subscriber) {
    ServiceProgressStreamer.stream(serviceFqn, eventSink, sse, progressTracker, subscriber);
  }

  private ProgressUpdate getLatestProgressUpdate(String pipelineFQN, UUID runId) {
    ProgressState state = progressTracker.getProgressState(pipelineFQN, runId);
    if (state != null && state.getLatestUpdate() != null) {
      return state.getLatestUpdate();
    }
    return null;
  }

  private CompletionStage<?> sendProgressEvent(
      SseEventSink eventSink, Sse sse, ProgressUpdate update) {
    if (!eventSink.isClosed()) {
      return eventSink.send(sse.newEvent(JsonUtils.pojoToJson(update)));
    }
    return CompletableFuture.completedFuture(null);
  }

  private boolean isTerminalProgressUpdate(ProgressUpdate update) {
    return update.getUpdateType() == ProgressUpdateType.PIPELINE_COMPLETE
        || update.getUpdateType() == ProgressUpdateType.ERROR;
  }

  public RestUtil.PutResponse<?> updateProgress(
      String fqn, UUID runId, ProgressUpdate progressUpdate) {
    if (progressTracker == null) {
      LOG.debug("Progress tracking is not configured, ignoring progress update");
      return new RestUtil.PutResponse<>(Response.Status.OK, progressUpdate, ENTITY_FIELDS_CHANGED);
    }

    progressTracker.updateProgress(fqn, runId, progressUpdate, progressPipeline(fqn));
    return new RestUtil.PutResponse<>(Response.Status.OK, progressUpdate, ENTITY_FIELDS_CHANGED);
  }

  /**
   * Bind every service event to the pipeline instance so a reused name cannot expose an older run.
   * A lookup failure must not fail progress reporting; subscribers omit events with no identity.
   */
  private IngestionPipeline progressPipeline(String fqn) {
    try {
      return getByName(null, fqn, getFields(""));
    } catch (Exception e) {
      LOG.debug("Could not load pipeline {} for progress: {}", fqn, e.getClass().getSimpleName());
      return null;
    }
  }

  public RestUtil.PutResponse<?> addOperationMetrics(
      String fqn, UUID runId, OperationMetricsBatch batch) {
    if (progressTracker == null) {
      LOG.debug("Progress tracking is not configured, ignoring metrics batch");
      return new RestUtil.PutResponse<>(Response.Status.OK, batch, ENTITY_FIELDS_CHANGED);
    }

    progressTracker.addMetricsBatch(fqn, runId, batch);
    return new RestUtil.PutResponse<>(Response.Status.OK, batch, ENTITY_FIELDS_CHANGED);
  }

  public PipelineServiceClientResponse deployIngestionPipeline(
      IngestionPipeline ingestionPipeline, ServiceEntityInterface service) {
    validateSourceConfigHasType(ingestionPipeline);
    validateTestSuiteConfig(ingestionPipeline, service);
    assertOwnsRunnerName(ingestionPipeline);
    applyStreamableLogsConfig(ingestionPipeline);
    return pipelineServiceClient.deployPipeline(ingestionPipeline, service);
  }

  public PipelineServiceClientResponse toggleIngestionPipeline(
      IngestionPipeline ingestionPipeline, ServiceEntityInterface service) {
    validateSourceConfigHasType(ingestionPipeline);
    validateTestSuiteConfig(ingestionPipeline, service);
    assertOwnsRunnerName(ingestionPipeline);
    return pipelineServiceClient.toggleIngestion(ingestionPipeline);
  }

  /**
   * Some runners know a pipeline by its name alone (the Airflow dag_id, the Kubernetes object
   * names), but a name is unique only within its service. A runner call for a pipeline whose name
   * maps onto a deployed pipeline of another service would act on that pipeline instead, so it is
   * refused (ADR:2026-11-05-a-runner-name-belongs-to-the-deployed-pipeline).
   */
  public void assertOwnsRunnerName(IngestionPipeline ingestionPipeline) {
    findDeployedNamesake(ingestionPipeline)
        .ifPresent(
            namesake -> {
              throw new BadRequestException(
                  String.format(
                      RUNNER_NAME_TAKEN,
                      ingestionPipeline.getFullyQualifiedName(),
                      namesake.getFullyQualifiedName()));
            });
  }

  protected Optional<EntityReference> findDeployedNamesake(IngestionPipeline ingestionPipeline) {
    boolean isAddressedByName =
        pipelineServiceClient != null && pipelineServiceClient.addressesPipelinesByName();
    return isAddressedByName ? findAmongDeployed(ingestionPipeline) : Optional.empty();
  }

  private Optional<EntityReference> findAmongDeployed(IngestionPipeline ingestionPipeline) {
    Set<String> runnerNames = runnerNames(ingestionPipeline.getName());
    return listOtherDeployedPipelines(ingestionPipeline).stream()
        .filter(other -> !Collections.disjoint(runnerNames, runnerNames(other.getName())))
        .findFirst();
  }

  /** Soft-deleted pipelines count: soft delete leaves their runner objects in place. */
  protected List<EntityReference> listOtherDeployedPipelines(IngestionPipeline ingestionPipeline) {
    return daoCollection
        .ingestionPipelineDAO()
        .listOtherDeployed(String.valueOf(ingestionPipeline.getId()));
  }

  /**
   * Coarser than any runner on purpose: case, separators and edge punctuation are ignored, so two
   * names a runner could confuse always compare equal. Airflow replaces non-ASCII letters,
   * Kubernetes lower-cases them first, and some (İ, the Kelvin sign) lower-case to ASCII.
   */
  static Set<String> runnerNames(String name) {
    String replacedFirst =
        NON_ALPHANUMERIC_ANY_CASE
            .matcher(name)
            .replaceAll(RUNNER_NAME_SEPARATOR)
            .toLowerCase(Locale.ROOT);
    String lowerCasedFirst =
        NON_ALPHANUMERIC.matcher(name.toLowerCase(Locale.ROOT)).replaceAll(RUNNER_NAME_SEPARATOR);
    return Stream.of(replacedFirst, lowerCasedFirst)
        .map(runnerName -> StringUtils.strip(runnerName, RUNNER_NAME_SEPARATOR))
        .collect(Collectors.toUnmodifiableSet());
  }

  public PipelineServiceClientResponse runIngestionPipeline(
      UriInfo uriInfo, IngestionPipeline ingestionPipeline, ServiceEntityInterface service) {
    return runIngestionPipeline(uriInfo, ingestionPipeline, service, RunOptions.NONE);
  }

  /**
   * For callers running the pipeline against its own service. The explicit-service overload stays
   * for the callers that run a pipeline against something else - a data contract's test suite, or
   * an app whose ingestion runner was set on the service first.
   */
  public PipelineServiceClientResponse runIngestionPipeline(
      UriInfo uriInfo, IngestionPipeline ingestionPipeline, RunOptions options) {
    ServiceEntityInterface service =
        Entity.getEntity(ingestionPipeline.getService(), "ingestionRunner", Include.NON_DELETED);
    return runIngestionPipeline(uriInfo, ingestionPipeline, service, options);
  }

  public PipelineServiceClientResponse runIngestionPipeline(
      UriInfo uriInfo,
      IngestionPipeline ingestionPipeline,
      ServiceEntityInterface service,
      RunOptions options) {
    validateTestSuiteConfig(ingestionPipeline, service);
    if (pipelineServiceClient == null) {
      return new PipelineServiceClientResponse()
          .withCode(200)
          .withReason("Pipeline Client Disabled");
    }
    assertOwnsRunnerName(ingestionPipeline);
    PipelineServiceClientResponse response =
        pipelineServiceClient.runPipelineWithOptions(ingestionPipeline, service, options);
    recordQueuedPipelineStatus(
        uriInfo, ingestionPipeline.getFullyQualifiedName(), response.getRunId());
    return response;
  }

  /**
   * A killed workflow usually dies before it can report its end, so the server records the kill
   * itself or the run shows as running forever. ADR:2026-12-03-a-killed-ingestion-run-ends-failed
   */
  public PipelineServiceClientResponse killIngestionPipeline(
      UriInfo uriInfo, IngestionPipeline ingestionPipeline) {
    PipelineServiceClientResponse response;
    if (pipelineServiceClient == null) {
      response =
          new PipelineServiceClientResponse().withCode(200).withReason("Pipeline Client Disabled");
    } else {
      assertOwnsRunnerName(ingestionPipeline);
      response = pipelineServiceClient.killIngestion(ingestionPipeline);
      if (isSuccessful(response)) {
        failRunsInProgress(uriInfo, ingestionPipeline.getFullyQualifiedName());
      }
    }
    return response;
  }

  private static boolean isSuccessful(PipelineServiceClientResponse response) {
    return response != null && response.getCode() >= 200 && response.getCode() < 300;
  }

  private void failRunsInProgress(UriInfo uriInfo, String pipelineFqn) {
    long killedAt = System.currentTimeMillis();
    getRecentPipelineStatuses(pipelineFqn).stream()
        .filter(run -> isRunGoing(run) && !nullOrEmpty(run.getRunId()))
        .forEach(run -> failKilledRun(uriInfo, pipelineFqn, run, killedAt));
  }

  // The kill already succeeded, so a failed write must not turn the response into an error.
  private void failKilledRun(
      UriInfo uriInfo, String pipelineFqn, PipelineStatus run, long killedAt) {
    try {
      addPipelineStatus(
          uriInfo,
          pipelineFqn,
          run.withPipelineState(PipelineStatusType.FAILED).withEndDate(killedAt));
    } catch (RuntimeException e) {
      LOG.warn(
          "Failed to record killed run [{}] of pipeline [{}] as failed: {}",
          run.getRunId(),
          pipelineFqn,
          e.getMessage());
    }
  }

  // Single deploy-time hook for enableStreamableLogs, shared by every deploy path.
  // Default turns the flag on when the server stores logs in S3, and otherwise keeps the pipeline's
  // own value; overrides resolve the pipeline's owning ingestion runner (service / test-suite /
  // application) and derive the flag from it.
  // ADR:2026-11-10-s3-log-storage-drives-streamable-logs
  protected void applyStreamableLogsConfig(IngestionPipeline ingestionPipeline) {
    if (isS3LogStorageEnabled()) {
      ingestionPipeline.setEnableStreamableLogs(true);
    }
  }

  public boolean isIngestionRunnerStreamableLogsEnabled(EntityReference ingestionRunner) {
    return false; // Default implementation
  }
}
