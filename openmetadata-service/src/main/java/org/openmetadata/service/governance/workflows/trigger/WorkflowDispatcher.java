package org.openmetadata.service.governance.workflows.trigger;

import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_EVENT_TYPE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LeaseLost;
import org.openmetadata.service.events.consumer.api.LogConsumer;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.LogTurn;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.events.consumer.api.TurnTransaction;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.workflows.WorkflowSignalDispatcher;
import org.openmetadata.service.governance.workflows.inheritance.InheritedFields;
import org.openmetadata.service.governance.workflows.read.DeclaredFields;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContext;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Starts governance workflows from change events. A turn reads a batch in offset order; for each
 * event the trigger index names the workflows it could start, the batch's entities are read once,
 * each candidate's filter is judged on that read, and the workflows that pass start in offset order
 * on this one thread, each once per run id. A start that fails its quick retries becomes a pending
 * start in the same commit as the position, and that workflow's later starts for the entity wait
 * behind it until it is made or waits for attention. If the
 * workflow definitions changed during a batch, the batch is read again with the new index before
 * its position moves; the starts it already made are not made twice.
 */
@Slf4j
public final class WorkflowDispatcher implements LogConsumer {
  /** The key of the system alert it replaces, so its position carries over. */
  public static final ConsumerKey KEY = new ConsumerKey("system.governanceWorkflows");

  private static final int BATCH = 100;
  private static final int MOST_RERUNS = 3;
  private static final Set<String> INDEX_TYPES = Set.of(Entity.WORKFLOW_DEFINITION, Entity.BOT);
  private static final String HELD =
      "waits behind an earlier start of the same workflow and entity";

  private final Parts parts;
  private final WorkflowTriggerMetrics metrics;
  private volatile TriggerIndex index;

  /**
   * What the dispatcher works with: the definitions' epoch now, the index at the epoch now, the
   * reader, the starter, the pending starts, the variables of a recognizer feedback event, what a
   * change starts for the entities under the changed one, how to tell the starter's subscription
   * cache the epoch, the quick retry of a start, and the registry its metrics go to.
   */
  public record Parts(
      Supplier<String> epoch,
      Supplier<TriggerIndex> indexNow,
      EntitiesAtEvents reader,
      WorkflowStarter starter,
      PendingStarts pending,
      Function<ChangeEvent, Map<String, Object>> recognizerVariables,
      Consumer<ChangeEvent> parentChanges,
      Consumer<String> atEpoch,
      Retry quickRetry,
      MeterRegistry meters) {}

  public WorkflowDispatcher(Parts parts) {
    this.parts = parts;
    this.metrics = new WorkflowTriggerMetrics(parts.meters());
  }

  /** Three attempts 100 ms apart, on the errors a database gives a transaction that lost a race. */
  public static Retry quickRetry() {
    return Retry.of(
        "workflow-dispatcher-start",
        RetryConfig.custom()
            .maxAttempts(3)
            .waitDuration(Duration.ofMillis(100))
            .retryOnException(WorkflowSignalDispatcher::isTransientDatabaseError)
            .build());
  }

  @Override
  public ConsumerKey key() {
    return KEY;
  }

  @Override
  public Priority priority() {
    return Priority.SYSTEM;
  }

  /**
   * The types any workflow starts on, the types they inherit from, and the definitions and bots that
   * change the index. Read from
   * the index of the last turn: a definition change is an event of this interest, and the turn it
   * wakes reads the new index.
   */
  @Override
  public Interest interest() {
    return new Interest.Types(typesOf(knownIndex()), Interest.Authors.ANYONE);
  }

  // An event that failed every turn that read it starts no workflow: the server log names it and
  // its entity, so an operator can see which entity's workflows did not run.
  @Override
  public void setAside(LogEvent event, TurnTransaction tx) {
    LOG.error(
        "Workflow dispatcher set aside change event at offset {} ({} of {} {}) after repeated"
            + " failures; it started no workflow",
        event.offset(),
        event.eventType(),
        event.entityType(),
        entityIdOf(event));
    metrics.kept("SET_ASIDE");
  }

