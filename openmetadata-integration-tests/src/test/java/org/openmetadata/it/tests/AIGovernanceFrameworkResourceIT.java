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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAIGovernanceFramework;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.schema.entity.ai.FrameworkAutoApplyRules;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class AIGovernanceFrameworkResourceIT {
  private static final String FRAMEWORKS = "/v1/aiGovernanceFrameworks";
  private static final List<String> AI_APPLICATIONS = List.of("aiApplication");

  @AfterEach
  void cleanup(TestNamespace namespace) {
    NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
  }

  @Test
  void createPersistsEnabledAndAutoApplyAssetTypes(TestNamespace namespace) throws Exception {
    final HttpClient http = SdkClients.adminClient().getHttpClient();
    final AIGovernanceFramework created =
        namespace.trackRoot(
            Entity.AI_GOVERNANCE_FRAMEWORK,
            http.execute(
                HttpMethod.POST,
                FRAMEWORKS,
                new CreateAIGovernanceFramework()
                    .withName(namespace.prefix("auto_apply_framework"))
                    .withEnabled(true)
                    .withAutoApply(new FrameworkAutoApplyRules().withAssetTypes(AI_APPLICATIONS)),
                AIGovernanceFramework.class));

    final AIGovernanceFramework stored =
        http.execute(
            HttpMethod.GET,
            FRAMEWORKS + "/" + created.getId() + "?fields=autoApply",
            null,
            AIGovernanceFramework.class);

    assertEquals(Boolean.TRUE, stored.getEnabled());
    assertEquals(AI_APPLICATIONS, stored.getAutoApply().getAssetTypes());
  }
}
