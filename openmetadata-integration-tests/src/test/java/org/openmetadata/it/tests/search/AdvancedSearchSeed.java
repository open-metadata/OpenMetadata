package org.openmetadata.it.tests.search;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.EnumMap;
import java.util.HashMap;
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
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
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
 * where the field is optional, so {@code Is null} has a document to find. Each pair records the
 * value its matching document should hold at each JSON pointer, so a test can check the index
 * against what was seeded rather than against what the index returned.
 */
final class AdvancedSearchSeed {

  /** Where a matching document holds each advanced-search field. */
  static final class Pointer {
    static final String OWNER = "/ownerDisplayName/0";
    static final String TAG = "/tags/0/tagFQN";
    static final String TIER = "/tier/tagFQN";
    static final String SERVICE = "/service/displayName";
    static final String DATABASE = "/database/displayName";
    static final String DATABASE_SCHEMA = "/databaseSchema/displayName";
    static final String COLUMN = "/columns/0/name";
    static final String DISPLAY_NAME = "/displayName";
    static final String SERVICE_TYPE = "/serviceType";
    static final String SCHEMA_FIELD = "/messageSchema/schemaFields/0/name";
    static final String CONTAINER_COLUMN = "/dataModel/columns/0/name";
    static final String DATA_MODEL_TYPE = "/dataModelType";
    static final String FIELD = "/fields/0/name";
    static final String TASK = "/tasks/0/displayName";
    static final String DOMAIN = "/domains/0/displayName";
    static final String NAME = "/name";
    static final String PROJECT = "/project";
    static final String CHART = "/charts/0/displayName";
    static final String RESPONSE_SCHEMA_FIELD = "/responseSchema/schemaFields/0/name";
    static final String REQUEST_SCHEMA_FIELD = "/requestSchema/schemaFields/0/name";
    static final String DATA_PRODUCT = "/dataProducts/0/displayName";

    private Pointer() {}
  }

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

  /**
   * The two seeded ids, the matching asset's indexed document (read once it has every expected
   * field) and the value seeded at each pointer of that document.
   */
  record Seeded(
      String matchingId, String otherId, JsonNode matchingDoc, Map<String, String> expected) {
    List<String> ids() {
      return List.of(matchingId, otherId);
    }
  }

  private record Created(
      EntityInterface<?> matching, EntityInterface<?> other, Map<String, String> expected) {}

  private record TableParent(DatabaseService service, Database database, DatabaseSchema schema) {}

  private static final String FIXTURE_DESCRIPTION = "Advanced search fixture";
  private static final String MATCHING = "matching";
  private static final String OTHER = "other";
  private static final String MATCHING_COLUMN = "colmatch";

  private final TestNamespace ns;
  private final String token;

  private AdvancedSearchSeed(TestNamespace ns) {
    this.ns = ns;
    this.token = "as" + ns.uniqueShortId();
  }

  /** Seeds every pair and waits for each matching document to hold every expected field. */
  static Map<AssetPair, Seeded> seed(TestNamespace ns) {
    AdvancedSearchSeed seed = new AdvancedSearchSeed(ns);
    Map<AssetPair, Seeded> seeded = new EnumMap<>(AssetPair.class);
    for (AssetPair pair : AssetPair.values()) {
      seeded.put(pair, awaitIndexed(pair, seed.create(pair)));
    }
    return seeded;
  }

  private static Seeded awaitIndexed(AssetPair pair, Created created) {
    UUID otherId = created.other().getId();
    SearchDocs.awaitDoc(pair.searchIndex, otherId, doc -> true);
    JsonNode matchingDoc =
        SearchDocs.awaitDoc(
            pair.searchIndex,
            created.matching().getId(),
            doc ->
                created.expected().keySet().stream().noneMatch(p -> doc.at(p).asText().isEmpty()));
    return new Seeded(
        created.matching().getId().toString(), otherId.toString(), matchingDoc, created.expected());
  }

