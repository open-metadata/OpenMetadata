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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.ai.FrameworkControlCoverage;
import org.openmetadata.schema.api.ai.FrameworkCoverageResponse;
import org.openmetadata.schema.api.ai.FrameworkCoverageSummary;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AIFrameworkControl;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.schema.entity.ai.GovernanceMetadata;
import org.openmetadata.schema.type.AICompliance;
import org.openmetadata.schema.type.AIComplianceRecord;
import org.openmetadata.schema.type.ComplianceFramework;
import org.openmetadata.schema.type.RemediationAction;
import org.openmetadata.schema.type.RemediationStatus;
import org.openmetadata.schema.type.Verification;

class FrameworkCoverageComputerTest {

  @Test
  void computeReportsPerControlStatusFromMatchingRemediationActions() {
    AIGovernanceFramework framework = new AIGovernanceFramework().withName("EU_AI_Act");
    List<AIFrameworkControl> controls = List.of(control("art-10"), control("art-14"));
    List<EntityInterface<?>> assets =
        List.of(
            compliantApplication("claimsCopilot", remediation("art-10", RemediationStatus.Open)),
            compliantApplication("financeCopilot"));

    FrameworkCoverageResponse coverage =
        FrameworkCoverageComputer.compute(framework, controls, assets);
    List<FrameworkControlCoverage> controlRows = coverage.getControls();

    FrameworkControlCoverage dataGovernanceControl = controlRow(controlRows, "art-10");
    assertEquals(FrameworkControlCoverage.Status.PARTIAL, dataGovernanceControl.getStatus());
    assertEquals(1, dataGovernanceControl.getAffectedAssetCount());
    assertEquals(2, dataGovernanceControl.getEvidenceCount());

    FrameworkControlCoverage oversightControl = controlRow(controlRows, "art-14");
    assertEquals(FrameworkControlCoverage.Status.MET, oversightControl.getStatus());
    assertEquals(0, oversightControl.getAffectedAssetCount());
    assertEquals(2, oversightControl.getEvidenceCount());
  }

  /**
   * Regression guard for the headline bug: the seeded framework name {@code china_ai} does not
   * case-insensitively equal its enum value {@code China_AI_Regulations}. Without the enum join, no
   * record matches and <em>every</em> in-scope asset is counted non-compliant (summary.compliant == 0
   * and affectedAssetCount == assetsInScope). With the alias-based resolution the record is matched,
   * so the compliant asset is counted as compliant and only the asset lacking a record is a Gap.
   */
  @Test
  void computeMatchesRecordsWhenSeedNameDiffersFromEnum() {
    // No complianceFramework field set — exercises the built-in seed-name alias backfill that
    // must also fix frameworks seeded before the field was introduced.
    AIGovernanceFramework framework = new AIGovernanceFramework().withName("china_ai");
    List<AIFrameworkControl> controls = List.of(control("cn-1"));
    List<EntityInterface<?>> assets =
        List.of(
            application("chinaBot", ComplianceFramework.China_AI_Regulations, statusCompliant()),
            application("noRecordBot", null, null));

    FrameworkCoverageResponse coverage =
        FrameworkCoverageComputer.compute(framework, controls, assets);

    FrameworkControlCoverage control = controlRow(coverage.getControls(), "cn-1");
    assertEquals(FrameworkControlCoverage.Status.GAP, control.getStatus());
    // Only the asset lacking a china_ai record falls short — proof the chinaBot record matched.
    assertEquals(1, control.getAffectedAssetCount());

    FrameworkCoverageSummary summary = coverage.getSummary();
    assertEquals(1, summary.getCompliant());
    assertEquals(1, summary.getNonCompliant());
  }

  /**
   * Forks default to a {@code <source>_fork} name that can never equal an enum value. The fork
   * inherits the source's complianceFramework so its records are still attributed.
   */
  @Test
  void computeMatchesRecordsForForkInheritingComplianceFramework() {
    AIGovernanceFramework framework =
        new AIGovernanceFramework()
            .withName("eu_ai_act_fork")
            .withComplianceFramework(ComplianceFramework.EU_AI_Act);
    List<AIFrameworkControl> controls = List.of(control("art-10"));
    List<EntityInterface<?>> assets =
        List.of(
            application("claimsCopilot", ComplianceFramework.EU_AI_Act, statusCompliant()),
            application("financeCopilot", ComplianceFramework.EU_AI_Act, statusCompliant()));

    FrameworkCoverageResponse coverage =
        FrameworkCoverageComputer.compute(framework, controls, assets);

    FrameworkControlCoverage control = controlRow(coverage.getControls(), "art-10");
    assertEquals(FrameworkControlCoverage.Status.MET, control.getStatus());
    assertEquals(0, control.getAffectedAssetCount());
    assertEquals(2, coverage.getSummary().getCompliant());
  }

