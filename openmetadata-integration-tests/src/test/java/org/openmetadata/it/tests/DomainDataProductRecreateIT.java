/*
 *  Copyright 2026 Collate.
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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.QueuedSearchWrites;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * A data product deleted and created again under the same name starts with no
 * assets, whether the data product alone or its whole domain was deleted: the
 * old product's assets do not carry over to the new one.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class DomainDataProductRecreateIT {

  @Test
  void aDataProductCreatedAgainStartsWithNoAssets(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String domainName = "recreated_" + ns.shortPrefix();
    final String productName = "sales_" + ns.shortPrefix();
    final Domain domain = createDomain(client, domainName);
    final Table table = createTable(client, ns, domain);
    final DataProduct first = createDataProduct(client, productName, domain);
    addAsset(client, first, table);
    assertTrue(hasAsset(client, first, table), "Sanity: the first product lists the asset");

    client.dataProducts().delete(first.getId().toString(), hardDelete());
    final DataProduct second = createDataProduct(client, productName, domain);
    assertNotEquals(first.getId(), second.getId());
    assertFalse(hasAsset(client, second, table), "A recreated data product must start empty");

    addAsset(client, second, table);
    client.domains().delete(domain.getId().toString(), hardDelete());
    final DataProduct third =
        createDataProduct(client, productName, createDomain(client, domainName));
    assertFalse(
        hasAsset(client, third, table),
        "A data product recreated under a recreated domain must start empty");
  }

  private static Map<String, String> hardDelete() {
    final Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");

    return params;
  }

  private static Domain createDomain(final OpenMetadataClient client, final String name) {
    return client
        .domains()
        .create(
            new CreateDomain()
                .withName(name)
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("Domain whose data product is recreated"));
  }

  private static DataProduct createDataProduct(
      final OpenMetadataClient client, final String name, final Domain domain) {
    return client
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(name)
                .withDescription("Data product recreated under the same name")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static Table createTable(
      final OpenMetadataClient client, final TestNamespace ns, final Domain domain) {
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));

    return client
        .tables()
        .create(
            new CreateTable()
                .withName("product_asset")
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static void addAsset(
      final OpenMetadataClient client, final DataProduct product, final Table table) {
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataProducts/" + product.getFullyQualifiedName() + "/assets/add",
            new BulkAssets()
                .withAssets(List.of(new EntityReference().withId(table.getId()).withType("table"))),
            RequestOptions.builder().build());
  }

  private static boolean hasAsset(
      final OpenMetadataClient client, final DataProduct product, final Table table) {
    QueuedSearchWrites.await();
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/dataProducts/" + product.getId() + "/assets?limit=100&offset=0",
            null,
            RequestOptions.builder().build())
        .contains("\"" + table.getId() + "\"");
  }
}
