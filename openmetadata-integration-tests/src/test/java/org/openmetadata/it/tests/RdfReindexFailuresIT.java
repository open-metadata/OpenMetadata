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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.rdf.RdfReindexFailuresResponse;
import org.openmetadata.service.Entity;

/**
 * Contract for {@code GET /v1/rdf/reindex/failures}: the endpoint the RDF app's "View Reindex
 * Failures" drawer reads. Before this endpoint existed the drawer called the search API, so RDF
 * failures were never viewable — these tests pin the envelope shape, the pagination and filter
 * parameters the drawer sends, entity-type validation, and the admin-only gate.
 */
// The envelope test compares the failure count with the page it reads, while other tests here and
// reindex runs elsewhere insert failure rows, so this class runs alone and one test at a time.
@Tag(TestTags.RDF)
@Execution(ExecutionMode.SAME_THREAD)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
public class RdfReindexFailuresIT {

  private static final String FAILURES_PATH = "/v1/rdf/reindex/failures";
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final java.net.http.HttpClient HTTP_CLIENT =
      java.net.http.HttpClient.newHttpClient();

  // dataConsumer JWT authorization resolves the user through SubjectCache; creating it up front
  // keeps the expected 403 deterministic regardless of suite ordering.
  @BeforeAll
  static void ensureDataConsumerUser() {
    UserTestFactory.getDataConsumer(null);
  }

