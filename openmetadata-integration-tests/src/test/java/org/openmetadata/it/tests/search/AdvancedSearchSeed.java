package org.openmetadata.it.tests.search;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.SearchServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.CreateChart;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateSearchIndex;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateTopic;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.APISchema;
import org.openmetadata.schema.type.ChartType;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ContainerDataModel;
import org.openmetadata.schema.type.DataModelType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.SchemaType;
import org.openmetadata.schema.type.SearchIndexDataType;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.Task;
import org.openmetadata.service.Entity;

/**
 * Seeds one matching and one other asset per type the advanced-search fields live on. The matching
 * asset carries a value in every field of its type; the other carries a different value, or none
 * where the field is optional, so {@code Is null} has a document to find.
 */
final class AdvancedSearchSeed {

  enum AssetPair {
    TABLES("table_search_index"),
    TOPICS("topic_search_index"),
    CONTAINERS("container_search_index"),
    DATA_MODELS("dashboard_data_model_search_index"),
    SEARCH_INDEXES("search_entity_search_index"),
    PIPELINES("pipeline_search_index"),
    DASHBOARDS("dashboard_search_index"),
    API_ENDPOINTS("api_endpoint_search_index");

    final String searchIndex;

    AssetPair(String searchIndex) {
      this.searchIndex = searchIndex;
    }
  }

  /** The two seeded ids and the matching asset's indexed document, read once it has every field. */
  record Seeded(String matchingId, String otherId, JsonNode matchingDoc) {
    List<String> ids() {
      return List.of(matchingId, otherId);
    }
  }

  private record Created(EntityInterface<?> matching, EntityInterface<?> other) {}

  private final TestNamespace ns;
  private final String token;

  private AdvancedSearchSeed(TestNamespace ns) {
    this.ns = ns;
    this.token = "as" + ns.uniqueShortId();
  }

  /** Seeds every pair and waits for each matching document to hold {@code requiredPointers}. */
  static Map<AssetPair, Seeded> seed(TestNamespace ns, Map<AssetPair, List<String>> pointers) {
    AdvancedSearchSeed seed = new AdvancedSearchSeed(ns);
    Map<AssetPair, Seeded> seeded = new EnumMap<>(AssetPair.class);
    for (AssetPair pair : AssetPair.values()) {
      Created created = seed.create(pair);
      seeded.put(pair, awaitIndexed(pair, created, pointers.getOrDefault(pair, List.of())));
    }
    return seeded;
  }

  private static Seeded awaitIndexed(AssetPair pair, Created created, List<String> pointers) {
    UUID otherId = created.other().getId();
    SearchDocs.awaitDoc(pair.searchIndex, otherId, doc -> true);
    JsonNode matchingDoc =
        SearchDocs.awaitDoc(
            pair.searchIndex,
            created.matching().getId(),
            doc -> pointers.stream().noneMatch(pointer -> doc.at(pointer).asText().isEmpty()));
    return new Seeded(created.matching().getId().toString(), otherId.toString(), matchingDoc);
  }

  private Created create(AssetPair pair) {
    return switch (pair) {
      case TABLES -> new Created(matchingTable(), table("other", "snowflake", "colother"));
      case TOPICS -> topics();
      case CONTAINERS -> containers();
      case DATA_MODELS -> dataModels();
      case SEARCH_INDEXES -> searchIndexes();
      case PIPELINES -> pipelines();
      case DASHBOARDS -> dashboards();
      case API_ENDPOINTS -> apiEndpoints();
    };
  }

  private String value(String field) {
    return field + token;
  }

  private EntityInterface<?> matchingTable() {
    Domain domain = domain();
    CreateTable create =
        tableRequest("postgres", "colmatch")
            .withName(ns.prefix("matching"))
            .withDisplayName(value("displayname"))
            .withOwners(List.of(owner()))
            .withTags(
                List.of(
                    SearchAssetFixtures.label(
                        SearchAssetFixtures.createTag(ns, value("tag")).getFullyQualifiedName(),
                        TagSource.CLASSIFICATION)))
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withDataProducts(List.of(dataProduct(domain)));
    return SearchAssetFixtures.client().tables().create(create);
  }

  private EntityInterface<?> table(String name, String serviceType, String column) {
    CreateTable create =
        tableRequest(serviceType, column)
            .withName(ns.prefix(name))
            .withDisplayName(value("displayname" + name));
    return SearchAssetFixtures.client().tables().create(create);
  }

  private CreateTable tableRequest(String serviceType, String column) {
    String service = DatabaseServiceTestFactory.create(ns, serviceType).getFullyQualifiedName();
    String database =
        DatabaseTestFactory.createWithName(service, value("database" + column))
            .getFullyQualifiedName();
    String schema =
        DatabaseSchemaTestFactory.create(database, value("schema" + column))
            .getFullyQualifiedName();
    return new CreateTable()
        .withDatabaseSchema(schema)
        .withColumns(
            List.of(new Column().withName(value(column)).withDataType(ColumnDataType.INT)));
  }

  private EntityReference owner() {
    return new EntityReference()
        .withId(UserTestFactory.createUser(ns, value("owner")).getId())
        .withType(Entity.USER);
  }

  private Domain domain() {
    return ns.trackRoot(
        Entity.DOMAIN,
        SearchAssetFixtures.client()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("domain"))
                    .withDisplayName(value("domain"))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Advanced search fixture")));
  }

