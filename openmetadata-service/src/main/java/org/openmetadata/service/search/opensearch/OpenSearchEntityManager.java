package org.openmetadata.service.search.opensearch;

import static org.openmetadata.service.exception.CatalogGenericExceptionMapper.getResponse;
import static org.openmetadata.service.search.SearchClient.ADD_UPDATE_ENTITY_RELATIONSHIP;
import static org.openmetadata.service.search.SearchClient.ADD_UPDATE_LINEAGE;
import static org.openmetadata.service.search.SearchClient.FIELDS_TO_REMOVE;
import static org.openmetadata.service.search.SearchClient.FIELDS_TO_REMOVE_WHEN_NULL;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchClient.RECONCILE_COLUMN_LINEAGE_SCRIPT;
import static org.openmetadata.service.search.SearchClient.UPDATE_CLASSIFICATION_TAG_FQN_BY_PREFIX_SCRIPT;
import static org.openmetadata.service.search.SearchClient.UPDATE_DATA_PRODUCT_FQN_SCRIPT;
import static org.openmetadata.service.search.SearchClient.UPDATE_FQN_PREFIX_SCRIPT;
import static org.openmetadata.service.search.SearchClient.UPDATE_GLOSSARY_TERM_TAG_FQN_BY_PREFIX_SCRIPT;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipRequest;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipResult;
import org.openmetadata.schema.api.entityRelationship.SearchSchemaEntityRelationshipResult;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.entityRelationship.NodeInformation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.ColumnLineageReconciler;
import org.openmetadata.service.search.EntityManagementClient;
import org.openmetadata.service.search.EntityManagementClient.ChildUpdateStatus;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchEngineErrors;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.search.SearchPropagationLimits;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchRetryUtil;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.UpdateByQueryOutcome;
import org.openmetadata.service.search.UpdateByQueryReconciler;
import org.openmetadata.service.search.indexes.ColumnSearchIndex;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;
import os.org.opensearch.client.json.JsonData;
import os.org.opensearch.client.opensearch.OpenSearchAsyncClient;
import os.org.opensearch.client.opensearch.OpenSearchClient;
import os.org.opensearch.client.opensearch._types.BuiltinScriptLanguage;
import os.org.opensearch.client.opensearch._types.BulkByScrollFailure;
import os.org.opensearch.client.opensearch._types.Conflicts;
import os.org.opensearch.client.opensearch._types.ErrorCause;
import os.org.opensearch.client.opensearch._types.FieldValue;
import os.org.opensearch.client.opensearch._types.OpenSearchException;
import os.org.opensearch.client.opensearch._types.Refresh;
import os.org.opensearch.client.opensearch._types.Result;
import os.org.opensearch.client.opensearch._types.SlicesCalculation;
import os.org.opensearch.client.opensearch._types.aggregations.StringTermsBucket;
import os.org.opensearch.client.opensearch._types.query_dsl.BoolQuery;
import os.org.opensearch.client.opensearch._types.query_dsl.Operator;
import os.org.opensearch.client.opensearch._types.query_dsl.Query;
import os.org.opensearch.client.opensearch._types.query_dsl.RangeQuery;
import os.org.opensearch.client.opensearch.core.BulkRequest;
import os.org.opensearch.client.opensearch.core.BulkResponse;
import os.org.opensearch.client.opensearch.core.DeleteByQueryRequest;
import os.org.opensearch.client.opensearch.core.DeleteByQueryResponse;
import os.org.opensearch.client.opensearch.core.DeleteResponse;
import os.org.opensearch.client.opensearch.core.GetResponse;
import os.org.opensearch.client.opensearch.core.SearchResponse;
import os.org.opensearch.client.opensearch.core.UpdateByQueryRequest;
import os.org.opensearch.client.opensearch.core.UpdateByQueryResponse;
import os.org.opensearch.client.opensearch.core.UpdateRequest;
import os.org.opensearch.client.opensearch.core.bulk.BulkOperation;
import os.org.opensearch.client.opensearch.core.search.Hit;
import os.org.opensearch.client.opensearch.tasks.GetTasksResponse;

/**
 * OpenSearch implementation of entity management operations.
 * This class handles all entity-related operations for OpenSearch.
 */
@Slf4j
public class OpenSearchEntityManager implements EntityManagementClient {
  private static final String MATCHING_INDICES = "matchingIndices";
  // A full page may be cut short, so the rewrite then targets the whole alias
  // (ADR:2026-11-11-a-global-alias-rewrite-targets-only-the-indices-holding-a-match).
  static final int MAX_MATCHING_INDICES = 1000;
  private final OpenSearchClient client;
  private final boolean isClientAvailable;
  private final OpenSearchAsyncClient asyncClient;
  private final boolean isAsyncClientAvailable;
  private final ObjectMapper objectMapper = new ObjectMapper();

  // Cap on how long a realtime bulk write blocks the (post-commit, request-thread) caller so a
  // stalled search backend can't hold the thread indefinitely; the async result is still handled.
  private static final long BULK_AWAIT_TIMEOUT_SECONDS = 30;
  private static final int MAX_SCRIPT_DELETE_ATTEMPTS = 3;

  public OpenSearchEntityManager(OpenSearchClient client) {
    this.client = client;
    this.isClientAvailable = client != null;
    this.asyncClient =
        this.isClientAvailable ? new OpenSearchAsyncClient(client._transport()) : null;
    this.isAsyncClientAvailable = this.asyncClient != null;
  }

  @Override
  public void createEntity(String indexName, String docId, String doc) throws IOException {
    upsertDocument(indexName, docId, doc, "create entity");
  }

  @Override
  public void createEntities(String indexName, List<Map<String, String>> docsAndIds)
      throws IOException {
    if (!isAsyncClientAvailable) {
      LOG.error("OpenSearch async client is not available. Cannot create entities.");
      return;
    }

    List<BulkOperation> operations = new ArrayList<>();
    for (Map<String, String> docAndId : docsAndIds) {
      if (docAndId == null || docAndId.isEmpty()) continue; // skip invalid entries
      Map.Entry<String, String> entry = docAndId.entrySet().iterator().next();
      operations.add(
          BulkOperation.of(
              b ->
                  b.index(
                      i ->
                          i.index(indexName)
                              .id(entry.getKey())
                              .document(toJsonData(entry.getValue())))));
    }

    if (operations.isEmpty()) {
      return;
    }

    BulkRequest bulkRequest = BulkRequest.of(b -> b.operations(operations).refresh(Refresh.True));
    // The write is awaited below so realtime column indexing is durable before the caller
    // returns; failures are routed to the retry queue in the handler.
    CompletableFuture<BulkResponse> future = asyncClient.bulk(bulkRequest);

    future.whenComplete(
        (response, error) -> {
          if (error != null) {
            String reason = SearchIndexRetryQueue.failureReason("createEntities", error);
            docsAndIds.forEach(
                docAndId ->
                    docAndId
                        .keySet()
                        .forEach(
                            docId -> {
                              if (SearchIndexRetryQueue.isUuid(docId)) {
                                SearchIndexRetryQueue.enqueue(docId, null, reason);
                              }
                            }));
            LOG.error("Failed to create entities in OpenSearch (async)", error);
            return;
          }

          if (response.errors()) {
            LOG.error(
                "Bulk indexing to OpenSearch encountered errors. Index: {}, Total: {}, Failed: {}",
                indexName,
                docsAndIds.size(),
                response.items().stream().filter(item -> item.error() != null).count());

            response.items().stream()
                .filter(item -> item.error() != null)
                .forEach(
                    item -> {
                      if (SearchIndexRetryQueue.isUuid(item.id())) {
                        SearchIndexRetryQueue.enqueue(
                            item.id(),
                            null,
                            SearchIndexRetryQueue.failureReason(
                                "createEntitiesItemError",
                                new RuntimeException(item.error().reason())));
                      }
                      LOG.error("Indexing failed for ID {}: {}", item.id(), item.error().reason());
                    });
          } else {
            LOG.info(
                "Successfully indexed {} entities to OpenSearch for index: {}",
                docsAndIds.size(),
                indexName);
          }
        });

    // Await the bulk so realtime indexing is read-your-write consistent: createEntities runs on
    // the request thread post-commit (SearchIndexHandler.isAsync() is false), like the synchronous
    // single-doc createEntity path, so a create-then-search in the same flow must see the docs
    // (refresh=True above makes them searchable the moment the write lands). The wait is bounded so
    // a stalled backend cannot hold the request thread; the whenComplete handler routes any failure
    // to the retry queue independently of this wait.
    awaitBulkCompletion(future, indexName);
  }

