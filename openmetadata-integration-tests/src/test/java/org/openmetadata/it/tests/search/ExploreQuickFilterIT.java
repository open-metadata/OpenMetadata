package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.AGGREGATIONS;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.BUCKETS;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.DATA_ASSET_INDEX;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.DELETED;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.KEY;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.addAsset;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.awaitExactIds;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.awaitIds;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.awaitIndexed;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.awaitResult;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.certificationOp;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.classification;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.client;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.createDataProduct;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.createDomain;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.createOwner;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.displayNameOp;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.domainOp;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.hits;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.idsQuery;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.label;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.must;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.ownerOp;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.patched;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.pinned;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.query;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.should;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.tagsOp;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.term;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.termsBuckets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.TopHits;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.EntityBuilderConstant;

/**
 * What the search server decides for Explore's quick filters, sort, highlight and aliases. Every
 * filter has the {@code query_filter} shape Explore sends, one {@code bool.should} per field inside
 * {@code bool.must}, with values lowercased as the keyword-normalised fields aggregate them, and is
 * pinned to the test's own ids so the shared cluster never changes a result.
 */
@Tag(TestLane.SEARCH_CLUSTER)
@ExtendWith(TestNamespaceExtension.class)
class ExploreQuickFilterIT {

  private static final String TIER_FIELD = "tier.tagFQN";
  private static final String TAGS_FIELD = "tags.tagFQN";
  private static final String ENTITY_TYPE_FIELD = "entityType.keyword";
  private static final String DOMAIN_FIELD = "domains.displayName.keyword";
  private static final String OWNER_FIELD = "ownerDisplayName";
  private static final String SERVICE_FIELD = "service.displayName.keyword";
  private static final String CERTIFICATION_FIELD = "certification.tagLabel.tagFQN";
  private static final String DATA_PRODUCT_FIELD = "dataProducts.displayName.keyword";
  private static final String FQN_FIELD = "fullyQualifiedName";
  private static final String TIER1 = "Tier.Tier1";
  private static final String TIER2 = "Tier.Tier2";
  private static final String TIER3 = "Tier.Tier3";
  private static final String PERSONAL = "PersonalData.Personal";
  private static final String GOLD = "Certification.Gold";
  private static final String SILVER = "Certification.Silver";
  private static final String TABLE_COLUMN_INDEX = "tableColumn";
  private static final String METRIC_INDEX = "metric";
  private static final String ENTITY_TYPE_AGGREGATION = "entityType";
  private static final String TOP_HITS = "top_hits#top";
  private static final String MATCH_ALL_VALUE = ".*";
  private static final Set<String> NAME_HIGHLIGHT_FIELDS = Set.of("name", "displayName");
  private static final Duration CERTIFICATION_VALIDITY = Duration.ofDays(30);
  private static final Map<String, String> NOT_DELETED = Map.of(DELETED, "false");

  private static final Map<String, String> NAME_SORT =
      Map.of("sort_field", "displayName.keyword", "sort_order", "asc", DELETED, "false");

  private static TestNamespace seedNamespace;
  private static Map<String, Object> everyTypeFilter;
  private static List<String> everyTypeBucket;

  /** A quick-filter field, the {@code sourceFields} Explore asks for, and where its value sits. */
  private enum CasedFacet {
    TIER(TIER_FIELD, "tier.tagFQN", "/tier/tagFQN"),
    DOMAIN(DOMAIN_FIELD, "domains.displayName", "/domains/0/displayName"),
    TAG(TAGS_FIELD, "tags.tagFQN", "/tags/0/tagFQN"),
    OWNER(OWNER_FIELD, "ownerDisplayName", "/ownerDisplayName/0"),
    SERVICE(SERVICE_FIELD, "service.displayName", "/service/displayName");

    final String field;
    final String sourceField;
    final String pointer;

    CasedFacet(String field, String sourceField, String pointer) {
      this.field = field;
      this.sourceField = sourceField;
      this.pointer = pointer;
    }
  }

