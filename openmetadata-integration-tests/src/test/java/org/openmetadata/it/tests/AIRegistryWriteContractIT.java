package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.factories.AIRegistryAssetTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@ExtendWith(TestNamespaceExtension.class)
class AIRegistryWriteContractIT {
  @ParameterizedTest
  @CsvSource({
    "aiApplication,aiApplications,applicationType",
    "llmModel,llmModels,baseModel",
    "mcpServer,mcpServers,serverType",
    "promptTemplate,promptTemplates,templateContent",
    "aiSkill,aiSkills,instructions"
  })
  void requiredFieldsSurviveRejectedPatches(
      String type, String collection, String field, TestNamespace ns) {
    String path = "/v1/" + collection;
    var request = AIRegistryAssetTestFactory.createRequest(type, ns.shortPrefix("required"), ns);
    JsonNode entity = create(type, path, request, ns);
    String item = path + "/" + entity.path("id").asText();
    var remove = List.of(Map.of("op", "remove", "path", "/" + field));
    invalid(HttpMethod.PATCH, item, remove, field);
    assertEquals(entity.get(field), http(HttpMethod.GET, item, null).get(field));
  }

  @Test
  void modelDefaultsAndRoundTripsWorkflowStatus(TestNamespace ns) {
    String path = "/v1/llmModels";
    var request =
        AIRegistryAssetTestFactory.createRequest("llmModel", ns.shortPrefix("roundtrip"), ns);
    request.put("governanceStatus", "PendingReview");
    JsonNode created = create("llmModel", path + "?asDraft=true", request, ns);
    String item = path + "/" + created.path("id").asText();
    assertEquals("BaseModel", created.path("modelType").asText());
    JsonNode stored = http(HttpMethod.GET, item, null);
    request.put("governanceStatus", stored.path("governanceStatus").asText());
    request.put("modelVersion", "next");
    JsonNode updated = http(HttpMethod.PUT, path, request);
    assertEquals(stored.path("entityStatus"), updated.path("entityStatus"));
    assertEquals("next", http(HttpMethod.GET, item, null).path("modelVersion").asText());
    var echo =
        List.of(
            Map.of(
                "op",
                "replace",
                "path",
                "/governanceStatus",
                "value",
                stored.path("governanceStatus").asText()));
    assertEquals(
        stored.path("governanceStatus"),
        http(HttpMethod.PATCH, item, echo).path("governanceStatus"));
    request.remove("governanceStatus");
    http(HttpMethod.PUT, path, request);
    assertEquals(
        stored.path("governanceStatus"), http(HttpMethod.GET, item, null).path("governanceStatus"));
    var change = List.of(Map.of("op", "replace", "path", "/governanceStatus", "value", "Rejected"));
    denied(HttpMethod.PATCH, item, change);
    request.put("governanceStatus", "Rejected");
    denied(HttpMethod.PUT, path, request);
    assertEquals(
        stored.path("governanceStatus"), http(HttpMethod.GET, item, null).path("governanceStatus"));
  }

  @Test
  void modelUpsertDefaultsNewModelsAndRetainsAnExistingType(TestNamespace ns) {
    String path = "/v1/llmModels";
    var request =
        AIRegistryAssetTestFactory.createRequest("llmModel", ns.shortPrefix("upsert"), ns);
    JsonNode created = http(HttpMethod.PUT, path, request);
    assertEquals("BaseModel", created.path("modelType").asText());
    request.put("modelType", "FineTuned");
    http(HttpMethod.PUT, path, request);
    request.remove("modelType");
    request.put("modelVersion", "updated");
    http(HttpMethod.PUT, path, request);
    assertEquals(
        "FineTuned",
        http(HttpMethod.GET, path + "/" + created.path("id").asText(), null)
            .path("modelType")
            .asText());
  }

