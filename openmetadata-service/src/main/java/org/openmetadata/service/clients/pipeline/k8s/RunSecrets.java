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

import io.kubernetes.client.custom.V1Patch;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.JSON;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import io.kubernetes.client.openapi.models.V1Secret;
import io.kubernetes.client.util.PatchUtils;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;

/**
 * The Secrets pods read their workflow config from: the pipeline's, which its scheduled runs read,
 * and one per one-off run, named after the run. It writes whatever content it is given and never
 * builds it. Every run Secret carries {@link #RUN_CONFIG_LABEL}, so a Secret a crash left without
 * its run is found by {@link #sweep}, whatever the run was for.
 */
@Slf4j
final class RunSecrets {
  static final String CONFIG_KEY = "config";
  static final String RUN_CONFIG_LABEL = "openmetadata.org/run-config";
  static final String RUN_CONFIG_SELECTOR = RUN_CONFIG_LABEL + "=true";
  // A run's Secret is unowned only between its create and its run's adopt, which takes seconds.
  static final Duration SWEEP_GRACE = Duration.ofMinutes(10);

  private final Supplier<CoreV1Api> coreApi;
  private final String namespace;
  private final K8sCalls calls;
  private final Map<String, String> annotations;
  private final Clock clock;
  private final AtomicReference<OffsetDateTime> lastSweep = new AtomicReference<>();

  RunSecrets(
      Supplier<CoreV1Api> coreApi,
      String namespace,
      K8sCalls calls,
      Map<String, String> annotations,
      Clock clock) {
    this.coreApi = coreApi;
    this.namespace = namespace;
    this.calls = calls;
    this.annotations = annotations;
    this.clock = clock;
  }

  static V1Secret configSecret(V1ObjectMeta metadata, String config) {
    return new V1Secret()
        .metadata(metadata)
        .data(Map.of(CONFIG_KEY, config.getBytes(StandardCharsets.UTF_8)));
  }

  /** Writes a one-off run's Secret, owned by nothing yet, with the run's labels and the run label. */
  V1Secret createUnowned(String runName, Map<String, String> runLabels, String config)
      throws ApiException {
    Map<String, String> labels = new HashMap<>(runLabels);
    labels.put(RUN_CONFIG_LABEL, "true");
    V1Secret secret =
        configSecret(
            new V1ObjectMeta()
                .name(runName)
                .namespace(namespace)
                .labels(labels)
                .annotations(annotations),
            config);
    return calls.createOrReadBack(
        () -> coreApi.get().createNamespacedSecret(namespace, secret).execute(),
        () -> coreApi.get().readNamespacedSecret(runName, namespace).execute());
  }

  /** Makes {@code owner} the owner of the run Secret {@code name}, so it goes with the run. */
  Object adopt(String name, V1OwnerReference owner) throws ApiException {
    V1Patch patch =
        new V1Patch(
            JSON.serialize(
                List.of(
                    Map.of(
                        "op",
                        "add",
                        "path",
                        "/metadata/ownerReferences",
                        "value",
                        List.of(owner)))));
    // The generated client would send a JSON Patch as application/json, which the API server
    // refuses for a PATCH, so PatchUtils resends the built call with the patch type.
    return calls.withRetry(
        () -> {
          Call call = coreApi.get().patchNamespacedSecret(name, namespace, patch).buildCall(null);
          return PatchUtils.patch(
              Object.class,
              () -> call,
              V1Patch.PATCH_FORMAT_JSON_PATCH,
              coreApi.get().getApiClient());
        });
  }

  /**
   * Creates or replaces the pipeline's Secret, keeping the stored resourceVersion.
   *
   * @return true if the Secret was created, false if it was replaced
   */
  boolean write(V1Secret secret) throws ApiException {
    String name = secret.getMetadata().getName();
    boolean created = false;
    try {
      V1Secret existing = coreApi.get().readNamespacedSecret(name, namespace).execute();
      secret.getMetadata().setResourceVersion(existing.getMetadata().getResourceVersion());
      coreApi.get().replaceNamespacedSecret(name, namespace, secret).execute();
      LOG.debug("Updated Secret: {}", name);
    } catch (ApiException e) {
      if (e.getCode() != K8sCalls.HTTP_NOT_FOUND) {
        throw e;
      }
      coreApi.get().createNamespacedSecret(namespace, secret).execute();
      LOG.debug("Created Secret: {}", name);
      created = true;
    }
    return created;
  }

  void delete(String name) throws ApiException {
    K8sCalls.deleteIfExists(() -> coreApi.get().deleteNamespacedSecret(name, namespace).execute());
    LOG.debug("Deleted Secret: {}", name);
  }

  /**
   * Deletes every Secret labelled with the pipeline: those of its one-off runs that outlived them,
   * such as one left unowned when a run failed to start and its cleanup failed too.
   */
  void deleteForPipeline(String pipelineName) throws ApiException {
    for (V1Secret secret : list(K8sPipelineClient.LABEL_PIPELINE + "=" + pipelineName)) {
      delete(secret.getMetadata().getName());
    }
  }

  /**
   * Deletes the run Secrets that have no owner and are older than {@link #SWEEP_GRACE}: those whose
   * run was never created or never adopted them, because the server stopped between the steps.
   */
  void sweep() throws ApiException {
    OffsetDateTime cutoff = OffsetDateTime.now(clock).minus(SWEEP_GRACE);
    for (V1Secret secret : list(RUN_CONFIG_SELECTOR)) {
      if (isLeftOver(secret.getMetadata(), cutoff)) {
        delete(secret.getMetadata().getName());
        LOG.info("Deleted run Secret {}, which no run owns", secret.getMetadata().getName());
      }
    }
  }

  /**
   * {@link #sweep}, unless one was tried within the grace period, so a bulk deploy lists the
   * Secrets once. A failure is logged and never thrown: the next due sweep tries again.
   */
  void sweepIfDue() {
    OffsetDateTime now = OffsetDateTime.now(clock);
    OffsetDateTime last = lastSweep.getAndUpdate(previous -> isDue(previous, now) ? now : previous);
    if (isDue(last, now)) {
      try {
        sweep();
      } catch (ApiException | RuntimeException e) {
        LOG.warn("Could not delete the run Secrets no run owns: {}", e.getMessage());
      }
    }
  }

  private static boolean isDue(OffsetDateTime lastTried, OffsetDateTime now) {
    return lastTried == null || lastTried.isBefore(now.minus(SWEEP_GRACE));
  }

  private List<V1Secret> list(String labelSelector) throws ApiException {
    return coreApi
        .get()
        .listNamespacedSecret(namespace)
        .labelSelector(labelSelector)
        .execute()
        .getItems();
  }

  private static boolean isLeftOver(V1ObjectMeta metadata, OffsetDateTime cutoff) {
    boolean unowned =
        metadata.getOwnerReferences() == null || metadata.getOwnerReferences().isEmpty();
    OffsetDateTime created = metadata.getCreationTimestamp();
    return unowned && created != null && created.isBefore(cutoff);
  }
}
