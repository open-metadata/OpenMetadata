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

package org.openmetadata.sdk.services.ontology;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.configuration.rdf.InferenceRule;
import org.openmetadata.schema.api.configuration.rdf.InferenceRuleStatus;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;

class InferenceRuleServiceTest {
  @Test
  void upsertsInferenceRuleByName() {
    final HttpClient httpClient = mock(HttpClient.class);
    final InferenceRuleService service = new InferenceRuleService(httpClient);
    final InferenceRule rule = new InferenceRule().withName("custom-rule");
    final InferenceRuleStatus status = new InferenceRuleStatus();
    when(httpClient.execute(
            HttpMethod.PUT, "/v1/rdf/rules/custom-rule", rule, InferenceRuleStatus.class))
        .thenReturn(status);

    assertSame(status, service.upsert("custom-rule", rule));
  }
}
