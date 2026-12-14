package org.openmetadata.service.governance.workflows.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.api.Interest;
import org.openmetadata.service.events.consumer.api.LogEvent;
import org.openmetadata.service.events.consumer.api.TurnResult;
import org.openmetadata.service.governance.workflows.read.WorkflowReadContext;

/** The dispatcher on in-memory parts: what it starts, holds, keeps pending and reads again. */
class WorkflowDispatcherTest {
  private static final String LOST_VALUE = "propertyValues.regulatoryScope";
  private final DispatcherFakes fakes = new DispatcherFakes();

  @BeforeEach
  void oneWorkflowOnTerms() {
    fakes.definitions.set(
        List.of(TriggerIndexTest.eventBased("Reviews", Entity.GLOSSARY_TERM, Set.of())));
  }

  @Test
  void aCreateStartsTheWorkflowsTriggerProcessForTheEntity() throws Exception {
    UUID term = UUID.randomUUID();

    drainOne(DispatcherFakes.termEvent(term, EventType.ENTITY_CREATED, "alice"));

    assertEquals(
        List.of("Reviews ReviewsTrigger " + term),
        fakes.starts.stream()
            .map(
                start ->
                    start.workflowKey() + " " + start.triggerProcessKey() + " " + start.entityId())
            .toList());
  }

  // The run judges nothing again: it carries the read the dispatcher judged the filter on.
  @Test
  void aStartCarriesTheReadItsFilterWasJudgedOn() throws Exception {
    drainOne(DispatcherFakes.termEvent(UUID.randomUUID(), EventType.ENTITY_CREATED, "alice"));

    WorkflowReadContext context =
        (WorkflowReadContext)
            fakes.starts.getFirst().transientVariables().get(WorkflowReadContext.VARIABLE);
    assertTrue(context.seededByDispatcher(), "the run's read context was not seeded");
  }

  // What operators see of the dispatcher: the candidate workflows of each event the index admits,
  // the ones a filter rejected, and how each start ended or why it was kept.
  @Test
  void candidatesStartsAndKeptStartsAreCounted() throws Exception {
    UUID term = UUID.randomUUID();
    UUID failing = UUID.randomUUID();
    fakes.failingEntities.add(failing);
    fakes
        .dispatcher()
        .drain(
            new ListTurn(() -> {})
                .add(
                    Entity.GLOSSARY_TERM,
                    DispatcherFakes.termEvent(term, EventType.ENTITY_CREATED, "alice"))
                .add(
                    Entity.GLOSSARY_TERM,
                    DispatcherFakes.termEvent(term, EventType.ENTITY_UPDATED, "alice", "followers"))
                .add(
                    Entity.GLOSSARY_TERM,
                    DispatcherFakes.termEvent(failing, EventType.ENTITY_CREATED, "alice")));

    assertEquals(
        2.0,
        fakes.meters.counter("workflow.trigger.candidates").count(),
        "the follow is no candidate");
    assertEquals(
        0.0,
        fakes.meters.counter("workflow.trigger.filtered").count(),
        "no filter rejects a create");
    assertEquals(
        1.0,
        fakes.meters.counter("workflow.starts", "result", "STARTED").count(),
        "the term's create started");
    assertEquals(
        1.0,
        fakes.meters.counter("workflow.starts", "result", "FAILED").count(),
        "the failing term's create was kept pending");
  }

  // The runtime gives up on an event that failed every turn; the dispatcher counts it, so the
  // event that started nothing shows on the starts metric.
  @Test
  void anEventSetAsideIsCountedAsStartingNothing() {
    fakes
        .dispatcher()
        .setAside(
            new LogEvent(7, Entity.GLOSSARY_TERM, "entityUpdated", "alice", Instant.now(), "{}"),
            null);

    assertEquals(
        1.0,
        fakes.meters.counter("workflow.starts", "result", "SET_ASIDE").count(),
        "the set-aside event was not counted");
  }

