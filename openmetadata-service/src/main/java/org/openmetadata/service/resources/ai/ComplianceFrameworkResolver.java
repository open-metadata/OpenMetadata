/*
 *  Copyright 2026 Collate.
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
package org.openmetadata.service.resources.ai;

import java.util.Locale;
import java.util.Map;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.schema.type.ComplianceFramework;

/**
 * Resolves the {@link ComplianceFramework} enum that links an {@link AIGovernanceFramework} entity
 * to the {@code aiCompliance.complianceRecords[]} entries stored on AI assets.
 *
 * <p>The record's {@code framework} field is a closed enum while the entity's {@code name} is a
 * free-form string, so joining them by raw name comparison fails whenever the name does not equal an
 * enum value (seeded {@code singapore_mgf}, {@code china_ai}, {@code us_bill_of_rights}, {@code
 * soc2_ai}, any fork named {@code <source>_fork}, and arbitrary custom names). Resolution order:
 *
 * <ol>
 *   <li>the explicit {@code complianceFramework} field on the entity (set on seed data, forked from
 *       the source, or chosen by the user on custom frameworks)
 *   <li>a known alias map for the built-in seed names (backfills frameworks seeded before the field
 *       existed, so existing deployments are fixed without a data migration)
 *   <li>case-insensitive match against the enum values (preserves the legacy name-based join for
 *       entities whose name happens to spell out an enum value)
 * </ol>
 *
 * <p>Returns {@code null} when none of the above yields a match, in which case the framework cannot
 * participate in the coverage/readiness joins (identical to the pre-fix behaviour for that entity).
 */
public final class ComplianceFrameworkResolver {

  /**
   * Built-in seed framework names whose display name does not case-insensitively equal their {@link
   * ComplianceFramework} enum value. Keys are lower-cased to keep lookups case-insensitive.
   */
  private static final Map<String, ComplianceFramework> SEED_NAME_ALIASES =
      Map.ofEntries(
          Map.entry("eu_ai_act", ComplianceFramework.EU_AI_Act),
          Map.entry("singapore_mgf", ComplianceFramework.Singapore_Model_AI_Governance),
          Map.entry("canada_aida", ComplianceFramework.Canada_AIDA),
          Map.entry("us_bill_of_rights", ComplianceFramework.US_AI_Bill_of_Rights),
          Map.entry("nist_ai_rmf", ComplianceFramework.NIST_AI_RMF),
          Map.entry("iso_iec_42001", ComplianceFramework.ISO_IEC_42001),
          Map.entry("uk_ai_regulation", ComplianceFramework.UK_AI_Regulation),
          Map.entry("china_ai", ComplianceFramework.China_AI_Regulations),
          Map.entry("soc2_ai", ComplianceFramework.SOC_2_AI));

  private ComplianceFrameworkResolver() {}

  public static ComplianceFramework resolve(final AIGovernanceFramework framework) {
    final ComplianceFramework result;
    if (framework == null) {
      result = null;
    } else {
      final ComplianceFramework explicit = framework.getComplianceFramework();
      if (explicit != null) {
        result = explicit;
      } else {
        final String name = framework.getName();
        if (name == null || name.isBlank()) {
          result = null;
        } else {
          final ComplianceFramework aliased = SEED_NAME_ALIASES.get(name.toLowerCase(Locale.ROOT));
          result = aliased != null ? aliased : fromValueOrNull(name);
        }
      }
    }
    return result;
  }

  private static ComplianceFramework fromValueOrNull(final String value) {
    ComplianceFramework result = null;
    for (final ComplianceFramework candidate : ComplianceFramework.values()) {
      if (candidate.value().equalsIgnoreCase(value)) {
        result = candidate;
        break;
      }
    }
    return result;
  }
}