  @ParameterizedTest
  @CsvSource({
    "aiApplication,aiApplications,biasMetrics,overallBiasScore",
    "mcpServer,mcpServers,usageMetrics,successRate"
  })
  void metricBoundsApplyOnEveryWrite(
      String type, String collection, String field, String metric, TestNamespace ns) {
    String path = "/v1/" + collection;
    var request = AIRegistryAssetTestFactory.createRequest(type, ns.shortPrefix("bounds"), ns);
    request.put(field, Map.of(metric, 1.01));
    invalid(HttpMethod.POST, path, request, metric);
    request.put(field, Map.of(metric, 1));
    JsonNode created = create(type, path, request, ns);
    String item = path + "/" + created.path("id").asText();
    request.put(field, Map.of(metric, -0.01));
    invalid(HttpMethod.PUT, path, request, metric);
    invalid(
        HttpMethod.PATCH,
        item,
        List.of(Map.of("op", "replace", "path", "/" + field + "/" + metric, "value", -0.01)),
        metric);
    assertEquals(1.0, http(HttpMethod.GET, item, null).path(field).path(metric).asDouble());
  }

  @ParameterizedTest
  @CsvSource({"llmModel,llmModels,mcpService", "mcpServer,mcpServers,llmService"})
  void wrongServiceTypeIsAFieldError(
      String type, String collection, String wrongType, TestNamespace ns) {
    String path = "/v1/" + collection;
    var request = AIRegistryAssetTestFactory.createRequest(type, ns.shortPrefix("service"), ns);
    JsonNode created = create(type, path, request, ns);
    String item = path + "/" + created.path("id").asText();
    String wrongCollection = wrongType.equals("llmService") ? "llmServices" : "mcpServices";
    String serviceType = wrongType.equals("llmService") ? "OpenAI" : "Mcp";
    var service =
        create(
            wrongType,
            "/v1/services/" + wrongCollection,
            Map.of("name", ns.shortPrefix("wrong"), "serviceType", serviceType),
            ns);
    invalid(
        HttpMethod.PATCH,
        item,
        List.of(
            Map.of(
                "op",
                "replace",
                "path",
                "/service",
                "value",
                Map.of("type", wrongType, "id", service.path("id").asText()))),
        "service");
    assertEquals(
        created.path("service").path("id"),
        http(HttpMethod.GET, item, null).path("service").path("id"));
  }

  @Test
  void emptyToolsUnknownComplianceFlagsAndBadEnumsNameTheField(TestNamespace ns) {
    var request = AIRegistryAssetTestFactory.createRequest("aiSkill", ns.shortPrefix("tools"), ns);
    JsonNode skill = create("aiSkill", "/v1/aiSkills", request, ns);
    invalid(
        HttpMethod.PATCH,
        "/v1/aiSkills/" + skill.path("id").asText(),
        List.of(Map.of("op", "add", "path", "/allowedTools", "value", List.of(""))),
        "allowedTools");
    var app =
        AIRegistryAssetTestFactory.createRequest("aiApplication", ns.shortPrefix("flags"), ns);
    app.put("applicationType", "InvalidApplicationType");
    invalid(HttpMethod.POST, "/v1/aiApplications", app, "applicationType");
    app.put("applicationType", "Agent");
    var record =
        Map.of(
            "framework",
            "EU_AI_Act",
            "status",
            "UnderReview",
            "euAIAct",
            Map.of("highRiskSystems", Map.of("unrecognizedFlag", true)));
    app.put(
        "governanceMetadata", Map.of("aiCompliance", Map.of("complianceRecords", List.of(record))));
    invalid(HttpMethod.POST, "/v1/aiApplications", app, "unrecognizedFlag");
    Object badGovernance = app.remove("governanceMetadata");
    JsonNode created = create("aiApplication", "/v1/aiApplications", app, ns);
    invalid(
        HttpMethod.PATCH,
        "/v1/aiApplications/" + created.path("id").asText(),
        List.of(Map.of("op", "add", "path", "/governanceMetadata", "value", badGovernance)),
        "unrecognizedFlag");
  }

