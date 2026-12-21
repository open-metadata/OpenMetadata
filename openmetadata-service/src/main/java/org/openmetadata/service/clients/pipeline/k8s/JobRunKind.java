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

import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.BatchV1Api;
import io.kubernetes.client.openapi.models.V1Job;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import java.util.Map;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;

/** One-off runs as plain Jobs. */
final class JobRunKind implements RunKind<V1Job> {
  static final String API_VERSION = "batch/v1";
  static final String KIND = "Job";
  static final String PROPAGATION_BACKGROUND = "Background";

  private final Supplier<BatchV1Api> batchApi;
  private final String namespace;
  private final K8sCalls calls;
  private final Builders<V1Job> builders;

  JobRunKind(
      Supplier<BatchV1Api> batchApi, String namespace, K8sCalls calls, Builders<V1Job> builders) {
    this.batchApi = batchApi;
    this.namespace = namespace;
    this.calls = calls;
    this.builders = builders;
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
}
