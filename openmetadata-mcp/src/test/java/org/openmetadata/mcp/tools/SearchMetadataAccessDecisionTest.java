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
package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.spec.McpSchema;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.configuration.PolicyEnforcementSettings;
import org.openmetadata.schema.configuration.PolicyEnforcementToggle;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchEngine;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationAuthorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.policyevaluator.SubjectCache;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class SearchMetadataAccessDecisionTest {
  private static final String TOOL = "search_metadata";
  private static final Map<String, Object> PARAMS =
      Map.of("entityType", Entity.TABLE, "ignorePersonaScope", true);

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void keywordReadUsesTheServerDecisionWhileMcpUsesTheLiveSwitch(boolean capturedOn)
      throws Exception {
    AtomicBoolean searchSwitch = new AtomicBoolean(capturedOn);
    SearchEngine engine = mock(SearchEngine.class);
    when(engine.execute(any(), any()))
        .thenAnswer(invocation -> responseFor(invocation.getArgument(1)));
    SearchRepository repository = repository(engine);
    Authorizer authorizer = mock(Authorizer.class);
    SearchMetadataTool tool = new SearchMetadataTool();

    try (var settings = mockStatic(SettingsCache.class);
        var users = mockStatic(SubjectCache.class);
        var impersonation = mockStatic(ImpersonationAuthorizer.class);
        var entities = mockStatic(Entity.class)) {
      entities.when(Entity::getSearchRepository).thenReturn(repository);
      settings
          .when(
              () ->
                  SettingsCache.getSettingOrDefault(
                      eq(SettingsType.RBAC_PREFERENCES),
                      any(RbacPreferences.class),
                      eq(RbacPreferences.class)))
          .thenAnswer(ignored -> preferences(searchSwitch.get()));

      SearchAccessDecision decision = SearchAccessDecision.capture();
      searchSwitch.set(!capturedOn);
      for (String caller : List.of("member", "admin", "bot", "impersonated")) {
        boolean admin = "admin".equals(caller);
        boolean bot = "bot".equals(caller);
        String actingBot = "impersonated".equals(caller) ? "bot" : null;
        User user = spy(new User().withName(caller).withIsAdmin(admin).withIsBot(bot));
        doReturn(new EntityReference().withName(caller).withType(Entity.USER))
            .when(user)
            .getEntityReference();
        users.when(() -> SubjectCache.getUserContext(caller)).thenReturn(user);
        CatalogSecurityContext context =
            new CatalogSecurityContext(() -> caller, "https", "Bearer", Set.of(), bot, actingBot);
        Map<String, Object> internal = tool.execute(authorizer, context, PARAMS, decision);

        McpSchema.CallToolRequest request =
            McpSchema.CallToolRequest.builder(TOOL)
                .arguments(
                    Map.of(
                        "entityType",
                        Entity.TABLE,
                        "ignorePersonaScope",
                        true,
                        "searchAccessDecision",
                        decision.name()))
                .build();
        McpSchema.CallToolResult external =
            new DefaultToolContext().callTool(authorizer, null, TOOL, context, request);
        assertFalse(Boolean.TRUE.equals(external.isError()), caller);
        assertEquals(
            !capturedOn && !admin ? 0 : 1,
            ((Map<?, ?>) external.structuredContent()).get("totalFound"),
            caller);
        assertEquals(capturedOn && !admin ? 0 : 1, internal.get("totalFound"), caller);
      }
    }
  }

  private static SearchRepository repository(SearchEngine engine) throws Exception {
    SearchRepository repository = mock(SearchRepository.class);
    SearchClient client = mock(SearchClient.class);
    when(client.searchEngine()).thenReturn(engine);
    when(client.getRbacConditionEvaluator())
        .thenReturn(new RBACConditionEvaluator(new OpenSearchQueryBuilderFactory()));
    when(repository.getSearchClient()).thenReturn(client);
    when(repository.getIndexMapping(Entity.TABLE)).thenReturn(IndexMapping.builder().build());
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    when(repository.getEntityTypesForIndex(Entity.TABLE)).thenReturn(List.of(Entity.TABLE));
    // Search access control refuses reads of an index it does not know.
    when(repository.getKnownIndexNames()).thenReturn(Set.of(Entity.TABLE));
    doCallRealMethod().when(repository).getSearchGateway();
    doCallRealMethod().when(repository).search(any(SearchRequest.class), any(SubjectContext.class));
    doCallRealMethod()
        .when(repository)
        .search(
            any(SearchRequest.class), any(SubjectContext.class), any(SearchAccessDecision.class));
    return repository;
  }

  private static RbacPreferences preferences(boolean enabled) {
    return new RbacPreferences()
        .withPolicyEnforcement(
            new PolicyEnforcementSettings()
                .withSearch(new PolicyEnforcementToggle().withEnabled(enabled)));
  }

  private static Response responseFor(ReadPolicy policy) {
    boolean denied = RowPredicate.FALSE.equals(policy.rows());
    List<?> hits =
        denied
            ? List.of()
            : List.of(
                Map.of(
                    "_source",
                    Map.of(
                        "name",
                        "sample",
                        "fullyQualifiedName",
                        "service.db.schema.sample",
                        "entityType",
                        Entity.TABLE)));
    return Response.ok(Map.of("hits", Map.of("total", Map.of("value", hits.size()), "hits", hits)))
        .build();
  }
}
