package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.it.util.ApiAssertions.assertForbidden;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.search.IndexAliasInspector;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@ExtendWith(TestNamespaceExtension.class)
class TestSupportSearchDocumentIT {

  @Test
  void documentReadThroughTheTestSupportProxyMatchesTheEngine(TestNamespace ns) {
    assumeFalse(OssTestServer.isExternalMode(), "Compares the proxy with direct engine access");
    final ServerHandle embedded = OssTestServer.defaultHandle();
    final ServerHandle proxied =
        new ServerHandle(
            embedded.baseUrl(),
            embedded.sdk(),
            embedded.searchHost(),
            embedded.searchPort(),
            embedded.searchScheme(),
            true);
    final Table table =
        TableTestFactory.createSimple(
            ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName());
    final String index = new IndexAliasInspector(embedded).indexNameFor(Entity.TABLE);
    final SearchClient engine = new SearchClient(embedded);
    await()
        .atMost(Duration.ofSeconds(30))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertThat(engine.document(index, table.getId()).path("found").asBoolean())
                    .isTrue());

    final JsonNode direct = engine.document(index, table.getId());
    final JsonNode viaProxy = new SearchClient(proxied).document(index, table.getId());

    assertThat(viaProxy.path("_source").path("id").asText()).isEqualTo(table.getId().toString());
    assertThat(viaProxy.path("_version")).isEqualTo(direct.path("_version"));
    assertThat(viaProxy.path("_seq_no")).isEqualTo(direct.path("_seq_no"));
    assertForbidden(
        () ->
            SdkClients.dataConsumerClient()
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    "/v1/test-support/search/doc?index=" + index + "&id=" + table.getId(),
                    null),
        "A non-admin must not read raw search documents");
  }
}
