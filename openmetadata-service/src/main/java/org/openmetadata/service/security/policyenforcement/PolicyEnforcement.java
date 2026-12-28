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

import java.util.Optional;
import java.util.function.Function;
import org.openmetadata.schema.configuration.PolicyEnforcementSettings;
import org.openmetadata.schema.configuration.PolicyEnforcementToggle;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.service.resources.settings.SettingsCache;

/**
 * Reads the {@code rbacPreferences} setting that decides, per surface, whether the caller's roles
 * and policies are enforced where metadata is returned
 * (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface).
 */
public final class PolicyEnforcement {

  /** A surface that returns metadata and can enforce the caller's policies on it. */
  public enum Surface {
    SEARCH(PolicyEnforcementSettings::getSearch),
    KNOWLEDGE_GRAPH(PolicyEnforcementSettings::getKnowledgeGraph),
    LIST_APIS(PolicyEnforcementSettings::getListApis);

    private final Function<PolicyEnforcementSettings, PolicyEnforcementToggle> toggle;

    Surface(Function<PolicyEnforcementSettings, PolicyEnforcementToggle> toggle) {
      this.toggle = toggle;
    }

    public boolean enabledIn(RbacPreferences preferences) {
      return Optional.ofNullable(preferences)
          .map(RbacPreferences::getPolicyEnforcement)
          .map(toggle)
          .map(PolicyEnforcementToggle::getEnabled)
          .orElse(Boolean.FALSE);
    }
  }

  private PolicyEnforcement() {}

  /** Whether the caller's policies are enforced on {@code surface}. Unset means not enforced. */
  public static boolean isEnforced(Surface surface) {
    return surface.enabledIn(current());
  }

  /** The stored preferences with every surface present; one never saved is off. */
  public static RbacPreferences current() {
    return complete(
        SettingsCache.getSettingOrDefault(
            SettingsType.RBAC_PREFERENCES, defaults(), RbacPreferences.class));
  }

  /** {@code stored} with every surface present; a surface it leaves out is off. */
  public static RbacPreferences complete(RbacPreferences stored) {
    PolicyEnforcementSettings enforcement =
        Optional.ofNullable(stored)
            .map(RbacPreferences::getPolicyEnforcement)
            .orElseGet(PolicyEnforcementSettings::new);
    return new RbacPreferences()
        .withPolicyEnforcement(
            new PolicyEnforcementSettings()
                .withSearch(orOff(enforcement.getSearch()))
                .withKnowledgeGraph(orOff(enforcement.getKnowledgeGraph()))
                .withListApis(orOff(enforcement.getListApis())));
  }

  private static PolicyEnforcementToggle orOff(PolicyEnforcementToggle toggle) {
    return new PolicyEnforcementToggle()
        .withEnabled(toggle != null && Boolean.TRUE.equals(toggle.getEnabled()));
  }

  /** Every surface present and off. */
  public static RbacPreferences defaults() {
    return complete(null);
  }
}