  private void awaitBulkCompletion(CompletableFuture<BulkResponse> future, String indexName) {
    try {
      future.get(BULK_AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (TimeoutException timedOut) {
      LOG.warn(
          "createEntities bulk for index {} did not complete within {}s; its result will be "
              + "handled asynchronously and any failure retried",
          indexName,
          BULK_AWAIT_TIMEOUT_SECONDS);
    } catch (ExecutionException | CancellationException failuresAlreadyRetried) {
      LOG.debug(
          "createEntities bulk for index {} finished exceptionally; retries were enqueued",
          indexName,
          failuresAlreadyRetried);
    }
  }

  @Override
  public void createTimeSeriesEntity(String indexName, String docId, String doc)
      throws IOException {
    upsertDocument(indexName, docId, doc, "create time series entity");
  }

  @Override
  public void deleteEntity(String indexName, String docId) throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot delete entity.");
      return;
    }

    DeleteResponse response =
        client.delete(d -> d.index(indexName).id(docId).refresh(Refresh.True));
    if (response.result() == Result.NotFound) {
      LOG.debug("No OpenSearch entity found to delete for index: {}, docId: {}", indexName, docId);
    } else {
      LOG.info(
          "Successfully deleted entity from OpenSearch for index: {}, docId: {}, result: {}",
          indexName,
          docId,
          response.result());
    }
  }

