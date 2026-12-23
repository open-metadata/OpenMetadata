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

package org.openmetadata.it.governance.domains;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * A data product search document written before 2.1.3 still carries {@code lifecycleStage}
 * (issue #38967).
 *
 * <p>An upgrade updates the index mapping in place, which cannot drop a field, so such documents
 * stay until the data product index is reindexed; the smart reindex picks the index because its
 * mapping changed. These tests put the key back on a document of the test's own data product, the
 * way a pre-2.1.3 server wrote it, and check what search serves and what a reindex writes.
 */
@ExtendWith(TestNamespaceExtension.class)
class DataProductSearchDocUpgradeIT {

  private static final String INDEX = "data_product_search_index";
  private static final String ENGINE_ALIAS = "openmetadata_" + INDEX;
  private static final String FIELD = "lifecycleStage";

  @Test
  void searchServesADocumentThatStillCarriesTheLifecycleStage(TestNamespace ns) {
    DataProduct product = productWithAStaleDocument(ns);

    JsonNode hit = onlyHit(searchById(product.getId()));

    assertEquals(product.getId().toString(), hit.path("_source").path("id").asText());
    assertEquals("PRODUCTION", hit.path("_source").path(FIELD).asText(), "the stale key is served");
  }

  @Test
  void reindexRebuildsTheDocumentWithoutTheLifecycleStage(TestNamespace ns) {
    DataProduct product = productWithAStaleDocument(ns);

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.POST,
            "/v1/search/reindexEntities",
            List.of(
                new EntityReference()
                    .withId(product.getId())
                    .withType("dataProduct")
                    .withFullyQualifiedName(product.getFullyQualifiedName())));

    JsonNode rebuilt = SearchDocs.awaitDoc(INDEX, product.getId(), doc -> !doc.has(FIELD));
    assertEquals(
        product.getEntityStatus().value(),
        rebuilt.path("entityStatus").asText(),
        "the rebuilt document keeps the product's entityStatus");
  }

  @Test
  void theLiveDataProductIndexMapsNoLifecycleStage() {
    JsonNode liveIndex = engineGet("/" + ENGINE_ALIAS + "/_mapping").elements().next();

    JsonNode properties = liveIndex.path("mappings").path("properties");
    assertFalse(properties.isEmpty(), "precondition: the index has mapped properties");
    assertFalse(properties.has(FIELD), "the index the server created maps no lifecycleStage");
  }

  /** A new data product whose search document is rewritten with the key put back. */
  private static DataProduct productWithAStaleDocument(TestNamespace ns) {
    DataProduct product = createProduct(ns);
    JsonNode written = SearchDocs.awaitDoc(INDEX, product.getId(), doc -> doc.has("id"));
    ObjectNode stale = (ObjectNode) written.deepCopy();
    stale.put(FIELD, "PRODUCTION");
    // No API writes lifecycleStage any more; only a pre-2.1.3 server put it in the document. The
    // test ends when the 2.1.3 upgrade path for it is removed.
    enginePut("/" + ENGINE_ALIAS + "/_doc/" + product.getId(), JsonUtils.pojoToJson(stale));
    return product;
  }

  private static DataProduct createProduct(TestNamespace ns) {
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("lcs_search_domain_" + shortId()))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("lifecycleStage search document"));
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix("lcs_search_product_" + shortId()))
                .withDescription("lifecycleStage search document")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static JsonNode searchById(UUID id) {
    String filter = "{\"query\":{\"ids\":{\"values\":[\"%s\"]}}}".formatted(id);
    return JsonUtils.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/search/query?q=&index=%s&from=0&size=10&query_filter=%s"
                    .formatted(INDEX, URLEncoder.encode(filter, StandardCharsets.UTF_8)),
                null));
  }

  private static JsonNode onlyHit(JsonNode response) {
    JsonNode hits = response.path("hits").path("hits");
    assertEquals(1, hits.size(), "one hit for the product's id, found " + hits);
    return hits.get(0);
  }

  private static JsonNode engineGet(String path) {
    return engine(new Request("GET", path));
  }

  private static void enginePut(String path, String json) {
    Request request = new Request("PUT", path);
    request.addParameter("refresh", "true");
    request.setJsonEntity(json);
    engine(request);
  }

  private static JsonNode engine(Request request) {
    try (Rest5Client client = TestSuiteBootstrap.createSearchClient()) {
      byte[] body = client.performRequest(request).getEntity().getContent().readAllBytes();
      return JsonUtils.readTree(new String(body, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(
          "Search engine request %s failed".formatted(request.getEndpoint()), e);
    }
  }

  private static String shortId() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
