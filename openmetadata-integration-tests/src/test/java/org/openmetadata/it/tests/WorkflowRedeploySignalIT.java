package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Every update of a workflow definition redeploys it. An entity event handled while the workflow
 * redeploys must still start the workflow: the signal used to reach no live trigger version, so
 * the entity silently stayed in the stage it was created in.
 *
 * <p>The workflow's trigger filter excludes every domain whose name lacks the test's namespaced
 * marker, so domains other classes create never start it.
 */
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(
    value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
public class WorkflowRedeploySignalIT {
  private static final String WORKFLOWS_PATH = "/v1/governance/workflowDefinitions";
  private static final String WORKFLOW_CONSUMER_PATH =
      "/v1/events/subscriptions/name/WorkflowEventConsumer/diagnosticInfo";
  private static final String MARKER = "redeployed";
  private static final int DOMAINS_CREATED_DURING_REDEPLOYS = 30;
  private static final Duration CREATE_INTERVAL = Duration.ofMillis(300);
  private static final Duration REDEPLOYING_AFTER_CREATES = Duration.ofSeconds(15);
  private static final Duration STATUS_TIMEOUT = Duration.ofMinutes(3);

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
      awaitEventsHandled();

      changeWorkflowState(workflow, "resume");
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
   * Creates marked domains while the workflow redeploys, and keeps redeploying a while after:
   * the workflow consumer handles the events after the domains are created.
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
      for (int i = 0; i < DOMAINS_CREATED_DURING_REDEPLOYS; i++) {
        domains.add(createDomain(ns, marker + i));
        Thread.sleep(CREATE_INTERVAL.toMillis());
      }
      Thread.sleep(REDEPLOYING_AFTER_CREATES.toMillis());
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
   * Waits until the workflow consumer has handled every event so far. It can be far behind: it waits
   * 30 seconds at each event number that a rolled back change took and never filled.
   */
  private static void awaitEventsHandled() {
    long latest = workflowConsumer().get("latestOffset").asLong();
    Awaitility.await("the workflow consumer handles the events up to " + latest)
        .atMost(STATUS_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .until(() -> workflowConsumer().get("currentOffset").asLong() >= latest);
  }

  private static JsonNode workflowConsumer() {
    return JsonUtils.readTree(execute(HttpMethod.GET, WORKFLOW_CONSUMER_PATH, null));
  }

  private static void awaitWorkflowSetDraft(List<Domain> domains) {
    try {
      Awaitility.await("the workflow sets every marked domain to Draft")
          .atMost(STATUS_TIMEOUT)
          .pollInterval(Duration.ofSeconds(2))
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
