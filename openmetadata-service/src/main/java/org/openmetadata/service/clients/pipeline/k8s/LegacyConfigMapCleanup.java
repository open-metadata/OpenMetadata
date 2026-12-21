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
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import java.io.IOException;
import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;

/**
 * Deletes the {@code om-config-<pipeline>} ConfigMap that releases before the pipeline Secret kept
 * the workflow config in. It exists only for pipelines an earlier release deployed, and the first
 * deploy or deletion of each removes it, so this class goes in the release after the one that moved
 * the config into Secrets. Until then no other object may be named {@code om-config-<pipeline>}:
 * this cleanup would delete it.
 *
 * <p>A run an earlier release started reads the ConfigMap each time one of its pods starts (a
 * retry, an exit handler), so a deploy keeps it while an unfinished run of either kind references
 * it. An upgrade may also switch between Jobs and OMJobs, and the earlier release's runs keep
 * running, so the kind this server does not start is checked too. Runs that cannot be listed count
 * as using it, except OMJobs on a cluster that does not serve them.
 */
@Slf4j
final class LegacyConfigMapCleanup {
  static final String PREFIX = "om-config-";
  private static final String CONFIG_MAP_KEY_REF = "configMapKeyRef";

  private final Supplier<CoreV1Api> coreApi;
  private final String namespace;
  private final RunKind<?> ownKind;
  private final RunKind<?> otherKind;

  LegacyConfigMapCleanup(
      Supplier<CoreV1Api> coreApi, String namespace, RunKind<?> ownKind, RunKind<?> otherKind) {
    this.coreApi = coreApi;
    this.namespace = namespace;
    this.ownKind = ownKind;
    this.otherKind = otherKind;
  }

  /**
   * Deletes the ConfigMap unless an unfinished run selected by {@code pipelineLabel} reads it. Runs
   * are listed only while it exists. A cleanup that fails is logged, so it never fails a deploy.
   */
  void deleteUnlessRead(String name, String pipelineLabel) {
    try {
      boolean exists = exists(name);
      boolean inUse = exists && isRead(name, pipelineLabel);
      if (inUse) {
        LOG.info("Keeping ConfigMap {} until the runs reading it end", name);
      }
      if (exists && !inUse) {
        delete(name);
      }
    } catch (ApiException e) {
      LOG.warn("Could not delete ConfigMap {}: HTTP {} {}", name, e.getCode(), e.getMessage());
    }
  }

  /** Deletes the ConfigMap; one already gone is fine. */
  void delete(String name) throws ApiException {
    K8sCalls.deleteIfExists(
        () -> coreApi.get().deleteNamespacedConfigMap(name, namespace).execute());
  }

  private boolean exists(String name) throws ApiException {
    boolean exists = true;
    try {
      coreApi.get().readNamespacedConfigMap(name, namespace).execute();
    } catch (ApiException e) {
      if (e.getCode() != K8sCalls.HTTP_NOT_FOUND) {
        throw e;
      }
      exists = false;
    }
    return exists;
  }

  private boolean isRead(String name, String pipelineLabel) throws ApiException {
    boolean inUse = true;
    try {
      inUse = anyReads(ownKind.unfinished(pipelineLabel), name);
    } catch (IOException e) {
      LOG.warn("Could not read the runs using ConfigMap {}: {}", name, e.getMessage());
    }
    return inUse || isReadByTheOtherKind(name, pipelineLabel);
  }

  private boolean isReadByTheOtherKind(String name, String pipelineLabel) {
    boolean inUse = true;
    try {
      inUse = anyReads(otherKind.unfinishedIfServed(pipelineLabel), name);
    } catch (ApiException | IOException e) {
      LOG.warn("Could not read the runs using ConfigMap {}: {}", name, e.getMessage());
    }
    return inUse;
  }

  /** Whether any env var in a run's spec is read from the named ConfigMap. */
  private static boolean anyReads(List<JsonNode> runs, String name) {
    return runs.stream()
        .flatMap(run -> run.path("spec").findValues(CONFIG_MAP_KEY_REF).stream())
        .anyMatch(reference -> name.equals(reference.path("name").asText()));
  }
}