  private record Composition(
      String tier1Table,
      String tier2Table,
      String tier1Dashboard,
      String tier2Topic,
      String untieredTable,
      String termFqn,
      String domainName,
      String ownerName) {
    List<String> ids() {
      return List.of(tier1Table, tier2Table, tier1Dashboard, tier2Topic, untieredTable);
    }
  }

  /** A table seeded with a mixed-case value in every facet, and the value it was given. */
  private record MixedCaseTable(String id, Map<CasedFacet, String> originals) {}

  private record Expectation(
      String label, List<Map<String, Object>> fields, Collection<String> kept) {}

  @BeforeAll
  static void seedEveryType() {
    seedNamespace = new TestNamespace(ExploreQuickFilterIT.class.getSimpleName());
    seedNamespace.setMethodId("seed");
    List<String> ids =
        Arrays.stream(ExploreAsset.values())
            .map(asset -> idOf(asset.create(seedNamespace)))
            .toList();
    String columnFqn = createTable(seedNamespace).getColumns().getFirst().getFullyQualifiedName();
    everyTypeFilter = query(should(List.of(idsQuery(ids), term(FQN_FIELD, lower(columnFqn)))));
    everyTypeBucket =
        new ArrayList<>(Arrays.stream(ExploreAsset.values()).map(a -> a.entityType).toList());
    everyTypeBucket.add(Entity.TABLE_COLUMN);
  }

  @AfterAll
  static void cleanup() {
    NamespaceCleanup.deleteRoots(seedNamespace.drainTrackedRoots());
  }

  /**
   * The first expectation keeps every patched doc, so once it passes all of them are indexed with
   * their tags, domain and owner, and each later exact set also proves its exclusions.
   */
  @Test
  void oneFieldOrsItsValuesAndFieldsAndTogether(TestNamespace ns) {
    Composition seeded = seedComposition(ns);
    awaitIndexed(seeded.ids());
    compositionExpectations(seeded)
        .forEach(
            expectation ->
                awaitExactIds(
                    expectation.label(),
                    pinned(must(expectation.fields()), seeded.ids()),
                    expectation.kept()));
  }

  @Test
  void certificationUnionAndColumnDocsCarryTheTableCertification(TestNamespace ns) {
    Table goldTable = createCertifiedTable(ns);
    String silverDashboard =
        patched("dashboards", SearchAssetFixtures.createDashboard(ns), certificationOp(SILVER));
    String goldTopic =
        patched("topics", SearchAssetFixtures.createTopic(ns), certificationOp(GOLD));
    String uncertified = idOf(createTable(ns));
    List<String> ids = List.of(idOf(goldTable), silverDashboard, goldTopic, uncertified);
    awaitIndexed(List.of(uncertified));

    awaitExactIds(
        "gold OR silver",
        pinned(must(List.of(anyOf(CERTIFICATION_FIELD, GOLD, SILVER))), ids),
        List.of(idOf(goldTable), silverDashboard, goldTopic));
    String columnFqn = goldTable.getColumns().getFirst().getFullyQualifiedName();
    awaitResult(
        "column " + columnFqn + " carries the table certification",
        () -> columnCertification(columnFqn),
        GOLD::equals);
  }

  @Test
  void assetAddedToADataProductIsFoundByTheDataProductFilter(TestNamespace ns) {
    Domain domain = createDomain(ns, "ProductDomain");
    DataProduct product = createDataProduct(ns, domain);
    Table inProduct = createDomainTable(ns, domain);
    Table outsideProduct = createDomainTable(ns, domain);
    addAsset(product, inProduct);
    awaitIndexed(List.of(idOf(outsideProduct)));

    awaitExactIds(
        "data product " + product.getDisplayName(),
        pinned(
            must(List.of(anyOf(DATA_PRODUCT_FIELD, product.getDisplayName()))),
            List.of(idOf(inProduct), idOf(outsideProduct))),
        List.of(idOf(inProduct)));
  }

