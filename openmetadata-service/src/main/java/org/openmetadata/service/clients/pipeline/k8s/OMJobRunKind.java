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
import io.kubernetes.client.openapi.apis.CustomObjectsApi;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;

/**
 * One-off runs as OMJobs, which the OMJob operator turns into a main pod and an exit handler, and
 * the schedule as a CronOMJob, which the operator turns into OMJobs.
 */
@Slf4j
final class OMJobRunKind implements RunKind<OMJob> {
  static final String GROUP = "pipelines.openmetadata.org";
  static final String VERSION = "v1";
  static final String PLURAL = "omjobs";
  static final String KIND = "OMJob";
  static final String SCHEDULE_PREFIX = "om-cronomjob-";
  private static final String SCHEDULE_PLURAL = "cronomjobs";
  private static final String SPEC = "spec";
  private static final String SUSPEND = "suspend";
  private static final Set<String> TERMINAL_PHASES = Set.of("Succeeded", "Failed");
  // A cluster without the OMJob resource (404), or a server not allowed to list OMJobs (403)
  private static final Set<Integer> ABSENT_OR_HIDDEN = Set.of(403, K8sCalls.HTTP_NOT_FOUND);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final Supplier<CustomObjectsApi> customObjectsApi;
  private final String namespace;
  private final K8sCalls calls;
  private final Builders<OMJob, CronOMJob> builders;

  OMJobRunKind(
      Supplier<CustomObjectsApi> customObjectsApi,
      String namespace,
      K8sCalls calls,
      Builders<OMJob, CronOMJob> builders) {
    this.customObjectsApi = customObjectsApi;
    this.namespace = namespace;
    this.calls = calls;
    this.builders = builders;
  }

  @Override
  public OMJob ingestionRun(IngestionPipeline pipeline, String runId) {
    return builders.ingestion().apply(pipeline, runId);
  }

  @Override
  public OMJob applicationRun(App application, String runId) {
    return builders.application().apply(application, runId);
  }

  @Override
  public String name(OMJob run) {
    return run.getMetadata().getName();
  }

  @Override
  public Map<String, String> labels(OMJob run) {
    return run.getMetadata().getLabels();
  }

  @Override
  public RunHandle create(OMJob run) throws ApiException {
    Object created =
        calls.createOrReadBack(
            () ->
                customObjectsApi
                    .get()
                    .createNamespacedCustomObject(GROUP, VERSION, namespace, PLURAL, run.toMap())
                    .execute(),
            () ->
                customObjectsApi
                    .get()
                    .getNamespacedCustomObject(GROUP, VERSION, namespace, PLURAL, name(run))
                    .execute());
    return new RunHandle(name(run), uid(created));
  }

  @Override
  public void delete(String name) throws ApiException {
    K8sCalls.deleteIfExists(
        () ->
            customObjectsApi
                .get()
                .deleteNamespacedCustomObject(GROUP, VERSION, namespace, PLURAL, name)
                .propagationPolicy(JobRunKind.PROPAGATION_BACKGROUND)
                .execute());
  }

  @Override
  public V1OwnerReference ownerOf(RunHandle run) {
    return new V1OwnerReference()
        .apiVersion(GROUP + "/" + VERSION)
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
    CronOMJob cronOMJob = builders.schedule().apply(pipeline);
    String name = cronOMJob.getMetadata().getName();
    Optional<String> created = Optional.empty();
    try {
      Object existing =
          customObjectsApi
              .get()
              .getNamespacedCustomObject(GROUP, VERSION, namespace, SCHEDULE_PLURAL, name)
              .execute();
      Object resourceVersion = metadata(existing).get("resourceVersion");
      if (resourceVersion != null) {
        cronOMJob.getMetadata().setResourceVersion(resourceVersion.toString());
      }
      customObjectsApi
          .get()
          .replaceNamespacedCustomObject(
              GROUP, VERSION, namespace, SCHEDULE_PLURAL, name, cronOMJob.toMap())
          .execute();
    } catch (ApiException e) {
      if (e.getCode() != K8sCalls.HTTP_NOT_FOUND) {
        throw e;
      }
      customObjectsApi
          .get()
          .createNamespacedCustomObject(
              GROUP, VERSION, namespace, SCHEDULE_PLURAL, cronOMJob.toMap())
          .execute();
      created = Optional.of(name);
    }
    return created;
  }

