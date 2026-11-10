package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.api.data.BusinessProcessLinkChange;
import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.services.governance.BusinessProcessService;
import org.openmetadata.service.Entity;

/**
 * Agents read the published version of a business process, and only the links its viewer may see.
 * The diagram links one table the restricted caller can view and one it cannot.
 */
class McpBusinessProcessIT extends McpTestBase {
  private static final String RESTRICTED_TAG = "PII.Sensitive";

  private static final String PUBLISHED =
      document(
          """
          <startEvent id="start"/>
          <task id="check" name="Check order">
            <dataInputAssociation><sourceRef>orders</sourceRef></dataInputAssociation>
          </task>
          <task id="audit" name="Audit">
            <dataOutputAssociation><targetRef>secret</targetRef></dataOutputAssociation>
          </task>
          <endEvent id="end"/>
          <dataStoreReference id="orders" name="Orders"/>
          <dataStoreReference id="secret" name="Secret"/>
          <sequenceFlow id="f1" sourceRef="start" targetRef="check"/>
          <sequenceFlow id="f2" sourceRef="check" targetRef="audit"/>
          <sequenceFlow id="f3" sourceRef="audit" targetRef="end"/>
          """);

  private static final String LATER_DRAFT =
      PUBLISHED.replace(
          "<endEvent id=\"end\"/>",
          "<task id=\"draftOnly\" name=\"Only in the draft\"/><endEvent id=\"end\"/>");

  private static Table visibleTable;
  private static Table hiddenTable;
  private static BusinessProcess process;
  private static BusinessProcess unpublished;
  private static String restrictedToken;

  @BeforeAll
  static void setup() throws Exception {
    initAuth();
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    visibleTable = createServiceDatabaseSchemaTable("mcp_bp_visible");
    hiddenTable = createServiceDatabaseSchemaTable("mcp_bp_hidden");
    patch(
        "tables/" + hiddenTable.getId(),
        """
        [{"op":"add","path":"/tags/0","value":{"tagFQN":"%s","source":"Classification",\
        "labelType":"Manual","state":"Confirmed"}}]"""
            .formatted(RESTRICTED_TAG));

    BusinessProcessService processes = SdkClients.adminClient().businessProcesses();
    process = processes.create(new CreateBusinessProcess().withName("mcp_bp_" + suffix));
    processes.saveDraft(process.getId(), PUBLISHED.getBytes(StandardCharsets.UTF_8), null);
    processes.changeLinks(
        process.getId(),
        new BusinessProcessLinkChange()
            .withAdd(List.of(link("orders", visibleTable), link("secret", hiddenTable))));
    processes.publish(process.getId(), DigestUtils.sha256Hex(PUBLISHED));
    processes.saveDraft(
        process.getId(),
        LATER_DRAFT.getBytes(StandardCharsets.UTF_8),
        DigestUtils.sha256Hex(PUBLISHED));

    unpublished = processes.create(new CreateBusinessProcess().withName("mcp_bp_new_" + suffix));
    restrictedToken = bearerFor(createRestrictedUser(suffix));
  }

  @Test
  void outline_listsTheStepsOfThePublishedDocumentWithTheirLinks() throws Exception {
    JsonNode outline = call("get_business_process", Map.of("fqn", process.getName()), authToken);

    assertThat(outline.path("hiddenLinks").asInt()).isZero();
    assertThat(outline.path("document").path("sha256").asText())
        .isEqualTo(DigestUtils.sha256Hex(PUBLISHED));
    assertThat(stepIds(outline)).containsExactly("start", "check", "audit", "end");
    assertThat(step(outline, "check").path("reads"))
        .extracting(JsonNode::asText)
        .containsExactly("table:" + visibleTable.getFullyQualifiedName());
    assertThat(step(outline, "audit").path("writes"))
        .extracting(JsonNode::asText)
        .containsExactly("table:" + hiddenTable.getFullyQualifiedName());
    assertThat(step(outline, "check").path("next").get(0).path("to").asText()).isEqualTo("audit");
  }

