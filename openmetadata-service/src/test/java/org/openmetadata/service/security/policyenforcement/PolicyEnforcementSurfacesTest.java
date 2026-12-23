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
package org.openmetadata.service.security.policyenforcement;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.KnowledgeGraphAccess;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.security.listaccess.ListAccess;
import org.openmetadata.service.security.listaccess.PolicyPushdownCache;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement.Surface;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Each surface's enforcement point honours its own {@code rbacPreferences} toggle. */
class PolicyEnforcementSurfacesTest {
  private static final List<MetadataOperation> VIEW = List.of(MetadataOperation.VIEW_BASIC);

  private static SubjectContext subject(boolean admin) {
    return new SubjectContext(
        new User().withId(UUID.randomUUID()).withName(admin ? "admin" : "alice").withIsAdmin(admin),
        null);
  }

  @Test
  void searchFollowsTheSearchToggle() {
    try (MockedStatic<PolicyEnforcement> off = PolicyEnforcementStubs.enforcing()) {
      assertFalse(SearchUtils.isAccessControlEnabled());
    }
    try (MockedStatic<PolicyEnforcement> on = PolicyEnforcementStubs.enforcing(Surface.SEARCH)) {
      assertTrue(SearchUtils.isAccessControlEnabled());
    }
  }

  @Test
  void knowledgeGraphPushesPoliciesDownOnlyForNonAdminUsersWhileEnforced() {
    AccessScope user = AccessScope.forUser(subject(false));
    AccessScope admin = AccessScope.forUser(subject(true));
    AccessScope system = AccessScope.system(AccessScope.SystemReason.SEARCH_REINDEXING);

    try (MockedStatic<PolicyEnforcement> off = PolicyEnforcementStubs.enforcing(Surface.SEARCH)) {
      assertFalse(KnowledgeGraphAccess.filtersFor(user));
    }
    try (MockedStatic<PolicyEnforcement> on =
        PolicyEnforcementStubs.enforcing(Surface.KNOWLEDGE_GRAPH)) {
      assertTrue(KnowledgeGraphAccess.filtersFor(user));
      assertFalse(KnowledgeGraphAccess.filtersFor(admin));
      assertFalse(KnowledgeGraphAccess.filtersFor(system));
    }
  }

  @Test
  void listApisOffKeepsThePerRowCheckWhereARuleCouldRefuseARow() {
    SubjectContext alice = subject(false);
    try (MockedStatic<PolicyEnforcement> off = PolicyEnforcementStubs.enforcing(Surface.SEARCH);
        MockedStatic<RowDecisionGate> gate = mockStatic(RowDecisionGate.class);
        MockedStatic<PolicyPushdownCache> cache = mockStatic(PolicyPushdownCache.class)) {
      gate.when(() -> RowDecisionGate.mayDiffer(alice, Entity.TABLE, VIEW)).thenReturn(true);
      assertSame(CallerScope.eachRowChecked(), ListAccess.forCaller(alice, Entity.TABLE, VIEW));

      gate.when(() -> RowDecisionGate.mayDiffer(alice, Entity.TABLE, VIEW)).thenReturn(false);
      assertSame(CallerScope.allRows(), ListAccess.forCaller(alice, Entity.TABLE, VIEW));

      cache.verifyNoInteractions();
    }
  }

  @Test
  void listApisOnCompilesTheCallersPoliciesIntoSql() {
    SubjectContext alice = subject(false);
    CallerScope compiled = CallerScope.eachRowChecked();
    try (MockedStatic<PolicyEnforcement> on = PolicyEnforcementStubs.enforcing(Surface.LIST_APIS);
        MockedStatic<PolicyPushdownCache> cache = mockStatic(PolicyPushdownCache.class)) {
      cache
          .when(() -> PolicyPushdownCache.getForSql(anyString(), any(), any()))
          .thenReturn(compiled);

      assertSame(compiled, ListAccess.forCaller(alice, Entity.TABLE, VIEW));
      cache.verify(() -> PolicyPushdownCache.getForSql(anyString(), any(), any()));
    }
  }

  @Test
  void adminsListEveryRowWhicheverTheToggle() {
    SubjectContext admin = subject(true);
    try (MockedStatic<PolicyEnforcement> on = PolicyEnforcementStubs.enforcing(Surface.LIST_APIS)) {
      assertSame(CallerScope.allRows(), ListAccess.forCaller(admin, Entity.TABLE, VIEW));
    }
    try (MockedStatic<PolicyEnforcement> off = PolicyEnforcementStubs.enforcing()) {
      assertSame(CallerScope.allRows(), ListAccess.forCaller(admin, Entity.TABLE, VIEW));
    }
  }
}
