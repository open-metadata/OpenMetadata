/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink;

import static org.openmetadata.service.governance.workflows.Workflow.ENTITY_LIST_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.FAILURE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowHandler.getProcessDefinitionKeyFromId;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowStopRequests;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink.SubBatchPrefetcher.FetchedSubBatch;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.NodeRun;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.wait.WaitingStep;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.secrets.WorkflowSinkSecrets;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;

/**
 * Flowable delegate that executes sink operations within a workflow.
 *
 * <p>This delegate supports two modes:
 *
 * <ul>
 *   <li><b>Single entity mode:</b> Processes one entity at a time (event-based workflows)
 *   <li><b>Batch mode:</b> Processes all entities in the batch at once (periodic batch workflows
 *       with batchMode=true in sink config). A provider without batch support writes them one by
 *       one, sub-batch by sub-batch.
 * </ul>
 *
 * <p>When batchMode is enabled in the sink config, the trigger automatically configures single
 * execution mode (cardinality=1), ensuring only one workflow instance processes the entire batch.
 *
 * <p>The entities a pass fails are written again in a later pass, after a timer, as often as the
 * provider's {@link SinkProvider#retryPolicy} allows. The node's outputs are set by the last pass.
 */
@Slf4j
public class SinkTaskDelegate extends WaitingStep {

  /** Sub-batches in a row that may write nothing before the remaining ones are skipped. */
  static final int MAX_CONSECUTIVE_FAILED_SUB_BATCHES = 3;

  /** Why the sub-batches left are not written once an administrator asked the run to stop. */
  static final String STOP_REQUESTED_REASON = "the workflow instance was terminated by an admin";

  /** Loads one entity of a batch from its entity link, on the prefetch thread; replaced in tests. */
  Function<String, EntityInterface<?>> entityLoader = SinkTaskDelegate::loadEntity;

  /** Whether the WorkflowInstance of a business key was asked to stop; replaced in tests. */
  Predicate<String> isStopRequested = WorkflowStopRequests::isStopRequested;

  private Expression sinkTypeExpr;
  private Expression sinkConfigExpr;
  private Expression syncModeExpr;
  private Expression outputFormatExpr;
  private Expression hierarchyConfigExpr;
  private Expression entityFilterExpr;
  private Expression batchModeExpr;
  private Expression timeoutSecondsExpr;
  private Expression inputNamespaceMapExpr;
  private Expression failureHandledByBranchExpr;

