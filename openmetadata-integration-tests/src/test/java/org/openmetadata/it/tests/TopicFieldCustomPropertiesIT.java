package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.SearchDocs.awaitDoc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTopic;
import org.openmetadata.schema.api.data.UpdateColumn;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.CustomPropertyConfig;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.SchemaType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ReferenceRow;

/**
 * Custom properties on topic schema fields (the {@code topicField} type): written through the
 * column API or inline on create, and served by every topic read path, with reference values kept
 * in their own rows like table column values.
 */
@Execution(ExecutionMode.CONCURRENT)
@ResourceLock(
    value = SharedResourceLocks.TOPIC_FIELD_CUSTOM_PROPERTIES,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
public class TopicFieldCustomPropertiesIT {

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final String TOPIC_FIELD = "topicField";
  private static final String TEAM = "team";
  private static final String TOPIC_INDEX = "topic_search_index";
  private static final String WITH_EXTENSION = "messageSchema,extension";
  private static final String PAGED_WITH_EXTENSION = "/columns?fields=extension&limit=50";
  private static final Map<String, String> HARD_DELETE =
      Map.of("hardDelete", "true", "recursive", "true");

  private static Type stringType;
  private static Type entityReferenceType;
  private final Deque<Runnable> fixtureCleanups = new ArrayDeque<>();

  @BeforeAll
  static void setupTypes() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    stringType = getTypeByName(client, "string");
    entityReferenceType = getTypeByName(client, "entityReference");
  }

  @AfterEach
  void removeFixtures() {
    while (!fixtureCleanups.isEmpty()) {
      try {
        fixtureCleanups.pop().run();
      } catch (Exception ignored) {
        // Best-effort teardown: a cleanup failure must not mask the assertion result.
      }
    }
  }

  /** The UI offers the value editor to users with EditCustomFields; the column API must agree. */
  @Test
  void test_topicField_valueWrite_needsEditCustomFields(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String propName = ns.prefix("grade");
    addProperty(admin, propName, stringType, null);
    try {
      Topic topic = TopicTestFactory.createSimple(ns);
      String fieldFqn = topic.getFullyQualifiedName() + ".default";
      // DataConsumer, every user's default role, allows EditDescription but not EditCustomFields.
      OpenMetadataClient consumer = userClient(ns, "consumer", List.of());
      OpenMetadataClient editor = userClient(ns, "editor", List.of(topicRoleAllowing(ns).getId()));

      assertThrows(
          ForbiddenException.class,
          () -> updateField(consumer, fieldFqn, Map.of(propName, "gold")));
      updateField(editor, fieldFqn, Map.of(propName, "gold"));

      assertEquals("gold", valueOf(getField(admin, fieldFqn), propName));
    } finally {
      removeProperty(admin, propName);
    }
  }

  @Test
  void test_topicField_valueWrittenThroughColumnApi_isServedByEveryRead(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propName = ns.prefix("owner");
    addProperty(client, propName, stringType, null);
    try {
      Topic topic = TopicTestFactory.createSimple(ns);
      String fieldFqn = topic.getFullyQualifiedName() + ".default";

      Field updated = updateField(client, fieldFqn, Map.of(propName, "orders-team"));

      assertEquals("orders-team", valueOf(updated, propName));
      assertEquals(
          "orders-team", valueOf(fieldNamed(topicWith(client, topic), "default"), propName));
      assertEquals("orders-team", valueOf(getField(client, fieldFqn), propName));
      assertEquals(
          "orders-team",
          rowExtension(client, topic, PAGED_WITH_EXTENSION, "default").path(propName).asText());
    } finally {
      removeProperty(client, propName);
    }
  }

  @Test
  void test_topicField_nestedFieldValue_persists(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propName = ns.prefix("unit");
    addProperty(client, propName, stringType, null);
    try {
      Topic topic = TopicTestFactory.createSimple(ns);

      updateField(
          client, topic.getFullyQualifiedName() + ".default.age", Map.of(propName, "years"));

      Field age = childNamed(fieldNamed(topicWith(client, topic), "default"), "age");
      assertEquals("years", valueOf(age, propName));
    } finally {
      removeProperty(client, propName);
    }
  }

  @Test
  void test_topicField_unknownProperty_isRejected(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Topic topic = TopicTestFactory.createSimple(ns);

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                updateField(
                    client,
                    topic.getFullyQualifiedName() + ".default",
                    Map.of(ns.prefix("undefined"), "value")));
    assertEquals(400, error.getStatusCode());
  }

  @Test
  void test_topicField_inlineValueOnCreate_persists(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propName = ns.prefix("inline");
    addProperty(client, propName, stringType, null);
    try {
      Field payload =
          new Field()
              .withName("payload")
              .withDataType(FieldDataType.STRING)
              .withExtension(Map.of(propName, "on-create"));
      Topic created =
          client
              .topics()
              .create(
                  new CreateTopic()
                      .withName(ns.prefix("inlineCpTopic"))
                      .withService(
                          MessagingServiceTestFactory.createKafka(ns).getFullyQualifiedName())
                      .withPartitions(1)
                      .withMessageSchema(
                          new MessageSchema()
                              .withSchemaType(SchemaType.JSON)
                              .withSchemaFields(List.of(payload))));

      assertEquals(
          "on-create", valueOf(fieldNamed(topicWith(client, created), "payload"), propName));
    } finally {
      removeProperty(client, propName);
    }
  }

  @Test
  void test_topicField_valueChange_isRecordedOnTheTopic(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propName = ns.prefix("tracked");
    addProperty(client, propName, stringType, null);
    try {
      Topic topic = TopicTestFactory.createSimple(ns);
      Double versionBefore = topicWith(client, topic).getVersion();

      updateField(client, topic.getFullyQualifiedName() + ".default", Map.of(propName, "v1"));

      Topic changed = topicWith(client, topic);
      assertTrue(changed.getVersion() > versionBefore, "a field value change bumps the version");
      assertTrue(
          hasFieldExtensionChange(changed.getChangeDescription(), "default"),
          "the change description names the field's extension");
    } finally {
      removeProperty(client, propName);
    }
  }

  @Test
  void test_topicField_reference_hardDeletedTargetIsRemoved(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propName = ns.prefix("teamRef");
    addProperty(client, propName, entityReferenceType, teamConfig());
    try {
      Team team = createTeam(client, ns, "fieldOwner");
      Topic topic = TopicTestFactory.createSimple(ns);
      updateField(
          client, topic.getFullyQualifiedName() + ".default", Map.of(propName, teamRef(team)));
      assertEquals(
          team.getId().toString(),
          referenceIdOf(fieldNamed(topicWith(client, topic), "default"), propName));
      awaitDoc(TOPIC_INDEX, topic.getId(), doc -> indexesReference(doc, propName, team.getId()));

      assertNull(
          referenceIdOf(
              fieldNamed(client.topics().get(topic.getId().toString(), "messageSchema"), "default"),
              propName),
          "reads without the extension field never carry a reference value");

      client.teams().delete(team.getId().toString(), HARD_DELETE);

      assertNull(referenceIdOf(fieldNamed(topicWith(client, topic), "default"), propName));
      awaitDoc(TOPIC_INDEX, topic.getId(), doc -> !indexesReference(doc, propName, team.getId()));
    } finally {
      removeProperty(client, propName);
    }
  }

  @Test
  void test_topicField_secondValue_keepsTheReferenceOnTheField(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String refProp = ns.prefix("steward");
    String textProp = ns.prefix("note");
    addProperty(client, refProp, entityReferenceType, teamConfig());
    addProperty(client, textProp, stringType, null);
    try {
      Team team = createTeam(client, ns, "steward");
      Topic topic = TopicTestFactory.createSimple(ns);
      String fieldFqn = topic.getFullyQualifiedName() + ".default";
      updateField(client, fieldFqn, Map.of(refProp, teamRef(team)));

      // The UI sends the field's whole extension: the reference it holds plus the new value.
      updateField(client, fieldFqn, Map.of(refProp, teamRef(team), textProp, "reviewed"));

      Field field = fieldNamed(topicWith(client, topic), "default");
      assertEquals(team.getId().toString(), referenceIdOf(field, refProp));
      assertEquals("reviewed", valueOf(field, textProp));
    } finally {
      removeProperty(client, refProp);
      removeProperty(client, textProp);
    }
  }

  /**
   * A field whose only value is a reference holds no inline extension, so a later write must apply
   * to a baseline that includes the stored reference.
   */
  @Test
  void test_topicField_referenceOnlyField_replacesItsReference(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propName = ns.prefix("custodian");
    addProperty(client, propName, entityReferenceType, teamConfig());
    try {
      Team first = createTeam(client, ns, "first");
      Team second = createTeam(client, ns, "second");
      Topic topic = TopicTestFactory.createSimple(ns);
      String fieldFqn = topic.getFullyQualifiedName() + ".default";
      updateField(client, fieldFqn, Map.of(propName, teamRef(first)));
      assertEquals(1, referenceRowsTo(first.getId()).size());

      updateField(client, fieldFqn, Map.of(propName, teamRef(second)));

      assertEquals(
          second.getId().toString(),
          referenceIdOf(fieldNamed(topicWith(client, topic), "default"), propName));
      assertTrue(referenceRowsTo(first.getId()).isEmpty());
      assertEquals(1, referenceRowsTo(second.getId()).size());
    } finally {
      removeProperty(client, propName);
    }
  }

  @Test
  void test_topicField_referenceOnlyField_clearsItsReference(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propName = ns.prefix("custodian");
    addProperty(client, propName, entityReferenceType, teamConfig());
    try {
      Team team = createTeam(client, ns, "cleared");
      Topic topic = TopicTestFactory.createSimple(ns);
      String fieldFqn = topic.getFullyQualifiedName() + ".default";
      updateField(client, fieldFqn, Map.of(propName, teamRef(team)));
      assertEquals(1, referenceRowsTo(team.getId()).size());

      // The UI sends an empty extension when the last value is removed.
      updateField(client, fieldFqn, Map.of());

      assertNull(referenceIdOf(fieldNamed(topicWith(client, topic), "default"), propName));
      assertTrue(referenceRowsTo(team.getId()).isEmpty());
    } finally {
      removeProperty(client, propName);
    }
  }

  @Test
  void test_topicField_putWithoutFieldValues_keepsStoredValues(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String refProp = ns.prefix("custodian");
    String textProp = ns.prefix("tier");
    addProperty(client, refProp, entityReferenceType, teamConfig());
    addProperty(client, textProp, stringType, null);
    try {
      Team team = createTeam(client, ns, "custodian");
      Topic topic = TopicTestFactory.createSimple(ns);
      updateField(
          client,
          topic.getFullyQualifiedName() + ".default",
          Map.of(refProp, teamRef(team), textProp, "gold"));

      Topic stored = client.topics().get(topic.getId().toString(), "messageSchema");
      fieldNamed(stored, "default").setExtension(null);
      putTopic(client, reingested(topic, stored));

      Field field = fieldNamed(topicWith(client, topic), "default");
      assertEquals("gold", valueOf(field, textProp));
      assertEquals(team.getId().toString(), referenceIdOf(field, refProp));
    } finally {
      removeProperty(client, refProp);
      removeProperty(client, textProp);
    }
  }

  @Test
  void test_topicField_referenceIsServedByEveryChildRead(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propName = ns.prefix("fieldTeam");
    addProperty(client, propName, entityReferenceType, teamConfig());
    try {
      Team team = createTeam(client, ns, "fieldTeam");
      Topic topic = TopicTestFactory.createSimple(ns);
      String fieldFqn = topic.getFullyQualifiedName() + ".default";
      String teamId = team.getId().toString();
      updateField(client, fieldFqn, Map.of(propName, teamRef(team)));

      // The stored topic holds no reference values, so only the enriched child reads serve them.
      assertAll(
          () ->
              assertEquals(
                  teamId, referenceIdOf(getField(client, fieldFqn), propName), "column API"),
          () ->
              assertEquals(
                  teamId,
                  rowReferenceId(client, topic, PAGED_WITH_EXTENSION, propName),
                  "paged fields"),
          () ->
              assertEquals(
                  teamId,
                  rowReferenceId(
                      client, topic, "/columns/search?q=default&fields=extension", propName),
                  "field search"),
          () ->
              assertNull(
                  rowReferenceId(client, topic, "/columns?fields=tags&limit=50", propName),
                  "paged fields without extension"));
    } finally {
      removeProperty(client, propName);
    }
  }

  @Test
  void test_topicField_removedField_dropsItsOwnAndNestedValues(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String refProp = ns.prefix("keeper");
    String textProp = ns.prefix("label");
    addProperty(client, refProp, entityReferenceType, teamConfig());
    addProperty(client, textProp, stringType, null);
    try {
      Team team = createTeam(client, ns, "keeper");
      Topic topic = TopicTestFactory.createSimple(ns);
      String fieldFqn = topic.getFullyQualifiedName() + ".default";
      updateField(client, fieldFqn, Map.of(refProp, teamRef(team), textProp, "pii"));
      updateField(client, fieldFqn + ".age", Map.of(refProp, teamRef(team), textProp, "years"));
      assertEquals(2, referenceRowsTo(team.getId()).size());
      Topic stored = client.topics().get(topic.getId().toString(), "messageSchema");
      Field storedDefault = fieldNamed(stored, "default");
      storedDefault.setExtension(null);
      childNamed(storedDefault, "age").setExtension(null);
      Topic withoutDefault = JsonUtils.deepCopy(stored, Topic.class);
      withoutDefault
          .getMessageSchema()
          .getSchemaFields()
          .removeIf(field -> "default".equals(field.getName()));

      putTopic(client, reingested(topic, withoutDefault));
      putTopic(client, reingested(topic, stored));

      Field field = fieldNamed(topicWith(client, topic), "default");
      Field age = childNamed(field, "age");
      assertNull(valueOf(field, textProp));
      assertNull(referenceIdOf(field, refProp));
      assertNull(valueOf(age, textProp));
      assertNull(referenceIdOf(age, refProp));
      assertTrue(referenceRowsTo(team.getId()).isEmpty());
    } finally {
      removeProperty(client, refProp);
      removeProperty(client, textProp);
    }
  }

  private static Type getTypeByName(OpenMetadataClient client, String name) throws Exception {
    return OBJECT_MAPPER.readValue(
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/metadata/types/name/" + name, null),
        Type.class);
  }

  private static Type topicFieldType(OpenMetadataClient client) throws Exception {
    return OBJECT_MAPPER.readValue(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/metadata/types/name/" + TOPIC_FIELD + "?fields=customProperties",
                null),
        Type.class);
  }

  private static void addProperty(
      OpenMetadataClient client, String name, Type propertyType, CustomPropertyConfig config)
      throws Exception {
    CustomProperty property =
        new CustomProperty()
            .withName(name)
            .withDescription("Test topic field property " + name)
            .withPropertyType(propertyType.getEntityReference())
            .withCustomPropertyConfig(config);
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/metadata/types/" + topicFieldType(client).getId(),
            property,
            Type.class);
  }

  /** Removes a property by patching the type; there is no per-property DELETE route. */
  private static void removeProperty(OpenMetadataClient client, String name) throws Exception {
    Type type = topicFieldType(client);
    List<CustomProperty> properties = type.getCustomProperties();
    int index = properties.stream().map(CustomProperty::getName).toList().indexOf(name);
    if (index >= 0) {
      JsonNode patch =
          OBJECT_MAPPER.readTree(
              String.format(
                  "[{\"op\":\"test\",\"path\":\"/customProperties/%d/name\",\"value\":\"%s\"},"
                      + "{\"op\":\"remove\",\"path\":\"/customProperties/%d\"}]",
                  index, name, index));
      client
          .getHttpClient()
          .execute(HttpMethod.PATCH, "/v1/metadata/types/" + type.getId(), patch, Type.class);
    }
  }

  private static Field updateField(
      OpenMetadataClient client, String fieldFqn, Map<String, Object> extension) throws Exception {
    UpdateColumn update = new UpdateColumn();
    update.setExtension(extension);
    return OBJECT_MAPPER.readValue(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.PUT,
                "/v1/columns/name/" + encode(fieldFqn) + "?entityType=topic",
                update),
        Field.class);
  }

  private static Field getField(OpenMetadataClient client, String fieldFqn) throws Exception {
    return OBJECT_MAPPER.readValue(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/columns/name/" + encode(fieldFqn) + "?entityType=topic&fields=extension",
                null),
        Field.class);
  }

  /** The {@code extension} of one row of a topic's schema-field page or search route. */
  private static JsonNode rowExtension(
      OpenMetadataClient client, Topic topic, String route, String fieldName) throws Exception {
    JsonNode page =
        OBJECT_MAPPER.readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/topics/name/" + encode(topic.getFullyQualifiedName()) + route,
                    null));
    return elementsOf(page.path("data")).stream()
        .filter(row -> fieldName.equals(row.path("name").asText()))
        .findFirst()
        .orElseThrow()
        .path("extension");
  }

  private static String rowReferenceId(
      OpenMetadataClient client, Topic topic, String route, String propName) throws Exception {
    return rowExtension(client, topic, route, "default").path(propName).path("id").asText(null);
  }

  private static Topic topicWith(OpenMetadataClient client, Topic topic) {
    return client.topics().get(topic.getId().toString(), WITH_EXTENSION);
  }

  private static Field fieldNamed(Topic topic, String name) {
    return topic.getMessageSchema().getSchemaFields().stream()
        .filter(field -> name.equals(field.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static Field childNamed(Field parent, String name) {
    return parent.getChildren().stream()
        .filter(field -> name.equals(field.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static String valueOf(Field field, String propName) {
    JsonNode extension = JsonUtils.valueToTree(field.getExtension());
    return extension == null ? null : extension.path(propName).asText(null);
  }

  private static String referenceIdOf(Field field, String propName) {
    JsonNode extension = JsonUtils.valueToTree(field.getExtension());
    JsonNode reference = extension == null ? null : extension.get(propName);
    return reference == null ? null : reference.path("id").asText(null);
  }

  private static boolean hasFieldExtensionChange(ChangeDescription change, String fieldName) {
    return change != null
        && Stream.of(change.getFieldsAdded(), change.getFieldsUpdated())
            .filter(changes -> changes != null)
            .flatMap(List::stream)
            .map(FieldChange::getName)
            .anyMatch(name -> name.contains(fieldName) && name.endsWith(".extension"));
  }

  /** Whether the topic's search document holds {@code targetId} on the default field's property. */
  private static boolean indexesReference(JsonNode doc, String propName, UUID targetId) {
    String id = targetId.toString();
    return elementsOf(doc.path("messageSchema").path("schemaFields")).stream()
        .filter(field -> "default".equals(field.path("name").asText()))
        .anyMatch(
            field ->
                id.equals(field.path("extension").path(propName).path("id").asText())
                    || elementsOf(field.path("customPropertiesTyped")).stream()
                        .anyMatch(typed -> id.equals(typed.path("refId").asText())));
  }

  private static List<JsonNode> elementsOf(JsonNode array) {
    List<JsonNode> elements = new ArrayList<>();
    array.forEach(elements::add);
    return elements;
  }

  private static void putTopic(OpenMetadataClient client, CreateTopic request) {
    client.getHttpClient().execute(HttpMethod.PUT, "/v1/topics", request, Topic.class);
  }

  /** The request a connector re-run sends: the stored schema, without field values. */
  private static CreateTopic reingested(Topic topic, Topic stored) {
    return new CreateTopic()
        .withName(topic.getName())
        .withService(topic.getService().getFullyQualifiedName())
        .withPartitions(topic.getPartitions())
        .withDescription("Re-ingested")
        .withMessageSchema(stored.getMessageSchema());
  }

  private static CustomPropertyConfig teamConfig() {
    CustomPropertyConfig config = new CustomPropertyConfig();
    config.setConfig(List.of(TEAM));
    return config;
  }

  private static Team createTeam(OpenMetadataClient client, TestNamespace ns, String name) {
    return client
        .teams()
        .create(new CreateTeam().withName(ns.prefix(name)).withTeamType(CreateTeam.TeamType.GROUP));
  }

  private static Map<String, Object> teamRef(Team team) {
    return Map.of(
        "id", team.getId().toString(),
        "type", TEAM,
        "name", team.getName(),
        "fullyQualifiedName", team.getFullyQualifiedName());
  }

  private Role topicRoleAllowing(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = ns.shortPrefix() + "editCustomFields";
    Rule allow =
        new Rule()
            .withName(name + "Allow")
            .withResources(List.of(Entity.TOPIC))
            .withOperations(List.of(MetadataOperation.EDIT_CUSTOM_FIELDS))
            .withEffect(Rule.Effect.ALLOW);
    Policy policy =
        admin
            .policies()
            .create(new CreatePolicy().withName(name + "_pol").withRules(List.of(allow)));
    fixtureCleanups.push(() -> admin.policies().delete(policy.getId()));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(name + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    fixtureCleanups.push(() -> admin.roles().delete(role.getId()));
    return role;
  }

  private OpenMetadataClient userClient(TestNamespace ns, String label, List<UUID> roleIds) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = ns.shortPrefix() + label;
    String email = name + "@test.openmetadata.org";
    User user =
        admin.users().create(new CreateUser().withName(name).withEmail(email).withRoles(roleIds));
    fixtureCleanups.push(() -> admin.users().delete(user.getId()));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private static List<ReferenceRow> referenceRowsTo(UUID target) {
    return Entity.getCollectionDAO()
        .customPropertyReferenceDAO()
        .findByTargets(List.of(target.toString()));
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
