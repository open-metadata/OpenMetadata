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
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAIApplication;
import org.openmetadata.schema.api.ai.CreateAIFrameworkControl;
import org.openmetadata.schema.api.ai.CreateAIGovernanceFramework;
import org.openmetadata.schema.api.ai.ForkAIGovernanceFrameworkRequest;
import org.openmetadata.schema.api.ai.ForkAIGovernanceFrameworkResponse;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AIFrameworkControl;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.ai.FrameworkAutoApplyRules;
import org.openmetadata.schema.entity.ai.GovernanceMetadata;
import org.openmetadata.schema.type.ComplianceFramework;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * End-to-end regression for the AI Governance framework coverage name-vs-enum join bug.
 *
 * <p>The coverage endpoint must join an asset's {@code aiCompliance.complianceRecords[]} (closed
 * {@link ComplianceFramework} enum) to a framework entity by the entity's {@code
 * complianceFramework} field (not its free-form name), so frameworks whose name does not equal an
 * enum value still attribute their records. Also covers the new {@code SOC_2_AI} enum, fork
 * inheritance of the enum, and PATCH of the field.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class AIGovernanceFrameworkCoverageIT {

  private static final String FRAMEWORKS = "/v1/aiGovernanceFrameworks";
  private static final String CONTROLS = "/v1/aiFrameworkControls";

  /**
   * A framework named nothing like an enum value, joined to a China_AI_Regulations record via the
   * explicit complianceFramework field. Before the fix this reported every control as GAP with
   * summary.compliant == 0.
   */
  @Test
  void coverageAttributesRecordsByComplianceEnumForMismatchedName(TestNamespace ns)
      throws Exception {
    String region = ns.prefix("cov_region_china");
    AIGovernanceFramework framework =
        createFramework(
            ns.prefix("china_named_framework"), ComplianceFramework.China_AI_Regulations, region);
    createControl(ns.prefix("cn-1"), "cn-1", framework.getFullyQualifiedName());
    AIApplication app =
        createCompliantApp(ns, "china_app", ComplianceFramework.China_AI_Regulations, region);

    JsonNode coverage = getCoverage(framework.getId());

    assertEquals(1, coverage.path("assetsInScope").asInt(), coverage.toString());
    JsonNode control = controlRow(coverage, "cn-1");
    assertEquals("Met", control.path("status").asText(), control.toString());
    assertEquals(0, control.path("affectedAssetCount").asInt(), control.toString());
    assertEquals(1, coverage.path("summary").path("compliant").asInt(), coverage.toString());
    assertEquals(0, coverage.path("summary").path("nonCompliant").asInt(), coverage.toString());
  }

  /** soc2_ai had no enum value; with SOC_2_AI added it can now receive records. */
  @Test
  void soc2FrameworkCoverageUsesNewEnum(TestNamespace ns) throws Exception {
    String region = ns.prefix("cov_region_soc2");
    AIGovernanceFramework framework =
        createFramework(ns.prefix("soc2_named_framework"), ComplianceFramework.SOC_2_AI, region);
    createControl(ns.prefix("soc2-cc1"), "soc2-cc1", framework.getFullyQualifiedName());
    createCompliantApp(ns, "soc2_app", ComplianceFramework.SOC_2_AI, region);

    JsonNode coverage = getCoverage(framework.getId());

    assertEquals(1, coverage.path("assetsInScope").asInt(), coverage.toString());
    assertEquals(
        "Met", controlRow(coverage, "soc2-cc1").path("status").asText(), coverage.toString());
    assertEquals(1, coverage.path("summary").path("compliant").asInt(), coverage.toString());
  }

  /** A fork inherits the source's complianceFramework so its records are attributed. */
  @Test
  void forkInheritsComplianceFrameworkAndCoverage(TestNamespace ns) throws Exception {
    String region = ns.prefix("cov_region_fork");
    AIGovernanceFramework source =
        createFramework(ns.prefix("fork_source_eu"), ComplianceFramework.EU_AI_Act, region);
    createControl(ns.prefix("art-10"), "art-10", source.getFullyQualifiedName());

    ForkAIGovernanceFrameworkResponse fork =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                FRAMEWORKS + "/" + source.getId() + "/fork",
                new ForkAIGovernanceFrameworkRequest().withName(ns.prefix("fork_eu")),
                ForkAIGovernanceFrameworkResponse.class);
    assertNotNull(fork.getFramework().getId());
    assertEquals(
        ComplianceFramework.EU_AI_Act,
        fork.getFramework().getComplianceFramework(),
        fork.getFramework().toString());

    createCompliantApp(ns, "fork_app", ComplianceFramework.EU_AI_Act, region);

    JsonNode coverage = getCoverage(fork.getFramework().getId());
    assertEquals(1, coverage.path("assetsInScope").asInt(), coverage.toString());
    assertEquals(
        "Met", controlRow(coverage, "art-10").path("status").asText(), coverage.toString());
    assertEquals(1, coverage.path("summary").path("compliant").asInt(), coverage.toString());
  }

  /** PATCH can change complianceFramework and the stored entity reflects it. */
  @Test
  void patchCanChangeComplianceFramework(TestNamespace ns) throws Exception {
    AIGovernanceFramework framework =
        createFramework(ns.prefix("patchable_framework"), ComplianceFramework.EU_AI_Act, null);

    ArrayNode patch = JsonUtils.getObjectMapper().createArrayNode();
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/complianceFramework")
        .set(
            "value",
            JsonUtils.getObjectMapper().valueToTree(ComplianceFramework.China_AI_Regulations));

    AIGovernanceFramework patched =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.PATCH,
                FRAMEWORKS + "/" + framework.getId(),
                patch,
                AIGovernanceFramework.class);
    assertEquals(ComplianceFramework.China_AI_Regulations, patched.getComplianceFramework());

    AIGovernanceFramework reloaded =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                FRAMEWORKS + "/" + framework.getId(),
                null,
                AIGovernanceFramework.class);
    assertEquals(
        ComplianceFramework.China_AI_Regulations,
        reloaded.getComplianceFramework(),
        reloaded.toString());
  }

  // ---- helpers ----

  private static AIGovernanceFramework createFramework(
      String name, ComplianceFramework complianceFramework, String region) throws Exception {
    CreateAIGovernanceFramework create =
        new CreateAIGovernanceFramework()
            .withName(name)
            .withComplianceFramework(complianceFramework);
    if (region != null) {
      create.setAutoApply(
          new FrameworkAutoApplyRules()
              .withAssetTypes(java.util.List.of("aiApplication"))
              .withRegions(java.util.List.of(region)));
    }
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.POST, FRAMEWORKS, create, AIGovernanceFramework.class);
  }

  private static AIFrameworkControl createControl(String name, String code, String frameworkFqn)
      throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            CONTROLS,
            new CreateAIFrameworkControl()
                .withName(name)
                .withCode(code)
                .withFramework(frameworkFqn),
            AIFrameworkControl.class);
  }

  private static AIApplication createCompliantApp(
      TestNamespace ns, String suffix, ComplianceFramework framework, String region)
      throws Exception {
    String regionJson =
        region == null
            ? ""
            : ",\"scopeAndDeployment\":{\"deploymentRegions\":[\"" + region + "\"]}";
    String metadata =
        "{\"aiCompliance\":{\"complianceRecords\":[{\"framework\":\""
            + framework.value()
            + "\",\"status\":\"Compliant\""
            + regionJson
            + ",\"verification\":{\"certificateUrl\":\"https://example.com/evidence/"
            + suffix
            + "\"}}]}}";
    GovernanceMetadata governance = JsonUtils.readValue(metadata, GovernanceMetadata.class);
    return SdkClients.adminClient()
        .aiApplications()
        .create(
            new CreateAIApplication()
                .withName(ns.prefix(suffix + "_" + UUID.randomUUID().toString().substring(0, 8)))
                .withApplicationType(ApplicationType.Chatbot)
                .withGovernanceMetadata(governance));
  }

  private static JsonNode getCoverage(UUID frameworkId) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET, FRAMEWORKS + "/" + frameworkId + "/coverage", null, JsonNode.class);
  }

  private static JsonNode controlRow(JsonNode coverage, String code) {
    for (JsonNode control : coverage.path("controls")) {
      if (code.equals(control.path("code").asText())) {
        return control;
      }
    }
    throw new AssertionError("control " + code + " not found in " + coverage);
  }
}
