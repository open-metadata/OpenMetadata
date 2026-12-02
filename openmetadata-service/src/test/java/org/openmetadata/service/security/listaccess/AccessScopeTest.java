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
package org.openmetadata.service.security.listaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.security.PrivateSearchFields;
import org.openmetadata.service.security.CatalogPrincipal;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class AccessScopeTest {

  @Test
  void userScopeRequiresNonNullSubjectAndDetectsAdmin() {
    assertThrows(NullPointerException.class, () -> AccessScope.forUser(null));
    assertThrows(NullPointerException.class, () -> AccessScope.forSecurityContext(null));

    SubjectContext regular =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("alice").withIsAdmin(false), null);
    AccessScope userScope = AccessScope.forUser(regular);
    assertFalse(userScope.isSystem());
    assertEquals(regular, userScope.subjectOrNull());
    assertTrue(userScope.requiresUserPolicyPushdown());

    SubjectContext admin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true), null);
    AccessScope adminScope = AccessScope.forUser(admin);
    assertFalse(adminScope.isSystem());
    assertEquals(admin, adminScope.subjectOrNull());
    assertFalse(adminScope.requiresUserPolicyPushdown());
  }

  @Test
  void forSecurityContextResolvesImpersonatedNonAdminUserNotImpersonatingBot() {
    User alice =
        new User()
            .withId(UUID.randomUUID())
            .withName("alice-impersonated")
            .withIsAdmin(false)
            .withIsBot(false);
    User mcpBot =
        new User()
            .withId(UUID.randomUUID())
            .withName("mcp-impersonator-bot")
            .withIsAdmin(false)
            .withIsBot(true)
            .withAllowImpersonation(true);

    SubjectCache.invalidateUser(alice.getName());
    SubjectCache.invalidateUser(mcpBot.getName());
    SearchRepository searchRepo = org.mockito.Mockito.mock(SearchRepository.class);
    org.mockito.Mockito.when(searchRepo.getIndexMapping(Entity.USER))
        .thenReturn(
            IndexMapping.builder().indexName("user_search_index").alias(Entity.USER).build());
    org.mockito.Mockito.when(searchRepo.getIndexOrAliasName(Entity.USER))
        .thenReturn("user_search_index");
    ImpersonationContext.markValidated(mcpBot.getName(), alice.getName());
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      entityMock.when(Entity::getSearchRepository).thenReturn(searchRepo);
      entityMock
          .when(
              () ->
                  Entity.getEntityByName(
                      eq(Entity.USER), eq(alice.getName()), anyString(), any(Include.class)))
          .thenReturn(alice);
      entityMock
          .when(
              () ->
                  Entity.getEntityByName(
                      eq(Entity.USER), eq(mcpBot.getName()), anyString(), any(Include.class)))
          .thenReturn(mcpBot);

      CatalogSecurityContext impersonatedContext =
          new CatalogSecurityContext(
              new CatalogPrincipal(alice.getName(), "alice@example.com"),
              "https",
              "jwt",
              Set.of(),
              false,
              mcpBot.getName());

      AccessScope scope = AccessScope.forSecurityContext(impersonatedContext);
      assertFalse(scope.isSystem());
      assertTrue(scope.requiresUserPolicyPushdown());
      assertEquals(alice.getName(), scope.subjectOrNull().user().getName());
      assertFalse(scope.subjectOrNull().isBot(), "Impersonated human must not inherit bot flag");
      assertEquals(mcpBot.getName(), scope.subjectOrNull().impersonatedBy());
      assertFalse(
          PrivateSearchFields.matchesPrivateFields(scope.subjectOrNull(), Entity.USER),
          "Impersonated non-admin human must not inherit the bot's private-field access");
    } finally {
      ImpersonationContext.clear();
      SubjectCache.invalidateUser(alice.getName());
      SubjectCache.invalidateUser(mcpBot.getName());
    }
  }

  @Test
  void systemScopeRequiresNonBlankReasonAndRecordsAuditMetric() {
    assertThrows(NullPointerException.class, () -> AccessScope.system(null));
    assertThrows(IllegalArgumentException.class, () -> AccessScope.system(""));
    assertThrows(IllegalArgumentException.class, () -> AccessScope.system("   "));

    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    Metrics.addRegistry(registry);
    try {
      AccessScope systemScope = AccessScope.system("background-reindexing");
      assertTrue(systemScope.isSystem());
      assertNull(systemScope.subjectOrNull());
      assertFalse(systemScope.requiresUserPolicyPushdown());
      assertEquals(
          1.0,
          registry
              .counter(AccessScope.SYSTEM_SCOPE_METRIC, "reason", "background-reindexing")
              .count());
    } finally {
      Metrics.removeRegistry(registry);
    }
  }
}
