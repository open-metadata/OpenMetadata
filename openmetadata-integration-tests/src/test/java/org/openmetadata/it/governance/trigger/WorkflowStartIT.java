package org.openmetadata.it.governance.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.flowable.engine.ProcessEngineConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.ScratchSchema;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.governance.CreateWorkflowDefinition;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.governance.workflows.trigger.FlowableWorkflowStarter;
import org.openmetadata.service.governance.workflows.trigger.JdbiStartRecords;
import org.openmetadata.service.governance.workflows.trigger.RunId;
import org.openmetadata.service.governance.workflows.trigger.SignalSubscriptions;
import org.openmetadata.service.governance.workflows.trigger.StartRecords;
import org.openmetadata.service.governance.workflows.trigger.WorkflowStart;
import org.openmetadata.service.governance.workflows.trigger.WorkflowStarter;
import org.openmetadata.service.governance.workflows.trigger.WorkflowStarter.Outcome;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * A run starts once per run id: when the start is repeated, when two starters race, and when a
 * server dies after the run started but before its start record committed.
 */
@ExtendWith(TestNamespaceExtension.class)
class WorkflowStartIT {

  @Test
  void aRepeatedStartMakesOneRun(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    WorkflowStart start = fixture.start(UUID.randomUUID());
    assertEquals(Outcome.STARTED, fixture.starter(records()).start(start), "the first start");
    assertEquals(
        Outcome.ALREADY_STARTED,
        fixture.starter(records()).start(start),
        "the repeated start finds the run");
    assertEquals(1, runsOf(start), "one run");
  }

  @Test
  void twoStartersRacingMakeOneRun(TestNamespace ns) throws Exception {
    Fixture fixture = fixture(ns);
    WorkflowStart start = fixture.start(UUID.randomUUID());
    CyclicBarrier together = new CyclicBarrier(2);
    CompletableFuture<Outcome> one = racer(fixture, start, together);
    CompletableFuture<Outcome> other = racer(fixture, start, together);

    List<Outcome> outcomes = Stream.of(one.join(), other.join()).sorted().toList();
    assertEquals(
        List.of(Outcome.STARTED, Outcome.ALREADY_STARTED),
        outcomes,
        "one starter starts the run and the other finds it started");
    assertEquals(1, runsOf(start), "one run");
  }

  @Test
  void aStartRepeatedAfterADeathBetweenTheRunAndItsRecordMakesOneRun(TestNamespace ns) {
    Fixture fixture = fixture(ns);
    WorkflowStart start = fixture.start(UUID.randomUUID());
    StartRecords diesAfterTheRun =
        new StartRecords() {
          @Override
          public boolean startOnce(WorkflowStart s, BooleanSupplier alreadyRun, Runnable run) {
            return records()
                .startOnce(
                    s,
                    alreadyRun,
                    () -> {
                      run.run();
                      throw new IllegalStateException(
                          "the server died before its record committed");
                    });
          }

          @Override
          public int deleteRuns(List<String> runIds) {
            return 0;
          }
        };
    // The record rolls back; the run committed on Flowable's own connection.
    assertThrows(
        IllegalStateException.class,
        () -> fixture.starter(diesAfterTheRun).start(start),
        "the server dies before the start record commits");
    assertEquals(1, runsOf(start), "the run that started before the death");
    assertEquals(
        Outcome.ALREADY_STARTED,
        fixture.starter(records()).start(start),
        "the repeated start finds the run");
    assertEquals(1, runsOf(start), "and makes no second one");
  }

  // A run's first steps write as it starts, such as closing the task of a run it supersedes, and a
  // worker on another thread acts on that write before the start returns. A store test on a copy of
  // the tables the start record and the probe write use.
  @Test
  void whatARunWritesWhileItStartsIsSeenByOtherThreadsAtOnce() {
    try (ScratchSchema copy = ScratchSchema.cloning("workflow_start", "change_event_consumers")) {
      EventSubscriptionDAO probe = copy.jdbi().onDemand(EventSubscriptionDAO.class);
      String owner = UUID.randomUUID().toString();
      WorkflowStart start =
          new WorkflowStart(
              UUID.randomUUID(), "w", "wTrigger", "signal", UUID.randomUUID(), Map.of(), Map.of());
      AtomicReference<String> seenFromAnotherThread = new AtomicReference<>();

      new JdbiStartRecords(copy.jdbi())
          .startOnce(
              start,
              () -> false,
              () -> {
                probe.upsertSubscriberExtension(owner, "written", "probe", "{\"timestamp\":1}");
                seenFromAnotherThread.set(
                    CompletableFuture.supplyAsync(
                            () -> probe.getSubscriberExtension(owner, "written"))
                        .join());
              });

      assertNotNull(seenFromAnotherThread.get(), "the write committed before the start returned");
    }
  }

