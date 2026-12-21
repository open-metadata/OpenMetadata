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
package org.openmetadata.service.clients.pipeline.k8s;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.BatchV1Api;
import io.kubernetes.client.openapi.models.V1CronJob;
import io.kubernetes.client.openapi.models.V1Job;
import io.kubernetes.client.openapi.models.V1JobStatus;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;

/** One-off runs as plain Jobs, scheduled by a CronJob. */
final class JobRunKind implements RunKind<V1Job> {
  static final String API_VERSION = "batch/v1";
  static final String KIND = "Job";
  static final String PROPAGATION_BACKGROUND = "Background";
  static final String SCHEDULE_PREFIX = "om-cronjob-";
  private static final Set<String> FINISHED_CONDITIONS = Set.of("Complete", "Failed");
  private static final String CONDITION_TRUE = "True";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final Supplier<BatchV1Api> batchApi;
  private final String namespace;
  private final K8sCalls calls;
  private final Builders<V1Job, V1CronJob> builders;
  private final JobsJson jobsJson;

  JobRunKind(
      Supplier<BatchV1Api> batchApi,
      String namespace,
      K8sCalls calls,
      Builders<V1Job, V1CronJob> builders,
      JobsJson jobsJson) {
    this.batchApi = batchApi;
    this.namespace = namespace;
    this.calls = calls;
    this.builders = builders;
    this.jobsJson = jobsJson;
  }

  /** Lists Jobs as raw JSON, so fields the bundled client cannot parse do not matter. */
  @FunctionalInterface
  interface JobsJson {
    String list(String labelSelector) throws IOException;
  }

  @Override
  public V1Job ingestionRun(IngestionPipeline pipeline, String runId) {
    return builders.ingestion().apply(pipeline, runId);
  }

  @Override
  public V1Job applicationRun(App application, String runId) {
    return builders.application().apply(application, runId);
  }

  @Override
  public String name(V1Job run) {
    return run.getMetadata().getName();
  }

  @Override
  public Map<String, String> labels(V1Job run) {
    return run.getMetadata().getLabels();
  }

  @Override
  public RunHandle create(V1Job run) throws ApiException {
    V1Job created =
        calls.createOrReadBack(
            () -> batchApi.get().createNamespacedJob(namespace, run).execute(),
            () -> batchApi.get().readNamespacedJob(name(run), namespace).execute());
    return new RunHandle(name(run), created.getMetadata().getUid());
  }

  @Override
  public void delete(String name) throws ApiException {
    K8sCalls.deleteIfExists(
        () ->
            batchApi
                .get()
                .deleteNamespacedJob(name, namespace)
                .propagationPolicy(PROPAGATION_BACKGROUND)
                .execute());
  }

  @Override
  public V1OwnerReference ownerOf(RunHandle run) {
    return new V1OwnerReference()
        .apiVersion(API_VERSION)
        .kind(KIND)
        .name(run.name())
        .uid(run.uid());
  }

  @Override
  public String scheduleName(String pipelineName) {
    return SCHEDULE_PREFIX + pipelineName;
  }

  @Override
  public Optional<String> schedule(IngestionPipeline pipeline) throws ApiException {
    V1CronJob cronJob = builders.schedule().apply(pipeline);
    String name = cronJob.getMetadata().getName();
    Optional<String> created = Optional.empty();
    try {
      V1CronJob existing = batchApi.get().readNamespacedCronJob(name, namespace).execute();
      // Use resourceVersion for optimistic locking
      cronJob.getMetadata().setResourceVersion(existing.getMetadata().getResourceVersion());
      batchApi.get().replaceNamespacedCronJob(name, namespace, cronJob).execute();
    } catch (ApiException e) {
      if (e.getCode() != K8sCalls.HTTP_NOT_FOUND) {
        throw e;
      }
      batchApi.get().createNamespacedCronJob(namespace, cronJob).execute();
      created = Optional.of(name);
    }
    return created;
  }

  @Override
  public void unschedule(String scheduleName) throws ApiException {
    K8sCalls.deleteIfExists(
        () -> batchApi.get().deleteNamespacedCronJob(scheduleName, namespace).execute());
  }

  @Override
  public boolean toggleSchedule(String scheduleName) throws ApiException {
    V1CronJob cronJob =
        calls.withRetry(
            () -> batchApi.get().readNamespacedCronJob(scheduleName, namespace).execute());
    boolean suspended = Boolean.TRUE.equals(cronJob.getSpec().getSuspend());
    cronJob.getSpec().setSuspend(!suspended);
    calls.withRetry(
        () -> batchApi.get().replaceNamespacedCronJob(scheduleName, namespace, cronJob).execute());
    return suspended;
  }

  @Override
  public List<String> runs(String labelSelector) throws ApiException {
    return list(labelSelector).stream().map(this::name).toList();
  }

  @Override
  public List<String> running(String labelSelector) throws ApiException {
    return list(labelSelector).stream().filter(JobRunKind::isActive).map(this::name).toList();
  }

  @Override
  public List<JsonNode> unfinished(String labelSelector) throws IOException {
    List<JsonNode> unfinished = new ArrayList<>();
    for (JsonNode job : MAPPER.readTree(jobsJson.list(labelSelector)).path("items")) {
      if (!isFinished(job)) {
        unfinished.add(job);
      }
    }
    return unfinished;
  }

  private List<V1Job> list(String labelSelector) throws ApiException {
    return batchApi
        .get()
        .listNamespacedJob(namespace)
        .labelSelector(labelSelector)
        .execute()
        .getItems();
  }

  private static boolean isActive(V1Job job) {
    V1JobStatus status = job.getStatus();
    return status != null && status.getActive() != null && status.getActive() > 0;
  }

  private static boolean isFinished(JsonNode job) {
    boolean finished = false;
    for (JsonNode condition : job.path("status").path("conditions")) {
      finished =
          finished
              || (FINISHED_CONDITIONS.contains(condition.path("type").asText())
                  && CONDITION_TRUE.equals(condition.path("status").asText()));
    }
    return finished;
  }
}