  // The event's entity id, or a placeholder when the event's JSON cannot be read.
  private static String entityIdOf(LogEvent event) {
    String id = "an unreadable event";
    try {
      id = String.valueOf(JsonUtils.readValue(event.json(), ChangeEvent.class).getEntityId());
    } catch (RuntimeException unreadable) {
      LOG.debug("Change event at offset {} could not be read", event.offset(), unreadable);
    }
    return id;
  }

  /**
   * The runtime reads a turn's events with the interest it asked for when the turn began. A
   * definition that starts a workflow on a type outside it ends the turn before its batch moves the
   * position: the next turn reads with the wider interest, so no event of the new type is passed
   * over. A turn that begins with that interest already too narrow reads nothing: a turn that reads
   * nothing moves the position to the head of the log, past the events it did not ask for.
   */
  @Override
  public TurnResult drain(LogTurn turn) throws LeaseLost {
    Pass pass = new Pass(typesOf(knownIndex()), parts.epoch().get());
    pass.widened = !covers(pass, pass.epoch);
    boolean stop = pass.widened || turn.shouldStop();
    while (!stop) {
      List<LogEvent> events = turn.read(BATCH);
      boolean readAgain = !events.isEmpty() && !handled(turn, events, pass);
      stop = readAgain || events.isEmpty() || turn.shouldStop();
    }
    return pass.widened
        ? new TurnResult.MoreWork(Duration.ZERO)
        : new TurnResult.CaughtUp(Duration.ZERO);
  }

  /** What one turn reads with, the epoch it judges at, and how often it read a batch again. */
  private static final class Pass {
    private final Set<String> readWith;
    private String epoch;
    private int reruns;
    private boolean widened;
    // A batch read again hands its parent changes over once.
    private long parentChangesThrough = Long.MIN_VALUE;

    private Pass(Set<String> readWith, String epoch) {
      this.readWith = readWith;
      this.epoch = epoch;
    }
  }

  // False when the index now starts workflows on a type this turn does not read: the batch is left
  // for the next turn. Starts already made are not made twice; their run ids are claimed.
  private boolean handled(LogTurn turn, List<LogEvent> events, Pass pass) throws LeaseLost {
    boolean covered = covers(pass, pass.epoch);
    if (covered) {
      List<Pending> pending = dispatch(turn, events, indexAt(pass.epoch), pass);
      String now = parts.epoch().get();
      covered = covers(pass, now);
      boolean rerun = !now.equals(pass.epoch) && pass.reruns < MOST_RERUNS;
      pass.reruns += rerun ? 1 : 0;
      pass.epoch = now;
      settleIf(covered, turn, events, pending, rerun);
    }
    if (!covered) {
      turn.rewindTo(events.getFirst().offset() - 1);
      pass.widened = true;
    }
    return covered;
  }

  private void settleIf(
      boolean covered, LogTurn turn, List<LogEvent> events, List<Pending> pending, boolean rerun)
      throws LeaseLost {
    if (covered) {
      settle(turn, events, pending, rerun);
    }
  }

  // Whether the turn reads every type the index at the epoch starts a workflow on.
  private boolean covers(Pass pass, String epoch) {
    return pass.readWith.containsAll(typesOf(indexAt(epoch)));
  }

  private TriggerIndex knownIndex() {
    return index == null ? indexAt(parts.epoch().get()) : index;
  }

  // A change can move the open tasks of any entity workflow, one that holds edits included, about
  // the changed entity or what inherits from it, and start the workflows of what inherits from it:
  // those types and the types they inherit from are read too.
  private static Set<String> typesOf(TriggerIndex index) {
    Set<String> types = new HashSet<>(index.entityTypes());
    types.addAll(index.reviewedTypes());
    types.addAll(InheritedFields.ancestorsOf(types));
    types.addAll(INDEX_TYPES);
    return types;
  }

  /** A start to keep for later, and the event it belongs to. */
  private record Pending(WorkflowStart start, long offset, String error) {}

  /** An event, its parsed form and the workflows it could start. */
  private record Decision(
      LogEvent event, ChangeEvent change, TriggerEvent trigger, List<TriggerCandidate> candidates) {
    boolean recognizerFeedback() {
      return Entity.RECOGNIZER_FEEDBACK.equals(change.getEntityType());
    }
  }

