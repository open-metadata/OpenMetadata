package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl;

import static org.openmetadata.service.governance.workflows.BatchExecutionPlan.FALSE_OUTCOME;
import static org.openmetadata.service.governance.workflows.BatchExecutionPlan.TRUE_OUTCOME;
import static org.openmetadata.service.governance.workflows.Workflow.ENTITY_LIST_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.EXCEPTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.FAILURE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RESULT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.WORKFLOW_RUNTIME_EXCEPTION;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.openmetadata.service.governance.workflows.BatchExecutionPlan;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;

/**
 * The entities a node handles in a workflow that runs once per batch, see {@link
 * BatchExecutionPlan}. The batch is the list of entity links the node reads from {@code
 * entityList}, in the namespace its input namespace map names and {@code global} by default. A
 * condition writes back the entities that take its continuing branch, and an action the entities
 * it applied to, so every node after them handles exactly those.
 *
 * <p>An entity a node fails on leaves the batch, as it would leave a per-entity run at the error end
 * event, and the rest of the batch goes on. The failure is recorded the way the sink records one:
 * a bounded summary in {@code global_exception} and {@code global_failure} set, which marks the
 * WorkflowInstance failed. On the trunk, an action that fails on every entity of the batch raises
 * the node's runtime error, as it does for one entity; on a branch it leaves the branch empty
 * instead, so the other branch's entities still go on.
 */
@Slf4j
public final class BatchEntities {
  /** Failed entities named in the recorded summary; the rest are counted. */
  static final int MAX_REPORTED_FAILURES = 20;

  private static final int MAX_FAILURE_MESSAGE_LENGTH = 300;

  private BatchEntities() {}

  /**
   * The batch fields Flowable injects into a node's delegate, see {@link BatchExecutionPlan}:
   * whether it handles the whole batch, the outcome a condition continues on, the branch it reads
   * its batch from, and the prefix a splitting condition writes its branches under. A field the
   * deployed BPMN does not carry is null.
   */
  public record BatchFields(
      Expression execution, Expression continuingOutcome, Expression source, Expression branches) {
    static BatchFields action(Expression execution, Expression source) {
      return new BatchFields(execution, null, source, null);
    }
  }

  /**
   * The execution a node runs in, the variables and namespaces it reads its entities from, and the
   * batch fields of its delegate.
   */
  public record NodeExecution(
      BatchFields fields,
      DelegateExecution execution,
      WorkflowVariableHandler varHandler,
      InputNamespaces namespaces) {
    public String nodeName() {
      return execution.getCurrentActivityId();
    }

    /**
     * The namespace of the entity list the node reads and narrows: the branch it is on, see {@link
     * BatchExecutionPlan#branchNamespace}, or its input namespace on the trunk.
     */
    public String batchNamespace() {
      String source = valueOf(fields.source());
      return StringUtils.isBlank(source) ? namespaceOf(namespaces) : source;
    }

    /** Whether the node is on a branch a splitting condition opened, not on the trunk. */
    public boolean isOnBranch() {
      return !StringUtils.isBlank(valueOf(fields.source()));
    }

    public boolean isBatch() {
      return Boolean.parseBoolean(valueOf(fields.execution()));
    }

    public String continuingOutcome() {
      return valueOf(fields.continuingOutcome());
    }

    public String branchPrefix() {
      return valueOf(fields.branches());
    }

    private String valueOf(Expression field) {
      return field != null ? (String) field.getValue(execution) : null;
    }
  }

  /**
   * Runs an action node: applies {@code action} to every entity of the batch and records the
   * outcome, see {@link ActionOutcome#record}, or runs {@code relatedEntityAction} when the node
   * handles {@code relatedEntity} alone.
   */
  static void applyAction(
      NodeExecution node, Consumer<String> action, Runnable relatedEntityAction) {
    applyActionToBatch(node, entityLinks -> action, relatedEntityAction);
  }

  /**
   * {@link #applyAction} with an action prepared once for the whole batch, before any entity is
   * handled: {@code prepare} receives the batch's entity links, so it can read what every entity
   * needs in one go, and returns the action for one entity.
   */
  static void applyActionToBatch(
      NodeExecution node,
      Function<List<String>, Consumer<String>> prepare,
      Runnable relatedEntityAction) {
    Optional<List<String>> batch = read(node);
    if (batch.isPresent()) {
      apply(node.nodeName(), batch.get(), prepare.apply(batch.get()))
          .record(node.varHandler(), node.batchNamespace(), batch.get(), node.isOnBranch());
    } else {
      relatedEntityAction.run();
    }
  }

