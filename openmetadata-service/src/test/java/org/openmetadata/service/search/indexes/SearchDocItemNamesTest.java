package org.openmetadata.service.search.indexes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Named.named;

import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.SearchIndex;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.data.Worksheet;
import org.openmetadata.schema.type.APISchema;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ContainerDataModel;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.MlFeature;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.Task;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * A document that uses the name of a task, a column or any other item as a field name adds a mapped
 * field per item, until large entities can no longer be indexed. The size of the entity does not
 * matter here: one item is enough to see its name used as a field. For tables, {@code
 * SearchIndexFieldLimitIT} checks the live mapping.
 */
class SearchDocItemNamesTest {

  private static final String ITEM = "uniqueItemName";
  private static final Pattern FIELD_NAMED_AFTER_ITEM =
      Pattern.compile("\"[^\"]*" + ITEM + "[^\"]*\":");

  @ParameterizedTest(name = "{0}")
  @MethodSource("documents")
  void itemNamesAreNotFieldNames(DataAssetIndex index) {
    String doc =
        JsonUtils.pojoToJson(
            index.buildSearchIndexDocInternal(JsonUtils.getMap(index.getEntity())));

    assertTrue(doc.contains(ITEM), "The document must hold the item: " + doc);
    assertEquals(
        List.of(),
        FIELD_NAMED_AFTER_ITEM.matcher(doc).results().map(MatchResult::group).toList(),
        "The name of an item must be a value, never a field name");
  }

  private static Stream<Named<DataAssetIndex>> documents() {
    List<Column> columns =
        List.of(new Column().withName(ITEM).withChildren(List.of(new Column().withName(ITEM))));
    List<Field> fields =
        List.of(new Field().withName(ITEM).withChildren(List.of(new Field().withName(ITEM))));
    APISchema apiSchema = new APISchema().withSchemaFields(fields);
    return Stream.of(
        named(
            "pipeline tasks",
            new PipelineIndex(new Pipeline().withTasks(List.of(new Task().withName(ITEM))))),
        named(
            "dashboard charts",
            new DashboardIndex(
                new Dashboard().withCharts(List.of(new EntityReference().withName(ITEM))))),
        named(
            "mlModel features",
            new MlModelIndex(
                new MlModel().withMlFeatures(List.of(new MlFeature().withName(ITEM))))),
        named(
            "searchIndex fields",
            new SearchEntityIndex(
                new SearchIndex().withFields(List.of(new SearchIndexField().withName(ITEM))))),
        named(
            "topic schema fields",
            new TopicIndex(
                new Topic().withMessageSchema(new MessageSchema().withSchemaFields(fields)))),
        named(
            "apiEndpoint request fields",
            new APIEndpointIndex(new APIEndpoint().withRequestSchema(apiSchema))),
        named(
            "apiEndpoint response fields",
            new APIEndpointIndex(new APIEndpoint().withResponseSchema(apiSchema))),
        named(
            "container columns",
            new ContainerIndex(
                new Container().withDataModel(new ContainerDataModel().withColumns(columns)))),
        named(
            "dashboardDataModel columns",
            new DashboardDataModelIndex(new DashboardDataModel().withColumns(columns))),
        named("worksheet columns", new WorksheetIndex(new Worksheet().withColumns(columns))),
        named("file columns", new FileIndex(new File().withColumns(columns))));
  }
}
