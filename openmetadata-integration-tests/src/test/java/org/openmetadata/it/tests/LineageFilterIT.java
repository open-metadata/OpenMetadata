package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.util.UriTestUtils.assertHttpStatusFor;
import static org.openmetadata.it.util.UriTestUtils.encodeURIComponent;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.LineageAggregationRequest;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * The lineage page filters (Service, Service Type, Database, Schema, Column, Domains, Owner, Tag,
 * Tier, Data Product, Glossary Term) and the Impact Analysis counts, run against the two endpoints
 * the UI calls.
 *
 * <p>The canvas calls {@code /getLineage}, which keeps the root and every node on the path to a
 * match (preserve_paths defaults to true). Impact Analysis calls {@code getLineageByEntityCount},
 * which returns only the matching nodes (preserve_paths defaults to false).
 *
 * <pre>
 *   root (postgres table) ─→ mid (postgres table, column mid_only)
 *                               ├─→ snowLeaf  (snowflake table, column snow_only, with a domain,
 *                               │              owner, data product, glossary term, tag and tier
 *                               │              nothing else has)
 *                               ├─→ pgLeaf    (postgres table)
 *                               └─→ topicLeaf (kafka topic)
 * </pre>
 *
 * <p>A second graph checks that a filter finds a match outside the first page of a level, which a
 * filter applied to the loaded page alone misses. Its Snowflake child is created last, after six
 * Postgres siblings, and pages are two nodes:
 *
 * <pre>
 *   farUp (snowflake) ─→ nearUp (postgres) ─→ wideRoot (postgres) ─→ 6 postgres children
 *                                                                 └─→ wideSnow (snowflake)
 * </pre>
 */
