package org.openmetadata.it.tests.search.scale;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.FieldSource;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.factories.MlModelServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.SearchServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateAPICollection;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.api.data.CreateFile;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateMlModel;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.data.CreateSearchIndex;
import org.openmetadata.schema.api.data.CreateSpreadsheet;
import org.openmetadata.schema.api.data.CreateStoredProcedure;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateTopic;
import org.openmetadata.schema.api.data.CreateWorksheet;
import org.openmetadata.schema.api.data.StoredProcedureCode;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.type.APIRequestMethod;
import org.openmetadata.schema.type.APISchema;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContainerDataModel;
import org.openmetadata.schema.type.DataModelType;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.MlFeature;
import org.openmetadata.schema.type.MlFeatureDataType;
import org.openmetadata.schema.type.SchemaType;
import org.openmetadata.schema.type.SearchIndexDataType;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.StoredProcedureLanguage;
import org.openmetadata.schema.type.Task;
import org.openmetadata.service.Entity;

/**
 * An entity past the search engine's limits per document (1,000 mapped fields, 10,000 nested
 * objects) is still indexed, with every item and the whole text. {@code
 * IndexMappingNestedFieldConsistencyTest} checks the mapping rules behind this on every PR.
 */
@Tag(TestLane.SCALE)
@ExtendWith(TestNamespaceExtension.class)
class LargeEntityIndexingScaleIT {

  /** Just past both limits, so an item that costs a field or a nested object fails the write. */
  private static final int ITEMS = 10_100;

  /** At 16 MB the engine ran out of heap and rejected the writes of the test that ran next. */
  private static final int TEXT_LENGTH = 2_000_000;

  static final List<Arguments> LARGE_ENTITIES =
      List.of(
          largeEntity("table", "/columns", LargeEntityIndexingScaleIT::table),
          largeEntity("container", "/dataModel/columns", LargeEntityIndexingScaleIT::container),
          largeEntity("dashboardDataModel", "/columns", LargeEntityIndexingScaleIT::dataModel),
          largeEntity("worksheet", "/columns", LargeEntityIndexingScaleIT::worksheet),
          largeEntity("file", "/columns", LargeEntityIndexingScaleIT::file),
          largeEntity("pipeline", "/tasks", LargeEntityIndexingScaleIT::pipeline),
          largeEntity("mlmodel", "/mlFeatures", LargeEntityIndexingScaleIT::mlModel),
          largeEntity("searchIndex", "/fields", LargeEntityIndexingScaleIT::searchIndex),
          largeEntity("topic", "/messageSchema/schemaFields", LargeEntityIndexingScaleIT::topic),
          largeEntity(
              "apiEndpoint", "/requestSchema/schemaFields", LargeEntityIndexingScaleIT::endpoint),
          largeEntity(
              "apiEndpoint", "/responseSchema/schemaFields", LargeEntityIndexingScaleIT::endpoint),
          largeEntity("glossaryTerm", "/synonyms", LargeEntityIndexingScaleIT::glossaryTerm));

  static final List<Arguments> LARGE_TEXTS =
      List.of(
          largeEntity("table", "/description", LargeEntityIndexingScaleIT::describedTable),
          largeEntity("query", "/query", LargeEntityIndexingScaleIT::query),
          largeEntity(
              "storedProcedure",
              "/storedProcedureCode/code",
              LargeEntityIndexingScaleIT::storedProcedure));

  @ParameterizedTest(name = "{0} {1}")
  @FieldSource("LARGE_ENTITIES")
  void everyItemIsIndexed(
      String index,
      String items,
      Function<TestNamespace, EntityInterface> create,
      TestNamespace ns) {
    EntityInterface entity = create.apply(ns);

    SearchDocs.awaitDocAsserted(
        index, entity.getId(), doc -> assertThat(doc.at(items).size()).isEqualTo(ITEMS));
  }

  @ParameterizedTest(name = "{0} {1}")
  @FieldSource("LARGE_TEXTS")
  void theWholeTextIsIndexed(
      String index,
      String text,
      Function<TestNamespace, EntityInterface> create,
      TestNamespace ns) {
    EntityInterface entity = create.apply(ns);

    SearchDocs.awaitDocAsserted(
        index,
        entity.getId(),
        doc -> assertThat(doc.at(text).asText().length()).isEqualTo(TEXT_LENGTH));
  }

  private static Arguments largeEntity(
      String index, String items, Function<TestNamespace, EntityInterface> create) {
    return Arguments.of(index, items, create);
  }

  private static <T> List<T> items(IntFunction<T> item) {
    return IntStream.range(0, ITEMS).mapToObj(item).toList();
  }

  private static List<Column> columns() {
    return items(i -> new Column().withName("column_" + i).withDataType(ColumnDataType.INT));
  }

  private static List<Field> fields() {
    return items(i -> new Field().withName("field_" + i).withDataType(FieldDataType.STRING));
  }

  private static String text() {
    return "word ".repeat(TEXT_LENGTH / 5 - 1) + "words";
  }

  private static EntityInterface table(TestNamespace ns) {
    return SdkClients.adminClient().tables().create(createTable(ns).withColumns(columns()));
  }

  private static EntityInterface describedTable(TestNamespace ns) {
    Column column = new Column().withName("id").withDataType(ColumnDataType.INT);
    return SdkClients.adminClient()
        .tables()
        .create(createTable(ns).withColumns(List.of(column)).withDescription(text()));
  }

  private static CreateTable createTable(TestNamespace ns) {
    return new CreateTable()
        .withName(ns.prefix("table"))
        .withDatabaseSchema(DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName());
  }

