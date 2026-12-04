package org.openmetadata.it.tests.search;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.awaitility.Awaitility;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.factories.MlModelServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateAPICollection;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreateMlModel;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateStoredProcedure;
import org.openmetadata.schema.api.data.StoredProcedureCode;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.type.StoredProcedureLanguage;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Minimal assets of each searchable type and the Explore-shaped search the advanced-search and
 * facet ITs run against them. Every query is pinned to the caller's own ids, so a result set is
 * exactly the ids a filter keeps and never depends on what else the shared cluster indexed.
 */
final class SearchAssetFixtures {

  static final String DATA_ASSET_INDEX = "dataAsset";
  private static final Duration INDEX_WAIT = Duration.ofSeconds(90);
  private static final Duration POLL = Duration.ofMillis(500);
  private static final String DESCRIPTION = "Search fixture";

  private SearchAssetFixtures() {}

  static EntityInterface<?> createTable(TestNamespace ns) {
    return TableTestFactory.createSimple(ns, createSchema(ns).getFullyQualifiedName());
  }

  static EntityInterface<?> createSchema(TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(ns);
  }

  static EntityInterface<?> createDatabase(TestNamespace ns) {
    return DatabaseTestFactory.create(
        ns, DatabaseServiceTestFactory.createPostgres(ns).getFullyQualifiedName());
  }

  static EntityInterface<?> createStoredProcedure(TestNamespace ns) {
    return client()
        .storedProcedures()
        .create(
            new CreateStoredProcedure()
                .withName(ns.prefix("procedure"))
                .withDatabaseSchema(createSchema(ns).getFullyQualifiedName())
                .withStoredProcedureCode(
                    new StoredProcedureCode()
                        .withLanguage(StoredProcedureLanguage.SQL)
                        .withCode("SELECT 1;")));
  }

  static EntityInterface<?> createTopic(TestNamespace ns) {
    return TopicTestFactory.createSimple(ns);
  }

  static EntityInterface<?> createDashboard(TestNamespace ns) {
    return client()
        .dashboards()
        .create(
            new CreateDashboard()
                .withName(ns.prefix("dashboard"))
                .withService(
                    DashboardServiceTestFactory.createMetabase(ns).getFullyQualifiedName()));
  }

  static EntityInterface<?> createPipeline(TestNamespace ns) {
    return client()
        .pipelines()
        .create(
            new CreatePipeline()
                .withName(ns.prefix("pipeline"))
                .withService(PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName()));
  }

  static EntityInterface<?> createMlModel(TestNamespace ns) {
    return client()
        .mlModels()
        .create(
            new CreateMlModel()
                .withName(ns.prefix("mlmodel"))
                .withAlgorithm("regression")
                .withService(MlModelServiceTestFactory.createMlflow(ns).getFullyQualifiedName()));
  }

  static EntityInterface<?> createContainer(TestNamespace ns) {
    return client()
        .containers()
        .create(
            new CreateContainer()
                .withName(ns.prefix("container"))
                .withService(StorageServiceTestFactory.createS3(ns).getFullyQualifiedName()));
  }

  static EntityInterface<?> createApiEndpoint(TestNamespace ns) {
    return client()
        .apiEndpoints()
        .create(
            new CreateAPIEndpoint()
                .withName(ns.prefix("endpoint"))
                .withApiCollection(createApiCollectionFqn(ns)));
  }

  static String createApiCollectionFqn(TestNamespace ns) {
    return client()
        .apiCollections()
        .create(
            new CreateAPICollection()
                .withName(ns.prefix("collection"))
                .withService(APIServiceTestFactory.createRest(ns).getFullyQualifiedName()))
        .getFullyQualifiedName();
  }

  static EntityInterface<?> createMetric(TestNamespace ns) {
    return ns.trackRoot(
        Entity.METRIC, client().metrics().create(new CreateMetric().withName(ns.prefix("metric"))));
  }

  static Tag createTag(TestNamespace ns, String name) {
    String classification =
        ns.trackRoot(
                Entity.CLASSIFICATION,
                client()
                    .classifications()
                    .create(
                        new CreateClassification()
                            .withName(ns.prefix("classification_" + name))
                            .withDescription(DESCRIPTION)))
            .getFullyQualifiedName();
    return createTag(classification, name);
  }

  static Tag createTag(String classificationFqn, String name) {
    return client()
        .tags()
        .create(
            new CreateTag()
                .withName(name)
                .withClassification(classificationFqn)
                .withDescription(DESCRIPTION));
  }

  static TagLabel label(String tagFqn, TagLabel.TagSource source) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(source)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  /** The filter Explore sends for one advanced-search rule, pinned to {@code ids}. */
  static Map<String, Object> oneRule(Map<String, Object> clause, Collection<String> ids) {
    return pinned(Map.of("bool", Map.of("must", List.of(clause))), ids);
  }

  /** {@code filter} ANDed with an ids query, in the {@code query.bool.must} shape Explore sends. */
  static Map<String, Object> pinned(Map<String, Object> filter, Collection<String> ids) {
    return Map.of(
        "query",
        Map.of("bool", Map.of("must", List.of(filter, Map.of("ids", Map.of("values", ids))))));
  }

  /** Ids Explore's dataAsset search returns for {@code queryFilter}, with deleted=false as sent. */
  static Set<String> searchIds(Map<String, Object> queryFilter) {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("q", "")
            .queryParam("index", DATA_ASSET_INDEX)
            .queryParam("size", "50")
            .queryParam("deleted", "false")
            .queryParam("query_filter", JsonUtils.pojoToJson(queryFilter))
            .build();
    JsonNode response =
        client()
            .getHttpClient()
            .execute(HttpMethod.GET, "/v1/search/query", null, JsonNode.class, options);
    Set<String> ids = new HashSet<>();
    response.path("hits").path("hits").forEach(hit -> ids.add(hit.path("_id").asText()));
    return ids;
  }

  static Set<String> awaitIds(Map<String, Object> queryFilter, Predicate<Set<String>> expected) {
    return Awaitility.await("dataAsset hits for " + queryFilter)
        .atMost(INDEX_WAIT)
        .pollInterval(POLL)
        .until(() -> searchIds(queryFilter), expected);
  }

  static JsonNode patch(String collection, EntityInterface<?> entity, JsonNode operations) {
    return client()
        .getHttpClient()
        .execute(
            HttpMethod.PATCH,
            "/v1/" + collection + "/" + entity.getId(),
            operations,
            JsonNode.class);
  }

  static OpenMetadataClient client() {
    return SdkClients.adminClient();
  }
}
