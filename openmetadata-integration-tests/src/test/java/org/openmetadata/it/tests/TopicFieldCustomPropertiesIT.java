package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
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
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.CustomPropertyConfig;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.SchemaType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;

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
  private static final String WITH_EXTENSION = "messageSchema,extension";
  private static final Map<String, String> HARD_DELETE =
      Map.of("hardDelete", "true", "recursive", "true");

  private static Type stringType;
  private static Type entityReferenceType;

  @BeforeAll
  static void setupTypes() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    stringType = getTypeByName(client, "string");
    entityReferenceType = getTypeByName(client, "entityReference");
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
      assertEquals("orders-team", pagedFieldValue(client, topic, "default", propName));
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
    CustomPropertyConfig config = new CustomPropertyConfig();
    config.setConfig(List.of(TEAM));
    addProperty(client, propName, entityReferenceType, config);
    try {
      Team team =
          client
              .teams()
              .create(
                  new CreateTeam()
                      .withName(ns.prefix("fieldOwner"))
                      .withTeamType(CreateTeam.TeamType.GROUP));
      Topic topic = TopicTestFactory.createSimple(ns);
      updateField(
          client, topic.getFullyQualifiedName() + ".default", Map.of(propName, teamRef(team)));
      assertEquals(
          team.getId().toString(),
          referenceIdOf(fieldNamed(topicWith(client, topic), "default"), propName));

      assertNull(
          referenceIdOf(
              fieldNamed(client.topics().get(topic.getId().toString(), "messageSchema"), "default"),
              propName),
          "reads without the extension field never carry a reference value");

      client.teams().delete(team.getId().toString(), HARD_DELETE);

      assertNull(referenceIdOf(fieldNamed(topicWith(client, topic), "default"), propName));
    } finally {
      removeProperty(client, propName);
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

  private static String pagedFieldValue(
      OpenMetadataClient client, Topic topic, String fieldName, String propName) throws Exception {
    JsonNode page =
        OBJECT_MAPPER.readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/topics/name/"
                        + encode(topic.getFullyQualifiedName())
                        + "/columns?fields=extension&limit=50",
                    null));
    List<JsonNode> rows = new ArrayList<>();
    page.path("data").forEach(rows::add);
    return rows.stream()
        .filter(row -> fieldName.equals(row.path("name").asText()))
        .findFirst()
        .orElseThrow()
        .path("extension")
        .path(propName)
        .asText();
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

  private static Map<String, Object> teamRef(Team team) {
    return Map.of(
        "id", team.getId().toString(),
        "type", TEAM,
        "name", team.getName(),
        "fullyQualifiedName", team.getFullyQualifiedName());
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