  private Created create(AssetPair pair) {
    return switch (pair) {
      case TABLES -> tables();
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

  /** The search index falls back to the name when an entity has no display name. */
  private static String shownName(EntityInterface<?> entity) {
    String displayName = entity.getDisplayName();
    return displayName == null || displayName.isBlank() ? entity.getName() : displayName;
  }

  private Created tables() {
    TableParent parent = tableParent("postgres", MATCHING_COLUMN);
    User owner = UserTestFactory.createUser(ns, value("owner"));
    Tag tag = SearchAssetFixtures.createTag(ns, value("tag"));
    Domain domain = domain();
    DataProduct product = dataProduct(domain);
    CreateTable matching = matchingTable(parent, owner, tag, domain, product);
    Map<String, String> expected = tableExpectations(parent, matching);
    expected.putAll(
        Map.of(
            Pointer.OWNER, shownName(owner),
            Pointer.TAG, tag.getFullyQualifiedName(),
            Pointer.DOMAIN, shownName(domain),
            Pointer.DATA_PRODUCT, shownName(product)));
    return new Created(
        SearchAssetFixtures.client().tables().create(matching), otherTable(), expected);
  }

  private CreateTable matchingTable(
      TableParent parent, User owner, Tag tag, Domain domain, DataProduct product) {
    return tableRequest(parent, MATCHING, MATCHING_COLUMN)
        .withDisplayName(value("displayname"))
        .withOwners(List.of(new EntityReference().withId(owner.getId()).withType(Entity.USER)))
        .withTags(
            List.of(
                SearchAssetFixtures.label(tag.getFullyQualifiedName(), TagSource.CLASSIFICATION)))
        .withDomains(List.of(domain.getFullyQualifiedName()))
        .withDataProducts(List.of(product.getFullyQualifiedName()));
  }

  private Map<String, String> tableExpectations(TableParent parent, CreateTable matching) {
    return new HashMap<>(
        Map.of(
            Pointer.SERVICE, shownName(parent.service()),
            Pointer.SERVICE_TYPE, parent.service().getServiceType().value(),
            Pointer.DATABASE, shownName(parent.database()),
            Pointer.DATABASE_SCHEMA, shownName(parent.schema()),
            Pointer.COLUMN, matching.getColumns().get(0).getName(),
            Pointer.DISPLAY_NAME, matching.getDisplayName(),
            Pointer.NAME, matching.getName()));
  }

  private EntityInterface<?> otherTable() {
    CreateTable create =
        tableRequest(tableParent("snowflake", "colother"), OTHER, "colother")
            .withDisplayName(value("displayname" + OTHER));
    return SearchAssetFixtures.client().tables().create(create);
  }

  private TableParent tableParent(String serviceType, String column) {
    DatabaseService service = DatabaseServiceTestFactory.create(ns, serviceType);
    Database database =
        DatabaseTestFactory.createWithName(
            service.getFullyQualifiedName(), value("database" + column));
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.create(
            database.getFullyQualifiedName(), value("schema" + column));
    return new TableParent(service, database, schema);
  }

  private CreateTable tableRequest(TableParent parent, String name, String column) {
    return new CreateTable()
        .withName(ns.prefix(name))
        .withDatabaseSchema(parent.schema().getFullyQualifiedName())
        .withColumns(
            List.of(new Column().withName(value(column)).withDataType(ColumnDataType.INT)));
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
                    .withDescription(FIXTURE_DESCRIPTION)));
  }