  private static HttpResponse<String> get(String query, String jwt) throws Exception {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder().uri(URI.create(SdkClients.getServerUrl() + FAILURES_PATH + query));
    if (jwt != null) {
      builder.header("Authorization", "Bearer " + jwt);
    }
    return HTTP_CLIENT.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String adminJwt() {
    return SdkClients.getAdminToken();
  }

  private static String dataConsumerJwt() {
    return JwtAuthProvider.tokenFor(
        "data-consumer@open-metadata.org",
        "data-consumer@open-metadata.org",
        new String[] {"DataConsumer"},
        3600);
  }

  private static void assertInvalidEntityTypeResponse(
      HttpResponse<String> response, String entityType) throws Exception {
    assertEquals(400, response.statusCode(), response.body());
    JsonNode body = MAPPER.readTree(response.body());
    assertEquals(400, body.path("code").asInt(), response.body());
    assertEquals(
        "Invalid entityType '%s'. Expected an RDF-indexable entity type.".formatted(entityType),
        body.path("message").asText(),
        response.body());
  }

  // The published bound, deliberately spelled out rather than read from the resource constant:
  // widening or narrowing it is a change to the documented contract, so this should fail loudly.
  private static final int MAX_PAGE_SIZE = 1000;

  private static void assertRejectedParameter(HttpResponse<String> response, String parameter)
      throws Exception {
    assertEquals(400, response.statusCode(), response.body());
    JsonNode body = MAPPER.readTree(response.body());
    assertEquals(400, body.path("code").asInt(), response.body());
    assertTrue(
        body.path("message").asText().contains(parameter),
        "message must name the rejected parameter: " + response.body());
  }

  @Test
  void listFailures_admin_returnsPaginatedEnvelope() throws Exception {
    HttpResponse<String> response = get("?limit=10&offset=0", adminJwt());

    assertEquals(200, response.statusCode(), response.body());
    JsonNode body = MAPPER.readTree(response.body());
    assertNotNull(body.get("data"), "envelope must carry a data array");
    assertTrue(body.get("data").isArray());
    assertEquals(10, body.get("limit").asInt());
    assertEquals(0, body.get("offset").asInt());
    assertTrue(body.get("total").asInt() >= 0);
    // The drawer pages on `total`; a page can never carry more rows than its limit,
    // and when everything fits on one page the two must agree.
    assertTrue(body.get("data").size() <= 10);
    if (body.get("total").asInt() <= 10) {
      assertEquals(body.get("total").asInt(), body.get("data").size());
    }
  }

  @Test
  void listFailures_preservesTheGeneratedFailureContract() throws Exception {
    String id = UUID.randomUUID().toString();
    String jobId = UUID.randomUUID().toString();
    String entityId = UUID.randomUUID().toString();
    long timestamp = 1_788_796_800_123L;
    var dao = Entity.getCollectionDAO().rdfIndexFailureDAO();
    dao.insert(
        id,
        jobId,
        "test-server",
        Entity.TABLE,
        entityId,
        "service.schema.failed_table",
        "ENTITY_WRITE",
        "upload rejected",
        "test stack",
        timestamp);
    try {
      HttpResponse<String> response = get("?entityType=table&limit=1000", adminJwt());
      assertEquals(200, response.statusCode(), response.body());
      RdfReindexFailuresResponse body =
          MAPPER.readValue(response.body(), RdfReindexFailuresResponse.class);
      var failure =
          body.getData().stream().filter(row -> id.equals(row.getId())).findFirst().orElseThrow();
      assertEquals(jobId, failure.getJobId());
      assertEquals(entityId, failure.getEntityId());
      assertEquals("service.schema.failed_table", failure.getEntityFqn());
      assertEquals("ENTITY_WRITE", failure.getFailureStage());
      assertEquals("upload rejected", failure.getErrorMessage());
      assertEquals("test stack", failure.getStackTrace());
      assertEquals(timestamp, failure.getTimestamp());
    } finally {
      dao.deleteById(id);
    }
  }

  @Test
  void listFailures_unknownEntityType_returns400() throws Exception {
    HttpResponse<String> response = get("?entityType=notAnEntityType", adminJwt());

    assertInvalidEntityTypeResponse(response, "notAnEntityType");
  }

  @Test
  void listFailures_registeredRdfEntityType_isAcceptedAfterTrimming() throws Exception {
    HttpResponse<String> response = get("?entityType=%20" + Entity.TABLE + "%20", adminJwt());

    assertEquals(200, response.statusCode(), response.body());
    assertNotNull(MAPPER.readTree(response.body()).get("data"));
  }

  @Test
  void listFailures_registeredTimeSeriesEntityType_returns400() throws Exception {
    HttpResponse<String> response = get("?entityType=" + Entity.QUERY_COST_RECORD, adminJwt());

    assertInvalidEntityTypeResponse(response, Entity.QUERY_COST_RECORD);
  }

  @Test
  void listFailures_blankEntityType_isTreatedAsNoFilter() throws Exception {
    HttpResponse<String> response = get("?entityType=%20%20%20", adminJwt());

    assertEquals(200, response.statusCode(), response.body());
    JsonNode body = MAPPER.readTree(response.body());
    assertNotNull(body.get("data"));
    assertTrue(body.get("total").asInt() >= 0);
  }

  @Test
  void listFailures_defaultsApplyWhenParametersOmitted() throws Exception {
    HttpResponse<String> response = get("", adminJwt());

    assertEquals(200, response.statusCode(), response.body());
    JsonNode body = MAPPER.readTree(response.body());
    assertEquals(50, body.get("limit").asInt(), "default page size");
    assertEquals(0, body.get("offset").asInt(), "default offset");
  }

  @Test
  void listFailures_negativeOffset_returns400() throws Exception {
    // Postgres raises "OFFSET must not be negative" from inside the DAO, which would surface as a
    // 500; the bound has to be enforced before the query is built.
    assertRejectedParameter(get("?offset=-1", adminJwt()), "offset");
  }

  @Test
  void listFailures_negativeLimit_returns400() throws Exception {
    assertRejectedParameter(get("?limit=-1", adminJwt()), "limit");
  }

  @Test
  void listFailures_limitAboveMax_returns400() throws Exception {
    // Each row carries a full errorMessage and stackTrace, so an unbounded page against a run that
    // failed wholesale would serialize the entire failure table into one response.
    assertRejectedParameter(get("?limit=" + (MAX_PAGE_SIZE + 1), adminJwt()), "limit");
  }

  @Test
  void listFailures_limitAtMax_returns200() throws Exception {
    HttpResponse<String> response = get("?limit=" + MAX_PAGE_SIZE, adminJwt());

    assertEquals(200, response.statusCode(), response.body());
    assertEquals(MAX_PAGE_SIZE, MAPPER.readTree(response.body()).get("limit").asInt());
  }

  @Test
  void listFailures_noAuth_returns401() throws Exception {
    assertEquals(401, get("", null).statusCode());
  }

  @Test
  void listFailures_dataConsumer_returns403() throws Exception {
    assertEquals(403, get("", dataConsumerJwt()).statusCode());
  }
}