  @Test
  void aggregateBucketsOnlyAssignedValuesInTheirOriginalCasing(TestNamespace ns) {
    MixedCaseTable seeded = seedMixedCaseTable(ns);
    List<String> ids = List.of(seeded.id());
    seedIndexedTier3Table(ns);

    seeded.originals().forEach((facet, original) -> assertBucketKeepsCasing(facet, original, ids));
    assertThat(bucketKeys(aggregate(CasedFacet.TIER, ids)))
        .as("an indexed Tier3 doc outside the filter has no bucket")
        .contains(lower(TIER1))
        .doesNotContain(lower(TIER3));
  }

  @ParameterizedTest
  @EnumSource(ExploreAsset.class)
  void nameSortOrdersEachDataAssetTypeByDisplayName(ExploreAsset asset, TestNamespace ns) {
    String token = SearchAssetFixtures.uniqueName("sort");
    List<String> displayNames = List.of("Charlie" + token, "alpha" + token, "Bravo" + token);
    Map<String, String> idByName = new HashMap<>();
    displayNames.forEach(name -> idByName.put(name, renamed(asset, ns, name)));
    List<String> expected =
        displayNames.stream()
            .sorted(String.CASE_INSENSITIVE_ORDER)
            .map(name -> idByName.get(name) + "=" + name)
            .toList();
    Map<String, Object> filter =
        pinned(must(List.of(anyOf(ENTITY_TYPE_FIELD, asset.filterValue()))), idByName.values());

    awaitResult(asset + " sorted by name A to Z", () -> rankedHits(filter), expected::equals);
  }

  /**
   * Explore's Column leg of the Name sort: column docs have generated ids, so they are pinned by
   * their FQNs rather than {@code ids}, and compared by display name alone.
   */
  @Test
  void nameSortOrdersColumnsByDisplayName(TestNamespace ns) {
    String token = SearchAssetFixtures.uniqueName("colsort");
    List<String> displayNames = List.of("Charlie" + token, "alpha" + token, "Bravo" + token);
    Table table = client().tables().create(columnsTableRequest(ns, displayNames));
    List<Map<String, Object>> columns =
        table.getColumns().stream()
            .map(column -> term(FQN_FIELD, lower(column.getFullyQualifiedName())))
            .toList();
    Map<String, Object> filter =
        query(must(List.of(anyOf(ENTITY_TYPE_FIELD, Entity.TABLE_COLUMN), should(columns))));
    List<String> expected = displayNames.stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();

    awaitResult(
        "columns sorted by name A to Z", () -> rankedDisplayNames(filter), expected::equals);
  }

  @Test
  void metricNameMatchIsHighlighted(TestNamespace ns) {
    String name = SearchAssetFixtures.uniqueName("zephyrmetric");
    String id = idOf(SearchAssetFixtures.createMetric(ns, name));

    List<String> fragments =
        awaitResult(
            "metric " + name + " highlighted",
            () -> nameHighlights(id, name),
            highlights -> !highlights.isEmpty());

    assertThat(fragments)
        .as("name or displayName highlight uses the server's pre-tag")
        .anyMatch(fragment -> fragment.contains(EntityBuilderConstant.PRE_TAG));
  }

  @ParameterizedTest
  @ValueSource(strings = {DATA_ASSET_INDEX, "all"})
  void exploreAliasesBucketEveryEntityType(String alias) {
    awaitResult(
        alias + " buckets every entity type",
        () -> entityTypeBuckets(alias),
        keys -> Set.copyOf(keys).equals(Set.copyOf(everyTypeBucket)));
  }

