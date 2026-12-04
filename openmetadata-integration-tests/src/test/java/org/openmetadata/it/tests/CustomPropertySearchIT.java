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

import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * The search half of the "Dashboard CP Advanced Search" Playwright tests: for each custom property
 * type, the {@code query_filter} the Explore advanced search sends for each operator finds the
 * dashboard carrying the value, or leaves it out.
 *
 * <p>{@code custom-property-search/operator-queries.json} holds those filters exactly as the UI
 * sends them: the {@code CustomPropertyAdvancedSearch.Operators.<Group>.browser.test.tsx} files
 * build them on the real query builder against the same values and fail when the page's filter
 * differs from the recorded one. The property is named {@code cpSearch} there and
 * renamed per run here; {@code $topic1}/{@code $topic2} stand for the referenced topics, whose
 * display names the filters search for.
 */
@ExtendWith(TestNamespaceExtension.class)
class CustomPropertySearchIT {

  private static final String QUERIES = "/custom-property-search/operator-queries.json";
  private static final String UI_NAME = "cpSearch";
  private static final Map<String, String> TOPIC_DISPLAY_NAMES =
      Map.of("$topic1", "PwOrdersTopic", "$topic2", "PwPaymentsTopic");

  static Stream<Arguments> cases() throws Exception {
    try (InputStream in = CustomPropertySearchIT.class.getResourceAsStream(QUERIES)) {
      JsonNode cases = JsonUtils.readTree(new String(in.readAllBytes()));
      return StreamSupport.stream(cases.spliterator(), false)
          .map(c -> Arguments.of(c.path("title").asText(), c));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void eachOperatorFindsOrLeavesOutTheDashboard(
      final String title, final JsonNode spec, final TestNamespace ns) throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String property = UI_NAME + UUID.randomUUID().toString().replace("-", "");
    register(client, property, spec);
    try {
      final Dashboard dashboard = createDashboard(ns, property, valueOf(spec.path("value"), ns));
      spec.path("steps")
          .forEach(step -> assertStep(title, step, property, dashboard.getFullyQualifiedName()));
    } finally {
      CustomPropertyTestSupport.removeProperty(client, Entity.DASHBOARD, property);
    }
  }

  private static void register(
      final OpenMetadataClient client, final String property, final JsonNode spec)
      throws Exception {
    final JsonNode config = spec.path("config");
    CustomPropertyTestSupport.registerProperty(
        client,
        Entity.DASHBOARD,
        property,
        spec.path("type").asText(),
        config.isNull() ? null : JsonUtils.treeToValue(config, Object.class));
  }

  private static Dashboard createDashboard(
      final TestNamespace ns, final String property, final Object value) {
    return SdkClients.adminClient()
        .dashboards()
        .create(
            new CreateDashboard()
                .withName(ns.prefix("cp_search"))
                .withService(DashboardServiceTestFactory.createLooker(ns).getFullyQualifiedName())
                .withExtension(Map.of(property, value)));
  }

  /** Waits for indexing: the dashboard must end up found, or stay out, under the UI's filter. */
  private static void assertStep(
      final String title, final JsonNode step, final String property, final String fqn) {
    final String filter =
        scopedTo(fqn, step.path("queryFilter").toString().replace(UI_NAME, property));
    final int expected = step.path("found").asBoolean() ? 1 : 0;
    Awaitility.await(title + " " + step.path("operator").asText())
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(expected, hits(filter)));
  }

  /** The UI's filter, narrowed to the one dashboard so other documents cannot match. */
  private static String scopedTo(final String fqn, final String uiFilter) {
    final JsonNode query = JsonUtils.readTree(uiFilter).path("query");
    return JsonUtils.pojoToJson(
        Map.of(
            "query",
            Map.of(
                "bool",
                Map.of(
                    "must",
                    List.of(
                        JsonUtils.treeToValue(query, Object.class),
                        Map.of("term", Map.of("fullyQualifiedName", fqn)))))));
  }

  private static int hits(final String queryFilter) {
    final String response =
        SdkClients.adminClient()
            .search()
            .query("*")
            .index("dashboard")
            .queryFilter(queryFilter)
            .size(10)
            .execute();
    return JsonUtils.readTree(response).path("hits").path("hits").size();
  }

  /** The stored value: as written, with each {@code $topicN} replaced by a real topic. */
  private static Object valueOf(final JsonNode value, final TestNamespace ns) {
    final Object result;
    if (value.isTextual() && TOPIC_DISPLAY_NAMES.containsKey(value.asText())) {
      result = topicRef(TOPIC_DISPLAY_NAMES.get(value.asText()), ns);
    } else if (value.isArray() && value.size() > 0 && value.get(0).asText().startsWith("$")) {
      final List<Object> refs = new ArrayList<>();
      value.forEach(item -> refs.add(valueOf(item, ns)));
      result = refs;
    } else {
      result = JsonUtils.treeToValue(value, Object.class);
    }
    return result;
  }

  private static EntityReference topicRef(final String displayName, final TestNamespace ns) {
    final Topic created = TopicTestFactory.createSimple(ns);
    final Topic topic =
        SdkClients.adminClient()
            .topics()
            .update(created.getId().toString(), created.withDisplayName(displayName));
    return topic.getEntityReference();
  }
}