@Execution(ExecutionMode.CONCURRENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class LineageFilterIT {

  private static final String GET_LINEAGE_PATH = "/v1/lineage/getLineage";
  private static final String AGGREGATE_PATH = "/v1/lineage/aggregate";
  private static final int WIDE_POSTGRES_CHILDREN = 6;
  private static final String PAGE_SIZE = "2";
  private static final String ENTITY_COUNT_PATH = "/v1/lineage/getLineageByEntityCount";
  private static final String MID_ONLY_COLUMN = "mid_only";
  private static final String SNOW_ONLY_COLUMN = "snow_only";
  private static final String DOWNSTREAM = "Downstream";
  private static final String UPSTREAM = "Upstream";
  private static final String SNOW_TAG = "PII.Sensitive";
  private static final String SNOW_TIER = "Tier.Tier1";

  private final OpenMetadataClient client = SdkClients.adminClient();
  private Table root;
  private Table mid;
  private Table snowLeaf;
  private Table pgLeaf;
  private Topic topicLeaf;
  private User snowOwner;
  private Domain snowDomain;
  private DataProduct snowProduct;
  private GlossaryTerm snowTerm;
  private Table wideRoot;
  private Table wideSnow;
  private Table nearUp;
  private Table farUp;
  private Pipeline pipeline;
  private Table pipelineInput;
  private Table pipelineOutput;
  private Table diamondRoot;
  private Table diamondHub;
  private Table diamondSide;
  private List<Table> diamondLeaves;
  private Table routeRoot;
  private Table routeMid;
  private Table routeMatch;

  @BeforeAll
  void setUp() {
    TestNamespace ns = new TestNamespace("LineageFilterIT");
    root = createTable(ns, DatabaseServiceTestFactory.createPostgres(ns), "root", "id");
    mid = createTable(ns, DatabaseServiceTestFactory.createPostgres(ns), "mid", MID_ONLY_COLUMN);
    snowOwner = UserTestFactory.createUser(ns, "lineage_owner");
    snowDomain = createDomain(ns);
    snowProduct = createDataProduct(ns, snowDomain);
    snowTerm = GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns));
    snowLeaf =
        createTable(
            ns,
            DatabaseServiceTestFactory.createSnowflake(ns),
            "snow",
            SNOW_ONLY_COLUMN,
            create ->
                create
                    .withOwners(List.of(snowOwner.getEntityReference()))
                    .withDomains(List.of(snowDomain.getFullyQualifiedName()))
                    .withDataProducts(List.of(snowProduct.getFullyQualifiedName()))
                    .withTags(
                        List.of(
                            glossaryLabel(snowTerm),
                            classificationLabel(SNOW_TAG),
                            classificationLabel(SNOW_TIER))));
    pgLeaf = createTable(ns, DatabaseServiceTestFactory.createPostgres(ns), "pg", "id");
    topicLeaf = TopicTestFactory.createSimple(ns);
    addEdge(root, mid);
    List.of(snowLeaf, pgLeaf, topicLeaf).forEach(leaf -> addEdge(mid, leaf));
    setUpWideGraph(ns);
    setUpPipelineGraph(ns);
    setUpDiamondGraph(ns);
    setUpRouteGraph(ns);
    awaitIndexedGraph();
  }

  private void setUpWideGraph(TestNamespace ns) {
    DatabaseService postgres = DatabaseServiceTestFactory.createPostgres(ns);
    wideRoot = createTable(ns, postgres, "wide_root", "id");
    for (int i = 0; i < WIDE_POSTGRES_CHILDREN; i++) {
      addEdge(wideRoot, createTable(ns, postgres, "wide_pg_" + i, "id"));
    }
    wideSnow = createTable(ns, DatabaseServiceTestFactory.createSnowflake(ns), "wide_snow", "id");
    addEdge(wideRoot, wideSnow);
    nearUp = createTable(ns, postgres, "near_up", "id");
    farUp = createTable(ns, DatabaseServiceTestFactory.createSnowflake(ns), "far_up", "id");
    addEdge(farUp, nearUp);
    addEdge(nearUp, wideRoot);
  }

  /**
   * A diamond: the root feeds a Postgres hub and a Snowflake side table, and the hub feeds the side
   * table too, plus three Snowflake leaves. Walked from the root, the side table is on the hub's
   * level, so the hub's children are the three leaves; walked from the hub, the side table would be
   * one of them.
   */
  private void setUpDiamondGraph(TestNamespace ns) {
    DatabaseService snowflake = DatabaseServiceTestFactory.createSnowflake(ns);
    diamondRoot = createTable(ns, DatabaseServiceTestFactory.createPostgres(ns), "dia_root", "id");
    diamondHub = createTable(ns, DatabaseServiceTestFactory.createPostgres(ns), "dia_hub", "id");
    diamondSide = createTable(ns, snowflake, "dia_side", "id");
    diamondLeaves =
        List.of(
            createTable(ns, snowflake, "dia_leaf_0", "id"),
            createTable(ns, snowflake, "dia_leaf_1", "id"),
            createTable(ns, snowflake, "dia_leaf_2", "id"));
    addEdge(diamondRoot, diamondHub);
    addEdge(diamondRoot, diamondSide);
    addEdge(diamondHub, diamondSide);
    diamondLeaves.forEach(leaf -> addEdge(diamondHub, leaf));
  }

  /**
   * Two routes to one Snowflake table: straight from the root, and through a Postgres table on the
   * same level. The Postgres table matches nothing and leads to no other match, so only the longer
   * route keeps it.
   */
  private void setUpRouteGraph(TestNamespace ns) {
    DatabaseService postgres = DatabaseServiceTestFactory.createPostgres(ns);
    routeRoot = createTable(ns, postgres, "route_root", "id");
    routeMid = createTable(ns, postgres, "route_mid", "id");
    routeMatch =
        createTable(ns, DatabaseServiceTestFactory.createSnowflake(ns), "route_snow", "id");
    addEdge(routeRoot, routeMid);
    addEdge(routeRoot, routeMatch);
    addEdge(routeMid, routeMatch);
  }

  /** A pipeline's lineage: its edge writes a Postgres table from a Snowflake one. */
  private void setUpPipelineGraph(TestNamespace ns) {
    pipeline =
        client
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(ns.prefix("etl"))
                    .withService(
                        PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName()));
    pipelineInput = createTable(ns, DatabaseServiceTestFactory.createSnowflake(ns), "etl_in", "id");
    pipelineOutput =
        createTable(ns, DatabaseServiceTestFactory.createPostgres(ns), "etl_out", "id");
    client
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(pipelineInput.getEntityReference())
                        .withToEntity(pipelineOutput.getEntityReference())
                        .withLineageDetails(
                            new LineageDetails().withPipeline(pipeline.getEntityReference()))));
  }

  @Test
  void getLineage_pipelineRootFilter_keepsTheTableItWritesAndTheMatchingInput() {
    JsonNode lineage = pipelineLineage(termFilter("serviceType", "Snowflake"));

    assertEquals(
        Set.of(
            pipeline.getFullyQualifiedName(),
            pipelineInput.getFullyQualifiedName(),
            pipelineOutput.getFullyQualifiedName()),
        nodeFqns(lineage));
  }

  @Test
  void getLineage_filter_findsMatchOutsideTheFirstPage() {
    JsonNode lineage = wideLineage("0", "1", termFilter("serviceType", "Snowflake"));

    assertEquals(fqns(wideRoot, wideSnow), nodeFqns(lineage));
    assertEquals(1, downstreamCount(lineage, wideRoot));
    assertEquals(
        Set.of(wideRoot.getFullyQualifiedName() + "->" + wideSnow.getFullyQualifiedName()),
        edgesInto(lineage, "downstreamEdges", wideSnow));
  }

  @Test
  void getLineage_filter_firstPageDrawsOnlyEachParentsFirstChildren() {
    JsonNode lineage = diamondLineage(diamondRoot, "0");

    assertEquals(
        fqns(diamondRoot, diamondHub, diamondSide, diamondLeaves.get(0), diamondLeaves.get(1)),
        nodeFqns(lineage));
    assertEquals(diamondLeaves.size(), downstreamCount(lineage, diamondHub));
    assertEquals(
        Set.of(diamondRoot.getFullyQualifiedName() + "->" + diamondSide.getFullyQualifiedName()),
        edgesInto(lineage, "downstreamEdges", diamondSide));
    assertEquals(
        Set.of(diamondHub.getFullyQualifiedName() + "->" + diamondSide.getFullyQualifiedName()),
        edgesInto(lineage, "crossEdges", diamondSide));
  }

  @Test
  void getLineage_filter_keepsANodeOnALongerRouteToAMatchAndSendsItsEdgeAsACrossLink() {
    JsonNode lineage = routeLineage(termFilter("serviceType", "Snowflake"));

    assertEquals(fqns(routeRoot, routeMid, routeMatch), nodeFqns(lineage));
    assertEquals(2, downstreamCount(lineage, routeRoot));
    assertEquals(
        Set.of(routeRoot.getFullyQualifiedName() + "->" + routeMatch.getFullyQualifiedName()),
        edgesInto(lineage, "downstreamEdges", routeMatch));
    assertEquals(
        Set.of(routeMid.getFullyQualifiedName() + "->" + routeMatch.getFullyQualifiedName()),
        edgesInto(lineage, "crossEdges", routeMatch));
  }

  @Test
  void getLineage_parentFqnWithoutAFilterIsRefused() {
    assertHttpStatusFor(
        client,
        400,
        HttpMethod.GET,
        GET_LINEAGE_PATH
            + "/"
            + DOWNSTREAM
            + "?type=table&upstreamDepth=0&downstreamDepth=2&fqn="
            + encodeURIComponent(diamondRoot.getFullyQualifiedName())
            + "&parent_fqn="
            + encodeURIComponent(diamondHub.getFullyQualifiedName()),
        null);
  }

  @Test
  void getLineage_filter_loadMoreOfANodePagesTheChildrenItsCountPromised() {
    JsonNode nextPage = diamondLineage(diamondHub, "2");

    assertEquals(fqns(diamondHub, diamondLeaves.get(2)), nodeFqns(nextPage));
    assertEquals(
        2,
        nextPage
            .path("nodes")
            .path(diamondLeaves.get(2).getFullyQualifiedName())
            .path("nodeDepth")
            .asInt());
    assertEquals(
        Set.of(
            diamondHub.getFullyQualifiedName()
                + "->"
                + diamondLeaves.get(2).getFullyQualifiedName()),
        edgesInto(nextPage, "downstreamEdges", diamondLeaves.get(2)));
  }

  @Test
  void getLineage_withoutFilter_rootCountsEveryChildBeyondThePage() {
    JsonNode lineage = wideLineage("0", "1", null);

    assertEquals(3, nodeFqns(lineage).size());
    assertEquals(WIDE_POSTGRES_CHILDREN + 1, downstreamCount(lineage, wideRoot));
  }

  @Test
  void getLineage_upstreamFilter_keepsTheNodeBetweenMatchAndRoot() {
    JsonNode lineage = wideLineage("2", "0", termFilter("serviceType", "Snowflake"));

    assertEquals(fqns(wideRoot, nearUp, farUp), nodeFqns(lineage));
    assertEquals(
        Set.of(farUp.getFullyQualifiedName() + "->" + nearUp.getFullyQualifiedName()),
        edgesInto(lineage, "upstreamEdges", nearUp));
  }

  @Test
  void getLineage_fqnFilter_revealsANodeOutsideThePageWithItsPath() {
    JsonNode downstream =
        wideLineage("0", "1", termFilter("fullyQualifiedName", wideSnow.getFullyQualifiedName()));
    JsonNode upstream =
        wideLineage("2", "0", termFilter("fullyQualifiedName", farUp.getFullyQualifiedName()));

    assertEquals(fqns(wideRoot, wideSnow), nodeFqns(downstream));
    assertEquals(fqns(wideRoot, nearUp, farUp), nodeFqns(upstream));
  }

  @Test
  void aggregate_takesABareQueryObjectAndRefusesPlainText() {
    assertEquals(
        Map.of("snowflake", 2), serviceTypeBuckets("{\"term\":{\"serviceType\":\"Snowflake\"}}"));
    assertHttpStatusFor(
        client,
        400,
        HttpMethod.POST,
        AGGREGATE_PATH,
        aggregationRequest("serviceType", ".*", "serviceType:Snowflake"));
  }

  @Test
  void aggregate_searchByNameFindsANodeOutsideThePage() {
    assertEquals(
        Set.of(wideSnow.getFullyQualifiedName().toLowerCase(Locale.ROOT)),
        buckets("fullyQualifiedName", ".*wide_snow.*", "").keySet());
  }

  @Test
  void aggregate_countsEveryEntityOfTheLineageNotOnlyAPage() {
    assertEquals(
        Map.of("postgres", WIDE_POSTGRES_CHILDREN + 2, "snowflake", 2), serviceTypeBuckets(""));
  }

  @Test
  void aggregate_narrowsToTheOtherSelectedFilters() {
    assertEquals(
        Map.of("snowflake", 2), serviceTypeBuckets(termFilter("serviceType", "Snowflake")));
  }

  @Test
  void getLineage_serviceFilter_keepsPathToMatch() {
    String filter = termFilter("service.displayName.keyword", snowLeaf.getService().getName());
    assertEquals(fqns(root, mid, snowLeaf), canvasNodes(filter));
  }

  @Test
  void getLineage_serviceTypeFilter_keepsPathToMatch() {
    assertEquals(fqns(root, mid, snowLeaf), canvasNodes(termFilter("serviceType", "Snowflake")));
    assertEquals(fqns(root, mid, topicLeaf), canvasNodes(termFilter("serviceType", "Kafka")));
  }

  @Test
  void getLineage_hierarchyFilters_matchIntermediateNode() {
    Set<String> expected = fqns(root, mid);
    assertEquals(
        expected,
        canvasNodes(termFilter("database.displayName.keyword", mid.getDatabase().getName())),
        "Database filter");
    assertEquals(
        expected,
        canvasNodes(
            termFilter("databaseSchema.displayName.keyword", mid.getDatabaseSchema().getName())),
        "Schema filter");
    assertEquals(
        expected,
        canvasNodes(termFilter("columns.name.keyword", MID_ONLY_COLUMN)),
        "Column filter");
  }

  @Test
  void getLineage_leafOnlyFilters_keepPathToLeafBehindNonMatchingMid() {
    Set<String> expected = fqns(root, mid, snowLeaf);
    assertAll(
        leafOnlyFilters().entrySet().stream()
            .map(f -> () -> assertEquals(expected, canvasNodes(f.getValue()), f.getKey())));
  }

  @Test
  void impactAnalysis_leafOnlyFilters_returnLeafBehindNonMatchingMid() {
    Set<String> expected = fqns(snowLeaf);
    assertAll(
        leafOnlyFilters().entrySet().stream()
            .map(
                f ->
                    () ->
                        assertEquals(
                            expected, impactAnalysisNodes(root, f.getValue()), f.getKey())));
  }

  @Test
  void impactAnalysis_serviceFilter_returnsOnlyMatches() {
    String filter = termFilter("service.displayName.keyword", snowLeaf.getService().getName());
    assertEquals(fqns(snowLeaf), impactAnalysisNodes(root, filter));
  }

  @Test
  void impactAnalysis_serviceTypeFilter_returnsOnlyMatches() {
    assertEquals(fqns(snowLeaf), impactAnalysisNodes(root, termFilter("serviceType", "Snowflake")));
    assertEquals(fqns(topicLeaf), impactAnalysisNodes(root, termFilter("serviceType", "Kafka")));
  }

  @Test
  void entityCount_totalsForRootMidAndLeafOfMixedTypes() {
    assertEquals(Map.of(1, 1, 2, 3), depthCounts(root, DOWNSTREAM));
    assertEquals(Map.of(1, 3), depthCounts(mid, DOWNSTREAM));
    assertEquals(Map.of(1, 1), depthCounts(mid, UPSTREAM));
    assertEquals(Map.of(1, 1, 2, 1), depthCounts(topicLeaf, UPSTREAM));
    assertEquals(Map.of(), depthCounts(topicLeaf, DOWNSTREAM));
  }

  @Test
  void getLineage_metadataFilters_keepsPathToMatch() {
    Set<String> expected = fqns(root, mid, snowLeaf);
    assertAll(
        metadataFilters().entrySet().stream()
            .map(f -> () -> assertEquals(expected, canvasNodes(f.getValue()), f.getKey())));
  }

  @Test
  void impactAnalysis_metadataFilters_returnOnlyMatches() {
    Set<String> expected = fqns(snowLeaf);
    assertAll(
        metadataFilters().entrySet().stream()
            .map(
                f ->
                    () ->
                        assertEquals(
                            expected, impactAnalysisNodes(root, f.getValue()), f.getKey())));
  }

  /**
   * The lineage page's Domains, Owners, Tag and Tier filters (the "Verify metadata filters" group),
   * each matching snowLeaf and nothing on the path to it, keyed by the UI's filter label.
   */
  private Map<String, String> metadataFilters() {
    return Map.of(
        "Domains filter",
        termFilter("domains.displayName.keyword", snowDomain.getDisplayName()),
        "Owners filter",
        termFilter("ownerDisplayName", displayNameOrName(snowOwner)),
        "Tag filter",
        termFilter("tags.tagFQN", SNOW_TAG),
        "Tier filter",
        termFilter("tier.tagFQN", SNOW_TIER));
  }

  /**
   * The lineage page's Database, Schema, Column, Data Product and Glossary Term filters,
   * each matching snowLeaf and nothing on the path to it, keyed by the UI's filter label.
   */
  private Map<String, String> leafOnlyFilters() {
    return Map.of(
        "Database filter",
        termFilter("database.displayName.keyword", snowLeaf.getDatabase().getName()),
        "Schema filter",
        termFilter("databaseSchema.displayName.keyword", snowLeaf.getDatabaseSchema().getName()),
        "Column filter",
        termFilter("columns.name.keyword", SNOW_ONLY_COLUMN),
        "Data Product filter",
        termFilter("dataProducts.displayName.keyword", snowProduct.getDisplayName()),
        "Glossary Term filter",
        termFilter("glossaryTags", snowTerm.getFullyQualifiedName()));
  }

  private Domain createDomain(TestNamespace ns) {
    return client
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.shortPrefix("lineage_dom"))
                .withDisplayName(ns.shortPrefix("Lineage Domain"))
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("Lineage filter"));
  }

  private DataProduct createDataProduct(TestNamespace ns, Domain domain) {
    return client
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.shortPrefix("lineage_dp"))
                .withDisplayName(ns.shortPrefix("Lineage DP"))
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDescription("Lineage filter"));
  }

  /** The index falls back to the owner's name when it has no display name. */
  private static String displayNameOrName(User user) {
    String displayName = user.getDisplayName();
    return displayName == null || displayName.isBlank() ? user.getName() : displayName;
  }

  private static TagLabel glossaryLabel(GlossaryTerm term) {
    return new TagLabel()
        .withTagFQN(term.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.GLOSSARY)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static TagLabel classificationLabel(String tagFqn) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private Table createTable(TestNamespace ns, DatabaseService service, String name, String column) {
    return createTable(ns, service, name, column, UnaryOperator.identity());
  }

  private Table createTable(
      TestNamespace ns,
      DatabaseService service,
      String name,
      String column,
      UnaryOperator<CreateTable> extra) {
    Database database =
        DatabaseTestFactory.createWithName(
            service.getFullyQualifiedName(), ns.prefix(name + "_db"));
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.create(
            database.getFullyQualifiedName(), ns.prefix(name + "_sch"));
    return client
        .tables()
        .create(
            extra.apply(
                new CreateTable()
                    .withName(ns.prefix(name))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(List.of(ColumnBuilder.of(column, "BIGINT").build()))));
  }

  private void addEdge(EntityInterface<?> from, EntityInterface<?> to) {
    client
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())));
  }

  private void awaitIndexedGraph() {
    Set<String> everyNode = fqns(root, mid, snowLeaf, pgLeaf, topicLeaf);
    Awaitility.await("lineage graph indexed")
        .atMost(Duration.ofSeconds(90))
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .until(
            () ->
                everyNode.equals(canvasNodes(null))
                    && nodeFqns(wideLineage("2", "1", null, "100")).size()
                        == WIDE_POSTGRES_CHILDREN + 4
                    && nodeFqns(pipelineLineage(null))
                        .contains(pipelineInput.getFullyQualifiedName())
                    && everyDiamondNode().size() == 6
                    && nodeFqns(routeLineage(null)).size() == 3);
  }

  /**
   * The route graph's downstream lineage, two per level. Two levels deep, so the walk follows the
   * edges of the first level's nodes: the longer route is two edges long.
   */
  private JsonNode routeLineage(String queryFilter) {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("fqn", routeRoot.getFullyQualifiedName())
            .queryParam("type", "table")
            .queryParam("upstreamDepth", "0")
            .queryParam("downstreamDepth", "2")
            .queryParam("includeDeleted", "false")
            .queryParam("size", PAGE_SIZE);
    if (queryFilter != null) {
      options.queryParam("query_filter", queryFilter);
    }
    return get(GET_LINEAGE_PATH, options.build());
  }

  /** The diamond's downstream lineage under a Snowflake filter, two per level. */
  private JsonNode diamondLineage(Table parent, String from) {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("fqn", diamondRoot.getFullyQualifiedName())
            .queryParam("type", "table")
            .queryParam("upstreamDepth", "0")
            .queryParam("downstreamDepth", "2")
            .queryParam("includeDeleted", "false")
            .queryParam("size", PAGE_SIZE)
            .queryParam("from", from)
            .queryParam("parent_fqn", parent.getFullyQualifiedName())
            .queryParam("query_filter", termFilter("serviceType", "Snowflake"));
    return get(GET_LINEAGE_PATH + "/" + DOWNSTREAM, options.build());
  }

  /** Every node of the diamond, unfiltered. */
  private Set<String> everyDiamondNode() {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fqn", diamondRoot.getFullyQualifiedName())
            .queryParam("type", "table")
            .queryParam("upstreamDepth", "0")
            .queryParam("downstreamDepth", "2")
            .queryParam("includeDeleted", "false")
            .queryParam("size", "100")
            .build();
    return nodeFqns(get(GET_LINEAGE_PATH, options));
  }

  private JsonNode pipelineLineage(String queryFilter) {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("fqn", pipeline.getFullyQualifiedName())
            .queryParam("type", "pipeline")
            .queryParam("upstreamDepth", "1")
            .queryParam("downstreamDepth", "0")
            .queryParam("includeDeleted", "false");
    if (queryFilter != null) {
      options.queryParam("query_filter", queryFilter);
    }
    return get(GET_LINEAGE_PATH, options.build());
  }

  private JsonNode wideLineage(String upstreamDepth, String downstreamDepth, String queryFilter) {
    return wideLineage(upstreamDepth, downstreamDepth, queryFilter, PAGE_SIZE);
  }

  private JsonNode wideLineage(
      String upstreamDepth, String downstreamDepth, String queryFilter, String size) {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("fqn", wideRoot.getFullyQualifiedName())
            .queryParam("type", "table")
            .queryParam("upstreamDepth", upstreamDepth)
            .queryParam("downstreamDepth", downstreamDepth)
            .queryParam("includeDeleted", "false")
            .queryParam("size", size);
    if (queryFilter != null) {
      options.queryParam("query_filter", queryFilter);
    }
    return get(GET_LINEAGE_PATH, options.build());
  }

  private static int downstreamCount(JsonNode lineage, EntityInterface<?> entity) {
    return lineage
        .path("nodes")
        .path(entity.getFullyQualifiedName())
        .path("paging")
        .path("entityDownstreamCount")
        .asInt(-1);
  }

  private static Set<String> edgesInto(
      JsonNode lineage, String edgesField, EntityInterface<?> entity) {
    Set<String> edges = new HashSet<>();
    for (JsonNode edge : lineage.path(edgesField)) {
      String to = edge.path("toEntity").path("fullyQualifiedName").asText();
      if (to.equals(entity.getFullyQualifiedName())) {
        edges.add(edge.path("fromEntity").path("fullyQualifiedName").asText() + "->" + to);
      }
    }
    return edges;
  }

  private Map<String, Integer> serviceTypeBuckets(String query) {
    return buckets("serviceType", ".*", query);
  }

  private Map<String, Integer> buckets(String field, String fieldValue, String query) {
    LineageAggregationRequest request = aggregationRequest(field, fieldValue, query);
    String response =
        client.getHttpClient().executeForString(HttpMethod.POST, AGGREGATE_PATH, request);
    return bucketCounts(response);
  }

  private LineageAggregationRequest aggregationRequest(
      String field, String fieldValue, String query) {
    return new LineageAggregationRequest()
        .withFqn(wideRoot.getFullyQualifiedName())
        .withType("table")
        .withUpstreamDepth(2)
        .withDownstreamDepth(1)
        .withAggregation(
            new AggregationRequest()
                .withIndex("all")
                .withFieldName(field)
                .withFieldValue(fieldValue)
                .withQuery(query)
                .withSize(20));
  }

  private static Map<String, Integer> bucketCounts(String response) {
    Map<String, Integer> buckets = new HashMap<>();
    JsonUtils.readTree(response)
        .path("aggregations")
        .forEach(
            aggregation ->
                aggregation
                    .path("buckets")
                    .forEach(
                        bucket ->
                            buckets.merge(
                                bucket.path("key").asText(),
                                bucket.path("doc_count").asInt(),
                                Integer::sum)));
    return buckets;
  }

  private Set<String> canvasNodes(String queryFilter) {
    RequestOptions.Builder options =
        RequestOptions.builder()
            .queryParam("fqn", root.getFullyQualifiedName())
            .queryParam("type", "table")
            .queryParam("upstreamDepth", "0")
            .queryParam("downstreamDepth", "2")
            .queryParam("includeDeleted", "false");
    if (queryFilter != null) {
      options.queryParam("query_filter", queryFilter);
    }
    return nodeFqns(get(GET_LINEAGE_PATH, options.build()));
  }

  private Set<String> impactAnalysisNodes(EntityInterface<?> entity, String queryFilter) {
    RequestOptions options =
        entityCountOptions(entity, DOWNSTREAM).queryParam("query_filter", queryFilter).build();
    Set<String> nodes = nodeFqns(get(ENTITY_COUNT_PATH, options));
    nodes.remove(entity.getFullyQualifiedName());
    return nodes;
  }

  private Map<Integer, Integer> depthCounts(EntityInterface<?> entity, String direction) {
    RequestOptions options =
        entityCountOptions(entity, direction).queryParam("include_pagination_info", "true").build();
    String depthInfoField =
        UPSTREAM.equals(direction) ? "upstreamDepthInfo" : "downstreamDepthInfo";
    Map<Integer, Integer> counts = new HashMap<>();
    get(ENTITY_COUNT_PATH, options)
        .path("paginationInfo")
        .path(depthInfoField)
        .forEach(info -> counts.put(info.path("depth").asInt(), info.path("entityCount").asInt()));
    counts.remove(0);
    return counts;
  }

  private RequestOptions.Builder entityCountOptions(EntityInterface<?> entity, String direction) {
    return RequestOptions.builder()
        .queryParam("fqn", entity.getFullyQualifiedName())
        .queryParam("direction", direction)
        .queryParam("nodeDepth", "3")
        .queryParam("maxDepth", "3")
        .queryParam("upstreamDepth", "3")
        .queryParam("downstreamDepth", "3")
        .queryParam("from", "0")
        .queryParam("size", "50");
  }

  private JsonNode get(String path, RequestOptions options) {
    String response = client.getHttpClient().executeForString(HttpMethod.GET, path, null, options);
    return JsonUtils.readTree(response);
  }

  private static Set<String> nodeFqns(JsonNode lineage) {
    Set<String> fqns = new HashSet<>();
    lineage.path("nodes").fieldNames().forEachRemaining(fqns::add);
    return fqns;
  }

  private static Set<String> fqns(EntityInterface<?>... entities) {
    Set<String> fqns = new HashSet<>();
    for (EntityInterface<?> entity : entities) {
      fqns.add(entity.getFullyQualifiedName());
    }
    return fqns;
  }

  private static String termFilter(String field, String value) {
    return String.format(
        "{\"query\":{\"bool\":{\"must\":[{\"bool\":{\"should\":[{\"term\":{\"%s\":\"%s\"}}]}}]}}}",
        field, value);
  }
}