  @Test
  void aStartThatKeepsFailingIsKeptPendingAndHoldsItsEntitysLaterStarts() throws Exception {
    UUID failing = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    fakes.failingEntities.add(failing);
    ListTurn turn =
        new ListTurn(() -> {})
            .add(
                Entity.GLOSSARY_TERM,
                DispatcherFakes.termEvent(failing, EventType.ENTITY_CREATED, "alice"))
            .add(
                Entity.GLOSSARY_TERM,
                DispatcherFakes.termEvent(
                    failing, EventType.ENTITY_UPDATED, "alice", "description"))
            .add(
                Entity.GLOSSARY_TERM,
                DispatcherFakes.termEvent(other, EventType.ENTITY_CREATED, "alice"));
    fakes.dispatcher().drain(turn);

    assertEquals(List.of(other), fakes.starts.stream().map(WorkflowStart::entityId).toList());
    assertEquals(
        List.of(1L, 2L),
        fakes.pendingRows.stream().map(PendingStarts.PendingStart::eventOffset).toList());
    assertEquals(
        "waits behind an earlier start of the same workflow and entity",
        fakes.pendingRows.get(1).lastError());
  }

  @Test
  void anEntityWithAPendingStartHoldsItsNextEventEvenWhenStartsWork() throws Exception {
    UUID term = UUID.randomUUID();
    fakes.failingEntities.add(term);
    fakes
        .dispatcher()
        .drain(
            new ListTurn(() -> {})
                .add(
                    Entity.GLOSSARY_TERM,
                    DispatcherFakes.termEvent(term, EventType.ENTITY_CREATED, "alice")));
    fakes.failingEntities.clear();
    fakes
        .dispatcher()
        .drain(
            new ListTurn(() -> {})
                .add(
                    Entity.GLOSSARY_TERM,
                    DispatcherFakes.termEvent(
                        term, EventType.ENTITY_UPDATED, "alice", "description")));

    assertEquals(List.of(), fakes.starts, "its second start waits behind its first");
    assertEquals(2, fakes.pendingRows.size(), "pending starts");
  }

  // A start that gave up waits for attention and holds nothing back: the entity's later events
  // start their runs.
  @Test
  void aStartWaitingForAttentionHoldsNoLaterStart() throws Exception {
    UUID term = UUID.randomUUID();
    fakes.pendingRows.add(pendingOf("Reviews", term, PendingStarts.ATTENTION));

    drainOne(DispatcherFakes.termEvent(term, EventType.ENTITY_UPDATED, "alice", "description"));

    assertEquals(
        List.of("Reviews"), fakes.starts.stream().map(WorkflowStart::workflowKey).toList());
  }

  // A workflow's pending start holds that workflow's later starts of the entity, not another
  // workflow's.
  @Test
  void aPendingStartHoldsOnlyItsOwnWorkflow() throws Exception {
    fakes.definitions.set(
        List.of(
            TriggerIndexTest.eventBased("Reviews", Entity.GLOSSARY_TERM, Set.of()),
            TriggerIndexTest.eventBased("Audits", Entity.GLOSSARY_TERM, Set.of())));
    UUID term = UUID.randomUUID();
    fakes.pendingRows.add(pendingOf("Reviews", term, PendingStarts.PENDING));

    drainOne(DispatcherFakes.termEvent(term, EventType.ENTITY_UPDATED, "alice", "description"));

    assertEquals(List.of("Audits"), fakes.starts.stream().map(WorkflowStart::workflowKey).toList());
    assertEquals(2, fakes.pendingRows.size(), "the Reviews start waits behind its own");
  }

  private void drainOne(String event) throws Exception {
    fakes.dispatcher().drain(new ListTurn(() -> {}).add(Entity.GLOSSARY_TERM, event));
  }

  private static PendingStarts.PendingStart pendingOf(String workflow, UUID entity, String status) {
    return new PendingStarts.PendingStart(
        new WorkflowStart(
            UUID.randomUUID(),
            workflow,
            workflow + "Trigger",
            "glossaryTerm-entityCreated",
            entity,
            Map.of(),
            Map.of()),
        0,
        5,
        status,
        "the start failed");
  }

