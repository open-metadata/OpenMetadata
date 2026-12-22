package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.search.IndexAliasInspector;
import org.openmetadata.it.search.ReindexEntitiesClient;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * Tier, Certification, classification tags and glossary terms land in separate fields of a search
 * document, and Explore filters each through its own field. Each type is checked after live
 * indexing and after {@code POST /v1/search/reindexEntities}. That endpoint rebuilds a document with
 * the same builder live indexing uses, so it covers the per-entity reindex request path; the
 * SearchIndexApp bulk sink is not exercised here.
 */
@Tag(TestLane.SEARCH_CLUSTER)
@ExtendWith(TestNamespaceExtension.class)
class SearchFacetSeparationIT {

  private static final String TIER_FQN = "Tier.Tier1";
  private static final String CERTIFICATION_FQN = "Certification.Gold";
  private static final String TIER_FIELD = "tier.tagFQN";
  private static final String CERTIFICATION_FIELD = "certification.tagLabel.tagFQN";
  private static final String TAGS_FIELD = "tags.tagFQN";
  private static final String TIER_PREFIX = "Tier.";
  private static final Duration QUIET_WINDOW = Duration.ofSeconds(5);
  private static final Duration POLL = Duration.ofMillis(500);

  private static final String BY_ID = "{\"query\":{\"ids\":{\"values\":[\"%s\"]}}}";

  private static ReindexEntitiesClient reindex;
  private static SearchClient search;
  private static IndexAliasInspector inspector;

  enum FacetAsset {
    TABLE(Entity.TABLE, "tables", "table", SearchAssetFixtures::createTable),
    API_ENDPOINT(
        Entity.API_ENDPOINT,
        "apiEndpoints",
        "api_endpoint",
        SearchAssetFixtures::createApiEndpoint),
    CONTAINER(Entity.CONTAINER, "containers", "container", SearchAssetFixtures::createContainer),
    DASHBOARD(Entity.DASHBOARD, "dashboards", "dashboard", SearchAssetFixtures::createDashboard),
    DATABASE(Entity.DATABASE, "databases", "database", SearchAssetFixtures::createDatabase),
    DATABASE_SCHEMA(
        Entity.DATABASE_SCHEMA,
        "databaseSchemas",
        "database_schema",
        SearchAssetFixtures::createSchema),
    METRIC(Entity.METRIC, "metrics", "metric", SearchAssetFixtures::createMetric),
    ML_MODEL(Entity.MLMODEL, "mlmodels", "mlmodel", SearchAssetFixtures::createMlModel),
    PIPELINE(Entity.PIPELINE, "pipelines", "pipeline", SearchAssetFixtures::createPipeline),
    STORED_PROCEDURE(
        Entity.STORED_PROCEDURE,
        "storedProcedures",
        "stored_procedure",
        SearchAssetFixtures::createStoredProcedure),
    TOPIC(Entity.TOPIC, "topics", "topic", SearchAssetFixtures::createTopic);

    private final String entityType;
    private final String collection;
    private final String searchIndex;
    private final Function<TestNamespace, EntityInterface<?>> creator;

    FacetAsset(
        String entityType,
        String collection,
        String indexPrefix,
        Function<TestNamespace, EntityInterface<?>> creator) {
      this.entityType = entityType;
      this.collection = collection;
      this.searchIndex = indexPrefix + "_search_index";
      this.creator = creator;
    }
  }

  private record Faceted(FacetAsset asset, EntityInterface<?> entity, Map<String, String> facets) {}

  private record FacetLabels(String tagFqn, String termFqn) {}

  @BeforeAll
  static void setup() {
    reindex = new ReindexEntitiesClient(OssTestServer.defaultHandle());
    search = new SearchClient(OssTestServer.defaultHandle());
    inspector = new IndexAliasInspector(OssTestServer.defaultHandle());
  }

  @ParameterizedTest
  @EnumSource(FacetAsset.class)
  void liveIndexKeepsFacetsSeparate(FacetAsset asset, TestNamespace ns) {
    assertFacetsSeparate(tagWithEveryFacet(asset, ns, createLabels(ns)));
  }

