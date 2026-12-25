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

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait;

import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.getResultFromBoolean;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.flowable.engine.delegate.DelegateExecution;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitingStep.Pass;

/**
 * The variables of one run of a waiting node, kept on the node's subprocess: they end with the
 * node however it ends, and a workflow that comes back to the node starts it afresh. The loop's
 * timer and flows read {@link #WAITING} and {@link #INTERVAL} by name.
 */
public final class NodeRun {
  static final String WAITING = "waiting";
  static final String INTERVAL = "waitInterval";
  private static final String DEADLINE = "waitDeadline";
  private static final String STARTED_AT = "runStartedAt";
  private static final String PIPELINE = "ingestionPipeline";
  private static final String PIPELINE_RUN = "ingestionPipelineRun";
  private static final String RETRY_ATTEMPT = "retryAttempt";
  private static final String RETRY_ENTITIES = "retryEntities";
  private static final String SETTLED = "settled";

  private final DelegateExecution node;
  private final String namespace;
  private final WorkflowVariableHandler variables;

  private NodeRun(DelegateExecution node, String namespace, WorkflowVariableHandler variables) {
    this.node = node;
    this.namespace = namespace;
    this.variables = variables;
  }

  /** The run of the node whose step {@code step} is executing. */
  public static NodeRun of(DelegateExecution step) {
    WorkflowVariableHandler variables = new WorkflowVariableHandler(step);
    return new NodeRun(step.getParent(), variables.getNodeNamespace(), variables);
  }

  /** The workflow's variables, for what the node reads and writes beyond its own run. */
  public WorkflowVariableHandler variables() {
    return variables;
  }

  /**
   * The key a call to another system carries, so a pass Flowable runs twice (a crash after the
   * call, before the commit) is recognised: the id of this run of the node, which a replayed pass
   * shares and a later run of the node does not. Hashed, as runners name a job after its first
   * characters and those of the engine's time-based ids repeat every seven minutes.
   */
  public String idempotencyKey() {
    return UUID.nameUUIDFromBytes(node.getId().getBytes(StandardCharsets.UTF_8)).toString();
  }

  /**
   * The run of an ingestion pipeline: the pipeline's name and the id the run reports under, null
   * from a runner that gives none.
   */
  public record IngestionRun(String pipeline, String id) {}

  /** The ingestion run the node started, kept for the passes that check it. */
  public Optional<IngestionRun> ingestionRun() {
    return Optional.ofNullable((String) get(PIPELINE))
        .map(pipeline -> new IngestionRun(pipeline, (String) get(PIPELINE_RUN)));
  }

  public void ingestionRun(IngestionRun started) {
    set(PIPELINE, started.pipeline());
    set(PIPELINE_RUN, started.id());
  }

  /** How many times the node has written again what it failed: 0 on its first pass. */
  public int retryAttempt() {
    return Optional.ofNullable((Integer) get(RETRY_ATTEMPT)).orElse(0);
  }

  /** The entity links the last pass failed, which this pass writes again. */
  public List<String> retryEntities() {
    return Optional.ofNullable((String) get(RETRY_ENTITIES))
        .map(json -> JsonUtils.readObjects(json, String.class))
        .orElse(List.of());
  }

  /** What earlier passes settled, as the JSON the node wrote, if a pass wrote again. */
  public Optional<String> settled() {
    return Optional.ofNullable((String) get(SETTLED));
  }

  /** Leaves the next pass the entities to write again and what earlier passes settled. */
  public void retry(int attempt, List<String> entityLinks, String settledJson) {
    set(RETRY_ATTEMPT, attempt);
    set(RETRY_ENTITIES, JsonUtils.pojoToJson(entityLinks));
    set(SETTLED, settledJson);
  }

  Optional<Long> deadline() {
    return Optional.ofNullable((Long) get(DEADLINE));
  }

  void deadline(long epochMillis) {
    set(DEADLINE, epochMillis);
  }

  Optional<Long> startedAt() {
    return Optional.ofNullable((Long) get(STARTED_AT));
  }

  void startedAt(long epochMillis) {
    set(STARTED_AT, epochMillis);
  }

  /** The wait before the pass that ran last, if it waited. */
  Optional<Duration> interval() {
    return Optional.ofNullable((String) get(INTERVAL)).map(Duration::parse);
  }

  /** Keeps what a pass decided: the wait before the next pass, or the node's result. */
  void record(Pass pass) {
    set(WAITING, pass instanceof Pass.Wait);
    switch (pass) {
      case Pass.Wait wait -> set(INTERVAL, wait.interval().toString());
      case Pass.Done done -> {
        variables.setNodeVariable(RESULT_VARIABLE, getResultFromBoolean(done.succeeded()));
        variables.setFailure(!done.succeeded());
      }
    }
  }

  private Object get(String name) {
    return node.getVariableLocal(getNamespacedVariableName(namespace, name));
  }

  private void set(String name, Object value) {
    node.setVariableLocal(getNamespacedVariableName(namespace, name), value);
  }
}