  private void settle(LogTurn turn, List<LogEvent> events, List<Pending> pending, boolean rerun)
      throws LeaseLost {
    if (rerun) {
      // The definitions changed while the batch ran: read it again with the new index.
      turn.rewindTo(events.getFirst().offset() - 1);
    } else {
      turn.commit(
          events.getLast().offset(),
          tx -> {
            pending.forEach(p -> parts.pending().add(tx, p.start(), p.offset(), p.error()));
            return null;
          });
    }
  }

  private List<Pending> dispatch(
      LogTurn turn, List<LogEvent> events, TriggerIndex batchIndex, Pass pass) throws LeaseLost {
    List<Decision> all = events.stream().map(event -> decide(event, batchIndex)).toList();
    handParentChangesOver(all, pass);
    List<Decision> decisions =
        all.stream().filter(decision -> !decision.candidates().isEmpty()).toList();
    Map<EntityAtEventReader.Wanted, EntityAtEvent> read =
        parts.reader().read(wanted(decisions, batchIndex));
    Set<PendingStarts.Held> held = new HashSet<>(parts.pending().held(entityIds(decisions)));
    List<Pending> pending = new ArrayList<>();
    for (Decision decision : decisions) {
      for (WorkflowStart start : startsOf(decision, read, batchIndex)) {
        startOrHold(turn, start, decision.event().offset(), held, pending);
      }
    }
    return pending;
  }

  // Handed over before the batch commits, as the old consumer did: a turn cut short before its
  // commit hands them over again.
  private void handParentChangesOver(List<Decision> decisions, Pass pass) {
    decisions.stream()
        .filter(decision -> decision.event().offset() > pass.parentChangesThrough)
        .forEach(decision -> parts.parentChanges().accept(decision.change()));
    pass.parentChangesThrough =
        Math.max(pass.parentChangesThrough, decisions.getLast().event().offset());
  }

  private static Decision decide(LogEvent event, TriggerIndex batchIndex) {
    ChangeEvent change = JsonUtils.readValue(event.json(), ChangeEvent.class);
    TriggerEvent trigger = TriggerEvent.of(change);
    return new Decision(event, change, trigger, batchIndex.candidates(trigger));
  }

  private static List<EntityAtEventReader.Wanted> wanted(
      List<Decision> decisions, TriggerIndex batchIndex) {
    return decisions.stream()
        .filter(decision -> !decision.recognizerFeedback())
        .map(decision -> wantedOf(decision, batchIndex))
        .toList();
  }

  private static EntityAtEventReader.Wanted wantedOf(Decision decision, TriggerIndex batchIndex) {
    ChangeEvent change = decision.change();
    return new EntityAtEventReader.Wanted(
        change.getEntityType(),
        change.getEntityId(),
        change.getCurrentVersion(),
        change.getEventType().value(),
        batchIndex.changedByBot(decision.trigger()).orElse(null));
  }

  private static List<UUID> entityIds(List<Decision> decisions) {
    return decisions.stream().map(decision -> decision.change().getEntityId()).distinct().toList();
  }

  // The starts an event makes: every candidate whose filter passes on the entity's read.
  private List<WorkflowStart> startsOf(
      Decision decision,
      Map<EntityAtEventReader.Wanted, EntityAtEvent> read,
      TriggerIndex batchIndex) {
    return decision.recognizerFeedback()
        ? recognizerStarts(decision)
        : Optional.ofNullable(read.get(wantedOf(decision, batchIndex)))
            .map(at -> passingStarts(decision, at))
            .orElse(List.of());
  }

  private List<WorkflowStart> passingStarts(Decision decision, EntityAtEvent at) {
    List<WorkflowStart> starts =
        decision.candidates().stream()
            .filter(candidate -> candidate.filter().passes(at))
            .map(
                candidate ->
                    startOf(decision, candidate, variablesOf(decision, at), seeded(decision, at)))
            .toList();
    metrics.judged(decision.candidates().size(), starts.size());
    return starts;
  }

