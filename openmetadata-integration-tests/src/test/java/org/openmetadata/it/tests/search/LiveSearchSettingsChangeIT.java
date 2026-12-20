package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.search.IndexAliasInspector;
import org.openmetadata.it.search.ReindexHelpers;
import org.openmetadata.it.search.RelevancyFixtures;
import org.openmetadata.it.search.SearchAssertions;
import org.openmetadata.it.search.SearchQueryHelper;
import org.openmetadata.it.search.SearchSettingsTestHelper;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAIApplication;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.search.AllowedSearchFields;
import org.openmetadata.schema.api.search.AssetTypeConfiguration;
import org.openmetadata.schema.api.search.FieldBoost;
import org.openmetadata.schema.api.search.RankingConfiguration;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.resources.settings.SettingsCache;

/**
 * Exercises the real Settings &gt; Search save path end to end: PUT a changed SearchSettings,
 * confirm the next {@code /v1/search/query} observes the new ranking, then restore the original. This
 * is the literal "change search relevancy in the UI, then search" flow, complementing the
 * inline-preview matrix in {@link SearchRelevancyPreviewIT} (which proves the bidirectional flip).
 *
 * <p>Mutates global SearchSettings, so it needs the search cluster to itself, and embedded-only: it invalidates the in-JVM
 * settings cache, whereas an external cluster would only pick the change up on its cache TTL.
 */
@Tag(TestLane.SEARCH_CLUSTER)
@ExtendWith(TestNamespaceExtension.class)
class LiveSearchSettingsChangeIT {

  private static final List<String> REGISTRY_TYPES =
      List.of(
          Entity.AI_APPLICATION,
          Entity.LLM_MODEL,
          Entity.MCP_SERVER,
          Entity.PROMPT_TEMPLATE,
          Entity.AI_SKILL);
  private static final String TABLE_INDEX = "table";
  private static final String DOMAIN_FIELD = "domains.displayName";
  private static final String TIER_FIELD = "tier.tagFQN";
  private static final String TIER_1 = "Tier.Tier1";
  private static final String TIER_2 = "Tier.Tier2";
  private static final double STRONG_BOOST = 1000.0;
  private static final Duration TIMEOUT = ReindexHelpers.searchPropagationTimeout();
  private static final Duration POLL = Duration.ofSeconds(3);

  private static ServerHandle server;
  private static IndexAliasInspector indices;
  private static SearchAssertions search;

  @BeforeAll
  static void setup() {
    server = OssTestServer.defaultHandle();
    indices = new IndexAliasInspector(server);
    search = new SearchAssertions(server);
  }

  @Test
  void savingAGlobalTermBoostReordersLiveSearch(final TestNamespace ns) {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(), "Mutates the global SearchSettings cache — embedded only");

    final String marker = RelevancyFixtures.uniqueToken("lt");
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    final Table tier1Table = RelevancyFixtures.createTable(schema, marker + "a", marker, TIER_1);
    RelevancyFixtures.createTable(schema, marker + "b", marker, TIER_2);
    RelevancyFixtures.awaitTablesIndexed(indices, search, marker, 2, TIMEOUT);