  @Test
  void promptParentMustIdentifyAnExistingTemplate(TestNamespace ns) {
    String prompts = "/v1/promptTemplates";
    var request =
        AIRegistryAssetTestFactory.createRequest("promptTemplate", ns.shortPrefix("child"), ns);
    var parentRequest = new HashMap<>(request);
    parentRequest.put("name", ns.shortPrefix("parent"));
    String child =
        prompts + "/" + create("promptTemplate", prompts, request, ns).path("id").asText();
    String parent = create("promptTemplate", prompts, parentRequest, ns).path("id").asText();
    http(
        HttpMethod.PATCH,
        child,
        List.of(
            Map.of(
                "op",
                "add",
                "path",
                "/parentTemplate",
                "value",
                Map.of("id", parent, "type", "promptTemplate"))));
    assertEquals(
        parent, http(HttpMethod.GET, child, null).path("parentTemplate").path("id").asText());
    http(
        HttpMethod.PATCH,
        child,
        List.of(Map.of("op", "add", "path", "/metrics", "value", Map.of("successRate", 0.85))));
    invalid(
        HttpMethod.PATCH,
        child,
        List.of(Map.of("op", "replace", "path", "/parentTemplate/type", "value", "mcpServer")),
        "parentTemplate");
    request.put("templateContent", "Revised prompt");
    http(HttpMethod.PUT, prompts, request);
    JsonNode saved = http(HttpMethod.GET, child, null);
    assertEquals(parent, saved.path("parentTemplate").path("id").asText());
    assertEquals(0.85, saved.path("metrics").path("successRate").asDouble());
  }

  @ParameterizedTest
  @CsvSource({
    "aiApplication,aiApplications,/applicationType,Agent",
    "llmModel,llmModels,/baseModel,other",
    "mcpServer,mcpServers,/serverType,Database",
    "promptTemplate,promptTemplates,/templateContent,Other",
    "aiSkill,aiSkills,/instructions,Other"
  })
  @ResourceLock(
      value = SharedResourceLocks.GOVERNANCE_HOOK_WORKFLOWS,
      mode = ResourceAccessMode.READ)
  void aUserWhoMayEditOnlySomeAttributesCanRequestAReview(
      String type, String collection, String field, String value, TestNamespace ns) {
    final Map<String, Object> request =
        new HashMap<>(
            AIRegistryAssetTestFactory.createRequest(type, ns.shortPrefix("partial"), ns));
    request.put(
        "reviewers",
        List.of(Map.of("id", UserTestFactory.createUser(ns, "reviewer").getId(), "type", "user")));
    final String draft = List.of("promptTemplate", "aiSkill").contains(type) ? "" : "?asDraft=true";
    final String id = create(type, "/v1/" + collection + draft, request, ns).path("id").asText();
    final User editor = UserTestFactory.createUser(ns, "editor");
    final var reader =
        SdkClients.createClient(editor.getName(), editor.getEmail(), new String[] {})
            .getHttpClient();
    final var definition =
        JsonUtils.valueToTree(List.of(Map.of("op", "replace", "path", field, "value", value)));

    assertThrows(
        ForbiddenException.class,
        () ->
            reader.execute(
                HttpMethod.PATCH, "/v1/" + collection + "/" + id, definition, JsonNode.class));
    final JsonNode submitted =
        reader.execute(
            HttpMethod.POST,
            "/v1/aiGovernance/" + type + "/" + id + "/submitForReview",
            null,
            JsonNode.class);
    assertEquals("In Review", submitted.path("entityStatus").asText());
  }

  @ParameterizedTest
  @CsvSource({
    "stage,EditStatus",
    "view,ViewAll;ViewBasic",
    "task_only,EditAll;EditDescription;EditTags;EditGlossaryTerms;EditTier;EditCertification"
  })
  void aDeniedUserCannotRequestAReview(String label, String denied, TestNamespace ns) {
    final Map<String, Object> request =
        new HashMap<>(
            AIRegistryAssetTestFactory.createRequest("aiSkill", ns.shortPrefix(label), ns));
    request.put(
        "reviewers",
        List.of(Map.of("id", UserTestFactory.createUser(ns, "reviewer").getId(), "type", "user")));
    final String id = create("aiSkill", "/v1/aiSkills", request, ns).path("id").asText();
    final User user = userDenied(ns, label, List.of(denied.split(";")));
    final var caller =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {}).getHttpClient();

