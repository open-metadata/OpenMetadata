/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.search.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.config.CacheConfiguration;
import org.openmetadata.service.dataInsight.DataInsightChartQuery;
import org.openmetadata.service.search.ReadOperation;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.ReadPolicyFactory;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.listaccess.TeamTree;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * The policy a Data Insights chart reads the snapshot copy under, built from real compiled
 * policies: who is filtered, who is not, and which policies the copy cannot judge.
 */
class ReadPolicyFactorySnapshotTest {
  private static final long DAY = 86_400_000L;
  private static final EntityReference FINANCE =
      new EntityReference()
          .withId(UUID.fromString("00000000-0000-0000-0000-000000000030"))
          .withType(Entity.DOMAIN)
          .withName("Finance")
          .withFullyQualifiedName("Finance");

  private SearchRepository previousSearchRepository;
  private RBACConditionEvaluator evaluator;

  @BeforeEach
  void setUp() {
    PolicyPushdownCache.resize(CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES);
    previousSearchRepository = Entity.getSearchRepository();
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getClusterAlias()).thenReturn("");
    when(searchRepository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(searchRepository.getKnownIndexNames())
        .thenReturn(
            Set.of(
                Entity.TABLE,
                "table_search_index",
                "all",
                "dataAsset",
                "di-data-assets-testcaseresult"));
    Entity.setSearchRepository(searchRepository);
    evaluator =
        new RBACConditionEvaluator(new OpenSearchQueryBuilderFactory(), emptyTree(), List::of);
  }

  @AfterEach
  void tearDown() {
    Entity.setSearchRepository(previousSearchRepository);
    PolicyPushdownCache.resize(CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES);
  }

  @Test
  void aRestrictedCallerReadsTheCopyUnderTheSnapshotRewrite() {
    ReadPolicy policy = snapshotPolicy(subject(allowAll(), denyUnowned(Entity.TABLE)), true);

    assertTrue(policy.readsSnapshot());
    assertFalse(policy.snapshot().unrestricted());
    assertTrue(policy.exact());
  }

  @Test
  void anAdminAndACallerWithTheSwitchOffAreNotFiltered() {
    SubjectContext admin = subject(allowAll(), denyUnowned(Entity.TABLE));
    when(admin.isAdmin()).thenReturn(true);
    SubjectContext restricted = subject(allowAll(), denyUnowned(Entity.TABLE));

    assertTrue(snapshotPolicy(admin, true).snapshot().unrestricted());
    assertTrue(snapshotPolicy(restricted, false).snapshot().unrestricted());
  }

  @Test
  void aSystemReadStaysCatalogWide() {
    ReadPolicy policy =
        factory(true).forRead(AccessScope.system(SystemReason.KPI_EVALUATION), snapshotChart());

    assertTrue(policy.snapshot().unrestricted());
    assertTrue(policy.exact());
  }

  @Test
  void aLiveChartKeepsTheLiveRenderingAndASearchOfTheCopyGetsTheCopys() {
    AccessScope scope = AccessScope.forUser(subject(allowAll(), denyUnowned(Entity.TABLE)));
    ReadPolicyFactory factory = factory(true);

    ReadPolicy live = factory.forRead(scope, chart(true));
    ReadPolicy liveSearch = factory.forRead(scope, search("table_search_index"));
    ReadPolicy copySearch = factory.forRead(scope, search("di-data-assets-table"));

    assertNull(live.snapshot());
    assertNull(liveSearch.snapshot());
    assertTrue(copySearch.readsSnapshot());
    assertFalse(copySearch.snapshot().unrestricted());
  }

  @Test
  void aFilteredReadOfAnythingButKnownLiveNamesOrTheCopyIsRefused() {
    AccessScope restricted = AccessScope.forUser(subject(allowAll(), denyUnowned(Entity.TABLE)));
    SubjectContext adminSubject = subject(allowAll());
    when(adminSubject.isAdmin()).thenReturn(true);

    for (String index :
        List.of(
            "di-data-assets-*,table_search_index",
            "*",
            "_all",
            "d*",
            ",",
            "<di-data-assets-table>",
            ".ds-di-data-assets-table-2026.12.10-000001",
            "*:di-data-assets-table")) {
      SearchException error =
          assertThrows(
              SearchException.class, () -> factory(true).forRead(restricted, search(index)));
      assertEquals(403, error.getResponse().getStatus(), index);
      assertNull(factory(false).forRead(restricted, search(index)).snapshot(), "switch off");
      assertNull(
          factory(true).forRead(AccessScope.forUser(adminSubject), search(index)).snapshot());
      assertNull(
          factory(true)
              .forRead(AccessScope.system(SystemReason.UNIT_TEST), search(index))
              .snapshot());
    }
  }

