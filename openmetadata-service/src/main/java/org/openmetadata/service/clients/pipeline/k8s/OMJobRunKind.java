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
import io.kubernetes.client.openapi.apis.CustomObjectsApi;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;

/** One-off runs as OMJobs, which the OMJob operator turns into a main pod and an exit handler. */
final class OMJobRunKind implements RunKind<OMJob> {
  static final String GROUP = "pipelines.openmetadata.org";
  static final String VERSION = "v1";
  static final String PLURAL = "omjobs";
  static final String KIND = "OMJob";

  private final Supplier<CustomObjectsApi> customObjectsApi;
  private final String namespace;
  private final K8sCalls calls;
  private final Builders<OMJob> builders;

  OMJobRunKind(
      Supplier<CustomObjectsApi> customObjectsApi,
      String namespace,
      K8sCalls calls,
      Builders<OMJob> builders) {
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

  private static String uid(Object customObject) {
    Object metadata = customObject instanceof Map<?, ?> fields ? fields.get("metadata") : null;
    return metadata instanceof Map<?, ?> metadataFields
        ? Objects.toString(metadataFields.get("uid"), null)
        : null;
  }
}