  /**
   * One pass of the sink: writes the batch, or the entities the last pass failed, then either waits
   * to write the ones it failed again, while the provider's retry policy allows, or ends the node.
   */
  @Override
  protected Pass pass(DelegateExecution execution, NodeRun nodeRun) {
    WorkflowVariableHandler varHandler = nodeRun.variables();
    SinkProvider sinkProvider = null;

    try {
      String sinkType = (String) sinkTypeExpr.getValue(execution);
      // The deployed sink config carries its secrets encrypted; the provider gets the plaintext.
      Object sinkConfig =
          WorkflowSinkSecrets.decrypt(
              JsonUtils.readOrConvertValue(sinkConfigExpr.getValue(execution), Object.class));
      String syncMode = (String) syncModeExpr.getValue(execution);
      String outputFormat = (String) outputFormatExpr.getValue(execution);
      Object hierarchyConfig =
          JsonUtils.readOrConvertValue(hierarchyConfigExpr.getValue(execution), Object.class);
      Object entityFilter =
          JsonUtils.readOrConvertValue(entityFilterExpr.getValue(execution), Object.class);
      boolean batchMode = Boolean.parseBoolean((String) batchModeExpr.getValue(execution));
      int timeoutSeconds =
          timeoutSecondsExpr != null
              ? Integer.parseInt((String) timeoutSecondsExpr.getValue(execution))
              : 300; // Default 5 minutes

      InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);

      // Check if we have an entity list for batch processing
      String entityListNamespace = inputNamespaces.namespaceFor(ENTITY_LIST_VARIABLE);
      List<String> entityList = null;
      if (entityListNamespace != null) {
        Object entityListObj =
            varHandler.getNamespacedVariable(entityListNamespace, ENTITY_LIST_VARIABLE);
        if (entityListObj instanceof List) {
          entityList = (List<String>) entityListObj;
        }
      }

      // Get the sink provider from registry
      sinkProvider =
          SinkProviderRegistry.getInstance()
              .create(sinkType, sinkConfig)
              .orElseThrow(
                  () ->
                      new IllegalArgumentException(
                          "No sink provider registered for type: " + sinkType));

      // Validate the configuration
      sinkProvider.validate(sinkConfig);

      // Build sink context
      SinkContext context =
          SinkContext.builder()
              .sinkConfig(sinkConfig)
              .syncMode(syncMode)
              .outputFormat(outputFormat)
              .hierarchyConfig(hierarchyConfig)
              .entityFilter(entityFilter)
              .batchMode(batchMode)
              .timeoutSeconds(timeoutSeconds)
              .workflowExecutionId(execution.getProcessInstanceId())
              .workflowName(getProcessDefinitionKeyFromId(execution.getProcessDefinitionId()))
              .idempotencyKey(nodeRun.idempotencyKey())
              .build();

      UnitOfWork.noteOutsideCall("sink");
      SinkRun run;
      boolean batch = batchMode && entityList != null;
      if (batch) {
        // Batch mode: process all entities at once (single workflow instance)
        String businessKey = execution.getProcessInstanceBusinessKey();
        List<String> entityLinks =
            nodeRun.retryAttempt() > 0 ? nodeRun.retryEntities() : entityList;
        run =
            executeBatchMode(
                context, sinkProvider, entityLinks, () -> isStopRequested.test(businessKey));
      } else {
        // Single entity mode: process one entity
        run = executeSingleEntityMode(context, sinkProvider, inputNamespaces, varHandler);
      }
      SinkOutcome outcome =
          SinkOutcome.of(
              run,
              nodeRun.retryAttempt(),
              nodeRun.settled().orElse(null),
              sinkProvider.retryPolicy(),
              !isFailureHandledByBranch(execution));
      LOG.info(
          "[{}] Sink pass: {}, batchMode={}", context.getWorkflowName(), outcome.describe(), batch);
      return outcome.applyTo(nodeRun);
    } finally {
      if (sinkProvider != null) {
        try {
          sinkProvider.close();
        } catch (Exception e) {
          LOG.warn("Error closing sink provider", e);
        }
      }
    }
  }

  /**
   * What a pass decided, applied to the node run as one value: wait and write again the entities
   * it failed, or publish the node's outputs and end it.
   */
  sealed interface SinkOutcome {
    Pass applyTo(NodeRun nodeRun);

    String describe();

    /**
     * A failed pass is written again while retries remain, unless an administrator stopped it or a
     * failure names no entity to write again. {@code settled} is what earlier passes settled.
     */
    static SinkOutcome of(
        SinkRun run,
        int attempt,
        String settled,
        SinkProvider.RetryPolicy retryPolicy,
        boolean raisesFailure) {
      boolean retry =
          attempt < retryPolicy.maxRetries()
              && !run.stopRequested()
              && !run.failedLinks().isEmpty()
              && run.failedLinks().size() == run.result().getFailedCount();
      SinkOutcome outcome;
      if (retry) {
        outcome =
            new Retry(
                attempt + 1,
                run.failedLinks(),
                total(settled, SinkResultSummary.from(run.result()).settled()),
                retryPolicy.delayBefore(attempt));
      } else {
        SinkResult result = total(settled, run.result());
        outcome = new Publish(result, raisesFailure && !run.stopRequested() && !result.isSuccess());
      }
      return outcome;
    }

    /** The node's result so far: what earlier passes settled, if any, plus this pass. */
    private static SinkResult total(String settled, SinkResult pass) {
      SinkResult total = pass;
      if (settled != null) {
        SinkResultTotals totals = new SinkResultTotals();
        totals.add(JsonUtils.readValue(settled, SinkResultSummary.class).settled());
        totals.add(pass);
        total = totals.toResult();
      }
      return total;
    }
  }

  /** Waits {@code delay}, then writes {@code failedLinks} again as pass {@code attempt}. */
  record Retry(int attempt, List<String> failedLinks, SinkResult settledSoFar, Duration delay)
      implements SinkOutcome {
    @Override
    public Pass applyTo(NodeRun nodeRun) {
      nodeRun.retry(
          attempt, failedLinks, JsonUtils.pojoToJson(SinkResultSummary.from(settledSoFar)));
      return new Pass.Wait(delay);
    }

    @Override
    public String describe() {
      return "writes %d failed entities again after %s".formatted(failedLinks.size(), delay);
    }
  }

  /**
   * Sets the node's outputs and ends it. {@code raisesFailure} persists the failure for the trigger
   * process, which owns the WorkflowInstance and reads it back through the call activity's output
   * mapping; the transient failure flag the node's result sets does not outlive this transaction.
   * A failure the workflow routes to its own branch is not raised, nor is a stop an administrator
   * asked for: the WorkflowInstance records that one itself.
   */
  record Publish(SinkResult result, boolean raisesFailure) implements SinkOutcome {
    @Override
    public Pass applyTo(NodeRun nodeRun) {
      WorkflowVariableHandler varHandler = nodeRun.variables();
      varHandler.setNodeVariable(
          "syncResult", JsonUtils.pojoToJson(SinkResultSummary.from(result)));
      varHandler.setNodeVariable("syncedCount", result.getSyncedCount());
      varHandler.setNodeVariable("failedCount", result.getFailedCount());
      varHandler.setNodeVariable("skippedCount", result.getSkippedCount());
      if (raisesFailure) {
        varHandler.setGlobalVariable(FAILURE_VARIABLE, true);
      }
      // A stopped run reports failure as well: an edge leaves on the result value it names, and
      // Flowable fails a node whose conditional edges match none.
      return new Pass.Done(result.isSuccess());
    }

    @Override
    public String describe() {
      return "completed: synced=%d, failed=%d, skipped=%d, success=%s"
          .formatted(
              result.getSyncedCount(),
              result.getFailedCount(),
              result.getSkippedCount(),
              result.isSuccess());
    }
  }

  private boolean isFailureHandledByBranch(DelegateExecution execution) {
    // Processes deployed before this field existed do not carry it; they keep raising the flag.
    return failureHandledByBranchExpr != null
        && Boolean.parseBoolean((String) failureHandledByBranchExpr.getValue(execution));
  }

  /**
   * Execute sink in batch mode - process entities in sub-batches to prevent OOM.
   *
   * <p>Each sub-batch holds as many entities as {@link SinkProvider#nextBatchSize} asks for. The
   * next sub-batch is fetched by a small pool while the current one is written, so at most two
   * sub-batches are in memory at once. No new sub-batch is written after {@link
   * #MAX_CONSECUTIVE_FAILED_SUB_BATCHES} sub-batches in a row failed every entity; the entities
   * left, fetched or not, are reported as failed. The same happens, checked before each sub-batch,
   * once an administrator asked the workflow instance to stop. {@link SinkProvider#finishBatch}
   * runs last, whatever was skipped, so a provider can write what it held back. A provider without
   * batch support writes each entity of a sub-batch through {@link SinkProvider#write}.
   */
  private SinkRun executeBatchMode(
      SinkContext context,
      SinkProvider sinkProvider,
      List<String> entityLinks,
      BooleanSupplier isStopRequested) {

    LOG.info(
        "[{}] Executing batch sink for {} entities", context.getWorkflowName(), entityLinks.size());

    BatchProgress progress = new BatchProgress(context.getWorkflowName(), isStopRequested);
    SubBatchCursor cursor = new SubBatchCursor(entityLinks);
    try (SubBatchPrefetcher prefetcher =
        new SubBatchPrefetcher(context.getWorkflowName(), entityLoader)) {
      prefetchNext(prefetcher, cursor, sinkProvider);
      while (prefetcher.hasPending()) {
        FetchedSubBatch current = prefetcher.take();
        if (progress.shouldStop()) {
          progress.skip(current.entityLinks());
        } else {
          prefetchNext(prefetcher, cursor, sinkProvider);
          progress.record(writeSubBatch(context, sinkProvider, current));
        }
      }
    }
    if (cursor.hasNext()) {
      progress.skip(cursor.remaining());
    }
    progress.record(finishBatch(context, sinkProvider));
    return new SinkRun(progress.toResult(), progress.wasStopRequested(), progress.failedLinks);
  }

  private static SubBatchOutcome finishBatch(SinkContext context, SinkProvider sinkProvider) {
    SinkResult finished = sinkProvider.finishBatch(context);
    boolean writeFailed = !finished.isSuccess() && finished.getSyncedCount() == 0;
    return new SubBatchOutcome(finished, List.of(), writeFailed, List.of());
  }

  private static void prefetchNext(
      SubBatchPrefetcher prefetcher, SubBatchCursor cursor, SinkProvider sinkProvider) {
    if (cursor.hasNext()) {
      prefetcher.prefetch(cursor.next(sinkProvider.nextBatchSize()));
    }
  }

  private SubBatchOutcome writeSubBatch(
      SinkContext context, SinkProvider sinkProvider, FetchedSubBatch subBatch) {
    List<EntityInterface<?>> entities = subBatch.entities();
    LOG.debug(
        "[{}] Processing sub-batch of {} entities", context.getWorkflowName(), entities.size());
    SinkResult written =
        entities.isEmpty()
            ? SinkResult.builder().success(true).build()
            : writeEntities(context, sinkProvider, entities);
    // A sub-batch whose every entity failed to load reached no provider, yet failed as a whole.
    boolean writeFailed =
        entities.isEmpty()
            ? !subBatch.fetchErrors().isEmpty()
            : madeNoProgress(written, entities.size());
    return new SubBatchOutcome(
        written, subBatch.fetchErrors(), writeFailed, failedLinks(subBatch, written));
  }

  /** Links of the sub-batch's entities that failed to load, or that the provider failed. */
  private static List<String> failedLinks(FetchedSubBatch subBatch, SinkResult written) {
    List<String> failed = new ArrayList<>(namedIn(subBatch.fetchErrors())); // named by link
    Set<String> notWritten = namedIn(written.getErrors());
    for (int i = 0; i < subBatch.entities().size(); i++) {
      if (notWritten.contains(subBatch.entities().get(i).getFullyQualifiedName())) {
        failed.add(subBatch.loadedLinks().get(i));
      }
    }
    return failed;
  }

  private static Set<String> namedIn(List<SinkResult.SinkError> errors) {
    return Optional.ofNullable(errors).orElse(List.of()).stream()
        .map(SinkResult.SinkError::getEntityFqn)
        .collect(Collectors.toSet());
  }

  private static SinkResult writeEntities(
      SinkContext context, SinkProvider sinkProvider, List<EntityInterface<?>> entities) {
    return sinkProvider.supportsBatch()
        ? write(context, entities, () -> sinkProvider.writeBatch(context, entities))
        : writeEachEntity(context, sinkProvider, entities);
  }

  /** One sub-batch's result, adding up the provider's single-entity writes. */
  private static SinkResult writeEachEntity(
      SinkContext context, SinkProvider sinkProvider, List<EntityInterface<?>> entities) {
    SinkResultTotals totals = SinkResultTotals.ofSubBatch();
    entities.forEach(entity -> totals.add(writeOne(context, sinkProvider, entity)));
    return totals.toResult();
  }

  private static SinkResult writeOne(
      SinkContext context, SinkProvider sinkProvider, EntityInterface<?> entity) {
    return write(context, List.of(entity), () -> sinkProvider.write(context, entity));
  }

  /**
   * What {@code call} wrote of {@code entities}. A write that throws, such as an endpoint that did
   * not answer, fails its entities only: the rest of the batch goes on, and the provider's retry
   * policy decides whether they are written again.
   */
  private static SinkResult write(
      SinkContext context, List<EntityInterface<?>> entities, Supplier<SinkResult> call) {
    SinkResult written;
    try {
      written = call.get();
    } catch (RuntimeException e) {
      LOG.warn(
          "[{}] Sink write of {} entities failed", context.getWorkflowName(), entities.size(), e);
      SinkResultTotals failed = SinkResultTotals.ofSubBatch();
      failed.addFailures(
          entities.stream()
              .map(
                  entity ->
                      SinkResult.SinkError.builder()
                          .entityFqn(entity.getFullyQualifiedName())
                          .errorMessage(e.getMessage())
                          .build())
              .toList());
      written = failed.toResult();
    }
    return written;
  }

  /**
   * Whether a sub-batch failed every entity it was given. A provider that holds entities back for
   * {@link SinkProvider#finishBatch} reports them neither synced nor failed, so a sub-batch with
   * any entity synced or held back made progress even when {@code success} is false.
   */
  private static boolean madeNoProgress(SinkResult written, int entityCount) {
    return !written.isSuccess()
        && written.getSyncedCount() == 0
        && written.getFailedCount() >= entityCount;
  }

  private static EntityInterface<?> loadEntity(String entityLinkStr) {
    MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(entityLinkStr);
    String fields =
        String.join(",", ReindexingUtil.getSearchIndexFields(entityLink.getEntityType()));
    return Entity.getEntity(entityLink, fields, Include.ALL);
  }

  /** Hands out consecutive slices of the batch's entity links. */
  private static final class SubBatchCursor {
    private final List<String> entityLinks;
    private int position;

    SubBatchCursor(List<String> entityLinks) {
      this.entityLinks = entityLinks;
    }

    boolean hasNext() {
      return position < entityLinks.size();
    }

    List<String> next(int requestedSize) {
      int end = (int) Math.min((long) position + Math.max(1, requestedSize), entityLinks.size());
      List<String> slice = entityLinks.subList(position, end);
      position = end;
      return slice;
    }

    List<String> remaining() {
      return entityLinks.subList(position, entityLinks.size());
    }
  }

  /**
   * Result of a sink pass; {@code stopRequested} means an administrator stopped it part-way, and
   * {@code failedLinks} are the entities it did not sync.
   */
  record SinkRun(SinkResult result, boolean stopRequested, List<String> failedLinks) {}

  /**
   * Result of one sub-batch; {@code writeFailed} means none of its entities was synced: the provider
   * failed all of them, or none could be loaded.
   */
  private record SubBatchOutcome(
      SinkResult written,
      List<SinkResult.SinkError> fetchErrors,
      boolean writeFailed,
      List<String> failedLinks) {}

  /**
   * Running totals for a batch execution, see {@link SinkResultTotals}, and whether it should stop
   * writing sub-batches.
   */
  private static final class BatchProgress {
    private final String workflowName;
    private final BooleanSupplier isStopRequested;
    private final SinkResultTotals totals = new SinkResultTotals();
    private final List<String> failedLinks = new ArrayList<>();
    private int consecutiveFailedSubBatches;
    private String stopReason;

    BatchProgress(String workflowName, BooleanSupplier isStopRequested) {
      this.workflowName = workflowName;
      this.isStopRequested = isStopRequested;
    }

    void record(SubBatchOutcome outcome) {
      totals.add(outcome.written());
      totals.addFailures(outcome.fetchErrors());
      failedLinks.addAll(outcome.failedLinks());
      consecutiveFailedSubBatches = outcome.writeFailed() ? consecutiveFailedSubBatches + 1 : 0;
    }

    boolean shouldStop() {
      if (stopReason == null) {
        stopReason = currentStopReason();
        if (stopReason != null) {
          LOG.warn("[{}] Sink stops starting new sub-batches: {}", workflowName, stopReason);
        }
      }
      return stopReason != null;
    }

    private String currentStopReason() {
      return consecutiveFailedSubBatches >= MAX_CONSECUTIVE_FAILED_SUB_BATCHES
          ? "%d consecutive sub-batches failed".formatted(consecutiveFailedSubBatches)
          : stopRequestedReason();
    }

    private String stopRequestedReason() {
      return isStopRequested.getAsBoolean() ? STOP_REQUESTED_REASON : null;
    }

    boolean wasStopRequested() {
      return STOP_REQUESTED_REASON.equals(stopReason);
    }

    void skip(List<String> subBatch) {
      failedLinks.addAll(subBatch);
      String message = "Not synced: %s".formatted(stopReason);
      totals.addFailures(
          subBatch.stream()
              .map(
                  entityLink ->
                      SinkResult.SinkError.builder()
                          .entityFqn(entityLink)
                          .errorMessage(message)
                          .build())
              .toList());
    }

    SinkResult toResult() {
      return totals.toResult();
    }
  }

  /** Execute sink in single entity mode - process one entity at a time. */
  private SinkRun executeSingleEntityMode(
      SinkContext context,
      SinkProvider sinkProvider,
      InputNamespaces inputNamespaces,
      WorkflowVariableHandler varHandler) {

    // Get entity from workflow context
    String relatedEntityNamespace = inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE);
    String relatedEntityValue =
        (String) varHandler.getNamespacedVariable(relatedEntityNamespace, RELATED_ENTITY_VARIABLE);

    MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(relatedEntityValue);
    String fields =
        String.join(",", ReindexingUtil.getSearchIndexFields(entityLink.getEntityType()));
    EntityInterface<?> entity = Entity.getEntity(entityLink, fields, Include.ALL);

    LOG.info(
        "[{}] Executing single entity sink for: {}",
        context.getWorkflowName(),
        entity.getFullyQualifiedName());

    SinkResult result = writeOne(context, sinkProvider, entity);
    return new SinkRun(result, false, result.isSuccess() ? List.of() : List.of(relatedEntityValue));
  }
}