  @Test
  void outline_dropsAndCountsTheLinksTheCallerCannotView() throws Exception {
    JsonNode outline =
        call("get_business_process", Map.of("fqn", process.getName()), restrictedToken);

    assertThat(outline.path("hiddenLinks").asInt()).isEqualTo(1);
    assertThat(step(outline, "check").path("reads"))
        .extracting(JsonNode::asText)
        .containsExactly("table:" + visibleTable.getFullyQualifiedName());
    assertThat(step(outline, "audit").has("writes")).isFalse();
    assertThat(outline.toString()).doesNotContain(hiddenTable.getFullyQualifiedName());
  }

  @Test
  void focusOnAnAssetKeepsTheStepsAroundIt_andOnAHiddenOneFindsNothing() throws Exception {
    Map<String, Object> focusOnHidden =
        Map.of("fqn", process.getName(), "focus", hiddenTable.getFullyQualifiedName(), "hops", 0);

    JsonNode asAdmin = call("get_business_process", focusOnHidden, authToken);
    JsonNode asRestricted = call("get_business_process", focusOnHidden, restrictedToken);

    assertThat(stepIds(asAdmin)).containsExactly("audit");
    assertThat(asRestricted.path("processes")).isEmpty();
    assertThat(asRestricted.path("message").asText())
        .startsWith("Nothing in this business process matches focus");
    assertThat(asRestricted.toString()).doesNotContain("audit");
  }

  @Test
  void entityDetails_leaveTheDraftSummaryOutForACallerWithoutEditAll() throws Exception {
    Map<String, Object> request =
        Map.of("entityType", Entity.BUSINESS_PROCESS, "fqn", process.getName());

    JsonNode asAdmin = call("get_entity_details", request, authToken);
    JsonNode asRestricted = call("get_entity_details", request, restrictedToken);

    assertThat(asAdmin.path("draft").path("sha256").asText())
        .isEqualTo(DigestUtils.sha256Hex(LATER_DRAFT));
    assertThat(asRestricted.has("draft")).as(asRestricted.toString()).isFalse();
    assertThat(asRestricted.path("publicationStatus").asText()).isEqualTo("UnpublishedChanges");
  }

  @Test
  void bpmn_returnsThePublishedXmlNotTheDraft() throws Exception {
    JsonNode bpmn =
        call("get_business_process", Map.of("fqn", process.getName(), "format", "bpmn"), authToken);

    assertThat(bpmn.path("xml").asText()).isEqualTo(PUBLISHED);
    assertThat(bpmn.path("xml").asText()).doesNotContain("draftOnly");
  }

  @Test
  void outline_ofABusinessProcessNobodyPublishedIsAnError() throws Exception {
    JsonNode failure =
        executeMcpRequest(
            McpTestUtils.createToolCallRequest(
                "get_business_process", Map.of("fqn", unpublished.getName())),
            authToken);

    assertThat(failure.path("result").path("isError").asBoolean()).isTrue();
    assertThat(failure.path("result").path("content").get(0).path("text").asText())
        .contains("has no published document yet");
  }

  @Test
  void assetRead_listsTheBusinessProcessesThatUseIt() throws Exception {
    Map<String, Object> request =
        Map.of(
            "entityType",
            Entity.TABLE,
            "fqn",
            visibleTable.getFullyQualifiedName(),
            "include",
            List.of("processes"));

    JsonNode asAdmin = call("get_entity_details", request, authToken);
    JsonNode asRestricted = call("get_entity_details", request, restrictedToken);

    for (JsonNode read : List.of(asAdmin, asRestricted)) {
      assertThat(read.path("processesTotal").asInt()).isEqualTo(1);
      assertThat(read.path("processesTruncated").asBoolean()).isFalse();
      assertThat(read.path("processes").get(0).path("businessProcess").asText())
          .isEqualTo(process.getName());
      assertThat(read.path("processes").get(0).path("steps"))
          .containsExactly(
              OBJECT_MAPPER.readTree(
                  "{\"id\":\"check\",\"name\":\"Check order\",\"access\":\"reads\"}"));
    }
  }