  @Test
  void everyIndexedReadOfTheCopyGetsTheCopysRendering() {
    AccessScope scope = AccessScope.forUser(subject(allowAll(), denyUnowned(Entity.TABLE)));
    String copy = "di-data-assets-table";
    List<ReadOperation<?>> reads =
        List.of(
            search(copy),
            new ReadOperation.SearchForExport(new SearchRequest().withIndex(copy).withQuery("*")),
            new ReadOperation.Aggregate(
                new AggregationRequest().withIndex(copy).withFieldName("x")),
            new ReadOperation.RawAggregate("*", copy, null, null),
            new ReadOperation.GenericAggregate("*", copy, null),
            new ReadOperation.CountByType(new SearchRequest().withQuery("*"), copy),
            new ReadOperation.FieldLookup(
                "name",
                "x",
                copy,
                new ReadOperation.Page(0, 10),
                ReadOperation.FieldOptions.simple(false)));
    for (ReadOperation<?> read : reads) {
      assertTrue(
          factory(true).forRead(scope, read).readsSnapshot(), read.getClass().getSimpleName());
    }
  }

  private static ReadOperation.Search search(String index) {
    return new ReadOperation.Search(new SearchRequest().withIndex(index).withQuery("*"));
  }

  private static ReadOperation.Search search(String index, SearchAccessDecision decision) {
    return new ReadOperation.Search(new SearchRequest().withIndex(index).withQuery("*"), decision);
  }

  /**
   * A search keeps the decision captured when its request started, so a switch turned off
   * mid-request does not lift the filter.
   */
  @Test
  void aSearchCapturedAsEnforcedIsFilteredAndRefusedWithTheSwitchNowOff() {
    AccessScope scope = AccessScope.forUser(subject(allowAll(), denyUnowned(Entity.TABLE)));
    ReadPolicyFactory switchOff = factory(false);

    ReadPolicy copy =
        switchOff.forRead(scope, search("di-data-assets-*", SearchAccessDecision.ENFORCED));
    SearchException refused =
        assertThrows(
            SearchException.class,
            () -> switchOff.forRead(scope, search("*", SearchAccessDecision.ENFORCED)));

    assertTrue(copy.readsSnapshot());
    assertFalse(copy.snapshot().unrestricted());
    assertEquals(403, refused.getResponse().getStatus());
  }

  /**
   * A search captured while the switch was off stays unfiltered, so a switch turned on
   * mid-request does not refuse it.
   */
  @Test
  void aSearchCapturedAsNotEnforcedIsNeitherFilteredNorRefusedWithTheSwitchNowOn() {
    AccessScope scope = AccessScope.forUser(subject(allowAll(), denyUnowned(Entity.TABLE)));
    ReadPolicyFactory switchOn = factory(true);

    ReadPolicy copy =
        switchOn.forRead(scope, search("di-data-assets-*", SearchAccessDecision.NOT_ENFORCED));
    ReadPolicy everything = switchOn.forRead(scope, search("*", SearchAccessDecision.NOT_ENFORCED));

    assertTrue(copy.snapshot().unrestricted());
    assertTrue(copy.exact());
    assertNull(everything.snapshot());
  }

  @Test
  void anOwnerPolicyLeavesOutIndexesWhoseOwnersAreNotNestedAndIsNotExact() {
    AccessScope scope = AccessScope.forUser(subject(allowAll(), denyUnowned(Entity.TABLE)));
    List<String> asked = new ArrayList<>();
    ReadPolicyFactory factory =
        new ReadPolicyFactory(
            evaluator,
            FieldVisibility.defaults(),
            () -> true,
            index -> {
              asked.add(index);
              return new NonNestedOwnerIndexes.Found(Set.of(".ds-di-data-assets-table-old"), false);
            });

    ReadPolicy chart = factory.forRead(scope, snapshotChart());

    assertEquals(Set.of(".ds-di-data-assets-table-old"), chart.snapshot().excludedIndexes());
    assertFalse(chart.exact(), "rows of the excluded index are missing from a count");
    assertEquals(List.of(snapshotChart().index()), asked);
  }

