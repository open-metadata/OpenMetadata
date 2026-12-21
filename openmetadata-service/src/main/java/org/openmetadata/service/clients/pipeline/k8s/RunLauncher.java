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
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.sdk.exception.PipelineServiceClientException;
import org.openmetadata.service.clients.pipeline.k8s.RunKind.RunHandle;

/**
 * Starts a one-off run of any {@link RunKind} in three steps: its config Secret, owned by nothing
 * yet; the run, whose pods find the Secret there from their first start; and the run adopting the
 * Secret, so Kubernetes deletes it with the run. A step that fails deletes what the run has so far.
 * A server that stops between the steps leaves an unowned Secret, which {@link RunSecrets#sweep}
 * deletes.
 */
@Slf4j
final class RunLauncher {
  private final RunSecrets secrets;

  RunLauncher(RunSecrets secrets) {
    this.secrets = secrets;
  }

  <R> void start(RunKind<R> kind, R run, String config) throws ApiException {
    String name = kind.name(run);
    secrets.createUnowned(name, kind.labels(run), config);
    RunHandle created = step(name, () -> kind.create(run), () -> secrets.delete(name));
    step(
        name,
        () -> secrets.adopt(name, kind.ownerOf(created)),
        () -> kind.delete(name),
        () -> secrets.delete(name));
  }

  private static <T> T step(String runName, K8sCalls.Call<T> step, K8sCalls.Action... cleanup)
      throws ApiException {
    try {
      return step.execute();
    } catch (ApiException | PipelineServiceClientException e) {
      for (K8sCalls.Action delete : cleanup) {
        deleteAfterFailedStart(runName, delete);
      }
      throw e;
    }
  }

  private static void deleteAfterFailedStart(String runName, K8sCalls.Action delete) {
    try {
      delete.run();
    } catch (ApiException e) {
      LOG.warn(
          "Could not clean up run {} after it failed to start: HTTP {} {}",
          runName,
          e.getCode(),
          e.getMessage());
    }
  }
}
