package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.APISchema;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContainerDataModel;
import org.openmetadata.schema.type.DescriptionUpdatePayload;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.MlFeature;
import org.openmetadata.schema.type.MlFeatureDataType;
import org.openmetadata.schema.type.SchemaType;
import org.openmetadata.schema.type.SearchIndexDataType;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Approving a description task about a nested field writes the description onto that field: API
 * endpoint request and response schema fields, a data model's columns, an ML model's features, and
 * a search index's fields, top-level and nested, a topic's nested schema fields and a container's
 * data model columns. {@link TaskResourceIT} covers table columns and top-level topic fields.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class TaskNestedFieldResolutionIT {

  /**
   * An entity with a nested field, the task's field path to it, and the JSON path of the field:
   * the array under the entity, then each field's name, descending through {@code children}.
   */
  private record Target(
      String label,
      String entityType,
      Function<TestNamespace, EntityInterface<?>> create,
      Function<EntityInterface<?>, Object> read,
      String fieldPath,
      String array,
      List<String> names) {
    @Override
    public String toString() {
      return label;
    }
  }

  static Stream<Arguments> targets() {
    return Stream.of(
            new Target(
                "apiEndpoint requestSchema",
                "apiEndpoint",
                TaskNestedFieldResolutionIT::apiEndpoint,
                TaskNestedFieldResolutionIT::readApiEndpoint,
                "requestSchema.schemaFields.default.name.last_name.description",
                "/requestSchema/schemaFields",
                List.of("default", "name", "last_name")),
            new Target(
                "apiEndpoint responseSchema",
                "apiEndpoint",
                TaskNestedFieldResolutionIT::apiEndpoint,
                TaskNestedFieldResolutionIT::readApiEndpoint,
                "responseSchema.schemaFields.default.name.last_name.description",
                "/responseSchema/schemaFields",
                List.of("default", "name", "last_name")),
            new Target(
                "dashboardDataModel column",
                "dashboardDataModel",
                ns -> {
                  DashboardDataModelResourceIT it = new DashboardDataModelResourceIT();
                  return it.createEntity(it.createMinimalRequest(ns));
                },
                entity -> new DashboardDataModelResourceIT().getEntity(entity.getId().toString()),
                "columns.name.description",
                "/columns",
                List.of("name")),
            new Target(
                "mlmodel feature",
                "mlmodel",
                ns -> {
                  MlModelResourceIT it = new MlModelResourceIT();
                  return it.createEntity(
                      it.createMinimalRequest(ns)
                          .withMlFeatures(
                              List.of(
                                  new MlFeature()
                                      .withName("sales")
                                      .withDataType(MlFeatureDataType.Numerical))));
                },
                entity -> new MlModelResourceIT().getEntity(entity.getId().toString()),
                "mlFeatures.sales.description",
                "/mlFeatures",
                List.of("sales")),
            new Target(
                "topic nested schema field",
                "topic",
                TaskNestedFieldResolutionIT::topic,
                entity -> new TopicResourceIT().getEntity(entity.getId().toString()),
                "messageSchema.schemaFields.default.name.last_name.description",
                "/messageSchema/schemaFields",
                List.of("default", "name", "last_name")),
            new Target(
                "container data model column",
                "container",
                TaskNestedFieldResolutionIT::container,
                entity ->
                    SdkClients.adminClient()
                        .containers()
                        .get(entity.getId().toString(), "dataModel"),
                "dataModel.columns.pw_object.description",
                "/dataModel/columns",
                List.of("pw_object")),
            new Target(
                "searchIndex field",
                "searchIndex",
                TaskNestedFieldResolutionIT::searchIndex,
                TaskNestedFieldResolutionIT::readSearchIndex,
                "fields.name.description",
                "/fields",
                List.of("name")),
            new Target(
                "searchIndex nested field",
                "searchIndex",
                TaskNestedFieldResolutionIT::searchIndex,
                TaskNestedFieldResolutionIT::readSearchIndex,
                "fields.customer.email.description",
                "/fields",
                List.of("customer", "email")))
        .map(Arguments::of);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("targets")
  void approvedDescriptionTaskWritesTheNestedField(final Target target, final TestNamespace ns) {
    final EntityInterface<?> entity = target.create().apply(ns);
    final String description = "Approved " + target.label() + " " + ns.uniqueShortId();

    final Task task =
        SdkClients.adminClient()
            .tasks()
            .create(
                new CreateTask()
                    .withName(ns.prefix("nested-description-" + ns.uniqueShortId()))
                    .withCategory(TaskCategory.MetadataUpdate)
                    .withType(TaskEntityType.DescriptionUpdate)
                    .withAbout(
                        TaskResourceIT.entityLink(
                            target.entityType(), entity.getFullyQualifiedName()))
                    .withPayload(
                        new DescriptionUpdatePayload()
                            .withFieldPath(target.fieldPath())
                            .withNewDescription(description)));
    TaskResourceIT.awaitTaskReadyForWorkflowResolution(task.getId());
    final Task resolved =
        SdkClients.adminClient()
            .tasks()
            .resolve(
                task.getId().toString(),
                new ResolveTask()
                    .withResolutionType(TaskResolutionType.Approved)
                    .withNewValue(description));

    assertEquals(TaskEntityStatus.Approved, resolved.getStatus());
    final JsonNode updated = JsonUtils.valueToTree(target.read().apply(entity));
    assertEquals(
        description,
        field(updated.at(target.array()), target.names()).path("description").asText(),
        "description of " + target.fieldPath() + " in " + updated.at(target.array()));
  }

  /** The field reached by following {@code names} through each level's {@code children}. */
  private static JsonNode field(final JsonNode array, final List<String> names) {
    JsonNode level = array;
    JsonNode found = MissingNode.getInstance();
    for (final String name : names) {
      found = named(level, name);
      level = found.path("children");
    }
    return found;
  }

  private static JsonNode named(final JsonNode array, final String name) {
    JsonNode match = array.path(name);
    for (final JsonNode item : array) {
      if (name.equals(item.path("name").asText())) {
        match = item;
      }
    }
    return match;
  }

  /** A record field {@code default} holding {@code name}, which holds {@code last_name}. */
  private static List<Field> nestedFields() {
    return List.of(
        new Field()
            .withName("default")
            .withDataType(FieldDataType.RECORD)
            .withChildren(
                List.of(
                    new Field()
                        .withName("name")
                        .withDataType(FieldDataType.RECORD)
                        .withChildren(
                            List.of(
                                new Field()
                                    .withName("last_name")
                                    .withDataType(FieldDataType.STRING))))));
  }

  private static EntityInterface<?> apiEndpoint(final TestNamespace ns) {
    final List<Field> fields = nestedFields();
    final APIEndpointResourceIT it = new APIEndpointResourceIT();
    return it.createEntity(
        it.createMinimalRequest(ns)
            .withRequestSchema(new APISchema().withSchemaFields(fields))
            .withResponseSchema(new APISchema().withSchemaFields(fields)));
  }

  private static EntityInterface<?> topic(final TestNamespace ns) {
    final TopicResourceIT it = new TopicResourceIT();
    return it.createEntity(
        it.createMinimalRequest(ns)
            .withMessageSchema(
                new MessageSchema()
                    .withSchemaText("{\"type\":\"record\",\"name\":\"Person\"}")
                    .withSchemaType(SchemaType.Avro)
                    .withSchemaFields(nestedFields())));
  }

  private static EntityInterface<?> container(final TestNamespace ns) {
    final ContainerResourceIT it = new ContainerResourceIT();
    return it.createEntity(
        it.createMinimalRequest(ns)
            .withDataModel(
                new ContainerDataModel()
                    .withIsPartitioned(false)
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("pw_object")
                                .withDataType(ColumnDataType.STRING)))));
  }

  private static Object readApiEndpoint(final EntityInterface<?> entity) {
    return SdkClients.adminClient()
        .apiEndpoints()
        .getByName(entity.getFullyQualifiedName(), "requestSchema,responseSchema");
  }

  private static EntityInterface<?> searchIndex(final TestNamespace ns) {
    final SearchIndexResourceIT it = new SearchIndexResourceIT();
    return it.createEntity(
        it.createMinimalRequest(ns)
            .withFields(
                List.of(
                    new SearchIndexField().withName("name").withDataType(SearchIndexDataType.TEXT),
                    new SearchIndexField()
                        .withName("customer")
                        .withDataType(SearchIndexDataType.OBJECT)
                        .withChildren(
                            List.of(
                                new SearchIndexField()
                                    .withName("email")
                                    .withDataType(SearchIndexDataType.KEYWORD))))));
  }

  private static Object readSearchIndex(final EntityInterface<?> entity) {
    return new SearchIndexResourceIT().getEntity(entity.getId().toString());
  }
}