  @Test
  void anOwnerPolicyReadsNoRowsWhenEveryIndexItReachesHasOwnersThatAreNotNested() {
    AccessScope scope = AccessScope.forUser(subject(allowAll(), denyUnowned(Entity.TABLE)));
    Set<String> legacy = Set.of(".ds-di-data-assets-table-old");
    ReadPolicyFactory factory =
        new ReadPolicyFactory(
            evaluator,
            FieldVisibility.defaults(),
            () -> true,
            index -> new NonNestedOwnerIndexes.Found(legacy, true));

    ReadPolicy chart = factory.forRead(scope, snapshotChart());

    assertTrue(chart.snapshot().partitions().isEmpty(), "no owner condition is sent");
    assertFalse(chart.snapshot().unrestricted());
    assertEquals(legacy, chart.snapshot().excludedIndexes());
    assertFalse(chart.exact());
  }

  @Test
  void aPolicyWithoutOwnerConditionsReadsEveryIndexWithoutLookingAtTheMapping() {
    AccessScope typeDenied = AccessScope.forUser(subject(allowAll(), deny(null, Entity.TABLE)));
    SubjectContext adminSubject = subject(allowAll(), denyUnowned(Entity.TABLE));
    when(adminSubject.isAdmin()).thenReturn(true);
    List<String> asked = new ArrayList<>();
    ReadPolicyFactory factory =
        new ReadPolicyFactory(
            evaluator,
            FieldVisibility.defaults(),
            () -> true,
            index -> {
              asked.add(index);
              return new NonNestedOwnerIndexes.Found(Set.of(".ds-di-data-assets-table-old"), false);
            });

    ReadPolicy restricted = factory.forRead(typeDenied, snapshotChart());
    ReadPolicy admin = factory.forRead(AccessScope.forUser(adminSubject), snapshotChart());

    assertTrue(restricted.snapshot().excludedIndexes().isEmpty());
    assertTrue(restricted.exact());
    assertTrue(admin.snapshot().unrestricted());
    assertTrue(asked.isEmpty(), "only an owner condition depends on the owners mapping");
  }

  @Test
  void theSnapshotExactnessIsIndependentOfTheLiveExactness() {
    SubjectContext reviewerLimited =
        subject(allowAll(), deny("!isReviewer()", Entity.DATA_PRODUCT));
    AccessScope scope = AccessScope.forUser(reviewerLimited);

    ReadPolicy live = factory(true).forRead(scope, chart(true));
    ReadPolicy snapshot = factory(true).forRead(scope, snapshotChart());

    assertTrue(live.exact(), "the live indexes hold every reviewer");
    assertFalse(snapshot.exact(), "the copy does not hold a data product's reviewers");
  }

  @Test
  void theRewriteIsCachedPerSubject() {
    SubjectContext subject = subject(allowAll(), denyUnowned(Entity.TABLE));

    assertSame(
        evaluator.compileSnapshotRewrite(subject), evaluator.compileSnapshotRewrite(subject));
  }

