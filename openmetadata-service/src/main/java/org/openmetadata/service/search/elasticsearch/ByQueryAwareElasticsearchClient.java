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
package org.openmetadata.service.search.elasticsearch;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import es.co.elastic.clients.elasticsearch._types.BulkIndexByScrollFailure;
import es.co.elastic.clients.elasticsearch._types.ElasticsearchException;
import es.co.elastic.clients.elasticsearch._types.ErrorResponse;
import es.co.elastic.clients.elasticsearch._types.query_dsl.Query;
import es.co.elastic.clients.elasticsearch.core.DeleteByQueryRequest;
import es.co.elastic.clients.elasticsearch.core.DeleteByQueryResponse;
import es.co.elastic.clients.elasticsearch.core.UpdateByQueryRequest;
import es.co.elastic.clients.elasticsearch.core.UpdateByQueryResponse;
import es.co.elastic.clients.elasticsearch.tasks.GetTasksResponse;
import es.co.elastic.clients.json.JsonpUtils;
import es.co.elastic.clients.transport.ElasticsearchTransport;
import es.co.elastic.clients.transport.Endpoint;
import es.co.elastic.clients.transport.JsonEndpoint;
import es.co.elastic.clients.transport.endpoints.SimpleEndpoint;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.search.ByQueryOutcome;
import org.openmetadata.service.search.ByQueryPolicy;
import org.openmetadata.service.search.IndexNameBatches;

/**
 * The Elasticsearch client every manager holds: the search checks of {@link
 * ShardFailureAwareElasticsearchClient}, and {@link ByQueryPolicy} on every update-by-query and
 * delete-by-query. Overriding the request methods covers the builder-lambda overloads too, so none
 * of the call sites can bypass the policy.
 */
@Slf4j
public class ByQueryAwareElasticsearchClient extends ShardFailureAwareElasticsearchClient {
  private static final String UPDATE_BY_QUERY = "update-by-query";
  private static final String DELETE_BY_QUERY = "delete-by-query";
  private static final String MATCH_ALL = "{\"match_all\":{}}";
  private static final String TASK_POLL_TIMEOUT = "30s";
  private static final long TASK_WAIT_LIMIT_MILLIS = Duration.ofMinutes(30).toMillis();
  // Waiting on a task that has not finished yet answers with a timeout; it is still running.
  private static final Set<Integer> STILL_RUNNING_STATUSES = Set.of(408, 429);

  public ByQueryAwareElasticsearchClient(final ElasticsearchTransport transport) {
    super(transport);
  }

  @Override
  public UpdateByQueryResponse updateByQuery(final UpdateByQueryRequest request)
      throws IOException {
    return mergeUpdates(
        IndexNameBatches.send(request.index(), indexes -> updateByQuery(request, indexes)));
  }

  private UpdateByQueryResponse updateByQuery(
      final UpdateByQueryRequest request, final List<String> indexes) throws IOException {
    final AtomicReference<UpdateByQueryResponse> response = new AtomicReference<>();
    ByQueryPolicy.run(
        target(UPDATE_BY_QUERY, indexes, request.query()),
        () -> refresh(indexes),
        () -> {
          final UpdateByQueryResponse sent =
              send(request, UpdateByQueryRequest._ENDPOINT, request.index(), indexes);
          response.set(sent);
          return Boolean.FALSE.equals(request.waitForCompletion())
              ? awaitTask(sent.task())
              : outcome(sent.versionConflicts(), sent.failures(), sent.timedOut());
        });
    return response.get();
  }

  @Override
  public DeleteByQueryResponse deleteByQuery(final DeleteByQueryRequest request)
      throws IOException {
    return mergeDeletes(
        IndexNameBatches.send(request.index(), indexes -> deleteByQuery(request, indexes)));
  }

  private DeleteByQueryResponse deleteByQuery(
      final DeleteByQueryRequest request, final List<String> indexes) throws IOException {
    final AtomicReference<DeleteByQueryResponse> response = new AtomicReference<>();
    ByQueryPolicy.run(
        target(DELETE_BY_QUERY, indexes, request.query()),
        () -> refresh(indexes),
        () -> {
          final DeleteByQueryResponse sent =
              send(request, DeleteByQueryRequest._ENDPOINT, request.index(), indexes);
          response.set(sent);
          return Boolean.FALSE.equals(request.waitForCompletion())
              ? awaitTask(sent.task())
              : outcome(sent.versionConflicts(), sent.failures(), sent.timedOut());
        });
    return response.get();
  }

  private static UpdateByQueryResponse mergeUpdates(final List<UpdateByQueryResponse> responses) {
    return responses.size() == 1
        ? responses.getFirst()
        : UpdateByQueryResponse.of(
            merged ->
                merged
                    .updated(sum(responses, UpdateByQueryResponse::updated))
                    .versionConflicts(sum(responses, UpdateByQueryResponse::versionConflicts))
                    .failures(
                        responses.stream()
                            .flatMap(response -> listOrEmpty(response.failures()).stream())
                            .toList())
                    .timedOut(
                        responses.stream()
                            .anyMatch(response -> Boolean.TRUE.equals(response.timedOut()))));
  }

