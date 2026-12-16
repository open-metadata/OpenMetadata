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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import java.util.Set;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.configuration.PolicyEnforcementSettings;
import org.openmetadata.schema.configuration.PolicyEnforcementToggle;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.resources.settings.SettingsCache;

/** Stubs the {@code rbacPreferences} setting on a {@code mockStatic(SettingsCache.class)}. */
public final class PolicyEnforcementStubs {
  private PolicyEnforcementStubs() {}

  public static void enforceSearch(MockedStatic<SettingsCache> settings, boolean enabled) {
    enforce(settings, enabled ? Set.of(PolicyEnforcement.Surface.SEARCH) : Set.of());
  }

  public static void enforce(
      MockedStatic<SettingsCache> settings, Set<PolicyEnforcement.Surface> enforced) {
    settings
        .when(
            () ->
                SettingsCache.getSettingOrDefault(
                    eq(SettingsType.RBAC_PREFERENCES), any(), eq(RbacPreferences.class)))
        .thenReturn(preferences(enforced));
  }

  /**
   * Replaces {@link PolicyEnforcement} so only {@code enforced} surfaces enforce. Close the returned
   * mock when the test ends.
   */
  public static MockedStatic<PolicyEnforcement> enforcing(PolicyEnforcement.Surface... enforced) {
    MockedStatic<PolicyEnforcement> mock = Mockito.mockStatic(PolicyEnforcement.class);
    for (PolicyEnforcement.Surface surface : enforced) {
      mock.when(() -> PolicyEnforcement.isEnforced(surface)).thenReturn(true);
    }
    return mock;
  }

  /**
   * Stores preferences enforcing only {@code enforced} behind {@code Entity.getSystemRepository()},
   * which every thread reads, unlike a static mock: use it when the code under test runs on a worker
   * thread. Closing restores the previous repository.
   */
  public static AutoCloseable storing(PolicyEnforcement.Surface... enforced) {
    SystemRepository previous = Entity.getSystemRepository();
    SystemRepository repository = Mockito.mock(SystemRepository.class);
    Mockito.when(repository.getConfigWithKey(SettingsType.RBAC_PREFERENCES.value()))
        .thenReturn(
            new Settings()
                .withConfigType(SettingsType.RBAC_PREFERENCES)
                .withConfigValue(preferences(Set.of(enforced))));
    Entity.setSystemRepository(repository);
    SettingsCache.invalidateSettings(SettingsType.RBAC_PREFERENCES.value());
    return () -> {
      Entity.setSystemRepository(previous);
      SettingsCache.invalidateSettings(SettingsType.RBAC_PREFERENCES.value());
    };
  }

  public static RbacPreferences preferences(Set<PolicyEnforcement.Surface> enforced) {
    return new RbacPreferences()
        .withPolicyEnforcement(
            new PolicyEnforcementSettings()
                .withSearch(toggle(enforced.contains(PolicyEnforcement.Surface.SEARCH)))
                .withKnowledgeGraph(
                    toggle(enforced.contains(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH)))
                .withListApis(toggle(enforced.contains(PolicyEnforcement.Surface.LIST_APIS))));
  }

  private static PolicyEnforcementToggle toggle(boolean enabled) {
    return new PolicyEnforcementToggle().withEnabled(enabled);
  }
}
