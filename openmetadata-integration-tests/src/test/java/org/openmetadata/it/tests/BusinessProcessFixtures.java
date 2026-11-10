package org.openmetadata.it.tests;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.BusinessProcessLinkChange;
import org.openmetadata.schema.api.data.BusinessProcessLinks;
import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.BusinessProcessPublicationStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.services.governance.BusinessProcessService;
import org.openmetadata.service.Entity;

/** The BPMN documents, business processes and principals the business process ITs share. */
final class BusinessProcessFixtures {
  static final String ADMIN = "admin";
  static final int MEBIBYTE = 1024 * 1024;
  private static final int PADDED_TASKS = 6;

  /** Start, then the task check, which reads the data store orders, then end. Nothing to fix. */
  static final String ORDER =
      process(
          """
          <startEvent id="start"/>
          <task id="check" name="Check order">
            <dataInputAssociation><sourceRef>orders</sourceRef></dataInputAssociation>
          </task>
          <endEvent id="end"/>
          <dataStoreReference id="orders" name="Orders"/>
          <sequenceFlow id="f1" sourceRef="start" targetRef="check"/>
          <sequenceFlow id="f2" sourceRef="check" targetRef="end"/>
          """);

  /** {@link #ORDER} with check renamed and the task ship between it and end. */
  static final String ORDER_WITH_SHIPPING =
      process(
          """
          <startEvent id="start"/>
          <task id="check" name="Check the order">
            <dataInputAssociation><sourceRef>orders</sourceRef></dataInputAssociation>
          </task>
          <task id="ship" name="Ship order"/>
          <endEvent id="end"/>
          <dataStoreReference id="orders" name="Orders"/>
          <sequenceFlow id="f1" sourceRef="start" targetRef="check"/>
          <sequenceFlow id="f2" sourceRef="check" targetRef="ship"/>
          <sequenceFlow id="f3" sourceRef="ship" targetRef="end"/>
          """);

  /** {@link #ORDER} without the data store orders. */
  static final String ORDER_WITHOUT_STORE =
      process(
          """
          <startEvent id="start"/>
          <task id="check" name="Check order"/>
          <endEvent id="end"/>
          <sequenceFlow id="f1" sourceRef="start" targetRef="check"/>
          <sequenceFlow id="f2" sourceRef="check" targetRef="end"/>
          """);

  /** A user and the client that signs in as them. */
  record Principal(User user, OpenMetadataClient client) {
    BusinessProcessService processes() {
      return client.businessProcesses();
    }

    EntityReference reference() {
      return user.getEntityReference();
    }
  }

  /** What a links response shows of one link. */
  record Shown(String elementId, UUID entityId, boolean isDangling, boolean isDeleted) {
    static Shown of(String elementId, UUID entityId) {
      return new Shown(elementId, entityId, false, false);
    }
  }

  private BusinessProcessFixtures() {}

