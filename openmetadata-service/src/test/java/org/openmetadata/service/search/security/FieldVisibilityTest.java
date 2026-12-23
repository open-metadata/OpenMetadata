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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class FieldVisibilityTest {
  private final FieldVisibility visibility =
      new FieldVisibility(FieldVisibility.DEFAULT_RULES, type -> null);

  @Test
  void emailIsHiddenFromAPlainUserOnTheUserIndex() {
    assertEquals(Set.of("email"), hidden(user(false, false), "user_search_index"));
    assertEquals(Set.of("email"), hidden(user(false, false), Entity.USER));
  }

  @Test
  void emailIsHiddenFromAPlainUserOnTheGlobalIndexes() {
    assertEquals(
        Set.of("email", "boundAssets", "usedByAgents", "usedByApplications"),
        hidden(user(false, false), SearchClient.GLOBAL_SEARCH_ALIAS));
    assertEquals(
        Set.of("email"), hidden(user(false, false), "table_search_index,user_search_index"));
    assertEquals(Set.of("email"), hidden(user(false, false), "user*"));
  }

  @Test
  void emailIsHiddenOnIndexesNamedWithTheClusterAlias() {
    FieldVisibility aliased =
        new FieldVisibility(FieldVisibility.DEFAULT_RULES, type -> null, () -> "openmetadata");
    SubjectContext plain = user(false, false);

    assertEquals(
        Set.of("email"),
        aliased.hiddenFields(AccessScope.forUser(plain), "openmetadata_user_search_index"));
    assertEquals(
        Set.of("email"),
        aliased.hiddenFields(AccessScope.forUser(plain), "remote:openmetadata_user_search_index"));
    assertEquals(
        Set.of("email"),
        aliased.hiddenFields(
            AccessScope.forUser(plain), "openmetadata_table_search_index,openmetadata_user*"));
  }

  @Test
  void anExcludedIndexDoesNotHideItsFields() {
    assertTrue(hidden(user(false, false), "table_search_index,-user_search_index").isEmpty());
  }

  @Test
  void emailIsVisibleToAdminsAndBots() {
    assertTrue(hidden(user(true, false), "user_search_index").isEmpty());
    assertTrue(hidden(user(false, true), "user_search_index").isEmpty());
    assertEquals(
        Set.of("boundAssets", "usedByAgents", "usedByApplications"),
        hidden(user(false, true), "all"));
    assertTrue(hidden(user(true, false), "all").isEmpty());
  }

  @Test
  void nothingIsHiddenOnIndexesThatCarryNoRestrictedField() {
    assertTrue(hidden(user(false, false), "table_search_index").isEmpty());
    assertTrue(hidden(user(false, false), null).isEmpty());
  }

  @Test
  void boundAssetsAreAdminOnlyIncludingForBots() {
    String index = Entity.ONTOLOGY_CONCEPT + "_search_index";

    assertEquals(Set.of("boundAssets"), hidden(user(false, false), index));
    assertEquals(Set.of("boundAssets"), hidden(user(false, true), index));
    assertTrue(hidden(user(true, false), index).isEmpty());
  }

  @ParameterizedTest
  @CsvSource({
    "llmModel, usedByAgents",
    "registry_prompt_template_search_index, usedByAgents",
    "registry_llm_model_search_index_rebuild_1700000000000, usedByAgents",
    "remote:registry_mcp_server_search_index, usedByApplications",
    "llmService, usedByAgents",
    "dataAsset, usedByApplications",
    "dataAssetEmbeddings, usedByAgents"
  })
  void historicConsumerListsAreHiddenOnRegistryAndSharedAliases(String index, String field)
      throws IOException {
    final Map<String, IndexMapping> mappings;
    try (var input = getClass().getResourceAsStream("/elasticsearch/indexMapping.json")) {
      mappings = JsonUtils.getObjectMapper().readValue(input, new TypeReference<>() {});
    }
    final var registry =
        new FieldVisibility(FieldVisibility.DEFAULT_RULES, mappings::get, () -> "registry");
    assertTrue(
        registry.hiddenFields(AccessScope.forUser(user(false, false)), index).contains(field));
    assertTrue(
        registry.hiddenFields(AccessScope.forUser(user(false, true)), index).contains(field));
  }

  @Test
  void systemScopeHidesNothing() {
    assertTrue(
        visibility
            .hiddenFields(AccessScope.system(SystemReason.UNIT_TEST), "user_search_index")
            .isEmpty());
  }

  private Set<String> hidden(SubjectContext subject, String index) {
    return visibility.hiddenFields(AccessScope.forUser(subject), index);
  }

  private static SubjectContext user(boolean admin, boolean bot) {
    return new SubjectContext(
        new User().withId(UUID.randomUUID()).withName("subject").withIsAdmin(admin).withIsBot(bot),
        null);
  }
}
