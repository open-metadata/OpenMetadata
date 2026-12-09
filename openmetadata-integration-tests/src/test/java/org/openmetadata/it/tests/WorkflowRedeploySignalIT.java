package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.jdbi3.AccessControlDAOs.ChangeEventDAO.ChangeEventRecord;

/**
 * Every update of a workflow definition redeploys it. An entity event handled while the workflow
 * redeploys must still start the workflow: the signal used to reach no live trigger version, so
 * the entity silently stayed in the stage it was created in.
 *
 * <p>Isolated because the workflow it deploys applies to every marked domain created meanwhile.
 */
@Isolated
@Execution(ExecutionMode.SAME_THREAD)
@ExtendWith(TestNamespaceExtension.class)
public class WorkflowRedeploySignalIT {
  private static final String WORKFLOWS_PATH = "/v1/governance/workflowDefinitions";
  private static final String MARKER = "redeployed";
  private static final int DOMAINS_CREATED_DURING_REDEPLOYS = 30;
  private static final Duration CREATE_INTERVAL = Duration.ofMillis(300);
  private static final Duration STATUS_TIMEOUT = Duration.ofMinutes(3);
  private static final String WORKFLOW_CONSUMER = "WorkflowEventConsumer";
  private static final int CREATED_EVENTS_READ = 1000;

  @Test
  void entityCreatedWhileItsWorkflowRedeploysStillStartsTheWorkflow(TestNamespace ns)
      throws Exception {
    String marker = ns.prefix(MARKER);
    ObjectNode request = stageWorkflowRequest(ns, marker);
    JsonNode workflow = JsonUtils.readTree(execute(HttpMethod.POST, WORKFLOWS_PATH, request));
    try {
      List<Domain> domains = createDomainsWhileRedeploying(ns, marker, request);
      assertTrue(
          domains.stream().noneMatch(domain -> domain.getEntityStatus() == EntityStatus.DRAFT),
          "Draft must come from the workflow, not from the stage a domain is created in");

      awaitWorkflowSetDraft(domains);
    } finally {
      deleteWorkflow(workflow);
    }
  }

  @Test
  void suspendedWorkflowRedeployedTakesNoSignal(TestNamespace ns) throws Exception {
    String marker = ns.prefix(MARKER);
    ObjectNode request = stageWorkflowRequest(ns, marker);
    JsonNode workflow = JsonUtils.readTree(execute(HttpMethod.POST, WORKFLOWS_PATH, request));
    try {
      changeWorkflowState(workflow, "suspend");
      List<Domain> whileSuspended = createDomainsWhileRedeploying(ns, marker, request);

      changeWorkflowState(workflow, "resume");
      // One consumer handles the events in order: once this domain reaches the workflow, every
      // event of the domains created while it was suspended has been handled too.
      awaitWorkflowSetDraft(List.of(createDomain(ns, marker + "resumed")));
      Map<String, EntityStatus> started =
          whileSuspended.stream()
              .map(domain -> SdkClients.adminClient().domains().get(domain.getId().toString()))
              .filter(domain -> domain.getEntityStatus() == EntityStatus.DRAFT)
              .collect(Collectors.toMap(Domain::getName, Domain::getEntityStatus));
      assertTrue(started.isEmpty(), "A suspended workflow started for " + started.keySet());
    } finally {
      deleteWorkflow(workflow);
    }
  }

  /**
   * Creates marked domains while the workflow redeploys, and keeps redeploying until the workflow
   * consumer has handled every one of them: it handles the events after the domains are created.
   */
  private static List<Domain> createDomainsWhileRedeploying(
      TestNamespace ns, String marker, ObjectNode request) throws Exception {
    AtomicBoolean redeploy = new AtomicBoolean(true);
    AtomicInteger redeploys = new AtomicInteger();
    ObjectNode own = request.deepCopy();
    CompletableFuture<Void> redeploying =
        CompletableFuture.runAsync(
            () -> {
              while (redeploy.get()) {
                own.put("description", "Redeploy " + redeploys.incrementAndGet());
                execute(HttpMethod.PUT, WORKFLOWS_PATH, own);
              }
            });
    List<Domain> domains = new ArrayList<>();
    try {
      long offsetBeforeDomains = Entity.getCollectionDAO().changeEventDAO().getLatestOffset();
      for (int i = 0; i < DOMAINS_CREATED_DURING_REDEPLOYS; i++) {
        domains.add(createDomain(ns, marker + i));
        Thread.sleep(CREATE_INTERVAL.toMillis());
      }
      awaitWorkflowConsumerHandled(domains, offsetBeforeDomains);
    } finally {
      redeploy.set(false);
      // A PUT still in flight would recreate the workflow after the test deletes it.
      redeploying.exceptionally(ignored -> null).join();
    }
    redeploying.get();
    assertTrue(redeploys.get() > 1, "the workflow must redeploy while the domains are created");
    return domains;
  }

