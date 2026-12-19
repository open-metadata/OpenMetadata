package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Renaming a data product to the name another one has is refused. The server half of
 * playwright/e2e/Features/DataProductRename.spec.ts's duplicate-name test.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class DataProductRenameIT {

  private static DataProduct product(Domain domain, String name) {
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(name)
                .withDescription("Rename test")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  @Test
  void renamingToAnExistingDataProductsNameIsRefused(TestNamespace ns) {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("rename_domain_" + suffix))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Rename test"));
    DataProduct taken = product(domain, ns.prefix("taken_" + suffix));
    DataProduct renamed = product(domain, ns.prefix("renamed_" + suffix));

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PATCH,
                        "/v1/dataProducts/" + renamed.getId(),
                        JsonUtils.readTree(
                            "[{\"op\":\"replace\",\"path\":\"/name\",\"value\":\""
                                + taken.getName()
                                + "\"}]")));

    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("already exists"), refused.getMessage());
  }
}