  private record Fixture(WorkflowDefinition workflow, Table table) {
    WorkflowStart start(UUID eventId) {
      Map<String, Object> variables = new HashMap<>();
      variables.put(
          "global_relatedEntity",
          new MessageParser.EntityLink(Entity.TABLE, table.getFullyQualifiedName())
              .getLinkString());
      variables.put("global_relatedEntityId", table.getId().toString());
      variables.put("global_updatedBy", "admin");
      variables.put("global_triggeringEventType", "entityCreated");
      return new WorkflowStart(
          RunId.of(eventId, workflow.getName()),
          workflow.getName(),
          TriggerFactory.getTriggerWorkflowId(workflow.getFullyQualifiedName()),
          "table-entityCreated",
          table.getId(),
          variables,
          Map.of());
    }

    WorkflowStarter starter(StartRecords records) {
      ProcessEngineConfiguration engine =
          WorkflowHandler.getInstance().getProcessEngineConfiguration();
      return new FlowableWorkflowStarter(
          engine.getRuntimeService(),
          engine.getRepositoryService(),
          engine.getHistoryService(),
          new SignalSubscriptions(engine.getRuntimeService(), engine.getRepositoryService()),
          records);
    }
  }

  private static StartRecords records() {
    return new JdbiStartRecords(Entity.getJdbi());
  }

  // A workflow on tables whose filter lets only the fixture's table through, so other tests'
  // tables do not run it.
  private static Fixture fixture(TestNamespace ns) {
    Table table =
        TableTestFactory.createWithName(
            ns,
            DatabaseSchemaTestFactory.createSimple(
                    ns, DatabaseServiceTestFactory.createPostgres(ns))
                .getFullyQualifiedName(),
            "started");
    String name = "startOnce" + UUID.randomUUID().toString().substring(0, 8);
    String json =
        """
        {"name":"%s",
         "description":"Starts once per event.",
         "trigger":{"type":"eventBasedEntity",
           "config":{"entityTypes":["table"],"events":["Created"],"exclude":[],
                     "filter":{"table":"{\\"!=\\":[{\\"var\\":\\"id\\"},\\"%s\\"]}"}},
           "output":["relatedEntity","updatedBy"]},
         "nodes":[{"type":"startEvent","subType":"startEvent","name":"Start"},
                  {"type":"endEvent","subType":"endEvent","name":"End"}],
         "edges":[{"from":"Start","to":"End"}]}
        """
            .formatted(name, table.getId());
    WorkflowDefinition workflow =
        ns.trackRoot(
            Entity.WORKFLOW_DEFINITION,
            SdkClients.adminClient()
                .workflowDefinitions()
                .create(JsonUtils.readValue(json, CreateWorkflowDefinition.class)));
    return new Fixture(workflow, table);
  }

  // Trigger processes only: the run's main process inherits the business key.
  private static long runsOf(WorkflowStart start) {
    return WorkflowHandler.getInstance()
        .getProcessEngineConfiguration()
        .getHistoryService()
        .createHistoricProcessInstanceQuery()
        .processDefinitionKey(start.triggerProcessKey())
        .processInstanceBusinessKey(start.runId().toString())
        .count();
  }

  private static CompletableFuture<Outcome> racer(
      Fixture fixture, WorkflowStart start, CyclicBarrier together) {
    return CompletableFuture.supplyAsync(
        () -> {
          await(together);
          return fixture.starter(records()).start(start);
        });
  }

  private static void await(CyclicBarrier barrier) {
    try {
      barrier.await();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
