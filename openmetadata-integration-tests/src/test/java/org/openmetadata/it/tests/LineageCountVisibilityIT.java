package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.util.UriTestUtils.encodeURIComponent;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.ImpersonatingClients;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TableType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The lineage graph's node counts and the pagination info of an entity-count page and of {@code
 * getPaginationInfo} cover only the assets that caller may view in both directions. Entity-count
 * pages are cut from those assets, so the counts and the pages agree.
 * A caller who may view every asset gets the counts and pages an admin gets.
 *
 * <p>The fixture: one table each side of the root that the restricted caller may not view, and one
 * it may. The tables the caller may not view sort first, so a page cut from the wrong set is
 * detectable.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
public class LineageCountVisibilityIT {

  private static final String PII_SENSITIVE = "PII.Sensitive";
  private static final String TABLE_INDEX = "table_search_index";
  private static final String PIPELINE_INDEX = "pipeline_search_index";

  /** More direct consumers than a lineage walk once read per hop, linked before the hidden ones. */
  private static final int WIDE_VIEWABLE = 1000;

  private static final int WIDE_HIDDEN = 5;
  private static final String NODE_LEVEL_FILTER =
      "{\"query\":{\"bool\":{\"must_not\":[{\"term\":{\"tier.tagFQN\":\"Tier.Tier1\"}}]}}}";

  private record Fixture(
      Table root, Table hiddenUp, Table visibleUp, Table hiddenDown, Table visibleDown) {}

  /** totalUpstream, totalDownstream, and entity count by depth for each direction. */
  private record Counts(
      int totalUpstream,
      int totalDownstream,
      Map<Integer, Integer> upstreamByDepth,
      Map<Integer, Integer> downstreamByDepth,
      int maxUpstreamDepth,
      int maxDownstreamDepth) {}