  private static Composition seedComposition(TestNamespace ns) {
    Domain domain = createDomain(ns, "CompositionDomain");
    User owner = createOwner(ns);
    String termFqn = SearchAssetFixtures.createGlossaryTerm(ns).getFullyQualifiedName();
    TagLabel term = label(termFqn, TagSource.GLOSSARY);
    return new Composition(
        patched(
            "tables",
            createTable(ns),
            tagsOp(classification(TIER1), classification(PERSONAL)),
            domainOp(domain),
            ownerOp(owner)),
        patched("tables", createTable(ns), tagsOp(classification(TIER2), term)),
        patched(
            "dashboards",
            SearchAssetFixtures.createDashboard(ns),
            tagsOp(classification(TIER1), term)),
        patched(
            "topics",
            SearchAssetFixtures.createTopic(ns),
            tagsOp(classification(TIER2)),
            domainOp(domain),
            ownerOp(owner)),
        idOf(createTable(ns)),
        termFqn,
        domain.getDisplayName(),
        owner.getDisplayName());
  }

  private static List<Expectation> compositionExpectations(Composition seeded) {
    return Stream.of(
            tierExpectations(seeded),
            tierCombinationExpectations(seeded),
            glossaryExpectations(seeded),
            membershipExpectations("domain", anyOf(DOMAIN_FIELD, seeded.domainName()), seeded),
            membershipExpectations("owner", anyOf(OWNER_FIELD, seeded.ownerName()), seeded))
        .flatMap(List::stream)
        .toList();
  }

  private static List<Expectation> tierExpectations(Composition seeded) {
    return List.of(
        new Expectation(
            "tier1 OR tier2",
            List.of(anyOf(TIER_FIELD, TIER1, TIER2)),
            List.of(
                seeded.tier1Table(),
                seeded.tier2Table(),
                seeded.tier1Dashboard(),
                seeded.tier2Topic())),
        new Expectation(
            "tier2",
            List.of(anyOf(TIER_FIELD, TIER2)),
            List.of(seeded.tier2Table(), seeded.tier2Topic())));
  }

  private static List<Expectation> tierCombinationExpectations(Composition seeded) {
    return List.of(
        new Expectation(
            "tier1 AND PersonalData.Personal",
            List.of(anyOf(TIER_FIELD, TIER1), anyOf(TAGS_FIELD, PERSONAL)),
            List.of(seeded.tier1Table())),
        new Expectation(
            "(table OR topic) AND (tier1 OR tier2)",
            List.of(
                anyOf(ENTITY_TYPE_FIELD, Entity.TABLE, Entity.TOPIC),
                anyOf(TIER_FIELD, TIER1, TIER2)),
            List.of(seeded.tier1Table(), seeded.tier2Table(), seeded.tier2Topic())));
  }

  private static List<Expectation> glossaryExpectations(Composition seeded) {
    return List.of(
        new Expectation(
            "glossary term",
            List.of(anyOf(TAGS_FIELD, seeded.termFqn())),
            List.of(seeded.tier2Table(), seeded.tier1Dashboard())),
        new Expectation(
            "glossary term AND tier2",
            List.of(anyOf(TAGS_FIELD, seeded.termFqn()), anyOf(TIER_FIELD, TIER2)),
            List.of(seeded.tier2Table())));
  }

  /** The domain and the owner were both given to the tier1 table and the tier2 topic. */
  private static List<Expectation> membershipExpectations(
      String label, Map<String, Object> member, Composition seeded) {
    return List.of(
        new Expectation(label, List.of(member), List.of(seeded.tier1Table(), seeded.tier2Topic())),
        new Expectation(
            label + " AND table",
            List.of(member, anyOf(ENTITY_TYPE_FIELD, Entity.TABLE)),
            List.of(seeded.tier1Table())));
  }

  /** A Tier3 table outside every pinned filter, seeded and awaited until its tier is searchable. */
  private static void seedIndexedTier3Table(TestNamespace ns) {
    String id = patched("tables", createTable(ns), tagsOp(classification(TIER3)));
    awaitIds(pinned(anyOf(TIER_FIELD, TIER3), List.of(id)), found -> found.contains(id));
  }

