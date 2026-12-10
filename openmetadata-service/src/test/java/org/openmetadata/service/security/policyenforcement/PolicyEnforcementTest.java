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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.configuration.PolicyEnforcementSettings;
import org.openmetadata.schema.configuration.PolicyEnforcementToggle;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement.Surface;

class PolicyEnforcementTest {

  @ParameterizedTest
  @EnumSource(Surface.class)
  void eachSurfaceReadsOnlyItsOwnToggle(Surface surface) {
    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      PolicyEnforcementStubs.enforce(settings, Set.of(surface));

      for (Surface other : Surface.values()) {
        assertEquals(other == surface, PolicyEnforcement.isEnforced(other), other.name());
      }
    }
  }

  @Test
  void nothingIsEnforcedWhenThePreferencesWereNeverSaved() {
    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      settings
          .when(
              () ->
                  SettingsCache.getSettingOrDefault(
                      eq(SettingsType.RBAC_PREFERENCES), any(), eq(RbacPreferences.class)))
          .thenReturn(null);

      Arrays.stream(Surface.values())
          .forEach(surface -> assertFalse(PolicyEnforcement.isEnforced(surface)));
      assertEquals(PolicyEnforcement.defaults(), PolicyEnforcement.current());
    }
  }

  @Test
  void aSurfaceMissingFromSavedPreferencesIsNotEnforced() {
    RbacPreferences onlySearch =
        new RbacPreferences()
            .withPolicyEnforcement(
                new PolicyEnforcementSettings()
                    .withSearch(new PolicyEnforcementToggle().withEnabled(true)));
    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      settings
          .when(
              () ->
                  SettingsCache.getSettingOrDefault(
                      eq(SettingsType.RBAC_PREFERENCES), any(), eq(RbacPreferences.class)))
          .thenReturn(onlySearch);

      assertTrue(PolicyEnforcement.isEnforced(Surface.SEARCH));
      assertFalse(PolicyEnforcement.isEnforced(Surface.KNOWLEDGE_GRAPH));
      assertFalse(PolicyEnforcement.isEnforced(Surface.LIST_APIS));
      RbacPreferences current = PolicyEnforcement.current();
      assertTrue(current.getPolicyEnforcement().getSearch().getEnabled());
      assertFalse(current.getPolicyEnforcement().getKnowledgeGraph().getEnabled());
      assertFalse(current.getPolicyEnforcement().getListApis().getEnabled());
    }
  }

  @Test
  void defaultsHoldEverySurfaceSwitchedOff() {
    RbacPreferences defaults = PolicyEnforcement.defaults();
    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      PolicyEnforcementStubs.enforce(settings, EnumSet.noneOf(Surface.class));
      assertEquals(defaults, PolicyEnforcement.current());
    }
  }
}