  @Test
  void definitionsThatChangeDuringABatchReadItAgainWithTheNewIndex() throws Exception {
    WorkflowDispatcher dispatcher = fakes.dispatcher();
    ListTurn turn =
        new ListTurn(
                () -> {
                  fakes.definitions.set(
                      List.of(
                          TriggerIndexTest.eventBased("Reviews", Entity.GLOSSARY_TERM, Set.of()),
                          TriggerIndexTest.eventBased("Audits", Entity.GLOSSARY_TERM, Set.of())));
                  fakes.epoch.set("e2");
                })
            .readingWith(dispatcher.interest())
            .add(
                Entity.GLOSSARY_TERM,
                DispatcherFakes.termEvent(UUID.randomUUID(), EventType.ENTITY_CREATED, "alice"));
    dispatcher.drain(turn);

    assertEquals(List.of(0L), turn.rewinds, "the batch was read again");
    assertEquals(
        Set.of("Reviews", "Audits"),
        fakes.starts.stream().map(WorkflowStart::workflowKey).collect(Collectors.toSet()));
    assertEquals(
        2,
        fakes.starts.stream().map(WorkflowStart::runId).distinct().count(),
        "the second pass asks Reviews again under the same run id, which its claim starts once");
    assertEquals(List.of(1L), turn.commits);
  }

  // A glossary's reviewers reach the terms under it, so the dispatcher also reads the types its
  // workflows' types inherit from.
  @Test
  void theTypesTheWorkflowsTypesInheritFromAreRead() {
    assertTrue(
        ((Interest.Types) fakes.dispatcher().interest()).entityTypes().contains(Entity.GLOSSARY));
  }

  // A workflow that holds table edits starts from change requests, not change events, yet its open
  // tasks follow the owners of the table and of the database above it, so both are read.
  @Test
  void theTypesOfAWorkflowThatHoldsEditsAndTheirParentsAreRead() {
    fakes.definitions.set(
        List.of(TriggerIndexTest.eventBased("Holds", Entity.TABLE, Set.of(), "Enforce")));

    Set<String> read = ((Interest.Types) fakes.dispatcher().interest()).entityTypes();

    assertTrue(read.containsAll(Set.of(Entity.TABLE, Entity.DATABASE)), read::toString);
  }

  // Every event read goes to the parent-change step, also one that starts nothing, and a batch
  // read again because the definitions changed hands its events over once.
  @Test
  void everyEventReadIsHandedToTheParentChangeStepOnce() throws Exception {
    WorkflowDispatcher dispatcher = fakes.dispatcher();
    UUID term = UUID.randomUUID();
    UUID table = UUID.randomUUID();
    ListTurn turn =
        new ListTurn(() -> fakes.epoch.set("e2"))
            .add(
                Entity.GLOSSARY_TERM,
                DispatcherFakes.termEvent(term, EventType.ENTITY_CREATED, "alice"))
            .add(Entity.TABLE, DispatcherFakes.tableEvent(table, "alice"));
    dispatcher.drain(turn);

    assertEquals(List.of(0L), turn.rewinds, "the batch was read again");
    assertEquals(
        List.of(term, table), fakes.parentChanges.stream().map(ChangeEvent::getEntityId).toList());
  }

  // A workflow on a type no workflow started on before is deployed while a turn runs. That turn
  // reads with the interest it began with, so it would pass over the new type's events: it moves
  // nothing, and the next turn, reading the new type, starts the workflow.
  @Test
  void aWorkflowOnANewTypeDeployedDuringATurnMissesNoEventOfIt() throws Exception {
    WorkflowDispatcher dispatcher = fakes.dispatcher();
    ListTurn during =
        new ListTurn(
                () -> {
                  fakes.definitions.set(
                      List.of(
                          TriggerIndexTest.eventBased("Reviews", Entity.GLOSSARY_TERM, Set.of()),
                          TriggerIndexTest.eventBased("Tables", Entity.TABLE, Set.of())));
                  fakes.epoch.set("e2");
                })
            .readingWith(dispatcher.interest())
            .add(
                Entity.GLOSSARY_TERM,
                DispatcherFakes.termEvent(UUID.randomUUID(), EventType.ENTITY_CREATED, "alice"))
            .add(Entity.TABLE, DispatcherFakes.tableEvent(UUID.randomUUID(), "alice"));

    TurnResult first = dispatcher.drain(during);

    assertInstanceOf(TurnResult.MoreWork.class, first, "the next turn reads the batch again");
    assertEquals(List.of(), during.commits, "positions moved past the table event");
    assertEquals(List.of(0L), during.rewinds);

    ListTurn next =
        new ListTurn(() -> {})
            .readingWith(dispatcher.interest())
            .add(
                Entity.GLOSSARY_TERM,
                DispatcherFakes.termEvent(UUID.randomUUID(), EventType.ENTITY_CREATED, "alice"))
            .add(Entity.TABLE, DispatcherFakes.tableEvent(UUID.randomUUID(), "alice"));
    dispatcher.drain(next);

    assertEquals(
        List.of("Reviews", "Reviews", "Tables"),
        fakes.starts.stream().map(WorkflowStart::workflowKey).toList(),
        "Reviews started on each turn's term, and Tables on the next turn's table");
    assertEquals(List.of(2L), next.commits);
  }