  // A recognizer feedback starts its workflows through its tag; a feedback deleted since starts
  // nothing, as before.
  private List<WorkflowStart> recognizerStarts(Decision decision) {
    List<WorkflowStart> starts = List.of();
    try {
      Map<String, Object> variables = parts.recognizerVariables().apply(decision.change());
      starts =
          decision.candidates().stream()
              .map(candidate -> startOf(decision, candidate, variables, Map.of()))
              .toList();
    } catch (EntityNotFoundException gone) {
      LOG.debug("Recognizer feedback {} is gone", decision.change().getEntityId());
    }
    return starts;
  }

  private static WorkflowStart startOf(
      Decision decision,
      TriggerCandidate candidate,
      Map<String, Object> variables,
      Map<String, Object> transientVariables) {
    return new WorkflowStart(
        RunId.of(decision.change().getId(), candidate.workflowName()),
        candidate.workflowName(),
        candidate.triggerProcessKey(),
        candidate.signal(),
        decision.change().getEntityId(),
        variables,
        transientVariables);
  }

  // The variables the workflow event consumer started a run with.
  private static Map<String, Object> variablesOf(Decision decision, EntityAtEvent at) {
    ChangeEvent change = decision.change();
    Map<String, Object> variables = new HashMap<>();
    variables.put(global(RELATED_ENTITY_VARIABLE), linkOf(change, at).getLinkString());
    variables.put(global(RELATED_ENTITY_ID_VARIABLE), at.entity().getId().toString());
    Optional.ofNullable(change.getUserName())
        .ifPresent(user -> variables.put(global(UPDATED_BY_VARIABLE), user));
    Optional.ofNullable(change.getCurrentVersion())
        .ifPresent(version -> variables.put(global(TRIGGERING_VERSION_VARIABLE), version));
    variables.put(global(TRIGGERING_EVENT_TYPE_VARIABLE), change.getEventType().value());
    Optional.ofNullable(at.changedByBot())
        .ifPresent(bot -> variables.put(global(CHANGED_BY_BOT_VARIABLE), bot));
    return variables;
  }

  // The run's trigger judges its filter on the dispatcher's read instead of reading again.
  private static Map<String, Object> seeded(Decision decision, EntityAtEvent at) {
    WorkflowReadContext context =
        new WorkflowReadContext(linkOf(decision.change(), at), at.entity().getId());
    context.seed(at.entity(), DeclaredFields.every());
    return Map.of(WorkflowReadContext.VARIABLE, context);
  }

  private static MessageParser.EntityLink linkOf(ChangeEvent change, EntityAtEvent at) {
    return new MessageParser.EntityLink(
        change.getEntityType(), at.entity().getFullyQualifiedName());
  }

  private static String global(String name) {
    return getNamespacedVariableName(GLOBAL_NAMESPACE, name);
  }

  // A workflow with a pending start for an entity holds its later starts for that entity behind it,
  // in order. A start is made only while the turn holds its lease.
  private void startOrHold(
      LogTurn turn,
      WorkflowStart start,
      long offset,
      Set<PendingStarts.Held> held,
      List<Pending> pending)
      throws LeaseLost {
    PendingStarts.Held key = new PendingStarts.Held(start.entityId(), start.workflowKey());
    if (!turn.lease().held()) {
      throw new LeaseLost("The dispatcher's lease ended before run " + start.runId());
    }
    if (held.contains(key)) {
      pending.add(new Pending(start, offset, HELD));
      metrics.kept("HELD");
    } else {
      try {
        metrics.started(parts.quickRetry().executeSupplier(() -> parts.starter().start(start)));
      } catch (RuntimeException failed) {
        LOG.warn(
            "Workflow {} did not start for run {}", start.workflowKey(), start.runId(), failed);
        pending.add(new Pending(start, offset, String.valueOf(failed.getMessage())));
        held.add(key);
        metrics.kept("FAILED");
      }
    }
  }

  private TriggerIndex indexAt(String epoch) {
    if (index == null || !index.epoch().equals(epoch)) {
      index = parts.indexNow().get();
      parts.atEpoch().accept(index.epoch());
    }
    return index;
  }
}