  /**
   * Runs a condition node: evaluates {@code condition} for every entity of the batch and records
   * the outcome, or evaluates {@code relatedEntityCondition} when the node handles {@code
   * relatedEntity} alone. Either result becomes the node's {@code result} variable.
   */
  static void evaluateCondition(
      NodeExecution node, Predicate<String> condition, BooleanSupplier relatedEntityCondition) {
    evaluateConditionOnBatch(node, entityLinks -> condition, relatedEntityCondition);
  }

  /**
   * {@link #evaluateCondition} with a condition prepared once for the whole batch, before any
   * entity is evaluated: {@code prepare} receives the batch's entity links, so it can read what
   * every entity needs in one go, and returns the condition for one entity.
   */
  static void evaluateConditionOnBatch(
      NodeExecution node,
      Function<List<String>, Predicate<String>> prepare,
      BooleanSupplier relatedEntityCondition) {
    boolean result =
        read(node)
            .map(entityLinks -> evaluateBatch(node, entityLinks, prepare.apply(entityLinks)))
            .orElseGet(relatedEntityCondition::getAsBoolean);
    node.varHandler().setNodeVariable(RESULT_VARIABLE, result);
  }

  /**
   * A condition with a branch prefix splits the batch into both outcomes, see {@link #split}; any
   * other narrows it to its continuing outcome, see {@link #evaluate}.
   */
  private static boolean evaluateBatch(
      NodeExecution node, List<String> entityLinks, Predicate<String> condition) {
    String branchPrefix = node.branchPrefix();
    return StringUtils.isBlank(branchPrefix)
        ? narrowBatch(node, entityLinks, condition)
        : split(node.nodeName(), branchPrefix, entityLinks, condition).record(node.varHandler());
  }

  /**
   * Evaluates a boolean condition for every entity of the batch and splits the entities by their
   * value into the {@code true} and {@code false} branches; an entity the condition failed on is
   * recorded and goes to neither.
   */
  static BranchOutcome split(
      String nodeName, String branchPrefix, List<String> entityLinks, Predicate<String> condition) {
    List<BatchParallelism.Outcome<Boolean>> outcomes =
        BatchParallelism.run(nodeName, entityLinks, condition::test);
    Failures failures = new Failures(nodeName, entityLinks.size());
    List<String> trueBranch = new ArrayList<>();
    List<String> falseBranch = new ArrayList<>();
    for (int i = 0; i < entityLinks.size(); i++) {
      String entityLink = entityLinks.get(i);
      BatchParallelism.Outcome<Boolean> outcome = outcomes.get(i);
      if (outcome.failed()) {
        failures.add(entityLink, outcome.failure());
      } else if (Boolean.TRUE.equals(outcome.value())) {
        trueBranch.add(entityLink);
      } else {
        falseBranch.add(entityLink);
      }
    }
    return new BranchOutcome(branchPrefix, trueBranch, falseBranch, failures);
  }

  private static boolean narrowBatch(
      NodeExecution node, List<String> entityLinks, Predicate<String> condition) {
    ConditionOutcome outcome =
        evaluate(node.nodeName(), entityLinks, node.continuingOutcome(), condition);
    outcome.record(node.varHandler(), node.batchNamespace(), entityLinks);
    return outcome.result();
  }

  /**
   * The batch's entity links when the node handles the whole batch; empty when it handles {@code
   * relatedEntity} alone, as a node deployed per entity or before batch fields existed does. A batch
   * that earlier nodes emptied is still the batch, so no node falls back to {@code relatedEntity},
   * which names an entity those nodes dropped.
   */
  public static Optional<List<String>> read(NodeExecution node) {
    Optional<List<String>> entityLinks = Optional.empty();
    if (node.isBatch()) {
      Object value =
          node.varHandler().getNamespacedVariable(node.batchNamespace(), ENTITY_LIST_VARIABLE);
      // Flowable returns process variables as untyped Object; the periodic trigger stores the
      // batch as a List of entity-link strings.
      if (value instanceof List<?> list) {
        entityLinks = Optional.of(list.stream().map(String::valueOf).toList());
      }
    }
    return entityLinks;
  }