  // A workflow on a type no workflow started on before is resumed, or committed before its event
  // is in the log, with no event of the turn's interest to show it. A turn that read nothing would
  // let the runtime move the position past the new type's events, so the turn reads nothing at all.
  @Test
  void aTurnBegunWithAnInterestTheDefinitionsOutgrewReadsNothing() throws Exception {
    WorkflowDispatcher dispatcher = fakes.dispatcher();
    Interest askedFor = dispatcher.interest();
    fakes.definitions.set(
        List.of(
            TriggerIndexTest.eventBased("Reviews", Entity.GLOSSARY_TERM, Set.of()),
            TriggerIndexTest.eventBased("Tables", Entity.TABLE, Set.of())));
    fakes.epoch.set("e2");
    ListTurn turn =
        new ListTurn(() -> {})
            .readingWith(askedFor)
            .add(Entity.TABLE, DispatcherFakes.tableEvent(UUID.randomUUID(), "alice"));

    TurnResult result = dispatcher.drain(turn);

    assertInstanceOf(TurnResult.MoreWork.class, result, "the next turn reads the wider interest");
    assertEquals(0, turn.reads, "reads of a turn whose interest misses the table workflow");
  }

  // A property definition removed from a term's scope versions each term that held a value for it;
  // the definition change is what a workflow reviews, so that version starts no run. A person who
  // removes a value of a property the term still declares has edited the term.
  @ParameterizedTest(name = "a value removal of a property the term {0}")
  @MethodSource("valueRemovals")
  void aValueRemovalStartsARunOnlyWhileTheTermStillDeclaresTheProperty(
      String declaration, List<String> declared, int starts) throws Exception {
    UUID term = UUID.randomUUID();
    fakes.storedTerms.put(term, termThatLostItsScope(term, declared));

    drainOne(DispatcherFakes.termEvent(term, EventType.ENTITY_UPDATED, "alice", LOST_VALUE));

    assertEquals(starts, fakes.starts.size(), "runs started");
  }

  static Stream<Arguments> valueRemovals() {
    return Stream.of(
        Arguments.of("no longer declares", List.of(), 0),
        Arguments.of("still declares", List.of("regulatoryScope"), 1));
  }

  // A term whose stored change only deletes its regulatoryScope value, with these properties.
  private static GlossaryTerm termThatLostItsScope(UUID id, List<String> declared) {
    return new GlossaryTerm()
        .withId(id)
        .withName("t")
        .withFullyQualifiedName("g.t" + id)
        .withVersion(0.2)
        .withChangeDescription(
            new ChangeDescription()
                .withFieldsDeleted(
                    List.of(new FieldChange().withName(LOST_VALUE).withOldValue("[\"GDPR\"]"))))
        .withEffectiveProperties(
            declared.stream()
                .map(
                    name ->
                        new EffectiveGlossaryTermProperty()
                            .withProperty(new GlossaryTermProperty().withName(name)))
                .toList());
  }

  @Test
  void aDeletedEntityStartsNothingAndItsPositionMoves() throws Exception {
    UUID gone = UUID.randomUUID();
    fakes.deletedEntities.add(gone);
    ListTurn turn =
        new ListTurn(() -> {})
            .add(
                Entity.GLOSSARY_TERM,
                DispatcherFakes.termEvent(gone, EventType.ENTITY_CREATED, "alice"));
    fakes.dispatcher().drain(turn);
    assertEquals(List.of(), fakes.starts, "starts for a deleted entity");
    assertEquals(List.of(1L), turn.commits);
  }
}
