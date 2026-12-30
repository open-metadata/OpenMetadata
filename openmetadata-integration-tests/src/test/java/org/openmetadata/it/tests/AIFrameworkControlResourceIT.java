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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.openmetadata.it.util.UriTestUtils.encodeURIComponent;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CopiedAIFrameworkControl;
import org.openmetadata.schema.api.ai.CreateAIFrameworkControl;
import org.openmetadata.schema.api.ai.CreateAIGovernanceFramework;
import org.openmetadata.schema.api.ai.ForkAIGovernanceFrameworkRequest;
import org.openmetadata.schema.api.ai.ForkAIGovernanceFrameworkResponse;
import org.openmetadata.schema.entity.ai.AIFrameworkControl;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.sdk.network.HttpMethod;

@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class AIFrameworkControlResourceIT {

  @Test
  void controlsWithTheSameNameAreScopedByFramework(TestNamespace namespace) throws Exception {
    String dottedFrameworkName = namespace.prefix("first_framework") + ".v1";
    AIGovernanceFramework firstFramework = createFramework(dottedFrameworkName);
    AIGovernanceFramework secondFramework = createFramework(namespace.prefix("second_framework"));
    String controlName = namespace.prefix("shared_control");

    AIFrameworkControl firstControl =
        createControl(controlName, firstFramework.getFullyQualifiedName());
    AIFrameworkControl secondControl =
        createControl(controlName, secondFramework.getFullyQualifiedName());

    assertNotEquals(firstControl.getId(), secondControl.getId());
    assertEquals("\"" + dottedFrameworkName + "\"", firstFramework.getFullyQualifiedName());
    assertEquals(
        firstFramework.getFullyQualifiedName() + "." + controlName,
        firstControl.getFullyQualifiedName());
    assertEquals(
        secondFramework.getFullyQualifiedName() + "." + controlName,
        secondControl.getFullyQualifiedName());
    assertEquals(firstFramework.getId(), firstControl.getFramework().getId());
    assertEquals(secondFramework.getId(), secondControl.getFramework().getId());

    JsonNode page =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/aiFrameworkControls?limit=1&framework="
                    + encodeURIComponent(firstFramework.getFullyQualifiedName()),
                null,
                JsonNode.class);
    assertEquals(1, page.path("paging").path("total").asInt());
    assertEquals(firstControl.getId().toString(), page.path("data").get(0).path("id").asText());
  }

  @Test
  void aForkCopiesTheControlsOfItsSourceFramework(TestNamespace namespace) throws Exception {
    AIGovernanceFramework source = createFramework(namespace.prefix("fork_source"));
    AIGovernanceFramework other = createFramework(namespace.prefix("fork_other"));
    String sourceControl = namespace.prefix("source_control");
    createControl(sourceControl, source.getFullyQualifiedName());
    createControl(namespace.prefix("other_control"), other.getFullyQualifiedName());

    ForkAIGovernanceFrameworkResponse fork =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/aiGovernanceFrameworks/" + source.getId() + "/fork",
                new ForkAIGovernanceFrameworkRequest().withName(namespace.prefix("fork")),
                ForkAIGovernanceFrameworkResponse.class);

    assertEquals(
        List.of(sourceControl),
        fork.getCopiedControls().stream().map(CopiedAIFrameworkControl::getName).toList());
    AIFrameworkControl copy =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/aiFrameworkControls/name/"
                    + encodeURIComponent(
                        fork.getFramework().getFullyQualifiedName() + "." + sourceControl),
                null,
                AIFrameworkControl.class);
    assertEquals(fork.getFramework().getId(), copy.getFramework().getId());
  }

  private AIGovernanceFramework createFramework(String name) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/aiGovernanceFrameworks",
            new CreateAIGovernanceFramework().withName(name),
            AIGovernanceFramework.class);
  }

  private AIFrameworkControl createControl(String name, String frameworkFqn) throws Exception {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/aiFrameworkControls",
            new CreateAIFrameworkControl().withName(name).withFramework(frameworkFqn),
            AIFrameworkControl.class);
  }
}