  /**
   * Evaluates a boolean condition for every entity of the batch. The entities whose value equals
   * the continuing outcome stay in the batch; with no continuing outcome every entity evaluated
   * stays. The result takes the continuing outcome when at least one entity matched it and the
   * other value otherwise, so the batch leaves on the continuing branch only when it is not empty.
   * A continuing outcome other than {@code true} reads as {@code false}, as the edge expression
   * coerces it. The entities are evaluated on {@link BatchParallelism}'s pool and recorded here, on
   * the calling thread, in batch order.
   */
  static ConditionOutcome evaluate(
      String nodeName,
      List<String> entityLinks,
      String continuingOutcome,
      Predicate<String> condition) {
    return evaluate(
        nodeName,
        continuingOutcome,
        entityLinks,
        BatchParallelism.run(nodeName, entityLinks, condition::test));
  }

  static ConditionOutcome evaluate(
      String nodeName,
      List<String> entityLinks,
      String continuingOutcome,
      Predicate<String> condition,
      BatchParallelism.Budget budget) {
    return evaluate(
        nodeName,
        continuingOutcome,
        entityLinks,
        BatchParallelism.run(nodeName, entityLinks, condition::test, budget));
  }

  private static ConditionOutcome evaluate(
      String nodeName,
      String continuingOutcome,
      List<String> entityLinks,
      List<BatchParallelism.Outcome<Boolean>> outcomes) {
    boolean continuingValue = continuingOutcome == null || Boolean.parseBoolean(continuingOutcome);
    Failures failures = new Failures(nodeName, entityLinks.size());
    List<String> evaluated = new ArrayList<>();
    List<String> matched = new ArrayList<>();
    for (int i = 0; i < entityLinks.size(); i++) {
      String entityLink = entityLinks.get(i);
      BatchParallelism.Outcome<Boolean> outcome = outcomes.get(i);
      if (outcome.failed()) {
        failures.add(entityLink, outcome.failure());
      } else {
        evaluated.add(entityLink);
        if (outcome.value() == continuingValue) {
          matched.add(entityLink);
        }
      }
    }
    boolean result = matched.isEmpty() ? !continuingValue : continuingValue;
    List<String> continuing = continuingOutcome != null ? matched : evaluated;
    return new ConditionOutcome(result, continuing, failures);
  }

  /**
   * Applies an action to every entity of the batch, each on its own, on {@link
   * BatchParallelism}'s pool; the outcomes are recorded here, on the calling thread, in batch order.
   */
  static ActionOutcome apply(String nodeName, List<String> entityLinks, Consumer<String> action) {
    return applied(
        nodeName,
        entityLinks,
        BatchParallelism.run(nodeName, entityLinks, entityLink -> run(action, entityLink)));
  }

  static ActionOutcome apply(
      String nodeName,
      List<String> entityLinks,
      Consumer<String> action,
      BatchParallelism.Budget budget) {
    return applied(
        nodeName,
        entityLinks,
        BatchParallelism.run(nodeName, entityLinks, entityLink -> run(action, entityLink), budget));
  }

  private static Boolean run(Consumer<String> action, String entityLink) {
    action.accept(entityLink);
    return Boolean.TRUE;
  }

  private static ActionOutcome applied(
      String nodeName, List<String> entityLinks, List<BatchParallelism.Outcome<Boolean>> outcomes) {
    Failures failures = new Failures(nodeName, entityLinks.size());
    List<String> applied = new ArrayList<>();
    for (int i = 0; i < entityLinks.size(); i++) {
      String entityLink = entityLinks.get(i);
      BatchParallelism.Outcome<Boolean> outcome = outcomes.get(i);
      if (outcome.failed()) {
        failures.add(entityLink, outcome.failure());
      } else {
        applied.add(entityLink);
      }
    }
    return new ActionOutcome(applied, failures);
  }

  /** Writes the batch the next nodes handle, when it differs from the one the node read. */
  static void writeIfChanged(
      WorkflowVariableHandler varHandler,
      String namespace,
      List<String> read,
      List<String> remaining) {
    if (remaining.size() != read.size()) {
      varHandler.setNamespacedVariable(namespace, ENTITY_LIST_VARIABLE, new ArrayList<>(remaining));
    }
  }