    assertThrows(
        ForbiddenException.class,
        () ->
            caller.execute(
                HttpMethod.POST,
                "/v1/aiGovernance/aiSkill/" + id + "/submitForReview",
                null,
                JsonNode.class));
    assertEquals(
        "Draft", http(HttpMethod.GET, "/v1/aiSkills/" + id, null).path("entityStatus").asText());
  }

  /** The edit right alone would admit the submission: a named deny must win over it. */
  @Test
  void aDeniedStageRefusesASubmitterWhoMayStillEditTheAsset(TestNamespace ns) {
    final Map<String, Object> request =
        new HashMap<>(
            AIRegistryAssetTestFactory.createRequest("aiSkill", ns.shortPrefix("editor"), ns));
    request.put(
        "reviewers",
        List.of(Map.of("id", UserTestFactory.createUser(ns, "reviewer").getId(), "type", "user")));
    final String id = create("aiSkill", "/v1/aiSkills", request, ns).path("id").asText();
    final User user = userDenied(ns, "editor", List.of("EditStatus"));
    final var caller =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {}).getHttpClient();
    final var description =
        JsonUtils.valueToTree(
            List.of(Map.of("op", "add", "path", "/description", "value", "Edited")));
    caller.execute(HttpMethod.PATCH, "/v1/aiSkills/" + id, description, JsonNode.class);

    assertThrows(
        ForbiddenException.class,
        () ->
            caller.execute(
                HttpMethod.POST,
                "/v1/aiGovernance/aiSkill/" + id + "/submitForReview",
                null,
                JsonNode.class));
    final JsonNode saved = http(HttpMethod.GET, "/v1/aiSkills/" + id, null);
    assertEquals("Edited", saved.path("description").asText());
    assertEquals("Draft", saved.path("entityStatus").asText());
  }

  private static User userDenied(TestNamespace ns, String label, List<String> operations) {
    final var admin = SdkClients.adminClient();
    final Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix(label + "_policy"))
                        .withRules(
                            List.of(
                                new Rule()
                                    .withName("deny")
                                    .withResources(List.of(Entity.AI_SKILL))
                                    .withOperations(
                                        operations.stream()
                                            .map(MetadataOperation::fromValue)
                                            .toList())
                                    .withEffect(Rule.Effect.DENY)))));
    final Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix(label + "_role"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    final String name = label + "_" + UUID.randomUUID().toString().substring(0, 8);
    return ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.om.org")
                    .withRoles(List.of(role.getId()))));
  }

  @ParameterizedTest
  @CsvSource({
    "aiApplication,aiApplications",
    "llmModel,llmModels",
    "mcpServer,mcpServers",
    "promptTemplate,promptTemplates",
    "aiSkill,aiSkills"
  })
  void aNameCannotBeBlank(String type, String collection, TestNamespace ns) {
    final Map<String, Object> request =
        new HashMap<>(AIRegistryAssetTestFactory.createRequest(type, ns.shortPrefix("blank"), ns));
    for (String name : List.of("   ", "\u00a0", "\u200b")) {
      request.put("name", name);
      invalid(HttpMethod.POST, "/v1/" + collection, request, "name");
    }
  }

  private static JsonNode create(
      String type, String path, Map<String, Object> body, TestNamespace ns) {
    JsonNode entity = http(HttpMethod.POST, path, body);
    // Deleting the service also deletes its models or servers.
    if (!type.equals("llmModel") && !type.equals("mcpServer")) {
      ns.trackRoot(type, UUID.fromString(entity.path("id").asText()));
    }
    return entity;
  }

  private static void invalid(HttpMethod method, String path, Object body, String field) {
    var error = assertThrows(OpenMetadataException.class, () -> http(method, path, body));
    assertTrue(error.getStatusCode() == 400 || error.getStatusCode() == 422, error.getMessage());
    assertTrue(error.getMessage().contains(field), error.getMessage());
  }

  private static void denied(HttpMethod method, String path, Object body) {
    assertEquals(
        403,
        assertThrows(OpenMetadataException.class, () -> http(method, path, body)).getStatusCode());
  }

  private static JsonNode http(HttpMethod method, String path, Object body) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            method,
            path,
            method == HttpMethod.PATCH ? JsonUtils.valueToTree(body) : body,
            JsonNode.class);
  }
}