  private static EntityInterface query(TestNamespace ns) {
    return SdkClients.adminClient()
        .queries()
        .create(
            new CreateQuery()
                .withName(ns.prefix("query"))
                .withService(DatabaseServiceTestFactory.createPostgres(ns).getFullyQualifiedName())
                .withQuery(text()));
  }

  private static EntityInterface storedProcedure(TestNamespace ns) {
    return SdkClients.adminClient()
        .storedProcedures()
        .create(
            new CreateStoredProcedure()
                .withName(ns.prefix("storedProcedure"))
                .withDatabaseSchema(
                    DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName())
                .withStoredProcedureCode(
                    new StoredProcedureCode()
                        .withLanguage(StoredProcedureLanguage.SQL)
                        .withCode(text())));
  }

  private static EntityInterface glossaryTerm(TestNamespace ns) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(ns.prefix("term"))
                .withDescription("A term with many synonyms")
                .withGlossary(GlossaryTestFactory.createSimple(ns).getFullyQualifiedName())
                .withSynonyms(items(i -> "synonym_" + i)));
  }

  private static EntityInterface container(TestNamespace ns) {
    return SdkClients.adminClient()
        .containers()
        .create(
            new CreateContainer()
                .withName(ns.prefix("container"))
                .withService(StorageServiceTestFactory.createS3(ns).getFullyQualifiedName())
                .withDataModel(new ContainerDataModel().withColumns(columns())));
  }

  private static EntityInterface dataModel(TestNamespace ns) {
    return SdkClients.adminClient()
        .dashboardDataModels()
        .create(
            new CreateDashboardDataModel()
                .withName(ns.prefix("dataModel"))
                .withService(DashboardServiceTestFactory.createLooker(ns).getFullyQualifiedName())
                .withDataModelType(DataModelType.LookMlView)
                .withColumns(columns()));
  }

  private static DriveService driveService(TestNamespace ns) {
    return ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns));
  }

  private static EntityInterface worksheet(TestNamespace ns) {
    EntityInterface spreadsheet =
        SdkClients.adminClient()
            .spreadsheets()
            .create(
                new CreateSpreadsheet()
                    .withName(ns.prefix("spreadsheet"))
                    .withService(driveService(ns).getFullyQualifiedName()));
    return SdkClients.adminClient()
        .worksheets()
        .create(
            new CreateWorksheet()
                .withName(ns.prefix("worksheet"))
                .withSpreadsheet(spreadsheet.getFullyQualifiedName())
                .withColumns(columns()));
  }

  private static EntityInterface file(TestNamespace ns) {
    return SdkClients.adminClient()
        .files()
        .create(
            new CreateFile()
                .withName(ns.prefix("file"))
                .withService(driveService(ns).getFullyQualifiedName())
                .withColumns(columns()));
  }

  private static EntityInterface pipeline(TestNamespace ns) {
    return SdkClients.adminClient()
        .pipelines()
        .create(
            new CreatePipeline()
                .withName(ns.prefix("pipeline"))
                .withService(PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName())
                .withTasks(items(i -> new Task().withName("task_" + i))));
  }

  private static EntityInterface mlModel(TestNamespace ns) {
    return SdkClients.adminClient()
        .mlModels()
        .create(
            new CreateMlModel()
                .withName(ns.prefix("mlModel"))
                .withService(MlModelServiceTestFactory.createMlflow(ns).getFullyQualifiedName())
                .withAlgorithm("Random Forest")
                .withMlFeatures(
                    items(
                        i ->
                            new MlFeature()
                                .withName("feature_" + i)
                                .withDataType(MlFeatureDataType.Numerical))));
  }

  private static EntityInterface searchIndex(TestNamespace ns) {
    return SdkClients.adminClient()
        .searchIndexes()
        .create(
            new CreateSearchIndex()
                .withName(ns.prefix("searchIndex"))
                .withService(
                    SearchServiceTestFactory.createElasticSearch(ns).getFullyQualifiedName())
                .withFields(
                    items(
                        i ->
                            new SearchIndexField()
                                .withName("field_" + i)
                                .withDataType(SearchIndexDataType.KEYWORD))));
  }

  private static EntityInterface topic(TestNamespace ns) {
    return SdkClients.adminClient()
        .topics()
        .create(
            new CreateTopic()
                .withName(ns.prefix("topic"))
                .withService(MessagingServiceTestFactory.createKafka(ns).getFullyQualifiedName())
                .withPartitions(1)
                .withMessageSchema(
                    new MessageSchema()
                        .withSchemaType(SchemaType.JSON)
                        .withSchemaFields(fields())));
  }

  private static EntityInterface endpoint(TestNamespace ns) {
    EntityInterface collection =
        SdkClients.adminClient()
            .apiCollections()
            .create(
                new CreateAPICollection()
                    .withName(ns.prefix("collection"))
                    .withEndpointURL(URI.create("https://localhost/api"))
                    .withService(APIServiceTestFactory.createRest(ns).getFullyQualifiedName()));
    return SdkClients.adminClient()
        .apiEndpoints()
        .create(
            new CreateAPIEndpoint()
                .withName(ns.prefix("endpoint"))
                .withApiCollection(collection.getFullyQualifiedName())
                .withEndpointURL(URI.create("https://localhost/api/users"))
                .withRequestMethod(APIRequestMethod.GET)
                .withRequestSchema(new APISchema().withSchemaFields(fields()))
                .withResponseSchema(new APISchema().withSchemaFields(fields())));
  }
}
