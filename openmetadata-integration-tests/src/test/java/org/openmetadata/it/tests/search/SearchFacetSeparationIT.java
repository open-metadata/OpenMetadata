package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeAll;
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
 * document, and Explore filters each through its own field. Live indexing and a recreate reindex
 * build the document by different code paths, so each type is checked after both. The reindex
 * check deletes the live document first: the per-entity reindex upserts, so without that the
 * live document would answer the second pass and the reindex path would go untested.
 */
@ExtendWith(TestNamespaceExtension.class)
class SearchFacetSeparationIT {

  private static final String TIER_FQN = "Tier.Tier1";
  private static final String CERTIFICATION_FQN = "Certification.Gold";
  private static final String TIER_FIELD = "tier.tagFQN";
  private static final String CERTIFICATION_FIELD = "certification.tagLabel.tagFQN";
  private static final String TAGS_FIELD = "tags.tagFQN";
  private static final String TIER_PREFIX = "Tier.";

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

  @BeforeAll
  static void setup() {
    reindex = new ReindexEntitiesClient(OssTestServer.defaultHandle());
    search = new SearchClient(OssTestServer.defaultHandle());
    inspector = new IndexAliasInspector(OssTestServer.defaultHandle());
  }

  @ParameterizedTest
  @EnumSource(FacetAsset.class)
  void liveIndexKeepsFacetsSeparate(FacetAsset asset, TestNamespace ns) {
    assertFacetsSeparate(tagWithEveryFacet(asset, ns));
  }

  @ParameterizedTest
  @EnumSource(FacetAsset.class)
  void recreateReindexKeepsFacetsSeparate(FacetAsset asset, TestNamespace ns) {
    Faceted faceted = tagWithEveryFacet(asset, ns);
    assertFacetsSeparate(faceted);
    deleteLiveDocument(faceted);

    reindex.recreateAndAwait(faceted.asset().entityType, List.of(faceted.entity()));

    assertFacetsSeparate(faceted);
  }

  private static void deleteLiveDocument(Faceted faceted) {
    String alias = inspector.aliasFor(faceted.asset().entityType);
    String byId = String.format(Locale.ROOT, BY_ID, faceted.entity().getId());
    search.post("/" + alias + "/_delete_by_query?refresh=true", byId);
    assertThat(search.search(alias, byId).path("hits").path("total").path("value").asInt())
        .as("live %s document removed before the reindex", faceted.asset().entityType)
        .isZero();
  }

  /** Mirrors the PATCH the Playwright suite sent: Tier1, Certification Gold, a tag and a term. */
  private static Faceted tagWithEveryFacet(FacetAsset asset, TestNamespace ns) {
    String tagFqn = SearchAssetFixtures.createTag(ns, "facet").getFullyQualifiedName();
    String termFqn =
        GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns))
            .getFullyQualifiedName();
    EntityInterface<?> entity = asset.creator.apply(ns);
    List<TagLabel> tags =
        List.of(
            SearchAssetFixtures.label(TIER_FQN, TagSource.CLASSIFICATION),
            SearchAssetFixtures.label(tagFqn, TagSource.CLASSIFICATION),
            SearchAssetFixtures.label(termFqn, TagSource.GLOSSARY));
    SearchAssetFixtures.patch(asset.collection, entity, facetPatch(tags));
    return new Faceted(
        asset,
        entity,
        Map.of(
            TIER_FQN,
            TIER_FIELD,
            CERTIFICATION_FQN,
            CERTIFICATION_FIELD,
            tagFqn,
            TAGS_FIELD,
            termFqn,
            TAGS_FIELD));
  }

  private static JsonNode facetPatch(List<TagLabel> tags) {
    AssetCertification certification =
        new AssetCertification()
            .withTagLabel(SearchAssetFixtures.label(CERTIFICATION_FQN, TagSource.CLASSIFICATION));
    return JsonUtils.valueToTree(
        List.of(
            Map.of("op", "add", "path", "/tags", "value", tags),
            Map.of("op", "add", "path", "/certification", "value", certification)));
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
    return Map.of(
        "bool",
        Map.of("should", List.of(Map.of("term", Map.of(field, value.toLowerCase(Locale.ROOT))))));
  }
}
