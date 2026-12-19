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

package org.openmetadata.service.migration.utils.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.utils.JsonUtils;

class RbacPreferencesMigrationTest {

  private static ObjectNode json(String text) {
    return (ObjectNode) JsonUtils.readTree(text);
  }

  @Test
  void takeRemovesTheLegacyFlagAndReturnsItsValue() {
    ObjectNode searchSettings =
        json("{\"globalSettings\":{\"enableAccessControl\":true,\"maxResultHits\":10000}}");

    assertEquals(Optional.of(true), RbacPreferencesMigration.take(searchSettings));
    assertFalse(searchSettings.path("globalSettings").has("enableAccessControl"));
    assertEquals(10000, searchSettings.path("globalSettings").path("maxResultHits").asInt());
  }

  @Test
  void takeLeavesSettingsWithoutTheFlagUnchanged() {
    ObjectNode searchSettings = json("{\"globalSettings\":{\"maxResultHits\":10000}}");

    assertEquals(Optional.empty(), RbacPreferencesMigration.take(searchSettings));
    assertEquals(Optional.empty(), RbacPreferencesMigration.take(json("{}")));
  }

  @Test
  void withSearchCreatesPreferencesThatDeserializeWithTheMigratedValue() {
    ObjectNode preferences = RbacPreferencesMigration.withSearch(null, true);

    RbacPreferences parsed = JsonUtils.readValue(preferences.toString(), RbacPreferences.class);
    assertTrue(parsed.getPolicyEnforcement().getSearch().getEnabled());
  }

  @Test
  void withSearchKeepsAToggleAlreadySavedThroughTheNewEndpoint() {
    ObjectNode stored =
        json(
            "{\"policyEnforcement\":{\"search\":{\"enabled\":false},"
                + "\"listApis\":{\"enabled\":true}}}");

    ObjectNode preferences = RbacPreferencesMigration.withSearch(stored, true);

    assertFalse(preferences.path("policyEnforcement").path("search").path("enabled").asBoolean());
    assertTrue(preferences.path("policyEnforcement").path("listApis").path("enabled").asBoolean());
  }

  @Test
  void withSearchAddsSearchNextToOtherStoredToggles() {
    ObjectNode stored = json("{\"policyEnforcement\":{\"knowledgeGraph\":{\"enabled\":true}}}");

    ObjectNode preferences = RbacPreferencesMigration.withSearch(stored, true);

    assertTrue(preferences.path("policyEnforcement").path("search").path("enabled").asBoolean());
    assertTrue(
        preferences.path("policyEnforcement").path("knowledgeGraph").path("enabled").asBoolean());
  }
}
