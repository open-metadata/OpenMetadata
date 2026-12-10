/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.LLMModelTestFactory;
import org.openmetadata.it.factories.LLMServiceTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.factories.MlModelServiceTestFactory;
import org.openmetadata.it.factories.SearchServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.ChangeEventLog;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.api.data.CreateAPICollection;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateMlModel;
import org.openmetadata.schema.api.data.CreateSearchIndex;
import org.openmetadata.schema.api.data.CreateTopic;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.McpServerType;
import org.openmetadata.schema.entity.ai.McpTransportType;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.SearchIndex;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.services.LLMService;
import org.openmetadata.schema.entity.services.McpService;
import org.openmetadata.schema.type.APISchema;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContainerDataModel;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.MlFeature;
import org.openmetadata.schema.type.SchemaType;
import org.openmetadata.schema.type.SearchIndexDataType;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.services.EntityServiceBase;
import org.openmetadata.service.Entity;

/**
 * The services without a database hierarchy export their assets, with the assets' nested fields,
 * columns and features, as one CSV, and take a partial one back: an asset or nested row described
 * by its key alone (ADR:2026-12-03-csv-import-maps-uploads-onto-the-importers-layout-and-skips-unchanged-rows). Dashboard and pipeline
 * services are covered by {@link CsvImportFlexibleFilesIT}.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class ServiceAssetsCsvIT {

  @Test
  void messagingServiceDescribesATopicAndItsField(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    EntityInterface<?> service = MessagingServiceTestFactory.createKafka(ns);
    MessageSchema schema =
        new MessageSchema()
            .withSchemaType(SchemaType.JSON)
            .withSchemaFields(
                List.of(new Field().withName("customer").withDataType(FieldDataType.STRING)));
    Topic topic =
        admin
            .topics()
            .create(
                new CreateTopic()
                    .withName(ns.shortPrefix("topic"))
                    .withService(service.getFullyQualifiedName())
                    .withPartitions(1)
                    .withMessageSchema(schema));
    String field = topic.getFullyQualifiedName() + ".customer";
    long since = System.currentTimeMillis();

    describeFromCsv(
        admin.messagingServices(),
        service,
        List.of(
            new Row(Entity.TOPIC, topic.getFullyQualifiedName()), new Row("topic.field", field)));

    Topic reloaded = admin.topics().getByName(topic.getFullyQualifiedName());
    assertEquals(described(topic.getFullyQualifiedName()), reloaded.getDescription());
    assertEquals(
        described(field),
        reloaded.getMessageSchema().getSchemaFields().getFirst().getDescription());
    // The edit is recorded as a change event, as a REST edit is, for audit, alerts and feeds.
    ChangeEventLog.awaitUpdateAuthor(Entity.TOPIC, topic.getId(), "description", since);
  }

  @Test
  void mlModelServiceDescribesAModelAndItsFeature(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    EntityInterface<?> service = MlModelServiceTestFactory.createMlflow(ns);
    MlModel model =
        admin
            .mlModels()
            .create(
                new CreateMlModel()
                    .withName(ns.shortPrefix("model"))
                    .withService(service.getFullyQualifiedName())
                    .withAlgorithm("xgboost")
                    .withMlFeatures(List.of(new MlFeature().withName("age"))));
    String feature = model.getFullyQualifiedName() + ".age";

    describeFromCsv(
        admin.mlModelServices(),
        service,
        List.of(
            new Row(Entity.MLMODEL, model.getFullyQualifiedName()),
            new Row("mlmodel.feature", feature)));

    MlModel reloaded = admin.mlModels().getByName(model.getFullyQualifiedName());
    assertEquals(described(model.getFullyQualifiedName()), reloaded.getDescription());
    assertEquals(described(feature), reloaded.getMlFeatures().getFirst().getDescription());
  }

  @Test
  void storageServiceDescribesAContainerAndItsColumn(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    EntityInterface<?> service = StorageServiceTestFactory.createS3(ns);
    ContainerDataModel dataModel =
        new ContainerDataModel()
            .withColumns(
                List.of(new Column().withName("payload").withDataType(ColumnDataType.STRING)));
    Container container =
        admin
            .containers()
            .create(
                new CreateContainer()
                    .withName(ns.shortPrefix("bucket"))
                    .withService(service.getFullyQualifiedName())
                    .withDataModel(dataModel));
    String column = container.getFullyQualifiedName() + ".payload";

    describeFromCsv(
        admin.storageServices(),
        service,
        List.of(
            new Row(Entity.CONTAINER, container.getFullyQualifiedName()),
            new Row("container.column", column)));

    Container reloaded =
        admin.containers().getByName(container.getFullyQualifiedName(), "dataModel");
    assertEquals(described(container.getFullyQualifiedName()), reloaded.getDescription());
    assertEquals(
        described(column), reloaded.getDataModel().getColumns().getFirst().getDescription());
  }

  @Test
  void searchServiceDescribesAnIndexAndItsField(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    EntityInterface<?> service = SearchServiceTestFactory.createElasticSearch(ns);
    SearchIndex index =
        admin
            .searchIndexes()
            .create(
                new CreateSearchIndex()
                    .withName(ns.shortPrefix("index"))
                    .withService(service.getFullyQualifiedName())
                    .withFields(
                        List.of(
                            new SearchIndexField()
                                .withName("title")
                                .withDataType(SearchIndexDataType.TEXT))));
    String field = index.getFullyQualifiedName() + ".title";

    describeFromCsv(
        admin.searchServices(),
        service,
        List.of(
            new Row(Entity.SEARCH_INDEX, index.getFullyQualifiedName()),
            new Row("searchIndex.field", field)));

    SearchIndex reloaded = admin.searchIndexes().getByName(index.getFullyQualifiedName());
    assertEquals(described(index.getFullyQualifiedName()), reloaded.getDescription());
    assertEquals(described(field), reloaded.getFields().getFirst().getDescription());
  }

  @Test
  void apiServiceDescribesACollectionAnEndpointAndItsField(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    EntityInterface<?> service = APIServiceTestFactory.createRest(ns);
    APICollection collection =
        admin
            .apiCollections()
            .create(
                new CreateAPICollection()
                    .withName(ns.shortPrefix("users"))
                    .withService(service.getFullyQualifiedName()));
    APISchema schema =
        new APISchema()
            .withSchemaFields(
                List.of(new Field().withName("userId").withDataType(FieldDataType.STRING)));
    APIEndpoint endpoint =
        admin
            .apiEndpoints()
            .create(
                new CreateAPIEndpoint()
                    .withName(ns.shortPrefix("getUser"))
                    .withApiCollection(collection.getFullyQualifiedName())
                    .withEndpointURL(URI.create("https://example.com/users"))
                    .withResponseSchema(schema));
    String field = endpoint.getFullyQualifiedName() + ".responseSchema.userId";

    describeFromCsv(
        admin.apiServices(),
        service,
        List.of(
            new Row(Entity.API_COLLECTION, collection.getFullyQualifiedName()),
            new Row(Entity.API_ENDPOINT, endpoint.getFullyQualifiedName()),
            new Row("apiEndpoint.field", field)));

    APIEndpoint reloaded = admin.apiEndpoints().getByName(endpoint.getFullyQualifiedName());
    assertEquals(
        described(collection.getFullyQualifiedName()),
        admin.apiCollections().getByName(collection.getFullyQualifiedName()).getDescription());
    assertEquals(described(endpoint.getFullyQualifiedName()), reloaded.getDescription());
    assertEquals(
        described(field),
        reloaded.getResponseSchema().getSchemaFields().getFirst().getDescription());
  }

  @Test
  void llmServiceDescribesAModel(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    LLMService service = LLMServiceTestFactory.createOpenAI(ns);
    LLMModel model = LLMModelTestFactory.createWithService(ns, service);

    describeFromCsv(
        admin.llmServices(),
        service,
        List.of(new Row(Entity.LLM_MODEL, model.getFullyQualifiedName())));

    assertEquals(
        described(model.getFullyQualifiedName()),
        admin.llmModels().getByName(model.getFullyQualifiedName()).getDescription());
  }

  @Test
  void mcpServiceDescribesAServer(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    McpService service =
        ns.trackRoot(
            Entity.MCP_SERVICE,
            admin
                .mcpServices()
                .create(
                    new CreateMcpService()
                        .withName(ns.prefix("mcp"))
                        .withServiceType(CreateMcpService.McpServiceType.Mcp)));
    McpServer server =
        admin
            .mcpServers()
            .create(
                new CreateMcpServer()
                    .withName(ns.shortPrefix("server"))
                    .withService(service.getFullyQualifiedName())
                    .withServerType(McpServerType.DataAccess)
                    .withTransportType(McpTransportType.Stdio));

    describeFromCsv(
        admin.mcpServices(),
        service,
        List.of(new Row(Entity.MCP_SERVER, server.getFullyQualifiedName())));

    assertEquals(
        described(server.getFullyQualifiedName()),
        admin.mcpServers().getByName(server.getFullyQualifiedName()).getDescription());
  }

  private record Row(String entityType, String fullyQualifiedName) {}

  /**
   * Checks every row is in the service's export, then imports a spreadsheet-style file that
   * describes each row by its key alone, and expects every row to pass.
   */
  private static void describeFromCsv(
      EntityServiceBase<?> client, EntityInterface<?> service, List<Row> rows) {
    String exported = client.exportCsv(service.getFullyQualifiedName());
    for (Row row : rows) {
      assertTrue(
          exported.contains("," + row.entityType() + "," + row.fullyQualifiedName()), exported);
    }
    String upload =
        rows.stream()
            .map(
                row ->
                    String.join(
                        ";",
                        row.fullyQualifiedName(),
                        described(row.fullyQualifiedName()),
                        row.entityType()))
            .collect(Collectors.joining("\n", "fullyQualifiedName;description;entityType\n", "\n"));

    CsvImportResult result =
        JsonUtils.readValue(
            client.importCsv(service.getFullyQualifiedName(), upload, false, false),
            CsvImportResult.class);

    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(rows.size(), result.getNumberOfRowsPassed(), result.getImportResultsCsv());
  }

  private static String described(String fullyQualifiedName) {
    return "Described from CSV: " + fullyQualifiedName;
  }
}