  @Override
  public void unschedule(String scheduleName) throws ApiException {
    K8sCalls.deleteIfExists(
        () ->
            customObjectsApi
                .get()
                .deleteNamespacedCustomObject(
                    GROUP, VERSION, namespace, SCHEDULE_PLURAL, scheduleName)
                .execute());
  }

  @Override
  public boolean toggleSchedule(String scheduleName) throws ApiException {
    Object existing =
        calls.withRetry(
            () ->
                customObjectsApi
                    .get()
                    .getNamespacedCustomObject(
                        GROUP, VERSION, namespace, SCHEDULE_PLURAL, scheduleName)
                    .execute());
    // Copies, as the maps the API returns may be unmodifiable
    Map<String, Object> cronOMJob = new HashMap<>(fields(existing));
    Map<String, Object> spec = new HashMap<>(fields(cronOMJob.get(SPEC)));
    cronOMJob.put(SPEC, spec);
    boolean suspended = Boolean.TRUE.equals(spec.getOrDefault(SUSPEND, false));
    spec.put(SUSPEND, !suspended);
    calls.withRetry(
        () ->
            customObjectsApi
                .get()
                .replaceNamespacedCustomObject(
                    GROUP, VERSION, namespace, SCHEDULE_PLURAL, scheduleName, cronOMJob)
                .execute());
    return suspended;
  }

  /** Every OMJob of the selector: the operator deletes an OMJob's pods with it. */
  @Override
  public List<String> runs(String labelSelector) throws ApiException {
    List<String> names = new ArrayList<>();
    for (JsonNode omJob : list(labelSelector)) {
      String name = omJob.path("metadata").path("name").asText("");
      if (!name.isEmpty()) {
        names.add(name);
      }
    }
    return names;
  }

  @Override
  public List<String> running(String labelSelector) throws ApiException {
    return runs(labelSelector);
  }

  @Override
  public List<JsonNode> unfinished(String labelSelector) throws ApiException {
    List<JsonNode> unfinished = new ArrayList<>();
    for (JsonNode omJob : list(labelSelector)) {
      if (!TERMINAL_PHASES.contains(omJob.path("status").path("phase").asText())) {
        unfinished.add(omJob);
      }
    }
    return unfinished;
  }

  /** A cluster without the OMJob resource, or a server not allowed to list OMJobs, has none. */
  @Override
  public List<JsonNode> unfinishedIfServed(String labelSelector) throws ApiException {
    List<JsonNode> unfinished = List.of();
    try {
      unfinished = unfinished(labelSelector);
    } catch (ApiException e) {
      if (!ABSENT_OR_HIDDEN.contains(e.getCode())) {
        throw e;
      }
      LOG.debug("OMJobs are not served or not visible: HTTP {}", e.getCode());
    }
    return unfinished;
  }

  private JsonNode list(String labelSelector) throws ApiException {
    Object omJobs =
        customObjectsApi
            .get()
            .listNamespacedCustomObject(GROUP, VERSION, namespace, PLURAL)
            .labelSelector(labelSelector)
            .execute();
    return MAPPER.valueToTree(omJobs).path("items");
  }

  private static Map<String, Object> metadata(Object customObject) {
    return fields(fields(customObject).get("metadata"));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> fields(Object value) {
    return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
  }

  private static String uid(Object customObject) {
    Object metadata = customObject instanceof Map<?, ?> fields ? fields.get("metadata") : null;
    return metadata instanceof Map<?, ?> metadataFields
        ? Objects.toString(metadataFields.get("uid"), null)
        : null;
  }
}