  @Override
  public void deleteEntityByFields(
      List<String> indexNames, List<Pair<String, String>> fieldAndValue) throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot delete entities by fields.");
      return;
    }

    DeleteByQueryResponse response =
        client.deleteByQuery(buildDeleteByFieldsRequest(indexNames, fieldAndValue));

    LOG.info(
        "DeleteByQuery response from OS - Deleted: {}, Failures: {}",
        response.deleted(),
        response.failures().size());

    if (response.versionConflicts() != null && response.versionConflicts() > 0) {
      LOG.warn(
          "DeleteByQuery skipped {} documents due to version conflicts for indices: {}, fields: {}",
          response.versionConflicts(),
          indexNames,
          fieldAndValue);
    }

    if (!response.failures().isEmpty()) {
      String failureDetails =
          response.failures().stream()
              .map(BulkByScrollFailure::toString)
              .collect(Collectors.joining("; "));
      LOG.error("DeleteByQuery encountered failures: {}", failureDetails);
    }
  }

  /**
   * A reindex can rewrite matched child docs between the scroll and the delete; with the default
   * conflicts=abort the whole cleanup failed with 409, so conflicted docs are skipped instead.
   */
  DeleteByQueryRequest buildDeleteByFieldsRequest(
      List<String> indexNames, List<Pair<String, String>> fieldAndValue) {
    BoolQuery.Builder boolQueryBuilder = new BoolQuery.Builder();
    for (Pair<String, String> p : fieldAndValue) {
      boolQueryBuilder.must(
          Query.of(q -> q.term(t -> t.field(p.getKey()).value(FieldValue.of(p.getValue())))));
    }
    return DeleteByQueryRequest.of(
        d ->
            d.index(indexNames)
                .query(q -> q.bool(boolQueryBuilder.build()))
                .conflicts(Conflicts.Proceed)
                .refresh(Refresh.True));
  }

  @Override
  public void deleteEntityByFQNPrefix(String indexName, String fqnPrefix) throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot delete entities by FQN prefix.");
      return;
    }

    // Build prefix query using the new OpenSearch client API
    DeleteByQueryResponse response =
        client.deleteByQuery(
            d ->
                d.index(indexName)
                    .query(
                        q ->
                            q.prefix(
                                p ->
                                    p.field("fullyQualifiedName.keyword")
                                        .value(fqnPrefix.toLowerCase())))
                    .refresh(Refresh.True));

    LOG.info(
        "DeleteByQuery by FQN prefix response from OS - Deleted: {}, Failures: {}",
        response.deleted(),
        response.failures().size());

    if (!response.failures().isEmpty()) {
      String failureDetails =
          response.failures().stream()
              .map(BulkByScrollFailure::toString)
              .collect(Collectors.joining("; "));
      LOG.error("DeleteByQuery by FQN prefix encountered failures: {}", failureDetails);
    }
  }

  @Override
  public void deleteByScript(String indexName, String scriptTxt, Map<String, Object> params)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot delete entities by script.");
      return;
    }

    DeleteByQueryRequest request = buildDeleteByScriptRequest(indexName, scriptTxt, params);
    for (int attempt = 1; attempt <= MAX_SCRIPT_DELETE_ATTEMPTS; attempt++) {
      if (attempt > 1) {
        client.indices().refresh(r -> r.index(request.index()));
      }
      DeleteByQueryResponse response = client.deleteByQuery(request);
      LOG.info(
          "DeleteByQuery by script response from OS - Attempt: {}, Deleted: {}, Version conflicts: {}, Failures: {}",
          attempt,
          response.deleted(),
          response.versionConflicts(),
          response.failures().size());
      if (!response.failures().isEmpty() || Boolean.TRUE.equals(response.timedOut())) {
        LOG.error(
            "DeleteByQuery script on {} failed: {}, timed out: {}",
            indexName,
            response.failures(),
            response.timedOut());
        break;
      }
      if (zeroIfNull(response.versionConflicts()) == 0) {
        break;
      }
      if (attempt == MAX_SCRIPT_DELETE_ATTEMPTS) {
        LOG.warn(
            "DeleteByQuery script on {} left {} version conflict(s) after {} attempts",
            indexName,
            response.versionConflicts(),
            attempt);
      }
    }
  }

  DeleteByQueryRequest buildDeleteByScriptRequest(
      String indexName, String scriptTxt, Map<String, Object> params) {
    return DeleteByQueryRequest.of(
        d ->
            d.index(indexName)
                .query(
                    q ->
                        q.script(
                            s ->
                                s.script(
                                    script ->
                                        script.inline(
                                            inline ->
                                                inline
                                                    .lang(
                                                        l ->
                                                            l.builtin(
                                                                BuiltinScriptLanguage.Painless))
                                                    .source(scriptTxt)
                                                    .params(convertToJsonDataMap(params))))))
                .conflicts(Conflicts.Proceed)
                .refresh(Refresh.True));
  }

  @Override
  public void softDeleteOrRestoreEntity(String indexName, String docId, String scriptTxt)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot soft delete/restore entity.");
      return;
    }

    client.update(
        u ->
            u.index(indexName)
                .id(docId)
                .refresh(Refresh.True)
                .retryOnConflict(3)
                .script(
                    s ->
                        s.inline(
                            inline ->
                                inline
                                    .lang(
                                        l ->
                                            l.builtin(
                                                os.org.opensearch.client.opensearch._types
                                                    .BuiltinScriptLanguage.Painless))
                                    .source(scriptTxt)
                                    .params(Map.of()))),
        Map.class);
    LOG.info(
        "Successfully soft deleted/restored entity in OpenSearch for index: {}, docId: {}",
        indexName,
        docId);
  }

  @Override
  public void softDeleteOrRestoreChildren(
      List<String> indexNames, String scriptTxt, List<Pair<String, String>> fieldAndValue)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot soft delete/restore children.");
      return;
    }

    BoolQuery.Builder boolQueryBuilder = new BoolQuery.Builder();

    for (Pair<String, String> p : fieldAndValue) {
      boolQueryBuilder.must(
          Query.of(q -> q.term(t -> t.field(p.getKey()).value(FieldValue.of(p.getValue())))));
    }

    UpdateByQueryRequest request =
        UpdateByQueryRequest.of(
            u ->
                u.index(indexNames)
                    .query(q -> q.bool(boolQueryBuilder.build()))
                    .conflicts(Conflicts.Proceed)
                    .script(
                        s ->
                            s.inline(
                                inline ->
                                    inline
                                        .lang(
                                            l ->
                                                l.builtin(
                                                    os.org.opensearch.client.opensearch._types
                                                        .BuiltinScriptLanguage.Painless))
                                        .source(scriptTxt)
                                        .params(Map.of())))
                    .refresh(Refresh.True));

    UpdateByQueryOutcome outcome = runReconciled("softDeleteOrRestoreChildren", request, true);

    LOG.info(
        "Successfully soft deleted/restored children in OpenSearch for indices: {}, updated documents: {}",
        indexNames,
        outcome.updatedDocuments());
  }

  @Override
  public void updateEntity(
      String indexName, String docId, Map<String, Object> doc, String scriptTxt) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update entity.");
      return;
    }

    try {
      UpdateRequest<Map, Map> request = buildUpdateEntityRequest(indexName, docId, doc, scriptTxt);
      SearchRetryUtil.executeWithRetry(() -> client.update(request, Map.class));

      LOG.info(
          "Successfully updated entity in OpenSearch for index: {}, docId: {}", indexName, docId);
    } catch (OpenSearchException e) {
      if (e.status() == 404) {
        LOG.warn(
            "Document not found during update for index: {}, docId: {}. The document may not have been indexed yet.",
            indexName,
            docId);
      } else {
        SearchIndexRetryQueue.enqueue(
            docId, null, SearchIndexRetryQueue.failureReason("updateEntity", e));
        LOG.error(
            "Failed to update entity in OpenSearch for index: {}, docId: {}", indexName, docId, e);
      }
    } catch (IOException e) {
      SearchIndexRetryQueue.enqueue(
          docId, null, SearchIndexRetryQueue.failureReason("updateEntity", e));
      LOG.error(
          "Failed to update entity in OpenSearch for index: {}, docId: {}", indexName, docId, e);
    }
  }

  UpdateRequest<Map, Map> buildUpdateEntityRequest(
      String indexName, String docId, Map<String, Object> doc, String scriptTxt) {
    Map<String, JsonData> params = convertToJsonDataMap(doc);
    return UpdateRequest.of(
        u ->
            u.index(indexName)
                .id(docId)
                .refresh(Refresh.True)
                .retryOnConflict(3)
                .scriptedUpsert(true)
                .upsert(SearchIndexUtils.toUpsertDocument(doc))
                .script(
                    s ->
                        s.inline(
                            inline ->
                                inline
                                    .lang(l -> l.builtin(BuiltinScriptLanguage.Painless))
                                    .source(scriptTxt)
                                    .params(params))));
  }

  @Override
  public void updateChildren(
      String indexName,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update children.");
      return;
    }

    try {
      submitChildUpdate(
          List.of(Entity.getSearchRepository().getIndexOrAliasName(indexName)),
          fieldAndValue,
          updates);
      LOG.info("Successfully submitted child update in OpenSearch for index: {}", indexName);
    } catch (IOException | OpenSearchException e) {
      SearchIndexRetryQueue.enqueue(
          null, fieldAndValue.getValue(), SearchIndexRetryQueue.failureReason("updateChildren", e));
      LOG.error("Failed to update children in OpenSearch for index: {}", indexName, e);
    }
  }

  @Override
  public void updateChildrenHoldingAny(
      String indexName,
      List<String> fields,
      String value,
      Pair<String, Map<String, Object>> updates) {
    if (isClientAvailable) {
      try {
        client.updateByQuery(
            buildUpdateChildrenRequest(
                List.of(Entity.getSearchRepository().getIndexOrAliasName(indexName)),
                holdingAnyQuery(fields, value),
                updates));
        LOG.info("Successfully submitted child update in OpenSearch for index: {}", indexName);
      } catch (IOException | OpenSearchException e) {
        SearchIndexRetryQueue.enqueue(
            null, value, SearchIndexRetryQueue.failureReason("updateChildrenHoldingAny", e));
        LOG.error("Failed to update children in OpenSearch for index: {}", indexName, e);
      }
    } else {
      LOG.error("OpenSearch client is not available. Cannot update children.");
    }
  }

  @Override
  public void updateChildren(
      List<String> indexNames,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    updateChildrenInBackground(indexNames, fieldAndValue, updates);
  }

  @Override
  public String updateChildrenInBackground(
      List<String> indexNames,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    String taskId = null;
    if (isClientAvailable) {
      taskId =
          client
              .updateByQuery(buildUpdateChildrenRequest(indexNames, fieldAndValue, updates))
              .task();
      LOG.info(
          "Successfully submitted child update in OpenSearch for indices: {} (task {})",
          indexNames,
          taskId);
    } else {
      LOG.error("OpenSearch client is not available. Cannot update children for indices.");
    }
    return taskId;
  }

  @Override
  public ChildUpdateStatus childUpdateStatus(String taskId) throws IOException {
    return childUpdateStatusOf(client.tasks().get(g -> g.taskId(taskId)));
  }

  // A task that ran to the end can still have failed: the engine reports a refused scroll as the
  // task's error, and per-document failures in its response.
  static ChildUpdateStatus childUpdateStatusOf(GetTasksResponse task) {
    ChildUpdateStatus status = ChildUpdateStatus.running();
    if (task.completed()) {
      List<String> failures = new ArrayList<>();
      if (task.error() != null) {
        failures.add(describe(task.error()));
      }
      if (task.response() != null) {
        task.response().failures().forEach(failure -> failures.add(failure.toString()));
        if (task.response().timedOut()) {
          failures.add("timed out");
        }
      }
      status =
          failures.isEmpty()
              ? ChildUpdateStatus.succeeded()
              : new ChildUpdateStatus(true, String.join("; ", failures));
    }
    return status;
  }

  // The engine wraps the reason a task stopped, e.g. too_many_scroll_contexts_exception, inside a
  // search_phase_execution_exception; report both.
  private static String describe(ErrorCause error) {
    String cause =
        error.causedBy() == null ? "" : " caused by %s".formatted(describe(error.causedBy()));
    return "%s: %s%s".formatted(error.type(), error.reason(), cause);
  }

  private void submitChildUpdate(
      List<String> indexNames,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    client.updateByQuery(buildUpdateChildrenRequest(indexNames, fieldAndValue, updates));
  }

  /**
   * Builds the inherited-field child propagation as an async update-by-query
   * ({@code wait_for_completion=false}). A synchronous update-by-query over a large child set (for
   * example a test suite with thousands of test cases) holds one HC5 socket open for the entire
   * scan and trips {@code socketTimeoutSecs} with a {@link java.net.SocketTimeoutException};
   * submitting it as a background task returns immediately and lets the cluster finish the
   * propagation and the post-task {@code refresh} on its own.
   *
   * <p>Sliced and throttled because the widest parent here is a service, whose children are every
   * asset it ever ingested. Unsliced, that is a single-threaded scroll over millions of documents;
   * unthrottled, it runs as fast as the cluster allows and starves concurrent ingestion and search
   * for the duration. {@code slices=auto} gives one slice per shard and
   * {@link SearchPropagationLimits#REQUESTS_PER_SECOND} caps the sustained write rate.
   */
  UpdateByQueryRequest buildUpdateChildrenRequest(
      List<String> indexNames,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates) {
    return buildUpdateChildrenRequest(indexNames, exactFieldQuery(fieldAndValue), updates);
  }

  /** The documents holding {@code value} in any of {@code fields}. */
  private Query holdingAnyQuery(List<String> fields, String value) {
    List<Query> holdings =
        fields.stream().map(field -> exactFieldQuery(Pair.of(field, value))).toList();
    return Query.of(q -> q.bool(b -> b.should(holdings).minimumShouldMatch("1")));
  }

  private UpdateByQueryRequest buildUpdateChildrenRequest(
      List<String> indexNames, Query selection, Pair<String, Map<String, Object>> updates) {
    Map<String, JsonData> params =
        convertToJsonDataMap(updates.getValue() == null ? Map.of() : updates.getValue());
    return UpdateByQueryRequest.of(
        u ->
            u.index(indexNames)
                .query(selection)
                .conflicts(Conflicts.Proceed)
                .waitForCompletion(false)
                .slices(s -> s.calculation(SlicesCalculation.Auto))
                .requestsPerSecond(SearchPropagationLimits.REQUESTS_PER_SECOND)
                .script(
                    s ->
                        s.inline(
                            inline ->
                                inline
                                    .lang(
                                        l ->
                                            l.builtin(
                                                os.org.opensearch.client.opensearch._types
                                                    .BuiltinScriptLanguage.Painless))
                                    .source(updates.getKey())
                                    .params(params)))
                .refresh(Refresh.True));
  }

  @Override
  public void updateChildren(
      List<String> indexNames,
      String field,
      List<String> values,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    if (!isClientAvailable) {
      throw new IOException(
          "OpenSearch client is not available. Cannot update children for indices.");
    }

    final Query query = anyOfFieldQuery(field, values);
    final List<String> indices = indicesHoldingMatches(indexNames, query);
    if (indices.isEmpty()) {
      LOG.debug("No documents match {} in {}; nothing to update", values, indexNames);
      return;
    }
    Map<String, JsonData> params =
        convertToJsonDataMap(updates.getValue() == null ? Map.of() : updates.getValue());

    UpdateByQueryRequest request =
        UpdateByQueryRequest.of(
            u ->
                u.index(indices)
                    .query(query)
                    .conflicts(Conflicts.Proceed)
                    .script(
                        s ->
                            s.inline(
                                inline ->
                                    inline
                                        .lang(
                                            l ->
                                                l.builtin(
                                                    os.org.opensearch.client.opensearch._types
                                                        .BuiltinScriptLanguage.Painless))
                                        .source(updates.getKey())
                                        .params(params)))
                    .refresh(Refresh.True));

    runReconciled("updateChildren", request, true).requireComplete();

    LOG.info("Successfully updated children in OpenSearch for indices: {}", indices);
  }

  /**
   * Same request shape as {@link #buildUpdateChildrenRequest}: an async, sliced, rate-limited
   * update-by-query, because a target referenced by many documents fans out widely. Each path is a
   * nested field in every index that maps it, so it is matched with a nested query only.
   */
  @Override
  public void updateChildrenByNestedField(
      List<String> indexNames,
      List<String> docIds,
      List<String> nestedPaths,
      String field,
      List<String> values,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update nested children.");
      return;
    }
    List<Query> matches = new ArrayList<>();
    if (!docIds.isEmpty()) {
      matches.add(Query.of(q -> q.ids(i -> i.values(docIds))));
    }
    matches.addAll(nestedTermsQueries(nestedPaths, field, values));
    updateAnyMatchInBackground(indexNames, matches, updates);
  }

  /** Same request shape as {@link #updateChildrenByNestedField}. */
  @Override
  public void updateReferenceCopies(
      List<String> indexNames,
      List<String> nestedPaths,
      List<String> objectPaths,
      String field,
      List<String> values,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update reference copies.");
      return;
    }
    List<FieldValue> fieldValues = values.stream().map(FieldValue::of).toList();
    List<Query> matches = new ArrayList<>(nestedTermsQueries(nestedPaths, field, values));
    for (String path : objectPaths) {
      // A copy no mapping declares, such as a subdomain's parent, is mapped dynamically as text,
      // which splits an id into tokens; its keyword sub-field holds the whole id.
      for (String idField : List.of(path + "." + field, path + "." + field + ".keyword")) {
        matches.add(
            Query.of(q -> q.terms(t -> t.field(idField).terms(tv -> tv.value(fieldValues)))));
      }
    }
    updateAnyMatchInBackground(indexNames, matches, updates);
  }

  private static List<Query> nestedTermsQueries(
      List<String> nestedPaths, String field, List<String> values) {
    List<FieldValue> fieldValues = values.stream().map(FieldValue::of).toList();
    List<Query> queries = new ArrayList<>();
    for (String path : nestedPaths) {
      Query terms =
          Query.of(
              q -> q.terms(t -> t.field(path + "." + field).terms(tv -> tv.value(fieldValues))));
      queries.add(Query.of(q -> q.nested(n -> n.path(path).ignoreUnmapped(true).query(terms))));
    }
    return queries;
  }

  private void updateAnyMatchInBackground(
      List<String> indexNames, List<Query> matches, Pair<String, Map<String, Object>> updates)
      throws IOException {
    Map<String, JsonData> params =
        convertToJsonDataMap(updates.getValue() == null ? Map.of() : updates.getValue());
    client.updateByQuery(
        u ->
            u.index(indexNames)
                .query(q -> q.bool(b -> b.should(matches).minimumShouldMatch("1")))
                .conflicts(Conflicts.Proceed)
                .waitForCompletion(false)
                .slices(sl -> sl.calculation(SlicesCalculation.Auto))
                .requestsPerSecond(SearchPropagationLimits.REQUESTS_PER_SECOND)
                .script(
                    s ->
                        s.inline(
                            inline ->
                                inline
                                    .lang(
                                        l ->
                                            l.builtin(
                                                os.org.opensearch.client.opensearch._types
                                                    .BuiltinScriptLanguage.Painless))
                                    .source(updates.getKey())
                                    .params(params))));
  }

  private Query anyOfFieldQuery(String field, List<String> values) {
    List<FieldValue> fieldValues = values.stream().map(FieldValue::of).toList();
    Query termsOnField =
        Query.of(q -> q.terms(t -> t.field(field).terms(tv -> tv.value(fieldValues))));
    Query result;
    if (field.endsWith(".keyword")) {
      result = termsOnField;
    } else {
      Query termsOnKeyword =
          Query.of(
              q -> q.terms(t -> t.field(field + ".keyword").terms(tv -> tv.value(fieldValues))));
      result =
          Query.of(
              q ->
                  q.bool(
                      b -> b.should(termsOnField).should(termsOnKeyword).minimumShouldMatch("1")));
    }
    return result;
  }

  @Override
  public Response getDocByID(String indexName, String entityId) throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot get document by ID.");
      return getResponse(Response.Status.NOT_FOUND, "Document not found.");
    }

    String index = Entity.getSearchRepository().getIndexOrAliasName(indexName);
    try {
      GetResponse<Map> response = client.get(g -> g.index(index).id(entityId), Map.class);

      // This path runs no query and has no SubjectContext, so it cannot tell whose restricted
      // memory a document is: a non-org-wide memory reads as not found rather than leaking.
      if (response != null
          && response.found()
          && ContextMemorySearchVisibility.isOrgWideReadable(response.source())) {
        return Response.status(Response.Status.OK).entity(response.source()).build();
      }
    } catch (OpenSearchException e) {
      if (e.status() == 404) {
        throw SearchEngineErrors.indexNotFound(index);
      } else {
        throw new SearchException(String.format("Search failed due to %s", e.getMessage()));
      }
    }
    return getResponse(Response.Status.NOT_FOUND, "Document not found.");
  }

  @Override
  public void updateEntityRelationship(
      String indexName,
      Pair<String, String> fieldAndValue,
      Map<String, Object> entityRelationshipData) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update entity relationship.");
      return;
    }

    try {
      Map<String, JsonData> params =
          entityRelationshipData != null
              ? Collections.singletonMap(
                  "entityRelationshipData", JsonData.of(entityRelationshipData))
              : Map.of();

      UpdateByQueryRequest request =
          UpdateByQueryRequest.of(
              u ->
                  u.index(indexName)
                      .query(exactFieldQuery(fieldAndValue))
                      .conflicts(Conflicts.Proceed)
                      .script(
                          s ->
                              s.inline(
                                  inline ->
                                      inline
                                          .lang(
                                              l ->
                                                  l.builtin(
                                                      os.org.opensearch.client.opensearch._types
                                                          .BuiltinScriptLanguage.Painless))
                                          .source(ADD_UPDATE_ENTITY_RELATIONSHIP)
                                          .params(params)))
                      .refresh(Refresh.True));

      runReconciled("updateEntityRelationship", request, true);

      LOG.info("Successfully updated entity relationship in OpenSearch for index: {}", indexName);

    } catch (IOException | OpenSearchException e) {
      LOG.error("Failed to update entity relationship in OpenSearch for index: {}", indexName, e);
    }
  }

  @Override
  public void reindexWithEntityIds(
      List<String> sourceIndices,
      String destinationIndex,
      String pipelineName,
      String entityType,
      List<UUID> entityIds) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot reindex entities.");
      return;
    }

    try {
      List<String> queryIDs = entityIds.stream().map(UUID::toString).collect(Collectors.toList());

      client.reindex(
          r ->
              r.source(s -> s.index(sourceIndices).query(q -> q.ids(ids -> ids.values(queryIDs))))
                  .dest(d -> d.index(destinationIndex).pipeline(pipelineName))
                  .refresh(Refresh.True));

      LOG.info("Reindex {} entities of type {} to vector index", entityIds.size(), entityType);
    } catch (IOException | OpenSearchException e) {
      LOG.error("Failed to reindex entities: {}", e.getMessage(), e);
    }
  }

  @Override
  public void updateByFqnPrefix(
      String indexName, String oldParentFQN, String newParentFQN, String prefixFieldCondition) {
    try {
      // The entity itself or one under it: a bare prefix also matches a sibling whose name merely
      // starts with the same text ("svc.raw" would match "svc.rawdata").
      Query prefixQuery =
          Query.of(
              q ->
                  q.bool(
                      b ->
                          b.should(
                                  s ->
                                      s.term(
                                          t ->
                                              t.field(prefixFieldCondition)
                                                  .value(FieldValue.of(oldParentFQN))))
                              .should(
                                  s ->
                                      s.prefix(
                                          p ->
                                              p.field(prefixFieldCondition)
                                                  .value(oldParentFQN + Entity.SEPARATOR)))
                              .minimumShouldMatch("1")));

      Map<String, JsonData> params =
          Map.of(
              "oldParentFQN", JsonData.of(oldParentFQN),
              "newParentFQN", JsonData.of(newParentFQN));

      UpdateByQueryRequest request =
          UpdateByQueryRequest.of(
              req ->
                  req.index(Entity.getSearchRepository().getIndexOrAliasName(indexName))
                      .query(prefixQuery)
                      .conflicts(Conflicts.Proceed)
                      .script(
                          s ->
                              s.inline(
                                  i ->
                                      i.lang(
                                              l ->
                                                  l.builtin(
                                                      os.org.opensearch.client.opensearch._types
                                                          .BuiltinScriptLanguage.Painless))
                                          .source(UPDATE_FQN_PREFIX_SCRIPT)
                                          .params(params)))
                      .refresh(Refresh.True));

      runReconciled(
          "updateByFqnPrefix",
          request,
          UpdateByQueryReconciler.prefixRenameIsReplaySafe(oldParentFQN, newParentFQN));

      LOG.info("Successfully propagated FQN updates for parent FQN: {}", oldParentFQN);

    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          null, newParentFQN, SearchIndexRetryQueue.failureReason("updateByFqnPrefix", e));
      LOG.error("Error while propagating FQN updates: {}", e.getMessage(), e);
    }
  }

  private Query exactFieldQuery(Pair<String, String> fieldAndValue) {
    String field = fieldAndValue.getKey();
    String value = fieldAndValue.getValue();
    if ("_id".equals(field)) {
      return Query.of(q -> q.ids(i -> i.values(value)));
    }

    Query termOnField = Query.of(q -> q.term(t -> t.field(field).value(FieldValue.of(value))));
    Query termOnKeyword =
        field.endsWith(".keyword")
            ? null
            : Query.of(q -> q.term(t -> t.field(field + ".keyword").value(FieldValue.of(value))));
    Query matchOnField =
        Query.of(
            q -> q.match(m -> m.field(field).query(FieldValue.of(value)).operator(Operator.And)));

    BoolQuery.Builder bool = new BoolQuery.Builder().should(termOnField).should(matchOnField);
    if (termOnKeyword != null) {
      bool.should(termOnKeyword);
    }
    return Query.of(q -> q.bool(bool.minimumShouldMatch("1").build()));
  }

  @Override
  @SneakyThrows
  public void updateLineage(
      String indexName, Pair<String, String> fieldAndValue, EsLineageData lineageData) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update lineage.");
      return;
    }

    Map<String, JsonData> params =
        Collections.singletonMap("lineageData", JsonData.of(JsonUtils.getMap(lineageData)));
    Query lineageQuery = buildLineageUpdateQuery(fieldAndValue);

    UpdateByQueryRequest request =
        UpdateByQueryRequest.of(
            u ->
                u.index(indexName)
                    .query(lineageQuery)
                    .conflicts(Conflicts.Proceed)
                    .script(
                        s ->
                            s.inline(
                                inline ->
                                    inline
                                        .lang(
                                            l ->
                                                l.builtin(
                                                    os.org.opensearch.client.opensearch._types
                                                        .BuiltinScriptLanguage.Painless))
                                        .source(ADD_UPDATE_LINEAGE)
                                        .params(params)))
                    .refresh(Refresh.True));

    runReconciled("updateLineage", request, true);

    LOG.info("Successfully updated lineage in OpenSearch for index: {}", indexName);
  }

  @Override
  public void deleteByRangeQuery(
      String index, String fieldName, Object gt, Object gte, Object lt, Object lte)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot delete by range query.");
      return;
    }
    // Build the range query
    Query query =
        Query.of(
            q ->
                q.range(
                    r -> {
                      RangeQuery.Builder builder = new RangeQuery.Builder().field(fieldName);
                      if (gt != null) builder.gt(JsonData.of(gt));
                      if (gte != null) builder.gte(JsonData.of(gte));
                      if (lt != null) builder.lt(JsonData.of(lt));
                      if (lte != null) builder.lte(JsonData.of(lte));
                      return builder;
                    }));

    // Execute delete-by-query with refresh
    DeleteByQueryResponse response =
        client.deleteByQuery(d -> d.index(index).query(query).refresh(Refresh.True));

    LOG.info(
        "DeleteByQuery response from OS - Deleted: {}, Failures: {}",
        response.deleted(),
        response.failures().size());

    if (!response.failures().isEmpty()) {
      String failureDetails =
          response.failures().stream()
              .map(BulkByScrollFailure::toString)
              .collect(Collectors.joining("; "));
      LOG.error("DeleteByQuery encountered failures: {}", failureDetails);
    }
  }

  @Override
  public void deleteByRangeAndTerm(
      String index,
      String rangeFieldName,
      Object gt,
      Object gte,
      Object lt,
      Object lte,
      String termKey,
      String termValue)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot delete by range and term query.");
      return;
    }

    // Build the range query
    Query rangeQuery =
        Query.of(
            q ->
                q.range(
                    r -> {
                      RangeQuery.Builder builder = new RangeQuery.Builder().field(rangeFieldName);
                      if (gt != null) builder.gt(JsonData.of(gt));
                      if (gte != null) builder.gte(JsonData.of(gte));
                      if (lt != null) builder.lt(JsonData.of(lt));
                      if (lte != null) builder.lte(JsonData.of(lte));
                      return builder;
                    }));

    // Build the term query
    Query termQuery = Query.of(q -> q.term(t -> t.field(termKey).value(FieldValue.of(termValue))));

    // Combine both queries with a bool query
    Query combinedQuery = Query.of(q -> q.bool(b -> b.must(rangeQuery).must(termQuery)));

    // Execute delete-by-query with refresh
    DeleteByQueryResponse response =
        client.deleteByQuery(d -> d.index(index).query(combinedQuery).refresh(Refresh.True));

    LOG.info(
        "DeleteByRangeAndTerm response from OS - Deleted: {}, Failures: {}",
        response.deleted(),
        response.failures().size());

    if (!response.failures().isEmpty()) {
      String failureDetails =
          response.failures().stream()
              .map(BulkByScrollFailure::toString)
              .collect(Collectors.joining("; "));
      LOG.error("DeleteByRangeAndTerm encountered failures: {}", failureDetails);
    }
  }

  @Override
  public void updateColumnsInUpstreamLineage(
      String indexName, HashMap<String, String> originalUpdatedColumnFqnMap) {
    reconcileColumnsInUpstreamLineage(indexName, originalUpdatedColumnFqnMap, List.of());
  }

  @Override
  public void deleteColumnsInUpstreamLineage(String indexName, List<String> deletedColumns) {
    reconcileColumnsInUpstreamLineage(indexName, Map.of(), deletedColumns);
  }

  @Override
  public void reconcileColumnsInUpstreamLineage(
      String indexName, Map<String, String> renamedColumns, List<String> deletedColumns) {
    if (!isClientAvailable) {
      LOG.error(
          "Search client is not available. Cannot reconcile column lineage for index {}",
          indexName);
      return;
    }
    Map<String, String> renames = renamedColumns == null ? Map.of() : renamedColumns;
    List<String> deletions = CommonUtil.listOrEmpty(deletedColumns);
    if (renames.isEmpty() && deletions.isEmpty()) {
      return;
    }
    try {
      UpdateByQueryRequest request = buildColumnLineageRequest(indexName, renames, deletions);
      SearchUtils.logColumnLineageFlush(
          ColumnLineageReconciler.reconcile(
              renames,
              () ->
                  columnLineageOutcome(
                      indexName, renames.size() + deletions.size(), client.updateByQuery(request)),
              () -> client.indices().refresh(r -> r.index(request.index()))));
    } catch (IOException | OpenSearchException e) {
      LOG.error("Error reconciling column lineage for index {}", indexName, e);
    }
  }

  private UpdateByQueryRequest buildColumnLineageRequest(
      String indexName, Map<String, String> renames, List<String> deletions) {
    List<String> affectedColumns = new ArrayList<>(renames.keySet());
    affectedColumns.addAll(deletions);
    Map<String, JsonData> params =
        Map.of("columnUpdates", JsonData.of(renames), "deletedFQNs", JsonData.of(deletions));
    // A following change queries the new FQN; without a refresh it can match zero documents,
    // so conflict retries cannot recover it.
    return UpdateByQueryRequest.of(
        req ->
            req.index(Entity.getSearchRepository().getIndexOrAliasName(indexName))
                .query(buildLineageColumnsQuery(affectedColumns))
                .conflicts(Conflicts.Proceed)
                .script(
                    s ->
                        s.inline(
                            i ->
                                i.lang(l -> l.builtin(BuiltinScriptLanguage.Painless))
                                    .source(RECONCILE_COLUMN_LINEAGE_SCRIPT)
                                    .params(params)))
                .refresh(Refresh.True));
  }

  private SearchUtils.ColumnLineageFlushOutcome columnLineageOutcome(
      String indexName, int requestedFqns, UpdateByQueryResponse response) {
    List<String> failures =
        new ArrayList<>(
            response.failures().stream()
                .map(BulkByScrollFailure::cause)
                .map(ErrorCause::reason)
                .toList());
    if (Boolean.TRUE.equals(response.timedOut())) {
      failures.add("Column lineage update-by-query timed out");
    }
    return new SearchUtils.ColumnLineageFlushOutcome(
        "Column reconciliation",
        indexName,
        requestedFqns,
        zeroIfNull(response.updated()),
        zeroIfNull(response.versionConflicts()),
        failures);
  }

  private UpdateByQueryOutcome runReconciled(
      String operation, UpdateByQueryRequest request, boolean replaySafe) throws IOException {
    UpdateByQueryOutcome outcome =
        UpdateByQueryReconciler.reconcile(
            () -> updateByQueryOutcome(operation, request.index(), client.updateByQuery(request)),
            () -> client.indices().refresh(r -> r.index(request.index())),
            replaySafe);
    outcome.report();
    return outcome;
  }

  private static UpdateByQueryOutcome updateByQueryOutcome(
      String operation, List<String> indices, UpdateByQueryResponse response) {
    List<String> failures =
        new ArrayList<>(
            response.failures().stream()
                .map(BulkByScrollFailure::cause)
                .map(ErrorCause::reason)
                .toList());
    if (Boolean.TRUE.equals(response.timedOut())) {
      failures.add(operation + " timed out");
    }
    return new UpdateByQueryOutcome(
        operation,
        indices,
        zeroIfNull(response.updated()),
        zeroIfNull(response.versionConflicts()),
        failures);
  }

  // Each shard an update-by-query reaches opens a scroll context, matching or not. Across the
  // global alias that is one per shard of every index, so a busy node exhausts its open scroll
  // contexts and the engine retries for about a minute before failing with 429 (#37466). A size-0
  // search opens none, so it picks the indices to rewrite.
  private List<String> indicesHoldingMatches(final List<String> indexNames, final Query query)
      throws IOException {
    SearchResponse<JsonData> response =
        client.search(
            s ->
                s.index(indexNames)
                    .size(0)
                    .query(query)
                    .aggregations(
                        MATCHING_INDICES,
                        a -> a.terms(t -> t.field("_index").size(MAX_MATCHING_INDICES))),
            JsonData.class);
    if (Boolean.TRUE.equals(response.timedOut())) {
      throw new IOException("Search for matching indices timed out in " + indexNames);
    }
    // A shard the search could not reach may hold a match, so the rename goes to the retry queue.
    if (response.shards().failed() > 0) {
      throw new IOException(
          "Search for the indices tagged in '%s' failed on %s shards"
              .formatted(indexNames, response.shards().failed()));
    }
    final List<String> indices =
        response.aggregations().get(MATCHING_INDICES).sterms().buckets().array().stream()
            .map(StringTermsBucket::key)
            .toList();
    return indices.size() < MAX_MATCHING_INDICES ? indices : List.copyOf(indexNames);
  }

  /**
   * The documents holding a tag under {@code fqnPrefix} in {@code tagField} or in {@code
   * policyTags}, both of which the tag rename scripts rewrite.
   */
  private static Query tagPrefixQuery(String tagField, String fqnPrefix) {
    return Query.of(
        q ->
            q.bool(
                b ->
                    b.should(s -> s.prefix(p -> p.field(tagField).value(fqnPrefix)))
                        .should(
                            s ->
                                s.prefix(
                                    p ->
                                        p.field(ColumnSearchIndex.POLICY_TAGS_FIELD)
                                            .value(fqnPrefix)))
                        .minimumShouldMatch("1")));
  }

  @Override
  public void updateGlossaryTermByFqnPrefix(
      String indexName, String oldFqnPrefix, String newFqnPrefix, String prefixFieldCondition) {
    if (isClientAvailable) {
      try {
        Query prefixQuery = tagPrefixQuery(prefixFieldCondition, oldFqnPrefix);
        List<String> indices =
            indicesHoldingMatches(
                List.of(Entity.getSearchRepository().getIndexOrAliasName(indexName)), prefixQuery);
        if (indices.isEmpty()) {
          LOG.info("No search documents are tagged under {}; nothing to rewrite", oldFqnPrefix);
        } else {
          UpdateByQueryOutcome outcome =
              renameTagPrefix(
                  "updateGlossaryTermByFqnPrefix",
                  indices,
                  prefixQuery,
                  UPDATE_GLOSSARY_TERM_TAG_FQN_BY_PREFIX_SCRIPT,
                  Pair.of(oldFqnPrefix, newFqnPrefix));
          LOG.info(
              "Successfully updated glossary term FQN for index: {}, updated: {}",
              indexName,
              outcome.updatedDocuments());
        }
      } catch (IOException | RuntimeException e) {
        SearchIndexRetryQueue.enqueue(
            null,
            newFqnPrefix,
            SearchIndexRetryQueue.failureReason("updateGlossaryTermByFqnPrefix", e));
        LOG.error("Error while updating glossary term FQN: {}", e.getMessage(), e);
      }
    } else {
      LOG.error("OpenSearch client is not available. Cannot update glossary term by FQN prefix.");
    }
  }

  @Override
  public void updateClassificationTagByFqnPrefix(
      String indexName, String oldFqnPrefix, String newFqnPrefix, String prefixFieldCondition) {
    if (isClientAvailable) {
      try {
        UpdateByQueryOutcome outcome =
            renameTagPrefix(
                "updateClassificationTagByFqnPrefix",
                List.of(Entity.getSearchRepository().getIndexOrAliasName(indexName)),
                tagPrefixQuery(prefixFieldCondition, oldFqnPrefix),
                UPDATE_CLASSIFICATION_TAG_FQN_BY_PREFIX_SCRIPT,
                Pair.of(oldFqnPrefix, newFqnPrefix));
        LOG.info(
            "Successfully updated classification tag FQN for index: {}, updated: {}",
            indexName,
            outcome.updatedDocuments());
      } catch (IOException | RuntimeException e) {
        SearchIndexRetryQueue.enqueue(
            null,
            newFqnPrefix,
            SearchIndexRetryQueue.failureReason("updateClassificationTagByFqnPrefix", e));
        LOG.error("Error while updating classification tag FQN: {}", e.getMessage(), e);
      }
    } else {
      LOG.error(
          "OpenSearch client is not available. Cannot update classification tag by FQN prefix.");
    }
  }

  /**
   * Runs a tag rename {@code script} on the documents {@code selection} matches in {@code
   * indices}, renaming the left FQN prefix of {@code renaming} to its right one, and runs it again
   * after version conflicts when running it twice is safe.
   */
  private UpdateByQueryOutcome renameTagPrefix(
      String operation,
      List<String> indices,
      Query selection,
      String script,
      Pair<String, String> renaming)
      throws IOException {
    Map<String, JsonData> params =
        Map.of(
            "oldParentFQN", JsonData.of(renaming.getLeft()),
            "newParentFQN", JsonData.of(renaming.getRight()));
    UpdateByQueryRequest request =
        UpdateByQueryRequest.of(
            req ->
                req.index(indices)
                    .query(selection)
                    .conflicts(Conflicts.Proceed)
                    .script(
                        s ->
                            s.inline(
                                i ->
                                    i.lang(
                                            l ->
                                                l.builtin(
                                                    os.org.opensearch.client.opensearch._types
                                                        .BuiltinScriptLanguage.Painless))
                                        .source(script)
                                        .params(params)))
                    .refresh(Refresh.True));
    return runReconciled(
        operation,
        request,
        UpdateByQueryReconciler.prefixRenameIsReplaySafe(renaming.getLeft(), renaming.getRight()));
  }

  @Override
  public void updateDataProductReferences(String oldFqn, String newFqn) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update data product references.");
      return;
    }

    try {
      // Query for all documents that have this data product in their dataProducts array
      // Note: dataProducts is not mapped as nested, so we use a simple term query
      Query termQuery =
          Query.of(
              q ->
                  q.term(
                      t ->
                          t.field("dataProducts.fullyQualifiedName").value(FieldValue.of(oldFqn))));

      Map<String, JsonData> params =
          Map.of(
              "oldFqn", JsonData.of(oldFqn),
              "newFqn", JsonData.of(newFqn));

      UpdateByQueryRequest request =
          UpdateByQueryRequest.of(
              req ->
                  req.index(Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS))
                      .query(termQuery)
                      .conflicts(Conflicts.Proceed)
                      .script(
                          s ->
                              s.inline(
                                  i ->
                                      i.lang(
                                              l ->
                                                  l.builtin(
                                                      os.org.opensearch.client.opensearch._types
                                                          .BuiltinScriptLanguage.Painless))
                                          .source(UPDATE_DATA_PRODUCT_FQN_SCRIPT)
                                          .params(params)))
                      .refresh(Refresh.True));

      UpdateByQueryOutcome outcome = runReconciled("updateDataProductReferences", request, true);

      LOG.info(
          "Successfully updated data product references from {} to {}, updated: {}",
          oldFqn,
          newFqn,
          outcome.updatedDocuments());

    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          null, newFqn, SearchIndexRetryQueue.failureReason("updateDataProductReferences", e));
      LOG.error("Error while updating data product references: {}", e.getMessage(), e);
    }
  }

  @Override
  public void updateAssetDomainsForDataProduct(
      String dataProductFqn, List<String> oldDomainFqns, List<EntityReference> newDomains) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update asset domains.");
      return;
    }

    try {
      // Query for all documents that have this data product in their dataProducts array
      Query termQuery =
          Query.of(
              q ->
                  q.term(
                      t ->
                          t.field("dataProducts.fullyQualifiedName")
                              .value(FieldValue.of(dataProductFqn))));

      // Convert new domains to a format suitable for the script
      List<Map<String, Object>> newDomainsData = new ArrayList<>();
      for (EntityReference domain : newDomains) {
        Map<String, Object> domainMap = new HashMap<>();
        domainMap.put("id", domain.getId().toString());
        domainMap.put("type", domain.getType());
        domainMap.put("name", domain.getName());
        domainMap.put("fullyQualifiedName", domain.getFullyQualifiedName());
        if (domain.getDisplayName() != null) {
          domainMap.put("displayName", domain.getDisplayName());
        }
        newDomainsData.add(domainMap);
      }

      Map<String, JsonData> params =
          Map.of(
              "oldDomainFqns", JsonData.of(oldDomainFqns),
              "newDomains", JsonData.of(newDomainsData));

      UpdateByQueryRequest request =
          UpdateByQueryRequest.of(
              req ->
                  req.index(
                          Entity.getSearchRepository()
                              .getWriteFanoutTargets(
                                  Entity.getSearchRepository()
                                      .getIndexOrAliasName(GLOBAL_SEARCH_ALIAS)))
                      .query(termQuery)
                      .conflicts(Conflicts.Proceed)
                      .script(
                          s ->
                              s.inline(
                                  i ->
                                      i.lang(
                                              l ->
                                                  l.builtin(
                                                      os.org.opensearch.client.opensearch._types
                                                          .BuiltinScriptLanguage.Painless))
                                          .source(SearchClient.UPDATE_ASSET_DOMAIN_SCRIPT)
                                          .params(params)))
                      .refresh(Refresh.True));

      UpdateByQueryOutcome outcome =
          runReconciled("updateAssetDomainsForDataProduct", request, true);

      LOG.info(
          "Successfully updated asset domains for data product {}: removed {}, added {}, updated {} documents",
          dataProductFqn,
          oldDomainFqns,
          newDomains.stream().map(EntityReference::getFullyQualifiedName).toList(),
          outcome.updatedDocuments());

    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          null,
          dataProductFqn,
          SearchIndexRetryQueue.failureReason("updateAssetDomainsForDataProduct", e));
      LOG.error("Error while updating asset domains for data product: {}", e.getMessage(), e);
    }
  }

  @Override
  public void updateAssetDomainsByIds(
      List<UUID> assetIds, List<String> oldDomainFqns, List<EntityReference> newDomains) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update asset domains.");
      return;
    }

    if (assetIds == null || assetIds.isEmpty()) {
      LOG.debug("No asset IDs provided for domain update.");
      return;
    }

    try {
      List<String> idValues = assetIds.stream().map(UUID::toString).toList();
      Query idsQuery = Query.of(q -> q.ids(i -> i.values(idValues)));

      List<Map<String, Object>> newDomainsData = new ArrayList<>();
      for (EntityReference domain : newDomains) {
        Map<String, Object> domainMap = new HashMap<>();
        domainMap.put("id", domain.getId().toString());
        domainMap.put("type", domain.getType());
        domainMap.put("name", domain.getName());
        domainMap.put("fullyQualifiedName", domain.getFullyQualifiedName());
        if (domain.getDisplayName() != null) {
          domainMap.put("displayName", domain.getDisplayName());
        }
        newDomainsData.add(domainMap);
      }

      Map<String, JsonData> params =
          Map.of(
              "oldDomainFqns", JsonData.of(oldDomainFqns),
              "newDomains", JsonData.of(newDomainsData));

      UpdateByQueryRequest request =
          UpdateByQueryRequest.of(
              req ->
                  req.index(
                          Entity.getSearchRepository()
                              .getWriteFanoutTargets(
                                  Entity.getSearchRepository()
                                      .getIndexOrAliasName(GLOBAL_SEARCH_ALIAS)))
                      .query(idsQuery)
                      .conflicts(Conflicts.Proceed)
                      .script(
                          s ->
                              s.inline(
                                  i ->
                                      i.lang(
                                              l ->
                                                  l.builtin(
                                                      os.org.opensearch.client.opensearch._types
                                                          .BuiltinScriptLanguage.Painless))
                                          .source(SearchClient.UPDATE_ASSET_DOMAIN_SCRIPT)
                                          .params(params)))
                      .refresh(Refresh.True));

      UpdateByQueryOutcome outcome = runReconciled("updateAssetDomainsByIds", request, true);

      outcome.requeueIfConflicted(idValues);

      LOG.info(
          "Successfully updated asset domains by IDs: {} assets, oldFqns={}, newFqns={}, updated {} documents",
          assetIds.size(),
          oldDomainFqns,
          newDomains.stream().map(EntityReference::getFullyQualifiedName).toList(),
          outcome.updatedDocuments());

    } catch (Exception e) {
      for (UUID assetId : assetIds) {
        SearchIndexRetryQueue.enqueue(
            assetId != null ? assetId.toString() : null,
            null,
            SearchIndexRetryQueue.failureReason("updateAssetDomainsByIds", e));
      }
      LOG.error("Error while updating asset domains by IDs: {}", e.getMessage(), e);
    }
  }

  @Override
  public void updateDomainFqnByPrefix(String oldFqn, String newFqn) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update domain FQNs.");
      return;
    }

    try {
      String domainIndexName = Entity.getSearchRepository().getIndexOrAliasName(Entity.DOMAIN);
      LOG.info(
          "Updating domain FQNs by prefix: index={}, oldFqn={}, newFqn={}",
          domainIndexName,
          oldFqn,
          newFqn);

      Query prefixQuery = Query.of(q -> q.prefix(p -> p.field("fullyQualifiedName").value(oldFqn)));
      Query entityTypeQuery =
          Query.of(q -> q.term(t -> t.field("entityType.keyword").value(FieldValue.of("domain"))));
      Query combinedQuery = Query.of(q -> q.bool(b -> b.must(prefixQuery, entityTypeQuery)));

      Map<String, JsonData> params =
          Map.of(
              "oldFqn", JsonData.of(oldFqn),
              "newFqn", JsonData.of(newFqn));

      UpdateByQueryRequest request =
          UpdateByQueryRequest.of(
              req ->
                  req.index(Entity.getSearchRepository().getWriteFanoutTargets(domainIndexName))
                      .query(combinedQuery)
                      .conflicts(Conflicts.Proceed)
                      .script(
                          s ->
                              s.inline(
                                  i ->
                                      i.lang(
                                              l ->
                                                  l.builtin(
                                                      os.org.opensearch.client.opensearch._types
                                                          .BuiltinScriptLanguage.Painless))
                                          .source(SearchClient.UPDATE_DOMAIN_FQN_BY_PREFIX_SCRIPT)
                                          .params(params)))
                      .refresh(Refresh.True));

      UpdateByQueryOutcome outcome =
          runReconciled(
              "updateDomainFqnByPrefix",
              request,
              UpdateByQueryReconciler.prefixRenameIsReplaySafe(oldFqn, newFqn));

      LOG.info("Updated domain FQNs: updated={}", outcome.updatedDocuments());

    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          null, newFqn, SearchIndexRetryQueue.failureReason("updateDomainFqnByPrefix", e));
      LOG.error("Error while updating domain FQNs by prefix: {}", e.getMessage(), e);
    }
  }

  @Override
  public void updateAssetDomainFqnByPrefix(String oldFqn, String newFqn) {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot update asset domain FQNs.");
      return;
    }

    try {
      String indexName =
          Entity.getSearchRepository().getIndexOrAliasName(SearchRepository.ACCESS_FIELD_COPIES);
      LOG.info(
          "Updating asset domain FQNs by prefix in search index: index={}, oldFqn={}, newFqn={}",
          indexName,
          oldFqn,
          newFqn);

      Query matchingDomainQuery = buildDomainFqnPrefixQuery(oldFqn);

      Map<String, JsonData> params =
          Map.of(
              "oldFqn", JsonData.of(oldFqn),
              "newFqn", JsonData.of(newFqn));

      UpdateByQueryRequest request =
          UpdateByQueryRequest.of(
              req ->
                  req.index(Entity.getSearchRepository().getWriteFanoutTargets(indexName))
                      .query(matchingDomainQuery)
                      .conflicts(Conflicts.Proceed)
                      .script(
                          s ->
                              s.inline(
                                  i ->
                                      i.lang(
                                              l ->
                                                  l.builtin(
                                                      os.org.opensearch.client.opensearch._types
                                                          .BuiltinScriptLanguage.Painless))
                                          .source(
                                              SearchClient.UPDATE_ASSET_DOMAIN_FQN_BY_PREFIX_SCRIPT)
                                          .params(params)))
                      .refresh(Refresh.True));

      UpdateByQueryOutcome outcome =
          runReconciled(
              "updateAssetDomainFqnByPrefix",
              request,
              UpdateByQueryReconciler.prefixRenameIsReplaySafe(oldFqn, newFqn));

      LOG.info("Updated asset domain FQNs in search: updated={}", outcome.updatedDocuments());

    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          null, newFqn, SearchIndexRetryQueue.failureReason("updateAssetDomainFqnByPrefix", e));
      LOG.error("Error while updating asset domain FQNs by prefix: {}", e.getMessage(), e);
    }
  }

  @Override
  public void reindexEntities(List<EntityReference> entities) throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot reindex entities.");
      return;
    }

    if (entities == null || entities.isEmpty()) {
      LOG.debug("No entities to reindex.");
      return;
    }
    List<BulkOperation> operations = new ArrayList<>();

    for (EntityReference entityRef : entities) {
      EntityInterface<?> entity = Entity.getEntity(entityRef, "*", Include.ALL);
      IndexMapping indexMapping = Entity.getSearchRepository().getIndexMapping(entityRef.getType());
      String indexName = indexMapping.getIndexName(Entity.getSearchRepository().getClusterAlias());

      String doc =
          JsonUtils.pojoToJson(
              Objects.requireNonNull(Entity.buildSearchIndex(entityRef.getType(), entity))
                  .buildSearchIndexDoc());

      operations.add(
          BulkOperation.of(
              b ->
                  b.update(
                      u ->
                          u.index(indexName)
                              .id(entity.getId().toString())
                              .retryOnConflict(3)
                              .docAsUpsert(true)
                              .document(toJsonData(doc)))));
    }

    BulkResponse response = client.bulk(b -> b.operations(operations).refresh(Refresh.True));

    if (response.errors()) {
      LOG.error(
          "Bulk reindex encountered errors. Total: {}, Failed: {}",
          entities.size(),
          response.items().stream().filter(item -> item.error() != null).count());

      response.items().stream()
          .filter(item -> item.error() != null)
          .forEach(
              item -> LOG.error("Reindex failed for ID {}: {}", item.id(), item.error().reason()));
    } else {
      LOG.info("Successfully reindexed {} entities in OpenSearch", entities.size());
    }
  }

  private void upsertDocument(String indexName, String docId, String doc, String operation)
      throws IOException {
    if (!isClientAvailable) {
      LOG.error("OpenSearch client is not available. Cannot {}.", operation);
      return;
    }
    SearchRetryUtil.executeWithRetry(
        () -> {
          client.update(
              u ->
                  u.index(indexName)
                      .id(docId)
                      .refresh(Refresh.True)
                      .retryOnConflict(3)
                      .docAsUpsert(true)
                      .doc(toJsonData(doc)),
              Map.class);
          LOG.info(
              "Successfully {} in OpenSearch for index: {}, docId: {}",
              operation,
              indexName,
              docId);
        });
  }

  @Override
  public SearchSchemaEntityRelationshipResult getSchemaEntityRelationship(
      String schemaFqn,
      String queryFilter,
      String includeSourceFields,
      int offset,
      int limit,
      int from,
      int size,
      boolean deleted)
      throws IOException {
    SearchSchemaEntityRelationshipResult result = new SearchSchemaEntityRelationshipResult();
    result.setData(
        new SearchEntityRelationshipResult()
            .withNodes(new java.util.TreeMap<>())
            .withUpstreamEdges(new HashMap<>())
            .withDownstreamEdges(new HashMap<>()));

    String finalQueryFilter = buildERQueryFilter(schemaFqn, queryFilter);
    String tableIndex =
        Entity.getSearchRepository().getIndexOrAliasName(SearchClient.TABLE_SEARCH_INDEX);
    SearchResponse<JsonData> searchResponse =
        OsUtils.searchEntitiesWithLimitOffset(
            client, tableIndex, finalQueryFilter, offset, limit, deleted);
    int total = 0;
    if (searchResponse == null
        || searchResponse.hits() == null
        || searchResponse.hits().total() == null) {
      result.setPaging(new Paging().withOffset(offset).withLimit(limit).withTotal(total));
      return result;
    }
    for (Hit<JsonData> hit : searchResponse.hits().hits()) {
      String sourceJson = hit.source().toJson().toString();
      Map<String, Object> source = JsonUtils.getMapFromJson(sourceJson);
      Object fqn = source.get(SearchClient.FQN_FIELD);
      if (fqn != null) {
        String fqnString = String.valueOf(fqn);
        SearchEntityRelationshipRequest request =
            new SearchEntityRelationshipRequest()
                .withFqn(fqnString)
                .withUpstreamDepth(0)
                .withDownstreamDepth(1)
                .withQueryFilter(queryFilter)
                .withIncludeDeleted(deleted)
                .withLayerFrom(from)
                .withLayerSize(size)
                .withIncludeSourceFields(
                    SearchUtils.getRequiredEntityRelationshipFields(includeSourceFields));
        SearchEntityRelationshipResult tableER =
            Entity.getSearchRepository().getSearchClient().searchEntityRelationship(request);
        Map.Entry<String, NodeInformation> tableNode =
            tableER.getNodes().entrySet().stream()
                .filter(e -> fqn.toString().equals(e.getKey()))
                .findFirst()
                .orElse(null);
        result
            .getData()
            .getNodes()
            .putIfAbsent(fqnString, Objects.requireNonNull(tableNode).getValue());
        result.getData().getUpstreamEdges().putAll(tableER.getUpstreamEdges());
        result.getData().getDownstreamEdges().putAll(tableER.getDownstreamEdges());
      }
    }
    total = (int) searchResponse.hits().total().value();
    result.setPaging(new Paging().withOffset(offset).withLimit(limit).withTotal(total));
    return result;
  }

  private Map<String, JsonData> convertToJsonDataMap(Map<String, Object> map) {
    List<String> fieldsToRemove = new ArrayList<>(SearchIndexUtils.listedFieldsToRemove(map));

    Map<String, JsonData> result =
        JsonUtils.getMap(map).entrySet().stream()
            .filter(
                entry -> {
                  if (entry.getValue() == null
                      && FIELDS_TO_REMOVE_WHEN_NULL.contains(entry.getKey())) {
                    fieldsToRemove.add(entry.getKey());
                    return false;
                  }
                  return entry.getValue() != null;
                })
            .collect(Collectors.toMap(Map.Entry::getKey, entry -> JsonData.of(entry.getValue())));

    if (!fieldsToRemove.isEmpty()) {
      result.put(FIELDS_TO_REMOVE, JsonData.of(fieldsToRemove));
    }

    return result;
  }

  private JsonData toJsonData(String doc) {
    Map<String, Object> docMap;
    try {
      docMap = objectMapper.readValue(doc, new TypeReference<>() {});
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("Invalid JSON input", e);
    }
    return JsonData.of(docMap);
  }

  private static String buildERQueryFilter(String schemaFqn, String queryFilter) {
    String schemaFqnWildcardClause =
        String.format(
            "{\"wildcard\":{\"fullyQualifiedName\":\"%s.*\"}}",
            ReindexingUtil.escapeDoubleQuotes(schemaFqn));
    String innerBoolFilter;
    if (!CommonUtil.nullOrEmpty(queryFilter) && !"{}".equals(queryFilter)) {
      innerBoolFilter = String.format("[ %s , %s ]", schemaFqnWildcardClause, queryFilter);
    } else {
      innerBoolFilter = String.format("[ %s ]", schemaFqnWildcardClause);
    }
    return String.format("{\"bool\":{\"must\":%s}}", innerBoolFilter);
  }

  private Query buildLineageUpdateQuery(Pair<String, String> fieldAndValue) {
    return exactFieldQuery(fieldAndValue);
  }

  private Query buildLineageColumnsQuery(List<String> columnFqns) {
    List<FieldValue> values = columnFqns.stream().map(FieldValue::of).toList();
    Query toColumnQuery =
        Query.of(
            q ->
                q.terms(
                    t ->
                        t.field("upstreamLineage.columns.toColumn.keyword")
                            .terms(tv -> tv.value(values))));
    Query fromColumnsQuery =
        Query.of(
            q ->
                q.terms(
                    t ->
                        t.field("upstreamLineage.columns.fromColumns.keyword")
                            .terms(tv -> tv.value(values))));
    return Query.of(
        q -> q.bool(b -> b.should(toColumnQuery).should(fromColumnsQuery).minimumShouldMatch("1")));
  }

  private Query buildDomainFqnPrefixQuery(String oldFqn) {
    Query prefixOnField =
        Query.of(q -> q.prefix(p -> p.field("domains.fullyQualifiedName").value(oldFqn)));
    Query prefixOnKeyword =
        Query.of(q -> q.prefix(p -> p.field("domains.fullyQualifiedName.keyword").value(oldFqn)));
    return Query.of(
        q -> q.bool(b -> b.should(prefixOnField).should(prefixOnKeyword).minimumShouldMatch("1")));
  }

  /**
   * Update-by-query counters are boxed and nullable in both clients. They are only ever logged, so
   * a null must not unbox into an exception that aborts the surrounding cleanup.
   */
  private static long zeroIfNull(Long count) {
    return count == null ? 0L : count;
  }
}