  /**
   * The consumer sends an event's signal before it moves its position past the event, so once its
   * position passes the created event of every domain, each signal was sent while redeploying.
   */
  private static void awaitWorkflowConsumerHandled(List<Domain> domains, long offsetBeforeDomains) {
    UUID consumerId =
        SdkClients.adminClient().eventSubscriptions().getByName(WORKFLOW_CONSUMER).getId();
    Awaitility.await("the workflow consumer to handle the created event of every domain")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(500))
        .atMost(STATUS_TIMEOUT)
        .until(() -> handledEveryCreatedEvent(consumerId, domains, offsetBeforeDomains));
  }

  private static boolean handledEveryCreatedEvent(
      UUID consumerId, List<Domain> domains, long offsetBeforeDomains) {
    List<Long> offsets = createdEventOffsets(domains, offsetBeforeDomains);
    return offsets.size() == domains.size() && positionOf(consumerId) >= Collections.max(offsets);
  }

  // A create's change event is written after its request returns, so it may not be there yet.
  private static List<Long> createdEventOffsets(List<Domain> domains, long offsetBeforeDomains) {
    Set<UUID> ids = domains.stream().map(Domain::getId).collect(Collectors.toSet());
    return Entity.getCollectionDAO()
        .changeEventDAO()
        .listAfter(
            EventType.ENTITY_CREATED,
            List.of(Entity.DOMAIN),
            0L,
            Long.MAX_VALUE,
            offsetBeforeDomains,
            CREATED_EVENTS_READ)
        .stream()
        .filter(record -> ids.contains(entityIdOf(record)))
        .map(ChangeEventRecord::offset)
        .toList();
  }

  private static UUID entityIdOf(ChangeEventRecord record) {
    return JsonUtils.readValue(record.json(), ChangeEvent.class).getEntityId();
  }

  private static long positionOf(UUID consumerId) {
    String stored =
        Entity.getCollectionDAO()
            .eventSubscriptionDAO()
            .getSubscriberExtension(consumerId.toString(), LedgerKeys.POSITION);
    return stored == null
        ? -1L
        : JsonUtils.readValue(stored, EventSubscriptionOffset.class).getCurrentOffset();
  }

  private static void awaitWorkflowSetDraft(List<Domain> domains) {
    try {
      Awaitility.await("the workflow sets every marked domain to Draft")
          .atMost(STATUS_TIMEOUT)
          .pollDelay(Duration.ZERO)
          .pollInterval(Duration.ofMillis(500))
          .until(() -> notDraft(domains).isEmpty());
    } catch (ConditionTimeoutException timeout) {
      throw new AssertionError(
          "Domains created during the redeploys never reached the workflow: " + notDraft(domains),
          timeout);
    }
  }

  private static Map<String, EntityStatus> notDraft(List<Domain> domains) {
    return domains.stream()
        .map(domain -> SdkClients.adminClient().domains().get(domain.getId().toString()))
        .filter(domain -> domain.getEntityStatus() != EntityStatus.DRAFT)
        .collect(Collectors.toMap(Domain::getName, Domain::getEntityStatus));
  }

  /** Sets every marked domain to Draft; its trigger filter excludes all other domains. */
  private static ObjectNode stageWorkflowRequest(TestNamespace ns, String marker) {
    JsonNodeFactory json = JsonNodeFactory.instance;
    ObjectNode trigger = json.objectNode().put("type", "eventBasedEntity");
    ObjectNode config = trigger.putObject("config");
    config.putArray("entityTypes").add(Entity.DOMAIN);
    config.putArray("events").add("Created");
    config.putArray("exclude").add(Entity.FIELD_ENTITY_STATUS);
    config
        .putObject("filter")
        .put(Entity.DOMAIN, "{\"!\":[{\"in\":[\"" + marker + "\",{\"var\":\"name\"}]}]}");
    trigger.putArray("output").add("relatedEntity").add("updatedBy");

    ArrayNode nodes = json.arrayNode();
    nodes.addObject().put("type", "startEvent").put("subType", "startEvent").put("name", "start");
    ObjectNode setDraft =
        nodes
            .addObject()
            .put("type", "automatedTask")
            .put("subType", "setEntityAttributeTask")
            .put("name", "setDraft");
    setDraft.putObject("config").put("fieldName", "status").put("fieldValue", "Draft");
    setDraft
        .putObject("inputNamespaceMap")
        .put("relatedEntity", "global")
        .put("updatedBy", "global");
    nodes.addObject().put("type", "endEvent").put("subType", "endEvent").put("name", "end");

    ArrayNode edges = json.arrayNode();
    edges.addObject().put("from", "start").put("to", "setDraft");
    edges.addObject().put("from", "setDraft").put("to", "end");

    ObjectNode workflow = json.objectNode();
    workflow.put("name", ns.prefix("redeployWorkflow"));
    workflow.put("displayName", "Redeployed workflow");
    workflow.put("description", "Sets marked domains to Draft");
    workflow.set("trigger", trigger);
    workflow.set("nodes", nodes);
    workflow.set("edges", edges);
    workflow.putObject("config").put("storeStageStatus", false);
    return workflow;
  }

  private static Domain createDomain(TestNamespace ns, String name) {
    return ns.trackRoot(
        Entity.DOMAIN,
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Domain created while its workflow redeploys")));
  }

  private static void changeWorkflowState(JsonNode workflow, String action) {
    execute(
        HttpMethod.PUT,
        WORKFLOWS_PATH + "/name/" + workflow.get("name").asText() + "/" + action,
        new HashMap<>());
  }

  private static void deleteWorkflow(JsonNode workflow) {
    execute(
        HttpMethod.DELETE,
        WORKFLOWS_PATH + "/" + workflow.get("id").asText() + "?hardDelete=true&recursive=true",
        null);
  }

  private static String execute(HttpMethod method, String path, Object body) {
    return SdkClients.adminClient().getHttpClient().executeForString(method, path, body);
  }
}
