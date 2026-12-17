package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Deleting a domain takes it off its assets and takes its subdomains with it. The server half of
 * playwright/e2e/Pages/DomainUIInteractions.spec.ts's "Delete Domain with Dependencies" group.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class DomainDeleteIT {

  private static Domain domain(TestNamespace ns, String name, String parent) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name + "_" + UUID.randomUUID().toString().substring(0, 8)))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Deleted with its dependencies")
                .withParent(parent));
  }

  private static void hardDelete(Domain domain) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "/v1/domains/" + domain.getId() + "?hardDelete=true&recursive=true",
            null);
  }

  @Test
  void aDeletedDomainLeavesItsAssets(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Domain domain = domain(ns, "with_assets", null);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table table =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.prefix("in_domain"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                    .withDomains(List.of(domain.getFullyQualifiedName())));

    hardDelete(domain);

    Awaitility.await("the table loses the deleted domain")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              Table refetched = client.tables().get(table.getId().toString(), "domains");
              assertTrue(
                  refetched.getDomains() == null || refetched.getDomains().isEmpty(),
                  "entity domains");
              JsonNode hit =
                  JsonUtils.readTree(
                          client
                              .search()
                              .query("id:" + table.getId())
                              .index("table_search_index")
                              .execute())
                      .path("hits")
                      .path("hits")
                      .path(0);
              assertTrue(hit.has("_source"), "the table is indexed");
              assertEquals(0, hit.path("_source").path("domains").size(), "search domains");
            });
  }

  @Test
  void aDeletedDomainTakesItsSubdomainsWithIt(TestNamespace ns) {
    Domain parent = domain(ns, "parent", null);
    Domain child = domain(ns, "child", parent.getFullyQualifiedName());

    hardDelete(parent);

    for (Domain gone : List.of(parent, child)) {
      OpenMetadataException missing =
          assertThrows(
              OpenMetadataException.class,
              () -> SdkClients.adminClient().domains().get(gone.getId().toString()));
      assertEquals(404, missing.getStatusCode(), gone.getName());
    }
  }

  @Test
  void aDeletedDomainTakesItsDataProductsWithIt(TestNamespace ns) {
    Domain domain = domain(ns, "with_products", null);
    DataProduct product =
        SdkClients.adminClient()
            .dataProducts()
            .create(
                new CreateDataProduct()
                    .withName(
                        ns.prefix("in_deleted_" + UUID.randomUUID().toString().substring(0, 8)))
                    .withDescription("Goes with its domain")
                    .withDomains(List.of(domain.getFullyQualifiedName())));

    hardDelete(domain);

    OpenMetadataException missing =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().dataProducts().get(product.getId().toString()));
    assertEquals(404, missing.getStatusCode());
  }
}