  private DataProduct dataProduct(Domain domain) {
    return SearchAssetFixtures.client()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix("product"))
                .withDisplayName(value("product"))
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDescription(FIXTURE_DESCRIPTION));
  }

  private Created topics() {
    String service = MessagingServiceTestFactory.createKafka(ns).getFullyQualifiedName();
    String schemaField = value("schemafield");
    MessageSchema schema =
        new MessageSchema()
            .withSchemaType(SchemaType.JSON)
            .withSchemaFields(List.of(stringField(schemaField)));
    CreateTopic matching =
        topicRequest(service, MATCHING)
            .withMessageSchema(schema)
            .withTags(
                List.of(
                    SearchAssetFixtures.label(RankingSupport.TIER1_TAG, TagSource.CLASSIFICATION)));
    return new Created(
        SearchAssetFixtures.client().topics().create(matching),
        SearchAssetFixtures.client().topics().create(topicRequest(service, OTHER)),
        Map.of(Pointer.TIER, RankingSupport.TIER1_TAG, Pointer.SCHEMA_FIELD, schemaField));
  }

  private CreateTopic topicRequest(String service, String name) {
    return new CreateTopic().withName(ns.prefix(name)).withService(service).withPartitions(1);
  }

  private Created containers() {
    String service = StorageServiceTestFactory.createS3(ns).getFullyQualifiedName();
    Column column = column("containercol");
    CreateContainer matching =
        new CreateContainer()
            .withName(ns.prefix(MATCHING))
            .withService(service)
            .withDataModel(new ContainerDataModel().withColumns(List.of(column)));
    CreateContainer other = new CreateContainer().withName(ns.prefix(OTHER)).withService(service);
    return new Created(
        SearchAssetFixtures.client().containers().create(matching),
        SearchAssetFixtures.client().containers().create(other),
        Map.of(Pointer.CONTAINER_COLUMN, column.getName()));
  }

  private Created dataModels() {
    String service = DashboardServiceTestFactory.createLooker(ns).getFullyQualifiedName();
    CreateDashboardDataModel matching =
        dataModelRequest(service, MATCHING, DataModelType.LookMlView).withProject(value("project"));
    return new Created(
        SearchAssetFixtures.client().dashboardDataModels().create(matching),
        SearchAssetFixtures.client()
            .dashboardDataModels()
            .create(dataModelRequest(service, OTHER, DataModelType.MetabaseDataModel)),
        Map.of(
            Pointer.DATA_MODEL_TYPE,
            matching.getDataModelType().value(),
            Pointer.PROJECT,
            matching.getProject()));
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
    return new Created(
        searchIndex(service, MATCHING),
        searchIndex(service, OTHER),
        Map.of(Pointer.FIELD, indexFieldName(MATCHING)));
  }

  private String indexFieldName(String name) {
    return value("indexfield" + name);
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
                            .withName(indexFieldName(name))
                            .withDataType(SearchIndexDataType.TEXT))));
  }

  private Created pipelines() {
    String service = PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName();
    String task = value("task");
    CreatePipeline matching =
        new CreatePipeline()
            .withName(ns.prefix(MATCHING))
            .withService(service)
            .withTasks(List.of(new Task().withName("task").withDisplayName(task)));
    CreatePipeline other = new CreatePipeline().withName(ns.prefix(OTHER)).withService(service);
    return new Created(
        SearchAssetFixtures.client().pipelines().create(matching),
        SearchAssetFixtures.client().pipelines().create(other),
        Map.of(Pointer.TASK, task));
  }

  private Created dashboards() {
    String service = DashboardServiceTestFactory.createMetabase(ns).getFullyQualifiedName();
    Chart chart = chart(service);
    CreateDashboard matching =
        new CreateDashboard()
            .withName(ns.prefix(MATCHING))
            .withService(service)
            .withCharts(List.of(chart.getFullyQualifiedName()));
    CreateDashboard other = new CreateDashboard().withName(ns.prefix(OTHER)).withService(service);
    return new Created(
        SearchAssetFixtures.client().dashboards().create(matching),
        SearchAssetFixtures.client().dashboards().create(other),
        Map.of(Pointer.CHART, shownName(chart)));
  }

  private Chart chart(String service) {
    return SearchAssetFixtures.client()
        .charts()
        .create(
            new CreateChart()
                .withName(ns.prefix("chart"))
                .withDisplayName(value("chart"))
                .withService(service)
                .withChartType(ChartType.Other));
  }

  private Created apiEndpoints() {
    String collection = SearchAssetFixtures.createApiCollectionFqn(ns);
    String requestField = value("requestfield");
    String responseField = value("responsefield");
    CreateAPIEndpoint matching =
        endpointRequest(collection, MATCHING)
            .withRequestSchema(apiSchema(requestField))
            .withResponseSchema(apiSchema(responseField));
    return new Created(
        SearchAssetFixtures.client().apiEndpoints().create(matching),
        SearchAssetFixtures.client().apiEndpoints().create(endpointRequest(collection, OTHER)),
        Map.of(
            Pointer.REQUEST_SCHEMA_FIELD,
            requestField,
            Pointer.RESPONSE_SCHEMA_FIELD,
            responseField));
  }

  private CreateAPIEndpoint endpointRequest(String collection, String name) {
    return new CreateAPIEndpoint().withName(ns.prefix(name)).withApiCollection(collection);
  }

  private static APISchema apiSchema(String fieldName) {
    return new APISchema().withSchemaFields(List.of(stringField(fieldName)));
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