  private static MixedCaseTable seedMixedCaseTable(TestNamespace ns) {
    Domain domain = createDomain(ns, "BucketDomain");
    User owner = createOwner(ns);
    String tagFqn = SearchAssetFixtures.createTag(ns, "MixedCaseTag").getFullyQualifiedName();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    String serviceName = SearchAssetFixtures.uniqueName("BucketService");
    patched("services/databaseServices", service, displayNameOp(serviceName));
    String schemaFqn = DatabaseSchemaTestFactory.createSimple(ns, service).getFullyQualifiedName();
    String tableId =
        patched(
            "tables",
            TableTestFactory.createSimple(ns, schemaFqn),
            tagsOp(classification(TIER1), classification(tagFqn)),
            domainOp(domain),
            ownerOp(owner));
    Map<CasedFacet, String> originals = new EnumMap<>(CasedFacet.class);
    originals.put(CasedFacet.TIER, TIER1);
    originals.put(CasedFacet.DOMAIN, domain.getDisplayName());
    originals.put(CasedFacet.TAG, tagFqn);
    originals.put(CasedFacet.OWNER, owner.getDisplayName());
    originals.put(CasedFacet.SERVICE, serviceName);
    return new MixedCaseTable(tableId, originals);
  }

  /** The bucket key is the lowercased value; the {@code top_hits} source keeps what was typed. */
  private static void assertBucketKeepsCasing(CasedFacet facet, String original, List<String> ids) {
    assertThat(original).as("%s fixture is mixed case", facet).isNotEqualTo(lower(original));
    JsonNode bucket =
        awaitResult(
            facet + " bucket " + lower(original),
            () -> findBucket(aggregate(facet, ids), lower(original)),
            found -> !found.isMissingNode());
    assertThat(bucket.path(TOP_HITS).at("/hits/hits/0/_source" + facet.pointer).asText())
        .as("%s top_hits label", facet)
        .isEqualTo(original);
  }

  /** The aggregate request an Explore quick-filter dropdown sends when it opens. */
  private static JsonNode aggregate(CasedFacet facet, List<String> ids) {
    AggregationRequest request =
        new AggregationRequest()
            .withIndex(DATA_ASSET_INDEX)
            .withFieldName(facet.field)
            .withFieldValue(MATCH_ALL_VALUE)
            .withQuery(JsonUtils.pojoToJson(query(idsQuery(ids))))
            .withSize(10)
            .withSourceFields(List.of(facet.sourceField))
            .withTopHits(new TopHits().withSize(1));
    return client()
        .getHttpClient()
        .execute(HttpMethod.POST, "/v1/search/aggregate", request, JsonNode.class);
  }

  private static List<JsonNode> buckets(JsonNode response) {
    List<JsonNode> buckets = new ArrayList<>();
    response.path(AGGREGATIONS).forEach(agg -> agg.path(BUCKETS).forEach(buckets::add));
    return buckets;
  }

  private static List<String> bucketKeys(JsonNode response) {
    return buckets(response).stream().map(bucket -> bucket.path(KEY).asText()).toList();
  }

  private static JsonNode findBucket(JsonNode response, String key) {
    return buckets(response).stream()
        .filter(bucket -> key.equals(bucket.path(KEY).asText()))
        .findFirst()
        .orElse(MissingNode.getInstance());
  }

  private static List<String> entityTypeBuckets(String alias) {
    JsonNode response =
        SearchAssetFixtures.search(alias, "", JsonUtils.pojoToJson(everyTypeFilter), NOT_DELETED);
    List<String> keys = new ArrayList<>();
    termsBuckets(response, ENTITY_TYPE_AGGREGATION)
        .forEach(bucket -> keys.add(bucket.path(KEY).asText()));
    return keys;
  }

  /** Each hit as {@code id=displayName}, in the order the server ranked them. */
  private static List<String> rankedHits(Map<String, Object> filter) {
    List<String> hits = new ArrayList<>();
    hits(SearchAssetFixtures.search(DATA_ASSET_INDEX, "", JsonUtils.pojoToJson(filter), NAME_SORT))
        .forEach(hit -> hits.add(hit.path("_id").asText() + "=" + displayNameOf(hit)));
    return hits;
  }

