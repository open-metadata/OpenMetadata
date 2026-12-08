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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * The searches behind a domain's Assets and Data Products tabs, sent with the
 * filter the page builds (DomainFilterUtils.getDomainSubtreeClauses): a domain
 * finds its subdomains' assets and data products with its own, a subdomain
 * only its own, and a glossary's domain reaches the terms that inherit it.
 * DomainAssetCounts.browser.test.tsx covers what the page shows for them.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class DomainSearchAssetsIT {

  private static final String ASSETS_INDEX = "all";
  private static final String DATA_PRODUCTS_INDEX = "data_product_search_index";

  @Test
  void aDomainFindsItsSubdomainsAssetsAndDataProductsWithItsOwn(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain parent = createDomain(client, "counted_" + ns.shortPrefix(), null);
    final Domain sub = createDomain(client, "sub", parent.getFullyQualifiedName());
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    final Table parentTable = createTable(client, schema, "parent_asset", parent);
    final Table subTable = createTable(client, schema, "sub_asset", sub);
    final DataProduct parentProduct =
        createDataProduct(client, "parent_dp_" + ns.shortPrefix(), parent);
    final DataProduct subProduct = createDataProduct(client, "sub_dp_" + ns.shortPrefix(), sub);

    awaitSearch(
        () -> {
          final String parentAssets = search(client, ASSETS_INDEX, parent);
          final String subAssets = search(client, ASSETS_INDEX, sub);
          final String parentProducts = search(client, DATA_PRODUCTS_INDEX, parent);
          final String subProducts = search(client, DATA_PRODUCTS_INDEX, sub);
          assertTrue(
              containsAll(parentAssets, parentTable.getId(), subTable.getId()), parentAssets);
          assertTrue(containsAll(subAssets, subTable.getId()), subAssets);
          assertFalse(containsAll(subAssets, parentTable.getId()), subAssets);
          assertTrue(
              containsAll(parentProducts, parentProduct.getId(), subProduct.getId()),
              parentProducts);
          assertTrue(containsAll(subProducts, subProduct.getId()), subProducts);
          assertFalse(containsAll(subProducts, parentProduct.getId()), subProducts);
        });
  }

  @Test
  void aGlossarysDomainReachesTheTermsThatInheritIt(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain domain = createDomain(client, "glossary_owner_" + ns.shortPrefix(), null);
    final Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName("assigned_" + ns.shortPrefix())
                    .withDescription("Glossary in a domain")
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    final GlossaryTerm term =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("inherits")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term inheriting the glossary's domain"));

    awaitSearch(
        () -> {
          final String assets = search(client, ASSETS_INDEX, domain);
          assertTrue(containsAll(assets, glossary.getId(), term.getId()), assets);
        });
  }

  /** Replaces `table`'s domains with `domain`, as moving it between domains does. */
  private static void moveTable(
      final OpenMetadataClient client, final Table table, final Domain domain) {
    final String patch =
        "[{\"op\":\"replace\",\"path\":\"/domains\",\"value\":[{\"id\":\""
            + domain.getId()
            + "\",\"type\":\"domain\"}]}]";
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/tables/" + table.getId(), JsonUtils.readTree(patch));
  }

  @Test
  void aMovedAssetLeavesItsOldDomainsAssets(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain from = createDomain(client, "move_from_" + ns.shortPrefix(), null);
    final Domain to = createDomain(client, "move_to_" + ns.shortPrefix(), null);
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    final Table table = createTable(client, schema, "moved_asset", from);

    moveTable(client, table, to);

    awaitSearch(
        () -> {
          final String fromAssets = search(client, ASSETS_INDEX, from);
          final String toAssets = search(client, ASSETS_INDEX, to);
          assertFalse(containsAll(fromAssets, table.getId()), fromAssets);
          assertTrue(containsAll(toAssets, table.getId()), toAssets);
        });
  }

  @Test
  void anAssetMovedIntoASubdomainStaysUnderItsParent(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain parent = createDomain(client, "move_parent_" + ns.shortPrefix(), null);
    final Domain sub = createDomain(client, "move_sub", parent.getFullyQualifiedName());
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    final Table table = createTable(client, schema, "moved_down", parent);

    moveTable(client, table, sub);

    awaitSearch(
        () -> {
          final String subAssets = search(client, ASSETS_INDEX, sub);
          final String parentAssets = search(client, ASSETS_INDEX, parent);
          assertTrue(containsAll(subAssets, table.getId()), subAssets);
          assertTrue(containsAll(parentAssets, table.getId()), parentAssets);
          assertEquals(
              sub.getId(),
              client.tables().get(table.getId().toString(), "domains").getDomains().get(0).getId());
        });
  }

  private static int assetCount(
      final OpenMetadataClient client, final String path, final String fqn) {
    return JsonUtils.readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null))
        .path(fqn)
        .asInt(0);
  }

  private static void bulkAssets(
      final OpenMetadataClient client, final String path, final Table table) {
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            path,
            new BulkAssets().withAssets(List.of(table.getEntityReference())).withDryRun(false));
  }

  @Test
  void theAssetCountsFollowAssetsAddedAndRemoved(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain domain = createDomain(client, "counts_" + ns.shortPrefix(), null);
    final DataProduct product = createDataProduct(client, "counts_dp_" + ns.shortPrefix(), domain);
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    final Table table = createTable(client, schema, "counted_later", domain);
    final String domainCounts = "/v1/domains/assets/counts";
    final String productCounts = "/v1/dataProducts/assets/counts";
    final String productAssets = "/v1/dataProducts/" + product.getFullyQualifiedName() + "/assets/";

    awaitSearch(
        () -> {
          assertEquals(1, assetCount(client, domainCounts, domain.getFullyQualifiedName()));
          assertEquals(0, assetCount(client, productCounts, product.getFullyQualifiedName()));
        });

    bulkAssets(client, productAssets + "add", table);

    awaitSearch(
        () -> assertEquals(1, assetCount(client, productCounts, product.getFullyQualifiedName())));

    bulkAssets(client, productAssets + "remove", table);
    bulkAssets(client, "/v1/domains/" + domain.getFullyQualifiedName() + "/assets/remove", table);

    awaitSearch(
        () -> {
          assertEquals(0, assetCount(client, productCounts, product.getFullyQualifiedName()));
          assertEquals(0, assetCount(client, domainCounts, domain.getFullyQualifiedName()));
        });
  }

  private static Domain createDomain(
      final OpenMetadataClient client, final String name, final String parent) {
    return client
        .domains()
        .create(
            new CreateDomain()
                .withName(name)
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("Domain whose assets are searched")
                .withParent(parent));
  }

  private static Table createTable(
      final OpenMetadataClient client,
      final DatabaseSchema schema,
      final String name,
      final Domain domain) {
    return client
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static DataProduct createDataProduct(
      final OpenMetadataClient client, final String name, final Domain domain) {
    return client
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(name)
                .withDescription("Data product counted under its domain")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  /** The search a domain tab sends: the domain itself or anything below it. */
  private static String search(
      final OpenMetadataClient client, final String index, final Domain domain) {
    final String fqn = domain.getFullyQualifiedName();
    final String filter =
        """
        {"query":{"bool":{"should":[\
        {"term":{"domains.fullyQualifiedName":"%s"}},\
        {"prefix":{"domains.fullyQualifiedName":"%s."}}]}}}"""
            .formatted(fqn, fqn);

    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/search/query?q=&index="
                + index
                + "&from=0&size=50&query_filter="
                + URLEncoder.encode(filter, StandardCharsets.UTF_8),
            null,
            RequestOptions.builder().build());
  }

  private static boolean containsAll(final String response, final UUID... ids) {
    return List.of(ids).stream().allMatch(id -> response.contains("\"" + id + "\""));
  }

  private static void awaitSearch(final Runnable assertion) {
    Awaitility.await("search index catches up")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(assertion::run);
  }
}
