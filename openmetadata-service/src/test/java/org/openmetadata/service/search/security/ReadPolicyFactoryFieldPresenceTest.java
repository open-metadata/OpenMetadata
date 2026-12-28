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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.config.CacheConfiguration;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.ReadPolicyFactory;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.listaccess.TeamTree;
import org.openmetadata.service.security.listaccess.TeamTree.TeamSubtree;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * {@code ReadPolicyFactory} resolves {@link IndexFieldPresence} from the requested index so the
 * pushed-down RBAC filter fails closed on time-series indices that map no top-level {@code owners}
 * / {@code domains}, and keeps the fields mapped everywhere the search UI reads.
 */
class ReadPolicyFactoryFieldPresenceTest {
  private SearchRepository previousSearchRepository;

  @BeforeEach
  void setUp() {
    PolicyPushdownCache.resize(CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES);
    previousSearchRepository = Entity.getSearchRepository();
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getClusterAlias()).thenReturn("");
    when(searchRepository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    // Entity tokens resolve to a single canonical type the way getIndexOrAliasName bypasses alias
    // expansion; aliases that reach several types resolve to all of them.
    when(searchRepository.getEntityTypesForIndex("mcpExecution"))
        .thenReturn(List.of(Entity.MCP_EXECUTION));
    when(searchRepository.getEntityTypesForIndex("testCaseResult"))
        .thenReturn(List.of(Entity.TEST_CASE_RESULT));
    when(searchRepository.getEntityTypesForIndex("testCaseResolutionStatus"))
        .thenReturn(List.of(Entity.TEST_CASE_RESOLUTION_STATUS));
    when(searchRepository.getEntityTypesForIndex("mcpServer"))
        .thenReturn(List.of(Entity.MCP_SERVER));
    when(searchRepository.getEntityTypesForIndex("table")).thenReturn(List.of(Entity.TABLE));
    when(searchRepository.getEntityTypesForIndex("all"))
        .thenReturn(List.of(Entity.TABLE, Entity.DASHBOARD, Entity.MCP_SERVER));
    when(searchRepository.getEntityTypesForIndex("")).thenReturn(List.of());
    Entity.setSearchRepository(searchRepository);
  }

  @AfterEach
  void tearDown() {
    Entity.setSearchRepository(previousSearchRepository);
    PolicyPushdownCache.resize(CacheConfiguration.DEFAULT_RBAC_CACHE_MAX_ENTRIES);
  }

  @Test
  void mcpExecutionResolvesOwnersAndDomainsUnmapped() {
    ReadPolicy policy = readUnder(domainOnlyCaller(), "mcpExecution");
    assertFalse(policy.fieldPresence().ownersMapped(), "mcpExecution maps no top-level owners");
    assertFalse(policy.fieldPresence().domainsMapped(), "mcpExecution maps no top-level domains");
    // The factory threads field presence to the renderer and folds the field-aware inexactness
    // into ReadPolicy.exact (asserted in SearchPolicyPushdownUnmappedFieldTest): the caller's
    // hasDomain() references the unmapped domains field, so an exact count/aggregate on
    // mcpExecution fails closed (forbidden) rather than returning an empty result labelled exact.
    assertFalse(
        policy.exact(),
        "mcpExecution read whose policy references the unmapped domains field must be inexact");
  }

  @Test
  void testCaseResultAndResolutionStatusResolveOwnersUnmappedDomainsMapped() {
    for (String index : List.of("testCaseResult", "testCaseResolutionStatus")) {
      ReadPolicy policy = readUnder(domainOnlyCaller(), index);
      assertFalse(policy.fieldPresence().ownersMapped(), index + " maps no top-level owners");
      assertTrue(policy.fieldPresence().domainsMapped(), index + " maps a top-level domains field");
      // hasDomain() references domains, which stay mapped here, so the policy stays exact.
      assertTrue(
          policy.exact(), index + " must stay exact when its policy's domains field is mapped");
    }
  }

  @Test
  void mcpServerAndTableAndAllAliasKeepBothFieldsMapped() {
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(new OpenSearchQueryBuilderFactory(), emptyTree(), List::of);
    ReadPolicyFactory factory =
        new ReadPolicyFactory(evaluator, FieldVisibility.defaults(), () -> true);
    for (String index : List.of("mcpServer", "table", "all")) {
      SubjectContext subject = domainOnlyCaller();
      ReadPolicy policy = factory.forRead(AccessScope.forUser(subject), index);
      assertTrue(policy.fieldPresence().ownersMapped(), index + " must keep owners mapped");
      assertTrue(policy.fieldPresence().domainsMapped(), index + " must keep domains mapped");
      assertTrue(policy.exact(), index + " must stay exact when both fields are mapped");
    }
  }

  @Test
  void unknownIndexDefaultsToMappedRatherThanRefusing() {
    ReadPolicy policy = readUnder(domainOnlyCaller(), "");
    assertEquals(IndexFieldPresence.MAPPED, policy.fieldPresence());
    assertTrue(policy.exact(), "an unrecognised index keeps the cached predicate's exactness");
  }

  private static ReadPolicy readUnder(SubjectContext subject, String index) {
    RBACConditionEvaluator evaluator =
        new RBACConditionEvaluator(new OpenSearchQueryBuilderFactory(), emptyTree(), List::of);
    return new ReadPolicyFactory(evaluator, FieldVisibility.defaults(), () -> true)
        .forRead(AccessScope.forUser(subject), index);
  }

  private static SubjectContext domainOnlyCaller() {
    EntityReference finance =
        new EntityReference()
            .withId(UUID.fromString("00000000-0000-0000-0000-000000000030"))
            .withType(Entity.DOMAIN)
            .withName("Finance")
            .withFullyQualifiedName("Finance");
    return subject(
        new CompiledRule(
            new Rule()
                .withName("DomainOnlyAccess")
                .withEffect(Rule.Effect.ALLOW)
                .withResources(List.of(Entity.ALL_RESOURCES))
                .withOperations(List.of(MetadataOperation.VIEW_BASIC))
                .withCondition("hasDomain()")),
        finance);
  }

  private static SubjectContext subject(CompiledRule rule, EntityReference domain) {
    User user =
        new User()
            .withId(UUID.randomUUID())
            .withName("caller-" + UUID.randomUUID())
            .withDomains(List.of(domain));
    SubjectContext.PolicyContext policyContext = mock(SubjectContext.PolicyContext.class);
    when(policyContext.getEntityType()).thenReturn(Entity.ROLE);
    when(policyContext.getEntityName()).thenReturn("DomainOnlyRole");
    when(policyContext.getRules()).thenReturn(List.of(rule));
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