  /**
   * How often the copy refuses: of the policy shapes the tests use, those whose rules reach an
   * attribute the copy does not hold are refused, every other one is answered. A rule over all
   * resources is answered: the test case rows it cannot judge are left out (default 6).
   */
  @Test
  void theFixturePoliciesTheCopyCannotJudgeAreRefused() {
    Map<String, List<CompiledRule>> fixtures = new LinkedHashMap<>();
    fixtures.put("allow all", List.of(allowAll()));
    fixtures.put("owner deny on table", List.of(allowAll(), denyUnowned(Entity.TABLE)));
    fixtures.put("owner deny on schema", List.of(allowAll(), denyUnowned(Entity.DATABASE_SCHEMA)));
    fixtures.put("owner deny on all", List.of(allowAll(), denyUnowned(Entity.ALL_RESOURCES)));
    fixtures.put("domain deny on table", List.of(allowAll(), deny("!hasDomain()", Entity.TABLE)));
    fixtures.put(
        "tier deny on schema",
        List.of(allowAll(), deny("matchAnyTag('Tier.Tier1')", Entity.DATABASE_SCHEMA)));
    fixtures.put(
        "tag deny on table",
        List.of(allowAll(), deny("matchAnyTag('PII.Sensitive')", Entity.TABLE)));
    fixtures.put(
        "reviewer deny on glossary term",
        List.of(allowAll(), deny("!isReviewer()", Entity.GLOSSARY_TERM)));
    fixtures.put(
        "reviewer deny on data product",
        List.of(allowAll(), deny("!isReviewer()", Entity.DATA_PRODUCT)));
    fixtures.put(
        "resource deny on schema", List.of(allowAll(), deny(null, Entity.DATABASE_SCHEMA)));
    fixtures.put(
        "domain-only access (DomainOnlyAccessPolicy)",
        List.of(
            rule(Rule.Effect.ALLOW, "hasDomain()", Entity.ALL_RESOURCES),
            deny("!hasDomain()", Entity.ALL_RESOURCES)));

    List<String> refused = new ArrayList<>();
    fixtures.forEach(
        (name, rules) -> {
          if (!snapshotPolicy(subject(rules.toArray(CompiledRule[]::new)), true).exact()) {
            refused.add(name);
          }
        });

    assertEquals(
        List.of("tag deny on table", "reviewer deny on data product"),
        refused,
        refused.size() + " of " + fixtures.size() + " fixture policies are refused");
  }

  private ReadPolicy snapshotPolicy(SubjectContext subject, boolean searchSwitch) {
    return factory(searchSwitch).forRead(AccessScope.forUser(subject), snapshotChart());
  }

  private ReadPolicyFactory factory(boolean searchSwitch) {
    return new ReadPolicyFactory(
        evaluator,
        FieldVisibility.defaults(),
        () -> searchSwitch,
        index -> NonNestedOwnerIndexes.Found.NONE);
  }

  private static ReadOperation.DataInsightChart snapshotChart() {
    return chart(false);
  }

  private static ReadOperation.DataInsightChart chart(boolean live) {
    return new ReadOperation.DataInsightChart(
        DataInsightChartQuery.of(new DataInsightCustomChart().withName("chart"), 0, DAY, live));
  }

  private static CompiledRule allowAll() {
    return rule(Rule.Effect.ALLOW, null, Entity.ALL_RESOURCES);
  }

  private static CompiledRule denyUnowned(String resource) {
    return deny("!isOwner()", resource);
  }

  private static CompiledRule deny(String condition, String resource) {
    return rule(Rule.Effect.DENY, condition, resource);
  }

  private static CompiledRule rule(Rule.Effect effect, String condition, String resource) {
    return new CompiledRule(
        new Rule()
            .withName("rule")
            .withEffect(effect)
            .withResources(List.of(resource))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withCondition(condition));
  }

  private static SubjectContext subject(CompiledRule... rules) {
    User user =
        new User()
            .withId(UUID.randomUUID())
            .withName("caller-" + UUID.randomUUID())
            .withDomains(List.of(FINANCE));
    SubjectContext.PolicyContext policyContext = mock(SubjectContext.PolicyContext.class);
    when(policyContext.getEntityType()).thenReturn(Entity.ROLE);
    when(policyContext.getEntityName()).thenReturn("Restricted");
    when(policyContext.getRules()).thenReturn(List.of(rules));
    SubjectContext subject = mock(SubjectContext.class);
    when(subject.user()).thenReturn(user);
    when(subject.getPolicies(any())).thenAnswer(invocation -> List.of(policyContext).iterator());
    return subject;
  }

  private static Supplier<TeamTree> emptyTree() {
    TeamTree tree =
        new TeamTree() {
          @Override
          public TeamSubtree subtreeOf(String teamName) {
            return new TeamSubtree(Set.of(), true);
          }

          @Override
          public TeamSubtree subtreeOf(UUID teamId) {
            return new TeamSubtree(Set.of(teamId), true);
          }
        };
    return () -> tree;
  }
}