  /**
   * The live document is deleted first and must stay absent through a quiet window, so the second
   * assertion can only pass on the document the reindex request wrote, not on a late live re-index.
   */
  @ParameterizedTest
  @EnumSource(FacetAsset.class)
  void reindexEntitiesKeepsFacetsSeparate(FacetAsset asset, TestNamespace ns) {
    Faceted faceted = tagWithEveryFacet(asset, ns, createLabels(ns));
    assertFacetsSeparate(faceted);
    deleteLiveDocument(faceted);
    awaitStaysDeleted(faceted);

    reindex.recreateAndAwait(asset.entityType, List.of(faceted.entity()));

    assertFacetsSeparate(faceted);
  }

  private static void deleteLiveDocument(Faceted faceted) {
    search.post(
        "/" + inspector.aliasFor(faceted.asset().entityType) + "/_delete_by_query?refresh=true",
        byId(faceted));
  }

  private static void awaitStaysDeleted(Faceted faceted) {
    Awaitility.await("live document stays deleted until the reindex runs")
        .during(QUIET_WINDOW)
        .atMost(QUIET_WINDOW.multipliedBy(2))
        .pollInterval(POLL)
        .until(() -> !isIndexed(faceted));
  }

  private static boolean isIndexed(Faceted faceted) {
    String alias = inspector.aliasFor(faceted.asset().entityType);
    return search.search(alias, byId(faceted)).path("hits").path("total").path("value").asInt() > 0;
  }

  private static String byId(Faceted faceted) {
    return String.format(Locale.ROOT, BY_ID, faceted.entity().getId());
  }

  private static FacetLabels createLabels(TestNamespace ns) {
    return new FacetLabels(
        SearchAssetFixtures.createTag(ns, "facet").getFullyQualifiedName(),
        GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns))
            .getFullyQualifiedName());
  }

  /** Mirrors the PATCH the Playwright suite sent: Tier1, Certification Gold, a tag and a term. */
  private static Faceted tagWithEveryFacet(FacetAsset asset, TestNamespace ns, FacetLabels labels) {
    EntityInterface<?> entity = asset.creator.apply(ns);
    SearchAssetFixtures.patch(asset.collection, entity, facetPatch(labels));
    return new Faceted(asset, entity, facetFields(labels));
  }

  private static Map<String, String> facetFields(FacetLabels labels) {
    return Map.of(
        TIER_FQN,
        TIER_FIELD,
        CERTIFICATION_FQN,
        CERTIFICATION_FIELD,
        labels.tagFqn(),
        TAGS_FIELD,
        labels.termFqn(),
        TAGS_FIELD);
  }

  private static JsonNode facetPatch(FacetLabels labels) {
    List<TagLabel> tags =
        List.of(
            SearchAssetFixtures.label(TIER_FQN, TagSource.CLASSIFICATION),
            SearchAssetFixtures.label(labels.tagFqn(), TagSource.CLASSIFICATION),
            SearchAssetFixtures.label(labels.termFqn(), TagSource.GLOSSARY));
    AssetCertification certification =
        new AssetCertification()
            .withTagLabel(SearchAssetFixtures.label(CERTIFICATION_FQN, TagSource.CLASSIFICATION));
    return JsonUtils.valueToTree(
        List.of(
            SearchAssetFixtures.addOperation("/tags", tags),
            SearchAssetFixtures.addOperation("/certification", certification)));
  }

  private static void assertFacetsSeparate(Faceted faceted) {
    String id = faceted.entity().getId().toString();
    faceted
        .facets()
        .forEach(
            (value, field) ->
                SearchAssetFixtures.awaitIds(
                    SearchAssetFixtures.pinned(exploreFacet(field, value), List.of(id)),
                    ids -> ids.contains(id)));
    JsonNode doc =
        SearchDocs.awaitDoc(
            faceted.asset().searchIndex,
            faceted.entity().getId(),
            source -> TIER_FQN.equals(source.at("/tier/tagFQN").asText()));
    assertThat(SearchDocs.tagFqns(doc))
        .as("Tier stays on tier.tagFQN and never leaks into tags[]")
        .noneMatch(tagFqn -> tagFqn.startsWith(TIER_PREFIX));
  }

  /** The clause an Explore quick-filter dropdown sends; values arrive lowercased. */
  private static Map<String, Object> exploreFacet(String field, String value) {
    return SearchAssetFixtures.should(
        List.of(SearchAssetFixtures.term(field, value.toLowerCase(Locale.ROOT))));
  }
}