  private static DeleteByQueryResponse mergeDeletes(final List<DeleteByQueryResponse> responses) {
    return responses.size() == 1
        ? responses.getFirst()
        : DeleteByQueryResponse.of(
            merged ->
                merged
                    .deleted(sum(responses, DeleteByQueryResponse::deleted))
                    .versionConflicts(sum(responses, DeleteByQueryResponse::versionConflicts))
                    .failures(
                        responses.stream()
                            .flatMap(response -> listOrEmpty(response.failures()).stream())
                            .toList())
                    .timedOut(
                        responses.stream()
                            .anyMatch(response -> Boolean.TRUE.equals(response.timedOut()))));
  }

  private static <R> long sum(final List<R> responses, final Function<R, Long> count) {
    return responses.stream().map(count).filter(Objects::nonNull).mapToLong(Long::longValue).sum();
  }

  /**
   * Sends {@code request} to {@code indexes}, some of the ones it names. A request cannot be copied
   * with fewer indexes: its builder only adds to the list it starts with.
   */
  private <Q, R> R send(
      final Q request,
      final Endpoint<Q, R, ErrorResponse> endpoint,
      final List<String> named,
      final List<String> indexes)
      throws IOException {
    return transport.performRequest(
        request,
        indexes.size() == named.size() ? endpoint : forIndexes(endpoint, indexes),
        transportOptions);
  }

  private static <Q, R> Endpoint<Q, R, ErrorResponse> forIndexes(
      final Endpoint<Q, R, ErrorResponse> endpoint, final List<String> indexes) {
    return new SimpleEndpoint<>(
        endpoint.id(),
        endpoint::method,
        sent -> withIndexes(endpoint.requestUrl(sent), indexes),
        endpoint::pathParameters,
        endpoint::queryParameters,
        endpoint::headers,
        endpoint::body,
        ((JsonEndpoint<Q, R, ErrorResponse>) endpoint).responseDeserializer());
  }

  /** {@code /<indexes>/_update_by_query} with its first segment replaced. */
  private static String withIndexes(final String requestUrl, final List<String> indexes) {
    final StringBuilder url = new StringBuilder("/");
    SimpleEndpoint.pathEncode(String.join(",", indexes), url);
    return url.append(requestUrl.substring(requestUrl.indexOf('/', 1))).toString();
  }

  private ByQueryPolicy.Target target(
      final String operation, final List<String> indexes, final Query query) {
    return new ByQueryPolicy.Target(
        operation,
        indexes,
        () -> query == null ? MATCH_ALL : JsonpUtils.toJsonString(query, _jsonpMapper()));
  }

  private void refresh(final List<String> indexes) throws IOException {
    indices().refresh(r -> r.index(indexes).ignoreUnavailable(true).allowNoIndices(true));
  }

  private ByQueryOutcome awaitTask(final String taskId) throws IOException {
    final long deadline = System.currentTimeMillis() + TASK_WAIT_LIMIT_MILLIS;
    Optional<ByQueryOutcome> finished = pollTask(taskId);
    while (finished.isEmpty() && System.currentTimeMillis() < deadline) {
      finished = pollTask(taskId);
    }
    return finished.isPresent() ? finished.get() : abandon(taskId);
  }

  private Optional<ByQueryOutcome> pollTask(final String taskId) throws IOException {
    Optional<ByQueryOutcome> finished = Optional.empty();
    try {
      final GetTasksResponse task =
          tasks()
              .get(
                  g ->
                      g.taskId(taskId)
                          .waitForCompletion(true)
                          .timeout(t -> t.time(TASK_POLL_TIMEOUT)));
      if (task.completed()) {
        finished =
            Optional.of(
                ByQueryOutcome.fromTaskResult(
                    JsonUtils.readTree(JsonpUtils.toJsonString(task, _jsonpMapper()))));
      }
    } catch (ElasticsearchException e) {
      if (!STILL_RUNNING_STATUSES.contains(e.status())) {
        throw e;
      }
    }
    return finished;
  }

  /** A task still running after the wait limit is cancelled, and its documents repaired. */
  private ByQueryOutcome abandon(final String taskId) {
    try {
      tasks().cancel(c -> c.taskId(taskId));
    } catch (IOException | ElasticsearchException e) {
      LOG.warn("Could not cancel search task {} after waiting for it", taskId, e);
    }
    return ByQueryOutcome.stillRunning();
  }

  private static ByQueryOutcome outcome(
      final Long versionConflicts,
      final List<BulkIndexByScrollFailure> failures,
      final Boolean timedOut) {
    return new ByQueryOutcome(
        versionConflicts == null ? 0 : versionConflicts,
        listOrEmpty(failures).stream()
            .map(f -> ByQueryOutcome.failureReason(f.cause().type(), f.cause().reason()))
            .toList(),
        Boolean.TRUE.equals(timedOut));
  }
}