  /** {@code soc2_ai} had no corresponding enum value, so no record could ever attach. */
  @Test
  void computeMatchesRecordsForSoc2FrameworkUsingNewEnum() {
    AIGovernanceFramework framework =
        new AIGovernanceFramework()
            .withName("soc2_ai")
            .withComplianceFramework(ComplianceFramework.SOC_2_AI);
    List<AIFrameworkControl> controls = List.of(control("soc2-cc1"));
    List<EntityInterface<?>> assets =
        List.of(application("auditBot", ComplianceFramework.SOC_2_AI, statusCompliant()));

    FrameworkCoverageResponse coverage =
        FrameworkCoverageComputer.compute(framework, controls, assets);

    FrameworkControlCoverage control = controlRow(coverage.getControls(), "soc2-cc1");
    assertEquals(FrameworkControlCoverage.Status.MET, control.getStatus());
    assertEquals(0, control.getAffectedAssetCount());
    assertEquals(1, coverage.getSummary().getCompliant());
  }

  /** A {@code soc2_ai} framework seeded before the field existed still resolves via the alias. */
  @Test
  void computeResolvesSoc2AiViaAliasWhenFieldAbsent() {
    AIGovernanceFramework framework = new AIGovernanceFramework().withName("soc2_ai");
    List<AIFrameworkControl> controls = List.of(control("soc2-cc1"));
    List<EntityInterface<?>> assets =
        List.of(application("auditBot", ComplianceFramework.SOC_2_AI, statusCompliant()));

    FrameworkCoverageResponse coverage =
        FrameworkCoverageComputer.compute(framework, controls, assets);

    assertEquals(1, coverage.getSummary().getCompliant());
    assertEquals(
        FrameworkControlCoverage.Status.MET,
        controlRow(coverage.getControls(), "soc2-cc1").getStatus());
  }

  /**
   * No false positives: a record for a different framework must not be attributed to the framework
   * under test, even after the enum join is in place. The asset is in-scope (pre-built asset list)
   * but carries only an EU_AI_Act record, while the framework is china_ai.
   */
  @Test
  void computeReportsGapWhenNoMatchingRecordExists() {
    AIGovernanceFramework framework = new AIGovernanceFramework().withName("china_ai");
    List<AIFrameworkControl> controls = List.of(control("cn-1"));
    List<EntityInterface<?>> assets =
        List.of(application("euBot", ComplianceFramework.EU_AI_Act, statusCompliant()));

    FrameworkCoverageResponse coverage =
        FrameworkCoverageComputer.compute(framework, controls, assets);

    FrameworkControlCoverage control = controlRow(coverage.getControls(), "cn-1");
    assertEquals(FrameworkControlCoverage.Status.GAP, control.getStatus());
    assertEquals(1, control.getAffectedAssetCount());
    assertEquals(0, coverage.getSummary().getCompliant());
    assertEquals(1, coverage.getSummary().getNonCompliant());
  }

  private AIFrameworkControl control(String code) {
    return new AIFrameworkControl()
        .withName(code)
        .withCode(code)
        .withDisplayName("Control " + code);
  }

  private AIComplianceRecord.Status statusCompliant() {
    return AIComplianceRecord.Status.COMPLIANT;
  }

  private AIApplication compliantApplication(String name, RemediationAction... remediationActions) {
    return new AIApplication()
        .withName(name)
        .withGovernanceMetadata(
            new GovernanceMetadata()
                .withAiCompliance(
                    new AICompliance()
                        .withComplianceRecords(
                            List.of(
                                new AIComplianceRecord()
                                    .withFramework(ComplianceFramework.EU_AI_Act)
                                    .withStatus(AIComplianceRecord.Status.COMPLIANT)
                                    .withVerification(
                                        new Verification()
                                            .withCertificateUrl(
                                                "https://example.com/evidence/" + name)))))
                .withRemediationActions(List.of(remediationActions)));
  }

  /** Bare AI application carrying a single compliance record (or none when {@code framework} is null). */
  private AIApplication application(
      String name, ComplianceFramework framework, AIComplianceRecord.Status status) {
    AICompliance aiCompliance = new AICompliance();
    if (framework != null) {
      aiCompliance.setComplianceRecords(
          List.of(
              new AIComplianceRecord()
                  .withFramework(framework)
                  .withStatus(status)
                  .withVerification(
                      new Verification()
                          .withCertificateUrl("https://example.com/evidence/" + name))));
    }
    return new AIApplication()
        .withName(name)
        .withGovernanceMetadata(new GovernanceMetadata().withAiCompliance(aiCompliance));
  }

  private RemediationAction remediation(String controlCode, RemediationStatus status) {
    return new RemediationAction()
        .withId(UUID.randomUUID())
        .withLabel("Fix " + controlCode)
        .withFrameworkRef(ComplianceFramework.EU_AI_Act)
        .withControlCode(controlCode)
        .withStatus(status);
  }

  private FrameworkControlCoverage controlRow(
      List<FrameworkControlCoverage> controls, String code) {
    return controls.stream()
        .filter(control -> code.equals(control.getCode()))
        .findFirst()
        .orElseThrow();
  }
}