  @Test
  void agentsCannotPatchTheDocumentOrCreateBusinessProcesses() throws Exception {
    JsonNode patch =
        executeMcpRequest(
            McpTestUtils.createPatchEntityToolCall(
                Entity.BUSINESS_PROCESS,
                process.getName(),
                "[{\"op\":\"replace\",\"path\":\"/document/sha256\",\"value\":\"x\"}]"),
            authToken);
    JsonNode create =
        executeMcpRequest(
            McpTestUtils.createToolCallRequest(
                "create_entity",
                Map.of("entityType", Entity.BUSINESS_PROCESS, "name", "mcp_bp_agent_made")),
            authToken);

    assertThat(patch.path("result").path("isError").asBoolean()).isTrue();
    assertThat(patch.path("result").path("content").get(0).path("text").asText())
        .contains("its document is uploaded, edited and published in the OpenMetadata UI");
    assertThat(create.path("result").path("isError").asBoolean()).isTrue();
    assertThat(create.path("result").path("content").get(0).path("text").asText())
        .contains("business processes are drawn and published in the OpenMetadata UI");
  }

  private JsonNode call(String tool, Map<String, Object> arguments, String token) throws Exception {
    JsonNode response =
        executeMcpRequest(McpTestUtils.createToolCallRequest(tool, arguments), token);
    assertThat(response.path("result").path("isError").asBoolean(false))
        .as(response.toString())
        .isFalse();
    return OBJECT_MAPPER.readTree(
        response.path("result").path("content").get(0).path("text").asText());
  }

  private static List<String> stepIds(JsonNode outline) {
    return StreamSupport.stream(outline.path("processes").spliterator(), false)
        .flatMap(process -> StreamSupport.stream(process.path("steps").spliterator(), false))
        .map(step -> step.path("id").asText())
        .toList();
  }

  private static JsonNode step(JsonNode outline, String id) {
    return StreamSupport.stream(outline.path("processes").spliterator(), false)
        .flatMap(process -> StreamSupport.stream(process.path("steps").spliterator(), false))
        .filter(step -> id.equals(step.path("id").asText()))
        .findFirst()
        .orElseThrow();
  }

  private static BusinessProcessElementLink link(String elementId, Table table) {
    return new BusinessProcessElementLink()
        .withElementId(elementId)
        .withEntity(new EntityReference().withId(table.getId()).withType(Entity.TABLE));
  }

  private static String document(String body) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
        + " targetNamespace=\"http://example.com/it\" id=\"definitions\">"
        + "<process id=\"p\">"
        + body
        + "</process></definitions>";
  }

  /** Views the whole catalog, except the tables tagged as restricted. */
  private static User createRestrictedUser(String suffix) throws Exception {
    List<MetadataOperation> viewOperations =
        List.of(MetadataOperation.VIEW_BASIC, MetadataOperation.VIEW_ALL);
    Rule allowCatalog =
        new Rule()
            .withName("AllowCatalog")
            .withResources(List.of("All"))
            .withOperations(viewOperations)
            .withEffect(Rule.Effect.ALLOW);
    Rule denyRestricted =
        new Rule()
            .withName("DenyRestrictedTables")
            .withResources(List.of(Entity.TABLE))
            .withOperations(viewOperations)
            .withCondition("matchAnyTag('%s')".formatted(RESTRICTED_TAG))
            .withEffect(Rule.Effect.DENY);
    Policy policy =
        post(
            "policies",
            new CreatePolicy()
                .withName("mcp_bp_policy_" + suffix)
                .withRules(List.of(allowCatalog, denyRestricted)),
            Policy.class);
    Role role =
        post(
            "roles",
            new CreateRole()
                .withName("mcp_bp_role_" + suffix)
                .withPolicies(List.of(policy.getFullyQualifiedName())),
            Role.class);
    String name = "mcp_bp_restricted_" + suffix;
    return post(
        "users",
        new CreateUser()
            .withName(name)
            .withEmail("%s@test.openmetadata.org".formatted(name))
            .withRoles(List.of(role.getId())),
        User.class);
  }

  private static String bearerFor(User user) {
    String email = user.getEmail();
    return "Bearer %s".formatted(JwtAuthProvider.tokenFor(email, email, new String[] {}, 3_600));
  }
}
