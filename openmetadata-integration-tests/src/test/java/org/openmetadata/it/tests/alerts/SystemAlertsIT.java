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

package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.EventConsumers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.ApiException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.governance.workflows.trigger.WorkflowDispatcher;

/**
 * The system alerts of a fresh install: the test server starts on an empty database, as a fresh
 * install does.
 */
class SystemAlertsIT {

  @Test
  void freshInstallRunsTheActivityFeedOnTheConsumerRuntime() throws Exception {
    String id = idOf("ActivityFeedAlert");
    EventConsumers.awaitListed(id);
    Awaitility.await("the activity feed's first turn")
        .atMost(Duration.ofSeconds(60))
        .until(() -> scheduling(id).hasNonNull("lastTurnEndedAt"));
    JsonNode scheduling = scheduling(id);
    assertTrue(scheduling.get("enabled").asBoolean(), "the feed is enabled");
    assertTrue(scheduling.hasNonNull("lastTurnBy"), "its last turn names a server: " + scheduling);
  }

  @Test
  void freshInstallStartsWorkflowsFromTheDispatcherWithNoTriggerAlert() {
    ApiException missing =
        assertThrows(
            ApiException.class,
            () -> SdkClients.adminClient().eventSubscriptions().getByName("WorkflowEventConsumer"));
    assertEquals(404, missing.getStatusCode(), "the workflow trigger alert is gone");
    EventConsumers.awaitFirstTurn(WorkflowDispatcher.KEY.value());
  }

  private static String idOf(String name) {
    return JsonUtils.readTree(get("/v1/events/subscriptions/name/" + name)).get("id").asText();
  }

  private static JsonNode scheduling(String id) {
    return JsonUtils.readTree(get("/v1/events/subscriptions/id/" + id + "/scheduling"));
  }

  private static String get(String path) {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.GET, path, null, RequestOptions.builder().build());
  }
}