  private static List<String> rankedDisplayNames(Map<String, Object> filter) {
    List<String> names = new ArrayList<>();
    hits(SearchAssetFixtures.search(DATA_ASSET_INDEX, "", JsonUtils.pojoToJson(filter), NAME_SORT))
        .forEach(hit -> names.add(displayNameOf(hit)));
    return names;
  }

  private static String displayNameOf(JsonNode hit) {
    return hit.at("/_source/displayName").asText();
  }

  private static List<String> nameHighlights(String id, String name) {
    String filter = JsonUtils.pojoToJson(query(idsQuery(List.of(id))));
    List<String> fragments = new ArrayList<>();
    hits(SearchAssetFixtures.search(METRIC_INDEX, name, filter, Map.of()))
        .forEach(hit -> fragments.addAll(nameFragments(hit.path("highlight"))));
    return fragments;
  }

  private static List<String> nameFragments(JsonNode highlight) {
    List<String> fragments = new ArrayList<>();
    NAME_HIGHLIGHT_FIELDS.forEach(
        field -> highlight.path(field).forEach(fragment -> fragments.add(fragment.asText())));
    return fragments;
  }

  private static String columnCertification(String columnFqn) {
    String filter = JsonUtils.pojoToJson(query(term(FQN_FIELD, lower(columnFqn))));
    return SearchAssetFixtures.search(TABLE_COLUMN_INDEX, "", filter, Map.of())
        .at("/hits/hits/0/_source/certification/tagLabel/tagFQN")
        .asText();
  }

  private static String renamed(ExploreAsset asset, TestNamespace ns, String displayName) {
    return patched(asset.collection, asset.create(ns), displayNameOp(displayName));
  }

  /** One Explore quick-filter field: its values ORed, lowercased as the keyword fields index them. */
  private static Map<String, Object> anyOf(String field, String... values) {
    return should(Arrays.stream(values).map(value -> term(field, lower(value))).toList());
  }

  private static Table createTable(TestNamespace ns) {
    return TableTestFactory.createSimple(
        ns, SearchAssetFixtures.createSchema(ns).getFullyQualifiedName());
  }

  /**
   * Certified at create, so its column docs are written from the certified table; a later
   * certification PATCH reaches column docs only through an async cascade that can lose a version
   * conflict to the inherited-fields update.
   */
  private static Table createCertifiedTable(TestNamespace ns) {
    long now = System.currentTimeMillis();
    return client()
        .tables()
        .create(
            tableRequest(ns, "certified")
                .withCertification(
                    new AssetCertification()
                        .withTagLabel(classification(GOLD))
                        .withAppliedDate(now)
                        .withExpiryDate(now + CERTIFICATION_VALIDITY.toMillis())));
  }

  private static Table createDomainTable(TestNamespace ns, Domain domain) {
    return client()
        .tables()
        .create(
            tableRequest(ns, SearchAssetFixtures.uniqueName("product"))
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static CreateTable tableRequest(TestNamespace ns, String name) {
    return new CreateTable()
        .withName(ns.prefix(name))
        .withDatabaseSchema(SearchAssetFixtures.createSchema(ns).getFullyQualifiedName())
        .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
  }

  private static CreateTable columnsTableRequest(TestNamespace ns, List<String> displayNames) {
    return tableRequest(ns, SearchAssetFixtures.uniqueName("columns"))
        .withColumns(
            displayNames.stream()
                .map(
                    name ->
                        new Column()
                            .withName(name)
                            .withDisplayName(name)
                            .withDataType(ColumnDataType.BIGINT))
                .toList());
  }

  private static String idOf(EntityInterface<?> entity) {
    return entity.getId().toString();
  }

  private static String lower(String value) {
    return value.toLowerCase(Locale.ROOT);
  }
}