  private String dataProduct(Domain domain) {
    return SearchAssetFixtures.client()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix("product"))
                .withDisplayName(value("product"))
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDescription("Advanced search fixture"))
        .getFullyQualifiedName();
  }

  private Created topics() {
    String service = MessagingServiceTestFactory.createKafka(ns).getFullyQualifiedName();
    MessageSchema schema =
        new MessageSchema()
            .withSchemaType(SchemaType.JSON)
            .withSchemaFields(List.of(stringField(value("schemafield"))));
    CreateTopic matching =
        topicRequest(service, "matching")
            .withMessageSchema(schema)
            .withTags(
                List.of(
                    SearchAssetFixtures.label(RankingSupport.TIER1_TAG, TagSource.CLASSIFICATION)));
    return new Created(
        SearchAssetFixtures.client().topics().create(matching),
        SearchAssetFixtures.client().topics().create(topicRequest(service, "other")));
  }

  private CreateTopic topicRequest(String service, String name) {
    return new CreateTopic().withName(ns.prefix(name)).withService(service).withPartitions(1);
  }

  private Created containers() {
    String service = StorageServiceTestFactory.createS3(ns).getFullyQualifiedName();
    CreateContainer matching =
        new CreateContainer()
            .withName(ns.prefix("matching"))
            .withService(service)
            .withDataModel(new ContainerDataModel().withColumns(List.of(column("containercol"))));
    CreateContainer other = new CreateContainer().withName(ns.prefix("other")).withService(service);
    return new Created(
        SearchAssetFixtures.client().containers().create(matching),
        SearchAssetFixtures.client().containers().create(other));
  }

  private Created dataModels() {
    String service = DashboardServiceTestFactory.createLooker(ns).getFullyQualifiedName();
    CreateDashboardDataModel matching =
        dataModelRequest(service, "matching", DataModelType.LookMlView)
            .withProject(value("project"));
    return new Created(
        SearchAssetFixtures.client().dashboardDataModels().create(matching),
        SearchAssetFixtures.client()
            .dashboardDataModels()
            .create(dataModelRequest(service, "other", DataModelType.MetabaseDataModel)));
  }

  private CreateDashboardDataModel dataModelRequest(
      String service, String name, DataModelType type) {
    return new CreateDashboardDataModel()
        .withName(ns.prefix(name))
        .withService(service)
        .withDataModelType(type)
        .withColumns(List.of(column("modelcol" + name)));
  }

  private Created searchIndexes() {
    String service = SearchServiceTestFactory.createElasticSearch(ns).getFullyQualifiedName();
    return new Created(searchIndex(service, "matching"), searchIndex(service, "other"));
  }

  private EntityInterface<?> searchIndex(String service, String name) {
    return SearchAssetFixtures.client()
        .searchIndexes()
        .create(
            new CreateSearchIndex()
                .withName(ns.prefix(name))
                .withService(service)
                .withFields(
                    List.of(
                        new SearchIndexField()
                            .withName(value("indexfield" + name))
                            .withDataType(SearchIndexDataType.TEXT))));
  }

  private Created pipelines() {
    String service = PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName();
    CreatePipeline matching =
        new CreatePipeline()
            .withName(ns.prefix("matching"))
            .withService(service)
            .withTasks(List.of(new Task().withName("task").withDisplayName(value("task"))));
    CreatePipeline other = new CreatePipeline().withName(ns.prefix("other")).withService(service);
    return new Created(
        SearchAssetFixtures.client().pipelines().create(matching),
        SearchAssetFixtures.client().pipelines().create(other));
  }

  private Created dashboards() {
    String service = DashboardServiceTestFactory.createMetabase(ns).getFullyQualifiedName();
    String chart =
        SearchAssetFixtures.client()
            .charts()
            .create(
                new CreateChart()
                    .withName(ns.prefix("chart"))
                    .withDisplayName(value("chart"))
                    .withService(service)
                    .withChartType(ChartType.Other))
            .getFullyQualifiedName();
    CreateDashboard matching =
        new CreateDashboard()
            .withName(ns.prefix("matching"))
            .withService(service)
            .withCharts(List.of(chart));
    CreateDashboard other = new CreateDashboard().withName(ns.prefix("other")).withService(service);
    return new Created(
        SearchAssetFixtures.client().dashboards().create(matching),
        SearchAssetFixtures.client().dashboards().create(other));
  }

  private Created apiEndpoints() {
    String collection = SearchAssetFixtures.createApiCollectionFqn(ns);
    CreateAPIEndpoint matching =
        new CreateAPIEndpoint()
            .withName(ns.prefix("matching"))
            .withApiCollection(collection)
            .withRequestSchema(apiSchema("requestfield"))
            .withResponseSchema(apiSchema("responsefield"));
    CreateAPIEndpoint other =
        new CreateAPIEndpoint().withName(ns.prefix("other")).withApiCollection(collection);
    return new Created(
        SearchAssetFixtures.client().apiEndpoints().create(matching),
        SearchAssetFixtures.client().apiEndpoints().create(other));
  }

  private APISchema apiSchema(String field) {
    return new APISchema().withSchemaFields(List.of(stringField(value(field))));
  }

  private static Field stringField(String name) {
    return new Field().withName(name).withDataType(FieldDataType.STRING);
  }

  private Column column(String name) {
    return new Column()
        .withName(value(name))
        .withDataType(ColumnDataType.VARCHAR)
        .withDataLength(64);
  }
}
