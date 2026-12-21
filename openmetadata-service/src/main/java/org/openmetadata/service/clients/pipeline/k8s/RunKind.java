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
import io.kubernetes.client.openapi.models.V1OwnerReference;
import java.util.Map;
import java.util.function.BiFunction;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;

/**
 * The object a one-off run is: a Job, or an OMJob when the operator is used. The client picks one
 * kind when it is built; {@link RunLauncher} starts a run of either the same way. The objects are
 * built by the client's builders, which each kind is given.
 */
interface RunKind<R> {

  R ingestionRun(IngestionPipeline pipeline, String runId);

  R applicationRun(App application, String runId);

  String name(R run);

  Map<String, String> labels(R run);

  /** Creates {@code run}; a create that finds it written, or gets no answer, reads it back. */
  RunHandle create(R run) throws ApiException;

  /** Deletes the run named {@code name} and its pods in the background; one already gone is fine. */
  void delete(String name) throws ApiException;

  /** The owner reference that makes {@code run} own an object, which Kubernetes deletes with it. */
  V1OwnerReference ownerOf(RunHandle run);

  /** A run that exists: its name and the uid the API server gave it. */
  record RunHandle(String name, String uid) {}

  /** The client's builders of one kind's runs, keyed by what the run is for. */
  record Builders<R>(
      BiFunction<IngestionPipeline, String, R> ingestion, BiFunction<App, String, R> application) {}
}