  @Test
  void countsAndPages_tagConditionedDeny_coverOnlyViewableAssets(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("tagcount"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");

    assertCountsExcludeOneAssetEachWay(restricted, f);
    assertPagesStartWithViewableAssets(restricted, f);
    assertGraphCounts(restricted, f, 1);
    assertGraphPagesHoldOnlyViewableAssets(restricted, f);
    assertEntityCountExportStartsWithViewableAsset(restricted, f);
  }

  @Test
  void countsAndPages_impersonatedCaller_coverWhatTheImpersonatedRequestMayView(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    // The deny holds only for impersonated requests, so the counts must be decided as one.
    User user =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("impcount"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "isImpersonated() && matchAnyTag('" + PII_SENSITIVE + "')");
    OpenMetadataClient impersonated = ImpersonatingClients.actingAs(ns, user.getName());

    assertCountsExcludeOneAssetEachWay(impersonated, f);
    assertPagesStartWithViewableAssets(impersonated, f);
    assertGraphCounts(impersonated, f, 1);
    assertGraphPagesHoldOnlyViewableAssets(impersonated, f);
  }

  @Test
  void countsAndPages_restrictedBot_coverOnlyViewableAssets(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    OpenMetadataClient bot = restrictedBot(ns, "matchAnyTag('" + PII_SENSITIVE + "')");

    assertCountsExcludeOneAssetEachWay(bot, f);
    assertPagesStartWithViewableAssets(bot, f);
    assertGraphCounts(bot, f, 1);
    assertGraphPagesHoldOnlyViewableAssets(bot, f);
  }

  @Test
  void countsAndPages_domainOnlyUser_coverOnlyAssetsInTheirDomain(TestNamespace ns) {
    Domain own = domain(ns, "count_own");
    Domain other = domain(ns, "count_other");
    Fixture f =
        fixture(
            ns,
            hidden -> hidden.withDomains(List.of(other.getFullyQualifiedName())),
            visible -> visible.withDomains(List.of(own.getFullyQualifiedName())));
    OpenMetadataClient domainUser = domainOnlyUser(ns, own);

    assertCountsExcludeOneAssetEachWay(domainUser, f);
    assertPagesStartWithViewableAssets(domainUser, f);
    assertGraphCounts(domainUser, f, 1);
    assertGraphPagesHoldOnlyViewableAssets(domainUser, f);
  }

  /**
   * root → mid → leaf, all in the caller's domain. A downstream page of the second asset up to depth
   * 2 holds leaf without mid, the asset that links leaf to the root. Leaf is still on it, so the
   * page agrees with the counts.
   */
  @Test
  void pages_domainOnlyUser_keepAnAssetWhoseLinkToTheRootIsOnAnotherPage(TestNamespace ns) {
    Domain own = domain(ns, "chain_own");
    UnaryOperator<CreateTable> inOwnDomain =
        create -> create.withDomains(List.of(own.getFullyQualifiedName()));
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = table(ns, schema, "chain_a_root", inOwnDomain);
    Table mid = table(ns, schema, "chain_b_mid", inOwnDomain);
    Table leaf = table(ns, schema, "chain_c_leaf", inOwnDomain);
    edge(root, mid);
    edge(mid, leaf);
    SearchDocs.awaitDoc(TABLE_INDEX, mid.getId(), doc -> upstreamCount(doc) == 1);
    SearchDocs.awaitDoc(TABLE_INDEX, leaf.getId(), doc -> upstreamCount(doc) == 1);
    OpenMetadataClient domainUser = domainOnlyUser(ns, own);

    for (String depth : List.of("&nodeDepth=2&maxDepth=2", "&maxDepth=2")) {
      String first = downstreamChainPage(root, depth, 0);
      String second = downstreamChainPage(root, depth, 1);
      assertEquals(List.of(mid.getFullyQualifiedName()), neighboursOf(domainUser, first, root));
      assertEquals(List.of(leaf.getFullyQualifiedName()), neighboursOf(domainUser, second, root));
      // The caller may view every asset of this lineage, so it is counted as an admin counts it.
      assertEquals(
          counts(SdkClients.adminClient(), second).totalDownstream(),
          counts(domainUser, second).totalDownstream(),
          second);
    }
  }

  private static String downstreamChainPage(Table root, String depth, int from) {
    return "/v1/lineage/getLineageByEntityCount?fqn="
        + encodeURIComponent(root.getFullyQualifiedName())
        + "&entityType=table&direction=Downstream"
        + depth
        + "&upstreamDepth=0&downstreamDepth=2&from="
        + from
        + "&size=1&include_pagination_info=true";
  }

  private static List<String> neighboursOf(OpenMetadataClient caller, String path, Table root) {
    JsonNode page = JsonUtils.readTree(get(caller, path));
    List<String> neighbours = new ArrayList<>();
    page.path("nodes").fieldNames().forEachRemaining(neighbours::add);
    neighbours.remove(root.getFullyQualifiedName());
    return neighbours;
  }

  /**
   * behindHidden → hiddenUp → root ← visibleUp ← hiddenFeed, visibleFeed. What the root reaches only
   * through an asset the caller may not view is not counted at any depth, on any count path or
   * graph page shape, nor is a hidden asset deeper in the lineage.
   */
  @Test
  void counts_deeperAssets_coverOnlyWhatTheRootReachesThroughViewableOnes(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table behindHidden = table(ns, schema, "count_behind", UnaryOperator.identity());
    Table hiddenFeed =
        table(ns, schema, "count_e_feed", create -> create.withTags(List.of(piiSensitive())));
    Table visibleFeed = table(ns, schema, "count_f_feed", UnaryOperator.identity());
    edge(behindHidden, f.hiddenUp());
    edge(hiddenFeed, f.visibleUp());
    edge(visibleFeed, f.visibleUp());
    SearchDocs.awaitDoc(TABLE_INDEX, f.hiddenUp().getId(), doc -> upstreamCount(doc) == 1);
    SearchDocs.awaitDoc(TABLE_INDEX, f.visibleUp().getId(), doc -> upstreamCount(doc) == 2);
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("deepcount"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    OpenMetadataClient admin = SdkClients.adminClient();
    String rootFqn = f.root().getFullyQualifiedName();
    long now = System.currentTimeMillis();
    String window = "&startTime=" + (now - Duration.ofDays(1).toMillis()) + "&endTime=" + now;
    String twoDeep =
        byEntityCount(f, "Upstream", "&nodeDepth=2&maxDepth=2", 0, 50, "")
            .replace("&upstreamDepth=1", "&upstreamDepth=2");

    for (String path : List.of(paginationInfoPath(f, ""), paginationInfoPath(f, window), twoDeep)) {
      Counts all = counts(admin, path);
      Counts seen = counts(restricted, path);
      String where = path + ": admin " + all + ", restricted " + seen;
      // hiddenUp, behindHidden and hiddenFeed
      assertEquals(all.totalUpstream() - 3, seen.totalUpstream(), where);
      // The second hop is the deepest depth either path reports, however it numbers depths.
      int secondHop = Collections.max(all.upstreamByDepth().keySet());
      assertEquals(3, all.upstreamByDepth().get(secondHop), where);
      assertEquals(1, seen.upstreamByDepth().getOrDefault(secondHop, 0), where);
    }

    String filtered = "&query_filter=" + encodeURIComponent(NODE_LEVEL_FILTER);
    for (String options : List.of("", filtered, window, "&size=1" + window)) {
      JsonNode graph = getGraph(restricted, rootFqn, "", options);
      assertNodeCount(graph, rootFqn, "Upstream", 1);
      for (Table hidden : List.of(f.hiddenUp(), behindHidden, hiddenFeed)) {
        assertNoNode(graph, hidden, options);
      }
      if (!options.contains("size=1")) {
        assertNodeCount(graph, f.visibleUp().getFullyQualifiedName(), "Upstream", 1);
      }
    }

    // A page of visibleUp's children, cut from the walk from the root.
    JsonNode children =
        getGraph(
            restricted,
            rootFqn,
            "/Upstream",
            filtered + "&parent_fqn=" + encodeURIComponent(f.visibleUp().getFullyQualifiedName()));
    assertNoNode(children, hiddenFeed, "parent_fqn");
    assertTrue(
        children.path("nodes").has(visibleFeed.getFullyQualifiedName()), children.toString());
    assertNodeCount(children, f.visibleUp().getFullyQualifiedName(), "Upstream", 1);
  }

  /**
   * The root has more direct consumers than a walk of 1,000 a hop reads; the five the caller may not
   * view are linked last. A walk cut at 1,000 meets only viewable assets, yet the counts read all of
   * them, so a cut walk must not be taken as the caller seeing them all. A caller who may view every
   * one of them gets an admin's totals: these requests decide up to the whole-lineage ceiling.
   * Each edge updates only its consumer's search document, which keeps the fixture light.
   */
  @Test
  @Tag("scale")
  void counts_moreAssetsThanAWalkReadsAHop_coverOnlyDecidedAssets(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table root = table(ns, schema, "wide_root", UnaryOperator.identity());
    List<Table> consumers =
        IntStream.range(0, WIDE_VIEWABLE + WIDE_HIDDEN)
            .parallel()
            .mapToObj(i -> wideConsumer(ns, schema, i))
            .toList();
    consumers.forEach(consumer -> plainEdge(root, consumer));
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("widecount"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    String fqn = encodeURIComponent(root.getFullyQualifiedName());
    String paginationInfo =
        "/v1/lineage/getPaginationInfo?fqn="
            + fqn
            + "&type=table&upstreamDepth=0&downstreamDepth=2";
    String entityCount =
        "/v1/lineage/getLineageByEntityCount?fqn="
            + fqn
            + "&entityType=table&direction=Downstream&nodeDepth=1&maxDepth=1"
            + "&upstreamDepth=0&downstreamDepth=2&from=0&size=10&include_pagination_info=true";
    Awaitility.await("every consumer's edge indexed")
        .pollInterval(Duration.ofSeconds(1))
        .atMost(Duration.ofMinutes(2))
        .until(
            () ->
                counts(SdkClients.adminClient(), paginationInfo)
                        .downstreamByDepth()
                        .getOrDefault(1, 0)
                    == WIDE_VIEWABLE + WIDE_HIDDEN);

    OpenMetadataClient viewer = ordinaryUser(ns);
    for (String path : List.of(paginationInfo, entityCount)) {
      Counts all = counts(SdkClients.adminClient(), path);
      Counts seen = counts(restricted, path);
      String where = path + ": admin " + all + ", restricted " + seen;
      assertEquals(
          WIDE_VIEWABLE + WIDE_HIDDEN, Collections.max(all.downstreamByDepth().values()), where);
      assertEquals(all.totalDownstream() - WIDE_HIDDEN, seen.totalDownstream(), where);
      assertEquals(all, counts(viewer, path), path);
    }
  }

  /**
   * The root's upstream entries name a parent the lineage walk cannot fetch: one soft-deleted, or
   * one the request's structural filter leaves out. The caller may not view that parent, and the
   * pages never show it, so the totals must not count it either.
   */
  @Test
  void counts_unfetchedUpstreamParents_matchThePages(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("unfetched"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    UnaryOperator<CreateTable> hidden = create -> create.withTags(List.of(piiSensitive()));

    Table deletedRoot = table(ns, schema, "unfetched_root_deleted", UnaryOperator.identity());
    Table kept = table(ns, schema, "unfetched_a_kept", UnaryOperator.identity());
    Table deleted = table(ns, schema, "unfetched_b_deleted", hidden);
    plainEdge(kept, deletedRoot);
    plainEdge(deleted, deletedRoot);
    SearchDocs.awaitDoc(TABLE_INDEX, deletedRoot.getId(), doc -> upstreamCount(doc) == 2);
    SdkClients.adminClient().tables().delete(deleted.getId());
    SearchDocs.awaitDoc(TABLE_INDEX, deleted.getId(), doc -> doc.path("deleted").asBoolean(false));
    assertTotalsMatchThePage(restricted, deletedRoot, kept, "");

    Table filteredRoot = table(ns, schema, "unfetched_root_filtered", UnaryOperator.identity());
    Table regular = table(ns, schema, "unfetched_c_regular", UnaryOperator.identity());
    Table view =
        table(
            ns,
            schema,
            "unfetched_d_view",
            create -> hidden.apply(create).withTableType(TableType.View));
    plainEdge(regular, filteredRoot);
    plainEdge(view, filteredRoot);
    SearchDocs.awaitDoc(TABLE_INDEX, filteredRoot.getId(), doc -> upstreamCount(doc) == 2);
    String noViews = "{\"query\":{\"bool\":{\"must_not\":[{\"term\":{\"tableType\":\"view\"}}]}}}";
    assertTotalsMatchThePage(
        restricted, filteredRoot, regular, "&query_filter=" + encodeURIComponent(noViews));
  }

  /**
   * The caller's upstream totals of {@code root}, on {@code getPaginationInfo} and on the
   * entity-count page, count exactly the root and the assets the page returns: {@code only}.
   */
  private static void assertTotalsMatchThePage(
      OpenMetadataClient caller, Table root, Table only, String extra) {
    String fqn = encodeURIComponent(root.getFullyQualifiedName());
    String paginationInfo =
        "/v1/lineage/getPaginationInfo?fqn="
            + fqn
            + "&type=table&upstreamDepth=1&downstreamDepth=0"
            + extra;
    String entityCount =
        "/v1/lineage/getLineageByEntityCount?fqn="
            + fqn
            + "&entityType=table&direction=Upstream&nodeDepth=1&maxDepth=1"
            + "&upstreamDepth=1&downstreamDepth=0&from=0&size=50&include_pagination_info=true"
            + extra;
    List<String> page = neighboursOf(caller, entityCount, root);
    Counts info = counts(caller, paginationInfo);
    Counts pageInfo = counts(caller, entityCount);
    String where =
        root.getName()
            + ": page "
            + page
            + ", pagination info "
            + info
            + ", entity-count "
            + pageInfo
            + ", admin pagination info "
            + counts(SdkClients.adminClient(), paginationInfo);
    assertEquals(List.of(only.getFullyQualifiedName()), page, where);
    // Both totals count the root at depth 0.
    assertEquals(page.size() + 1, info.totalUpstream(), where);
    assertEquals(page.size() + 1, pageInfo.totalUpstream(), where);
  }

  /**
   * root → near → far, hidden. A page whose node depth lies past its max depth reads to its node
   * depth, so its totals must leave out the hidden asset there too.
   */
  @Test
  void counts_pageDeeperThanItsMaxDepth_coverOnlyViewableAssets(TestNamespace ns) {
    Chain chain = chain(ns, "deeper");
    String path = downstreamEntityCount(chain.root(), 2, 1);

    Counts all = counts(SdkClients.adminClient(), path);
    Counts seen = counts(chain.restricted(), path);

    String where = path + ": admin " + all + ", restricted " + seen;
    assertEquals(2, all.downstreamByDepth().getOrDefault(2, 0), where);
    assertEquals(all.totalDownstream() - 1, seen.totalDownstream(), where);
  }

  /**
   * root → near → viewable far and hidden far. A page of depth 2 lists near first, so the page from
   * the second entry holds the far assets only; their links to near, on the first page, stay for a
   * caller who may view near, as they do for an admin.
   */
  @Test
  void entityCountPage_keepsLinksToViewableAssetsOnOtherPages(TestNamespace ns) {
    Chain chain = chain(ns, "links");
    String path = downstreamEntityCount(chain.root(), 2, 2).replace("&from=0&", "&from=1&");

    Set<String> all = downstreamEdges(SdkClients.adminClient(), path);
    Set<String> viewer = downstreamEdges(ordinaryUser(ns), path);
    Set<String> restricted = downstreamEdges(chain.restricted(), path);

    Set<String> withoutHidden = new TreeSet<>(all);
    withoutHidden.removeIf(edge -> edge.contains("links_hidden_far"));
    assertTrue(
        all.stream()
            .map(edge -> edge.split(" -> "))
            .anyMatch(ends -> ends[0].contains("links_near") && ends[1].contains("links_far")),
        "admin: " + all);
    assertEquals(all, viewer);
    assertEquals(withoutHidden, restricted, "admin: " + all);
  }

  /**
   * Upstream counts of a pipeline also search, at every depth, for lineage that runs through that
   * depth's assets as an edge's pipeline. The root pipeline feeds output from input; another
   * pipeline, parent, feeds output too, and elsewhere carries lineage from a hidden table. That
   * lineage is never walked from the root, so a restricted caller's totals must not count it.
   */
  @Test
  void counts_pipelineRootUpstream_leaveOutLineageNoWalkRead(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("pipecount"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    Pipeline root = pipeline(service, ns.prefix("pipecount_root"));
    Pipeline parent = pipeline(service, ns.prefix("pipecount_parent"));
    Table input = table(ns, schema, "pipecount_input", UnaryOperator.identity());
    Table output = table(ns, schema, "pipecount_output", UnaryOperator.identity());
    Table elsewhereIn =
        table(
            ns,
            schema,
            "pipecount_elsewhere_in",
            create -> create.withTags(List.of(piiSensitive())));
    Table elsewhereOut = table(ns, schema, "pipecount_elsewhere_out", UnaryOperator.identity());
    // The root runs input → output; input is fed by the pipeline parent, which runs elsewhereIn →
    // elsewhereOut. Only the inputs of the edges a pipeline runs are upstream of that pipeline.
    edgeVia(input.getEntityReference(), output.getEntityReference(), root);
    edgeVia(parent.getEntityReference(), input.getEntityReference(), null);
    edgeVia(elsewhereIn.getEntityReference(), elsewhereOut.getEntityReference(), parent);
    SearchDocs.awaitDoc(TABLE_INDEX, output.getId(), doc -> upstreamCount(doc) == 1);
    SearchDocs.awaitDoc(TABLE_INDEX, input.getId(), doc -> upstreamCount(doc) == 1);
    SearchDocs.awaitDoc(TABLE_INDEX, elsewhereOut.getId(), doc -> upstreamCount(doc) == 1);
    // The walk reads the parent pipeline's own document, which is in another index than the tables.
    awaitIndexed(PIPELINE_INDEX, root.getId());
    awaitIndexed(PIPELINE_INDEX, parent.getId());
    String path =
        "/v1/lineage/getPaginationInfo?fqn="
            + encodeURIComponent(root.getFullyQualifiedName())
            + "&type=pipeline&upstreamDepth=3&downstreamDepth=0";

    Counts all = counts(SdkClients.adminClient(), path);
    Counts seen = counts(restricted, path);

    // The totals count the root. The admin's also counts the hidden table, which only the
    // pipeline-as-edge read reaches. A fixture that stopped reaching it would give the restricted
    // caller 3 whatever the code does.
    assertEquals(4, all.totalUpstream(), path + ": admin " + all + ", restricted " + seen);
    // The root, input and parent, which the walk from the root reads and the caller may view.
    assertEquals(3, seen.totalUpstream(), path + ": admin " + all + ", restricted " + seen);
  }

  /** root → near → far and hiddenFar; hiddenFar is hidden from {@code restricted}. */
  private record Chain(Table root, OpenMetadataClient restricted) {}

  private static Chain chain(TestNamespace ns, String name) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    OpenMetadataClient restricted =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix(name),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + PII_SENSITIVE + "')");
    Table root = table(ns, schema, name + "_root", UnaryOperator.identity());
    Table near = table(ns, schema, name + "_near", UnaryOperator.identity());
    Table far = table(ns, schema, name + "_far", UnaryOperator.identity());
    Table hiddenFar =
        table(ns, schema, name + "_hidden_far", create -> create.withTags(List.of(piiSensitive())));
    plainEdge(root, near);
    plainEdge(near, far);
    plainEdge(near, hiddenFar);
    SearchDocs.awaitDoc(TABLE_INDEX, near.getId(), doc -> upstreamCount(doc) == 1);
    SearchDocs.awaitDoc(TABLE_INDEX, far.getId(), doc -> upstreamCount(doc) == 1);
    SearchDocs.awaitDoc(TABLE_INDEX, hiddenFar.getId(), doc -> upstreamCount(doc) == 1);
    return new Chain(root, restricted);
  }

  /** The downstream entity-count page of {@code root} at {@code nodeDepth}, read to {@code maxDepth}. */
  private static String downstreamEntityCount(Table root, int nodeDepth, int maxDepth) {
    return "/v1/lineage/getLineageByEntityCount?fqn="
        + encodeURIComponent(root.getFullyQualifiedName())
        + "&entityType=table&direction=Downstream&nodeDepth="
        + nodeDepth
        + "&maxDepth="
        + maxDepth
        + "&from=0&size=50&include_pagination_info=true";
  }

  /** The downstream edges of the page at {@code path}, as from → to FQNs. */
  private static Set<String> downstreamEdges(OpenMetadataClient caller, String path) {
    Set<String> edges = new TreeSet<>();
    JsonUtils.readTree(get(caller, path))
        .path("downstreamEdges")
        .forEach(
            edge ->
                edges.add(
                    edge.path("fromEntity").path("fullyQualifiedName").asText()
                        + " -> "
                        + edge.path("toEntity").path("fullyQualifiedName").asText()));
    return edges;
  }

  private static Pipeline pipeline(PipelineService service, String name) {
    return SdkClients.adminClient()
        .pipelines()
        .create(new CreatePipeline().withName(name).withService(service.getFullyQualifiedName()));
  }

  /** An edge from {@code from} to {@code to}, through {@code pipeline} when one is given. */
  private static void edgeVia(EntityReference from, EntityReference to, Pipeline pipeline) {
    EntitiesEdge edge = new EntitiesEdge().withFromEntity(from).withToEntity(to);
    if (pipeline != null) {
      edge.withLineageDetails(
          new LineageDetails()
              .withPipeline(
                  new EntityReference().withId(pipeline.getId()).withType(Entity.PIPELINE)));
    }
    SdkClients.adminClient().lineage().addLineage(new AddLineage().withEdge(edge));
  }

  /** The {@code i}th consumer of the wide root: the last {@link #WIDE_HIDDEN} are hidden. */
  private static Table wideConsumer(TestNamespace ns, DatabaseSchema schema, int i) {
    boolean hidden = i >= WIDE_VIEWABLE;
    String name = String.format(hidden ? "wide_z_hidden_%05d" : "wide_a_viewable_%05d", i);
    return table(
        ns, schema, name, create -> hidden ? create.withTags(List.of(piiSensitive())) : create);
  }

  /** An edge without column lineage, which keeps the search documents small. */
  private static void plainEdge(Table from, Table to) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())));
  }

  @Test
  void countsAndPages_ownerConditionedDeny_coverOnlyOwnedAssets(TestNamespace ns) {
    User user =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("ownercount"), Entity.TABLE, MetadataOperation.VIEW_BASIC, "!isOwner()");
    OpenMetadataClient restricted =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    Fixture f = fixture(ns, List.of(), List.of(user.getEntityReference()), List.of());

    assertCountsExcludeOneAssetEachWay(restricted, f);
    assertPagesStartWithViewableAssets(restricted, f);
    assertGraphCounts(restricted, f, 1);
  }

  @Test
  void countsAndPages_admin_coverEveryAsset(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    OpenMetadataClient admin = SdkClients.adminClient();

    // Upstream page, upstream to depth 1 and downstream to depth 2.
    Counts entityCount = counts(admin, upstreamPage(f, 0, 50, ""));
    assertEquals(3, entityCount.totalUpstream());
    assertEquals(Map.of(0, 1, 1, 2), entityCount.upstreamByDepth());
    assertEquals(3, entityCount.totalDownstream());
    assertEquals(Map.of(0, 1, 1, 2), entityCount.downstreamByDepth());

    Counts paginationInfo = counts(admin, paginationInfoPath(f, ""));
    assertEquals(3, paginationInfo.totalUpstream());
    assertEquals(3, paginationInfo.totalDownstream());

    assertPageNeighbours(admin, upstreamPage(f, 0, 1, ""), f, f.hiddenUp());
    assertPageNeighbours(admin, downstreamPage(f, 0, 1), f, f.hiddenDown());
    assertGraphCounts(admin, f, 2);
  }

  @Test
  void countsAndPages_botThatViewsEverything_matchAdmin(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    assertSameAsAdmin(SdkClients.botClient(), f);
  }

  @Test
  void countsAndPages_ordinaryCallerThatViewsEverything_matchAdmin(TestNamespace ns) {
    Fixture f = fixture(ns, List.of(piiSensitive()), List.of(), List.of());
    assertSameAsAdmin(ordinaryUser(ns), f);
  }

  private static void assertSameAsAdmin(OpenMetadataClient caller, Fixture f) {
    OpenMetadataClient admin = SdkClients.adminClient();
    for (Map.Entry<String, String> path : countPaths(f).entrySet()) {
      assertEquals(counts(admin, path.getValue()), counts(caller, path.getValue()), path.getKey());
    }
    assertPageNeighbours(caller, upstreamPage(f, 0, 1, ""), f, f.hiddenUp());
    assertPageNeighbours(caller, downstreamPage(f, 0, 1), f, f.hiddenDown());
    assertGraphCounts(caller, f, 2);
  }

  private static void assertGraphCounts(
      OpenMetadataClient caller, Fixture fixture, int expectedCount) {
    String rootFqn = fixture.root().getFullyQualifiedName();
    String filtered = "&query_filter=" + encodeURIComponent(NODE_LEVEL_FILTER);
    assertAll(
        () -> assertGraphRootCounts(caller, rootFqn, "&size=1", expectedCount),
        () -> assertGraphRootCounts(caller, rootFqn, "&size=1" + filtered, expectedCount),
        () -> assertGraphCount(caller, fixture.visibleDown(), rootFqn, "Upstream", expectedCount),
        () -> assertGraphCount(caller, fixture.visibleUp(), rootFqn, "Downstream", expectedCount));
  }

  private static void assertGraphRootCounts(
      OpenMetadataClient caller, String rootFqn, String options, int expectedCount) {
    JsonNode graph = getGraph(caller, rootFqn, "", options);
    assertAll(
        () -> assertNodeCount(graph, rootFqn, "Upstream", expectedCount),
        () -> assertNodeCount(graph, rootFqn, "Downstream", expectedCount));
  }

  private static void assertGraphCount(
      OpenMetadataClient caller,
      Table anchor,
      String nodeFqn,
      String direction,
      int expectedCount) {
    JsonNode graph = getGraph(caller, anchor.getFullyQualifiedName(), "/" + direction, "");
    assertNodeCount(graph, nodeFqn, direction, expectedCount);
  }

  private static JsonNode getGraph(
      OpenMetadataClient caller, String rootFqn, String suffix, String options) {
    return JsonUtils.readTree(
        get(
            caller,
            "/v1/lineage/getLineage"
                + suffix
                + "?fqn="
                + encodeURIComponent(rootFqn)
                + "&type=table&upstreamDepth=2&downstreamDepth=2"
                + options));
  }

  /**
   * A graph page holds only assets the caller may view, whatever its size, and the viewable
   * neighbours on a page large enough for every neighbour.
   */
  private static void assertGraphPagesHoldOnlyViewableAssets(OpenMetadataClient caller, Fixture f) {
    String rootFqn = f.root().getFullyQualifiedName();
    String filtered = "&query_filter=" + encodeURIComponent(NODE_LEVEL_FILTER);
    for (String options : List.of("&size=1", "&size=1" + filtered, "", filtered)) {
      JsonNode graph = getGraph(caller, rootFqn, "", options);
      assertNoNode(graph, f.hiddenUp(), options);
      assertNoNode(graph, f.hiddenDown(), options);
      if (!options.contains("size=1")) {
        assertTrue(graph.path("nodes").has(f.visibleUp().getFullyQualifiedName()), options);
        assertTrue(graph.path("nodes").has(f.visibleDown().getFullyQualifiedName()), options);
      }
    }
  }

  private static void assertNoNode(JsonNode graph, Table table, String where) {
    assertFalse(
        graph.path("nodes").has(table.getFullyQualifiedName()),
        where + " -> " + table.getFullyQualifiedName());
  }

  /** An entity-count export of one row is cut from the assets the caller may view. */
  private static void assertEntityCountExportStartsWithViewableAsset(
      OpenMetadataClient caller, Fixture f) {
    String csv =
        exportResult(
            caller,
            "/v1/lineage/exportByEntityCountAsync?entityType=table&direction=Upstream"
                + "&nodeDepth=1&maxDepth=1&from=0&size=1&fqn="
                + encodeURIComponent(f.root().getFullyQualifiedName()));
    assertTrue(csv.contains(f.visibleUp().getFullyQualifiedName()), csv);
    assertFalse(csv.contains(f.hiddenUp().getFullyQualifiedName()), csv);
  }

  private static String exportResult(OpenMetadataClient caller, String exportPath) {
    String jobId = JsonUtils.readTree(get(caller, exportPath)).path("jobId").asText();
    String jobPath = "/v1/csvAsyncJobs/" + jobId;
    Awaitility.await("export job " + jobId + " completes")
        .atMost(Duration.ofSeconds(120))
        .pollInterval(Duration.ofSeconds(1))
        .until(
            () -> {
              String status = JsonUtils.readTree(get(caller, jobPath)).path("status").asText();
              assertNotEquals("FAILED", status, exportPath);
              return "COMPLETED".equals(status);
            });
    return get(caller, jobPath + "/result");
  }

  private static void assertNodeCount(
      JsonNode graph, String fqn, String direction, int expectedCount) {
    JsonNode paging = graph.path("nodes").path(fqn).path("paging");
    assertEquals(expectedCount, paging.path("entity" + direction + "Count").asInt(-1), direction);
  }

  /** Each count path, for the restricted caller, counts one asset fewer each way than for admin. */
  private static void assertCountsExcludeOneAssetEachWay(OpenMetadataClient restricted, Fixture f) {
    OpenMetadataClient admin = SdkClients.adminClient();
    for (Map.Entry<String, String> path : countPaths(f).entrySet()) {
      Counts all = counts(admin, path.getValue());
      Counts seen = counts(restricted, path.getValue());
      String where = path.getKey() + ": admin " + all + ", restricted " + seen;
      assertEquals(all.totalUpstream() - 1, seen.totalUpstream(), where);
      assertEquals(all.totalDownstream() - 1, seen.totalDownstream(), where);
      assertOneFewerAtOneDepth(all.upstreamByDepth(), seen.upstreamByDepth(), where);
      assertOneFewerAtOneDepth(all.downstreamByDepth(), seen.downstreamByDepth(), where);
      assertEquals(all.maxUpstreamDepth(), seen.maxUpstreamDepth(), where);
      assertEquals(all.maxDownstreamDepth(), seen.maxDownstreamDepth(), where);
    }
  }

  /** A page of one starts with the viewable neighbour, and the next page holds no neighbour. */
  private static void assertPagesStartWithViewableAssets(OpenMetadataClient restricted, Fixture f) {
    assertPageNeighbours(restricted, upstreamPage(f, 0, 1, ""), f, f.visibleUp());
    assertPageNeighbours(restricted, upstreamPage(f, 1, 1, ""), f, null);
    assertPageNeighbours(restricted, downstreamPage(f, 0, 1), f, f.visibleDown());
    assertPageNeighbours(restricted, downstreamPage(f, 1, 1), f, null);
  }

  private static void assertOneFewerAtOneDepth(
      Map<Integer, Integer> all, Map<Integer, Integer> seen, String where) {
    int fewer = 0;
    for (Map.Entry<Integer, Integer> depth : all.entrySet()) {
      int difference = depth.getValue() - seen.getOrDefault(depth.getKey(), 0);
      assertTrue(difference >= 0, where);
      fewer += difference;
    }
    assertTrue(all.keySet().containsAll(seen.keySet()), where);
    assertEquals(1, fewer, where);
  }

  private static void assertPageNeighbours(
      OpenMetadataClient caller, String path, Fixture f, Table expectedNeighbour) {
    List<String> neighbours = neighboursOf(caller, path, f.root());
    if (expectedNeighbour == null) {
      assertTrue(neighbours.isEmpty(), path + " -> " + neighbours);
    } else {
      assertEquals(List.of(expectedNeighbour.getFullyQualifiedName()), neighbours, path);
    }
  }

  /** Every count path, by name: entity-count pages of each shape, and getPaginationInfo. */
  private static Map<String, String> countPaths(Fixture f) {
    Map<String, String> paths = new LinkedHashMap<>();
    paths.put("entity count, upstream page", upstreamPage(f, 0, 50, ""));
    paths.put("entity count, upstream counts only", upstreamPage(f, 0, 0, ""));
    paths.put("entity count, downstream page", downstreamPage(f, 0, 50));
    paths.put(
        "entity count, no node depth", byEntityCount(f, "Upstream", "&maxDepth=1", 0, 50, ""));
    paths.put(
        "entity count, column filter",
        upstreamPage(f, 0, 50, "&column_filter=" + encodeURIComponent("columnName:id")));
    paths.put(
        "entity count, node-level filter",
        upstreamPage(f, 0, 50, "&query_filter=" + encodeURIComponent(NODE_LEVEL_FILTER)));
    paths.put("getPaginationInfo", paginationInfoPath(f, ""));
    paths.put(
        "getPaginationInfo, node-level filter",
        paginationInfoPath(f, "&query_filter=" + encodeURIComponent(NODE_LEVEL_FILTER)));
    return paths;
  }

  /** An upstream page of depth 1, with the other direction counted too. */
  private static String upstreamPage(Fixture f, int from, int size, String extra) {
    return byEntityCount(f, "Upstream", "&nodeDepth=1&maxDepth=1", from, size, extra);
  }

  private static String downstreamPage(Fixture f, int from, int size) {
    return byEntityCount(f, "Downstream", "&nodeDepth=1&maxDepth=1", from, size, "");
  }

  private static String byEntityCount(
      Fixture f, String direction, String depth, int from, int size, String extra) {
    return "/v1/lineage/getLineageByEntityCount?fqn="
        + encodeURIComponent(f.root().getFullyQualifiedName())
        + "&entityType=table&direction="
        + direction
        + depth
        + "&upstreamDepth=1&downstreamDepth=2&from="
        + from
        + "&size="
        + size
        + "&include_pagination_info=true"
        + extra;
  }

  private static String paginationInfoPath(Fixture f, String extra) {
    return "/v1/lineage/getPaginationInfo?fqn="
        + encodeURIComponent(f.root().getFullyQualifiedName())
        + "&type=table&upstreamDepth=2&downstreamDepth=2"
        + extra;
  }

  private static Counts counts(OpenMetadataClient caller, String path) {
    JsonNode body = JsonUtils.readTree(get(caller, path));
    JsonNode info = body.has("paginationInfo") ? body.get("paginationInfo") : body;
    assertFalse(info.isMissingNode() || info.isNull(), path + " has no pagination info");
    return new Counts(
        info.path("totalUpstreamEntities").asInt(),
        info.path("totalDownstreamEntities").asInt(),
        byDepth(info.path("upstreamDepthInfo")),
        byDepth(info.path("downstreamDepthInfo")),
        info.path("maxUpstreamDepth").asInt(),
        info.path("maxDownstreamDepth").asInt());
  }

  private static Map<Integer, Integer> byDepth(JsonNode depthInfo) {
    Map<Integer, Integer> counts = new TreeMap<>();
    depthInfo.forEach(d -> counts.put(d.path("depth").asInt(), d.path("entityCount").asInt()));
    return counts;
  }

  private static String get(OpenMetadataClient caller, String path) {
    return caller.getHttpClient().executeForString(HttpMethod.GET, path, null, null);
  }

  /**
   * hiddenUp, visibleUp → root → hiddenDown, visibleDown. The hidden tables carry {@code
   * hiddenTags}; the visible ones and the root are owned by {@code visibleOwners}.
   */
  private static Fixture fixture(
      TestNamespace ns,
      List<TagLabel> hiddenTags,
      List<EntityReference> visibleOwners,
      List<EntityReference> hiddenOwners) {
    return fixture(
        ns,
        hidden -> hidden.withTags(hiddenTags).withOwners(hiddenOwners),
        visible -> visible.withOwners(visibleOwners));
  }

  /** The same lineage, with the hidden tables and the others (root included) marked as given. */
  private static Fixture fixture(
      TestNamespace ns, UnaryOperator<CreateTable> hidden, UnaryOperator<CreateTable> visible) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table hiddenUp = table(ns, schema, "count_a_up", hidden);
    Table visibleUp = table(ns, schema, "count_b_up", visible);
    Table root = table(ns, schema, "count_root", visible);
    Table hiddenDown = table(ns, schema, "count_c_down", hidden);
    Table visibleDown = table(ns, schema, "count_d_down", visible);
    edge(hiddenUp, root);
    edge(visibleUp, root);
    edge(root, hiddenDown);
    edge(root, visibleDown);
    Fixture f = new Fixture(root, hiddenUp, visibleUp, hiddenDown, visibleDown);
    awaitIndexed(f);
    return f;
  }

  private static Table table(
      TestNamespace ns, DatabaseSchema schema, String name, UnaryOperator<CreateTable> marks) {
    return SdkClients.adminClient()
        .tables()
        .create(
            marks.apply(
                new CreateTable()
                    .withName(ns.prefix(name))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)))));
  }

  private static void edge(Table from, Table to) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())
                        .withLineageDetails(
                            new LineageDetails()
                                .withColumnsLineage(
                                    List.of(
                                        new ColumnLineage()
                                            .withFromColumns(
                                                List.of(from.getFullyQualifiedName() + ".id"))
                                            .withToColumn(to.getFullyQualifiedName() + ".id"))))));
  }

  /**
   * Waits for every edge in the search documents, which the lineage is walked on, rather than for a
   * lineage response, which may be cached before the last edge is indexed.
   */
  private static void awaitIndexed(Fixture f) {
    SearchDocs.awaitDoc(TABLE_INDEX, f.root().getId(), doc -> upstreamCount(doc) == 2);
    SearchDocs.awaitDoc(TABLE_INDEX, f.hiddenDown().getId(), doc -> upstreamCount(doc) == 1);
    SearchDocs.awaitDoc(TABLE_INDEX, f.visibleDown().getId(), doc -> upstreamCount(doc) == 1);
  }

  private static void awaitIndexed(String index, UUID id) {
    SearchDocs.awaitDoc(index, id, doc -> id.toString().equals(doc.path("id").asText()));
  }

  private static int upstreamCount(JsonNode doc) {
    return doc.path("upstreamLineage").size();
  }

  /** A user with no role, whom the organization's default policy lets view every table. */
  private static OpenMetadataClient ordinaryUser(TestNamespace ns) {
    String name = ns.shortPrefix("viewer");
    String email = name + "@test.openmetadata.org";
    User user =
        SdkClients.adminClient().users().create(new CreateUser().withName(name).withEmail(email));
    ns.trackRoot(Entity.USER, user.getId());
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  private static Domain domain(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("Lineage count domain scope"));
  }

  /** A user with only the domain-only role, in {@code domain}. */
  private static OpenMetadataClient domainOnlyUser(TestNamespace ns, Domain domain) {
    String name = ns.shortPrefix("domcount");
    String email = name + "@test.openmetadata.org";
    OpenMetadataClient admin = SdkClients.adminClient();
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(email)
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withRoles(List.of(admin.roles().getByName("DomainOnlyAccessRole").getId())));
    ns.trackRoot(Entity.USER, user.getId());
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  /**
   * A bot that may view everything except tables matching {@code denyCondition}. JwtFilter names a
   * bot after its email's local part, so the bot user is named after it.
   */
  private static OpenMetadataClient restrictedBot(TestNamespace ns, String denyCondition) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String botName = "cntbot" + ns.shortPrefix();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(botName + "_policy")
                    .withDescription("A bot that may not view some tables")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName(botName + "_view")
                                .withResources(List.of("All"))
                                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                .withEffect(Rule.Effect.ALLOW),
                            new Rule()
                                .withName(botName + "_deny")
                                .withResources(List.of(Entity.TABLE))
                                .withOperations(List.of(MetadataOperation.VIEW_BASIC))
                                .withCondition(denyCondition)
                                .withEffect(Rule.Effect.DENY))));
    ns.trackRoot(Entity.POLICY, policy.getId());
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(botName + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    ns.trackRoot(Entity.ROLE, role.getId());
    User botUser =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(botName)
                    .withEmail(botName + "@test.com")
                    .withIsBot(true)
                    .withRoles(List.of(role.getId()))
                    .withAuthenticationMechanism(
                        new AuthenticationMechanism()
                            .withAuthType(AuthenticationMechanism.AuthType.JWT)
                            .withConfig(
                                new JWTAuthMechanism()
                                    .withJWTTokenExpiry(JWTTokenExpiry.Unlimited))));
    admin.bots().create(new CreateBot().withName(botName + "_bot").withBotUser(botUser.getName()));
    String token = admin.users().generateToken(botUser.getId(), JWTTokenExpiry.Seven).getJWTToken();
    return new OpenMetadataClient(
        OpenMetadataConfig.builder()
            .serverUrl(SdkClients.baseUrl())
            .accessToken(token)
            .readTimeout(300000)
            .writeTimeout(300000)
            .build());
  }

  private static TagLabel piiSensitive() {
    return new TagLabel()
        .withTagFQN(PII_SENSITIVE)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }
}