    final SearchSettings original = SearchSettingsTestHelper.currentSettings(server);
    try {
      final SearchSettings settings = SearchSettingsTestHelper.copyOf(original);
      SearchSettingsTestHelper.clearBoosts(settings, TABLE_INDEX);
      SearchSettingsTestHelper.addGlobalTermBoost(settings, TIER_FIELD, TIER_1, STRONG_BOOST);
      SearchSettingsTestHelper.putSettings(server, settings);

      awaitLiveTopHit(marker, tier1Table.getId().toString());
    } finally {
      SearchSettingsTestHelper.putSettings(server, original);
    }
  }

  @Test
  void startupAddsRegistrySearchSettingsToAPreviouslyTunedCatalog() {
    Assumptions.assumeFalse(server.isExternal());
    final var dao = Entity.getCollectionDAO().systemDAO();
    final String key = SettingsType.SEARCH_SETTINGS.value();
    final String original = dao.getConfigJsonWithKey(key);
    final SearchSettings legacy = JsonUtils.readValue(original, SearchSettings.class);
    legacy
        .getAssetTypeConfigurations()
        .removeIf(config -> REGISTRY_TYPES.contains(config.getAssetType()));
    legacy.getAllowedFields().removeIf(entry -> REGISTRY_TYPES.contains(entry.getEntityType()));
    SearchSettingsTestHelper.setOnlySearchField(legacy, TABLE_INDEX, "description", 37.0);

    try {
      dao.insertSettings(key, JsonUtils.pojoToJson(legacy));
      restartSettingsCache();

      final SearchSettings loaded = SearchSettingsTestHelper.currentSettings(server);
      assertThat(loaded.getAssetTypeConfigurations())
          .extracting(AssetTypeConfiguration::getAssetType)
          .containsAll(REGISTRY_TYPES);
      assertThat(loaded.getAllowedFields())
          .extracting(AllowedSearchFields::getEntityType)
          .containsAll(REGISTRY_TYPES);
      assertThat(SearchSettingsTestHelper.assetConfig(loaded, Entity.AI_SKILL).getSearchFields())
          .extracting(FieldBoost::getField)
          .contains("trigger");
      assertThat(SearchSettingsTestHelper.assetConfig(loaded, TABLE_INDEX).getSearchFields())
          .containsExactlyElementsOf(
              SearchSettingsTestHelper.assetConfig(legacy, TABLE_INDEX).getSearchFields());
    } finally {
      dao.insertSettings(key, original);
      SettingsCache.invalidateSettings(key);
    }
  }

  @Test
  void startupPreservesRegistryMatchesFromATunedDefault(final TestNamespace ns) {
    Assumptions.assumeFalse(server.isExternal());
    final String marker = RelevancyFixtures.uniqueToken("domain");
    final String skill = createSkill(ns, "inherited", "python", createDomain(ns, marker));
    final var dao = Entity.getCollectionDAO().systemDAO();
    final String key = SettingsType.SEARCH_SETTINGS.value();
    final String original = dao.getConfigJsonWithKey(key);
    final SearchSettings legacy = JsonUtils.readValue(original, SearchSettings.class);
    legacy
        .getAssetTypeConfigurations()
        .removeIf(config -> REGISTRY_TYPES.contains(config.getAssetType()));
    final var inherited = legacy.getDefaultConfiguration();
    inherited.setSearchFields(
        List.of(
            new FieldBoost()
                .withField(DOMAIN_FIELD)
                .withBoost(37.0)
                .withMatchType(FieldBoost.MatchType.STANDARD)));
    inherited.setRanking(new RankingConfiguration().withEnabled(false));

    try {
      dao.insertSettings(key, JsonUtils.pojoToJson(legacy));
      SettingsCache.invalidateSettings(key);
      Awaitility.await()
          .atMost(TIMEOUT)
          .pollInterval(POLL)
          .untilAsserted(
              () ->
                  assertThat(
                          SearchQueryHelper.probeIndex(server, Entity.AI_SKILL, marker, 10).ids())
                      .containsExactly(skill));

      restartSettingsCache();
      final String upgraded = dao.getConfigJsonWithKey(key);
      final SearchSettings stored = JsonUtils.readValue(upgraded, SearchSettings.class);
      for (String type : REGISTRY_TYPES) {
        final var config = SearchSettingsTestHelper.assetConfig(stored, type);
        assertThat(config.getSearchFields()).isEqualTo(inherited.getSearchFields());
        assertThat(config.getRanking()).isEqualTo(inherited.getRanking());
      }
      restartSettingsCache();
      assertThat(dao.getConfigJsonWithKey(key)).isEqualTo(upgraded);
      for (String index : List.of(Entity.AI_SKILL, String.join(",", REGISTRY_TYPES))) {
        assertThat(SearchQueryHelper.probeIndex(server, index, marker, 10).ids())
            .containsExactly(skill);
      }
    } finally {
      dao.insertSettings(key, original);
      SettingsCache.invalidateSettings(key);
    }
  }

  private static void restartSettingsCache() {
    SettingsCache.cleanUp();
    SettingsCache.initializeWithoutDeploymentSettings(
        OpenMetadataApplicationConfigHolder.getInstance());
  }

  @Test
  void savingRegistryFieldWeightsReversesThePreviewAndLiveOrder(final TestNamespace ns) {
    Assumptions.assumeFalse(server.isExternal());
    final String marker = RelevancyFixtures.uniqueToken("skill");
    final String other = RelevancyFixtures.uniqueToken("other");
    final String domain = createDomain(ns, marker);
    final String runtimeHit = createSkill(ns, "runtimeMatch", marker, createDomain(ns, other));
    final String domainHit = createSkill(ns, "domainMatch", other, domain);
    final var app =
        ns.trackRoot(
            Entity.AI_APPLICATION,
            server
                .sdk()
                .aiApplications()
                .create(
                    new CreateAIApplication()
                        .withName(ns.prefix("siblingApp"))
                        .withApplicationType(ApplicationType.Agent)
                        .withDomains(List.of(domain))));
    final SearchSettings original = SearchSettingsTestHelper.currentSettings(server);
    final SearchSettings runtimeFirst = skillWeights(original, 100.0, 1.0);
    final SearchSettings domainFirst = skillWeights(original, 1.0, 100.0);
    final List<String> indexes = List.of(Entity.AI_SKILL, String.join(",", REGISTRY_TYPES));

    final SearchSettings withApplicationDomain = SearchSettingsTestHelper.copyOf(original);
    SearchSettingsTestHelper.setOnlySearchField(
        withApplicationDomain, Entity.AI_APPLICATION, DOMAIN_FIELD, 1.0);
    Awaitility.await()
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .untilAsserted(
            () ->
                assertThat(
                        SearchSettingsTestHelper.previewIds(
                            server, marker, Entity.AI_APPLICATION, withApplicationDomain, 10))
                    .contains(app.getId().toString()));

    Awaitility.await()
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .untilAsserted(
            () ->
                assertThat(
                        SearchSettingsTestHelper.previewIds(
                            server, marker, Entity.AI_SKILL, runtimeFirst, 10))
                    .containsExactlyInAnyOrder(runtimeHit, domainHit));

    try {
      for (String index : indexes) {
        assertThat(SearchSettingsTestHelper.previewIds(server, marker, index, runtimeFirst, 10))
            .containsExactly(runtimeHit, domainHit);
        assertThat(SearchSettingsTestHelper.previewIds(server, marker, index, domainFirst, 10))
            .containsExactly(domainHit, runtimeHit);
      }
      SearchSettingsTestHelper.putSettings(server, runtimeFirst);
      for (String index : indexes) {
        assertThat(SearchQueryHelper.probeIndex(server, index, marker, 10).ids())
            .containsExactly(runtimeHit, domainHit);
      }
      SearchSettingsTestHelper.putSettings(server, domainFirst);
      assertThat(
              SearchSettingsTestHelper.assetConfig(
                      SearchSettingsTestHelper.currentSettings(server), Entity.AI_SKILL)
                  .getSearchFields())
          .containsExactlyElementsOf(
              SearchSettingsTestHelper.assetConfig(domainFirst, Entity.AI_SKILL).getSearchFields());
      for (String index : indexes) {
        assertThat(SearchQueryHelper.probeIndex(server, index, marker, 10).ids())
            .containsExactly(domainHit, runtimeHit);
      }
    } finally {
      SearchSettingsTestHelper.putSettings(server, original);
    }
  }

  private static String createDomain(TestNamespace ns, String displayName) {
    final var request =
        new CreateDomain()
            .withName(ns.prefix(displayName))
            .withDisplayName(displayName)
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withDescription("Registry ranking fixture");
    return ns.trackRoot(Entity.DOMAIN, server.sdk().domains().create(request))
        .getFullyQualifiedName();
  }

  private static String createSkill(TestNamespace ns, String name, String runtime, String domain) {
    final var request =
        new CreateAISkill()
            .withName(ns.prefix(name))
            .withDescription("Search relevance test")
            .withInstructions("Review the asset.")
            .withRuntime(runtime)
            .withDomains(List.of(domain));
    return ns.trackRoot(Entity.AI_SKILL, server.sdk().aiSkills().create(request))
        .getId()
        .toString();
  }

  private static SearchSettings skillWeights(
      SearchSettings original, double runtime, double domain) {
    final SearchSettings settings = SearchSettingsTestHelper.copyOf(original);
    SearchSettingsTestHelper.assetConfig(settings, Entity.AI_SKILL)
        .setSearchFields(
            List.of(
                new FieldBoost()
                    .withField("runtime")
                    .withBoost(runtime)
                    .withMatchType(FieldBoost.MatchType.STANDARD),
                new FieldBoost()
                    .withField(DOMAIN_FIELD)
                    .withBoost(domain)
                    .withMatchType(FieldBoost.MatchType.STANDARD)));
    return settings;
  }

  /**
   * Polls {@code /v1/search/query} until the boosted table is the top hit. The poll rides out the
   * settings-cache refresh and any per-query response-cache TTL, so the assertion proves the saved
   * change took effect without flaking on caching.
   */
  private static void awaitLiveTopHit(final String query, final String expectedId) {
    Awaitility.await("live search ranks the boosted tier first")
        .atMost(TIMEOUT)
        .pollInterval(POLL)
        .pollDelay(Duration.ZERO)
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              final List<String> ids =
                  SearchQueryHelper.probeIndex(server, TABLE_INDEX, query, 10).ids();
              assertThat(ids).as("live search for '%s' must return hits", query).isNotEmpty();
              assertThat(ids.get(0)).isEqualTo(expectedId);
            });
  }
}