  /** One process with the id {@code p} holding {@code body}. */
  static String process(String body) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
        + " targetNamespace=\"http://example.com/it\" id=\"definitions\">"
        + "<process id=\"p\">"
        + body
        + "</process></definitions>";
  }

  /**
   * A publishable document of exactly {@code size} bytes: a chain of tasks whose documentation
   * pads it out. One text may hold at most 1,048,576 characters, so the padding is spread.
   */
  static byte[] documentOfSize(int size) {
    int padding = size - paddedDocument(0, 0).length();
    return bytes(paddedDocument(padding / PADDED_TASKS, padding % PADDED_TASKS));
  }

  private static String paddedDocument(int paddingPerTask, int extraPadding) {
    StringBuilder body = new StringBuilder("<startEvent id=\"start\"/><endEvent id=\"end\"/>");
    String previous = "start";
    for (int index = 0; index < PADDED_TASKS; index++) {
      String task = "t" + index;
      body.append("<task id=\"%s\"><documentation>".formatted(task))
          .append("x".repeat(paddingPerTask + (index == 0 ? extraPadding : 0)))
          .append("</documentation></task>")
          .append(flow(previous, task));
      previous = task;
    }
    return process(body.append(flow(previous, "end")).toString());
  }

  private static String flow(String source, String target) {
    return "<sequenceFlow id=\"to_%s\" sourceRef=\"%s\" targetRef=\"%s\"/>"
        .formatted(target, source, target);
  }

  static byte[] bytes(String xml) {
    return xml.getBytes(StandardCharsets.UTF_8);
  }

  static String sha256(byte[] document) {
    return DigestUtils.sha256Hex(document);
  }

  static String sha256(String xml) {
    return sha256(bytes(xml));
  }

  static BusinessProcessService processes() {
    return SdkClients.adminClient().businessProcesses();
  }

  static BusinessProcess create(TestNamespace ns, String baseName) {
    return processes().create(new CreateBusinessProcess().withName(ns.prefix(baseName)));
  }

  static BusinessProcess createOwnedBy(TestNamespace ns, String baseName, EntityReference owner) {
    return processes()
        .create(
            new CreateBusinessProcess().withName(ns.prefix(baseName)).withOwners(List.of(owner)));
  }

  /** A new business process whose draft is {@code xml}, saved by the admin. */
  static BusinessProcess drafted(TestNamespace ns, String baseName, String xml) {
    BusinessProcess process = create(ns, baseName);
    processes().saveDraft(process.getId(), bytes(xml), null);
    return process;
  }

  /** A new business process whose published document is {@code xml}, published by the admin. */
  static BusinessProcess published(TestNamespace ns, String baseName, String xml) {
    return processes().publish(drafted(ns, baseName, xml).getId(), sha256(xml));
  }

  /**
   * A new business process that publishes {@link #ORDER} with its data store orders linked to
   * {@code entity}.
   */
  static BusinessProcess publishedLinkedTo(
      TestNamespace ns, String baseName, EntityReference entity) {
    UUID id = drafted(ns, baseName, ORDER).getId();
    processes().changeLinks(id, adding(link("orders", entity)));
    return processes().publish(id, sha256(ORDER));
  }

  /** A JSON patch that sets the text at {@code path}. */
  static JsonNode setting(String path, String value) {
    JsonNodeFactory json = JsonNodeFactory.instance;
    return json.arrayNode()
        .add(json.objectNode().put("op", "add").put("path", path).put("value", value));
  }

  static BusinessProcessPublicationStatus statusOf(UUID id) {
    return processes().get(id.toString(), "publicationStatus").getPublicationStatus();
  }

  /** A link as a client names it: the element, and the id and type of the entity. */
  static BusinessProcessElementLink link(String elementId, EntityReference entity) {
    return new BusinessProcessElementLink()
        .withElementId(elementId)
        .withEntity(new EntityReference().withId(entity.getId()).withType(entity.getType()));
  }

  static BusinessProcessLinkChange adding(BusinessProcessElementLink... links) {
    return new BusinessProcessLinkChange().withAdd(List.of(links));
  }

  static BusinessProcessLinkChange removing(BusinessProcessElementLink... links) {
    return new BusinessProcessLinkChange().withRemove(List.of(links));
  }

  static List<Shown> shown(BusinessProcessLinks links) {
    return links.getLinks().stream()
        .map(
            link ->
                new Shown(
                    link.getElementId(),
                    link.getEntity().getId(),
                    link.getDangling(),
                    link.getDeleted()))
        .toList();
  }

  /** The names of the rows a business process keeps beside its entity row, sorted. */
  static List<String> extensionsOf(UUID id) {
    return Entity.getCollectionDAO()
        .entityExtensionDAO()
        .getExtensionNames(id, Entity.BUSINESS_PROCESS)
        .stream()
        .sorted()
        .toList();
  }

  /** How many entities the business process has a link row to, in the draft or published. */
  static int linkRowsOf(UUID id) {
    return Entity.getCollectionDAO()
        .relationshipDAO()
        .findTo(id, Entity.BUSINESS_PROCESS, Relationship.USES.ordinal())
        .size();
  }

  /** A user with no role and no team of their own. */
  static Principal user(TestNamespace ns) {
    return principal(ns, newUser(ns));
  }

  static Principal memberOf(TestNamespace ns, Team team) {
    return principal(ns, newUser(ns).withTeams(List.of(team.getId())));
  }

  static Team team(TestNamespace ns) {
    return ns.trackRoot(
        Entity.TEAM,
        SdkClients.adminClient()
            .teams()
            .create(
                new CreateTeam()
                    .withName("bp_team_" + ns.uniqueShortId())
                    .withTeamType(CreateTeam.TeamType.GROUP)));
  }

  /** Someone the catalog lets edit every business process, and who owns none. */
  static Principal editor(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = "bp_editor_" + ns.uniqueShortId();
    Rule editEvery =
        new Rule()
            .withName("editEveryBusinessProcess")
            .withResources(List.of(Entity.BUSINESS_PROCESS))
            .withOperations(List.of(MetadataOperation.EDIT_ALL, MetadataOperation.VIEW_ALL))
            .withEffect(Rule.Effect.ALLOW);
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(new CreatePolicy().withName(name).withRules(List.of(editEvery))));
    Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(name)
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    return principal(ns, newUser(ns).withRoles(List.of(role.getId())));
  }

  /** Signs in as a user another helper created. */
  static Principal signedIn(User user) {
    return new Principal(
        user, SdkClients.createClient(user.getName(), user.getEmail(), new String[] {}));
  }

  private static CreateUser newUser(TestNamespace ns) {
    String name = "bp_" + ns.uniqueShortId();
    return new CreateUser().withName(name).withEmail(name + "@test.openmetadata.org");
  }

  private static Principal principal(TestNamespace ns, CreateUser create) {
    return signedIn(ns.trackRoot(Entity.USER, SdkClients.adminClient().users().create(create)));
  }
}