  private static String namespaceOf(InputNamespaces namespaces) {
    return namespaces.namespaceForOrDefault(ENTITY_LIST_VARIABLE, GLOBAL_NAMESPACE);
  }

  /** What a batch condition decided: its result, and the entities that stay in the batch. */
  record ConditionOutcome(boolean result, List<String> continuing, Failures failures) {
    void record(WorkflowVariableHandler varHandler, String namespace, List<String> read) {
      failures.record(varHandler);
      writeIfChanged(varHandler, namespace, read, continuing);
    }
  }

  /**
   * What a branching condition decided: the entities of each outcome. Each branch's list and
   * whether it has entities are written in that branch's namespace. The {@code false} branch is
   * taken also when neither has entities, so the run always leaves the condition on one edge.
   */
  record BranchOutcome(
      String branchPrefix, List<String> trueBranch, List<String> falseBranch, Failures failures) {
    /** Writes both branches and returns whether the batch had entities of the true outcome. */
    boolean record(WorkflowVariableHandler varHandler) {
      failures.record(varHandler);
      writeBranch(varHandler, TRUE_OUTCOME, trueBranch, !trueBranch.isEmpty());
      writeBranch(
          varHandler, FALSE_OUTCOME, falseBranch, !falseBranch.isEmpty() || trueBranch.isEmpty());
      return !trueBranch.isEmpty();
    }

    private void writeBranch(
        WorkflowVariableHandler varHandler,
        String outcome,
        List<String> entityLinks,
        boolean taken) {
      String namespace = BatchExecutionPlan.branchNamespace(branchPrefix, outcome);
      varHandler.setNamespacedVariable(
          namespace, ENTITY_LIST_VARIABLE, new ArrayList<>(entityLinks));
      varHandler.setNamespacedVariable(namespace, BatchExecutionPlan.BRANCH_TAKEN_VARIABLE, taken);
    }
  }

  /** What a batch action did: the entities it applied to, which stay in the batch. */
  record ActionOutcome(List<String> applied, Failures failures) {
    /**
     * Records the failures and the remaining batch. On the trunk, a batch that had entities and the
     * action applied to none of them raises the node's runtime error, as every per-entity run would
     * end at the error end. On a branch it does not: the error end ends the whole run, which would
     * also stop the other branch's entities, so the branch continues with no entities instead.
     */
    void record(
        WorkflowVariableHandler varHandler, String namespace, List<String> read, boolean onBranch) {
      failures.record(varHandler);
      if (!onBranch && !read.isEmpty() && applied.isEmpty()) {
        throw new BpmnError(WORKFLOW_RUNTIME_EXCEPTION, failures.summary());
      }
      writeIfChanged(varHandler, namespace, read, applied);
    }
  }

  /** Counts the entities a node failed on, naming the first {@link #MAX_REPORTED_FAILURES}. */
  static final class Failures {
    private final String nodeName;
    private final int batchSize;
    private final List<String> reported = new ArrayList<>();
    private int count;
    private RuntimeException firstException;

    Failures(String nodeName, int batchSize) {
      this.nodeName = nodeName;
      this.batchSize = batchSize;
    }

    void add(String entityLink, RuntimeException exception) {
      count++;
      if (firstException == null) {
        firstException = exception;
      }
      if (reported.size() < MAX_REPORTED_FAILURES) {
        String message = StringUtils.abbreviate(exception.getMessage(), MAX_FAILURE_MESSAGE_LENGTH);
        reported.add("%s: %s".formatted(entityLink, message));
        LOG.warn("[{}] Failed for {}: {}", nodeName, entityLink, message);
      }
    }

    String summary() {
      String unnamed =
          count > reported.size() ? " (+%d more)".formatted(count - reported.size()) : "";
      return "Node '%s' failed for %d of %d entities of the batch: %s%s"
          .formatted(nodeName, count, batchSize, String.join("; ", reported), unnamed);
    }

    void record(WorkflowVariableHandler varHandler) {
      if (count > 0) {
        LOG.warn("[{}] {}", nodeName, summary());
        varHandler.setGlobalVariable(
            EXCEPTION_VARIABLE,
            "%s%n%s".formatted(summary(), ExceptionUtils.getStackTrace(firstException)));
        // Persisted so the trigger process, which owns the WorkflowInstance, reads it back
        // through the call activity's output mapping.
        varHandler.setGlobalVariable(FAILURE_VARIABLE, true);
      }
    }
  }
}
