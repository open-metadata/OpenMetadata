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
import io.kubernetes.client.openapi.models.V1OwnerReference;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;

/**
 * The objects a pipeline runs as: one-off runs are Jobs and the schedule a CronJob, or OMJobs and a
 * CronOMJob when the operator is used. The client picks one kind when it is built and goes through
 * it to start, schedule, list, kill and delete runs; {@link RunLauncher} starts a run of either the
 * same way. The objects are built by the client's builders, which each kind is given.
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

  /** The name of the scheduled object of the pipeline named {@code pipelineName}. */
  String scheduleName(String pipelineName);

  /**
   * Creates the pipeline's scheduled object, or replaces the one there.
   *
   * @return the name of the object it created; empty when it replaced one
   */
  Optional<String> schedule(IngestionPipeline pipeline) throws ApiException;

  /** Deletes the scheduled object named {@code scheduleName}; one already gone is fine. */
  void unschedule(String scheduleName) throws ApiException;

  /**
   * Suspends the scheduled object named {@code scheduleName} if it starts runs, or resumes it.
   *
   * @return whether it starts runs now
   */
  boolean toggleSchedule(String scheduleName) throws ApiException;

  /** The names of the runs matching {@code labelSelector}, for the pipeline's deletion. */
  List<String> runs(String labelSelector) throws ApiException;

  /**
   * The runs matching {@code labelSelector} that have not finished, as the API returns them: a
   * kill stops these, and the earlier release ConfigMap stays while one of them reads it. A run
   * whose pod has not started yet, or that waits between retries, has not finished.
   */
  List<JsonNode> unfinished(String labelSelector) throws ApiException;

  /**
   * {@link #unfinished}, for runs of a kind this server does not start: a cluster may not serve
   * that kind at all. Only the ConfigMap cleanup asks this; a kill asks {@link #unfinished}.
   */
  default List<JsonNode> unfinishedIfServed(String labelSelector) throws ApiException {
    return unfinished(labelSelector);
  }

  /** The name of a run as the API returns it; empty when it has none. */
  static String nameOf(JsonNode run) {
    return run.path("metadata").path("name").asText("");
  }

  /** A run that exists: its name and the uid the API server gave it. */
  record RunHandle(String name, String uid) {}

  /** The client's builders of one kind's runs, keyed by what the run is for, and its schedule. */
  record Builders<R, S>(
      BiFunction<IngestionPipeline, String, R> ingestion,
      BiFunction<App, String, R> application,
      Function<IngestionPipeline, S> schedule) {}
}
