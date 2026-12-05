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

package org.openmetadata.service.datacontract.odcs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.ContractSecurity;
import org.openmetadata.schema.api.data.Policy;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.TermsOfUse;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.ODCSConverter;

class ODCSExportContextTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final ODCSExportService exporter = new ODCSExportService(contract -> List.of());

  @Test
  void resolvesDataProductAndDomainFromGovernedTable() {
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName("my_service.my_db.my_schema.orders")
            .withDataProducts(
                List.of(
                    new EntityReference()
                        .withType(Entity.DATA_PRODUCT)
                        .withName("Sales")
                        .withFullyQualifiedName("Sales")))
            .withDomains(
                List.of(
                    new EntityReference()
                        .withType(Entity.DOMAIN)
                        .withName("Marketing")
                        .withFullyQualifiedName("Marketing")));

    ODCSExportContext context = ODCSExportContext.fromEntity(table, table.getEntityReference());

    assertEquals("Sales", context.dataProduct());
    assertEquals("Marketing", context.domain());
  }

  @Test
  void resolvesSubDomainHierarchyAndSortedMultipleMemberships() {
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName("my_service.my_db.my_schema.orders")
            .withDataProducts(
                List.of(
                    new EntityReference().withType(Entity.DATA_PRODUCT).withName("Sales"),
                    new EntityReference().withType(Entity.DATA_PRODUCT).withName("Analytics")))
            .withDomains(
                List.of(
                    new EntityReference()
                        .withType(Entity.DOMAIN)
                        .withName("Campaigns")
                        .withFullyQualifiedName("Marketing.Campaigns")));

    ODCSExportContext context = ODCSExportContext.fromEntity(table, table.getEntityReference());

    assertEquals("Analytics, Sales", context.dataProduct());
    assertEquals("Marketing.Campaigns", context.domain());
  }

  @Test
  void leavesDataProductAndDomainUnsetWhenAssetBelongsToNone() {
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("orders")
            .withFullyQualifiedName("my_service.my_db.my_schema.orders");

    ODCSExportContext context = ODCSExportContext.fromEntity(table, table.getEntityReference());

    assertNull(context.dataProduct());
    assertNull(context.domain());
  }

  @Test
  void resolvesDataProductEntityContractItselfAndItsDomain() {
    DataProduct dataProduct =
        new DataProduct()
            .withId(UUID.randomUUID())
            .withName("Sales")
            .withFullyQualifiedName("Sales")
            .withDomains(
                List.of(
                    new EntityReference()
                        .withType(Entity.DOMAIN)
                        .withName("Marketing")
                        .withFullyQualifiedName("Marketing")));

    ODCSExportContext context =
        ODCSExportContext.fromEntity(
            dataProduct,
            new EntityReference()
                .withId(dataProduct.getId())
                .withType(Entity.DATA_PRODUCT)
                .withName("Sales")
                .withFullyQualifiedName("Sales"));

    assertEquals("Sales", context.dataProduct());
    assertEquals("Marketing", context.domain());
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void exportWritesGovernanceMetadataAndInheritedPartsAcrossVersions(String version) {
    DataContract effective =
        new DataContract()
            .withId(UUID.randomUUID())
            .withName("sales_dp_contract - orders")
            .withEntityStatus(EntityStatus.DRAFT)
            .withEntity(
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType(Entity.TABLE)
                    .withName("orders")
                    .withFullyQualifiedName("my_service.my_db.my_schema.orders"))
            .withSla(
                new ContractSLA()
                    .withInherited(true)
                    .withRefreshFrequency(
                        new RefreshFrequency()
                            .withInterval(24)
                            .withUnit(RefreshFrequency.Unit.HOUR)))
            .withSecurity(
                new ContractSecurity()
                    .withInherited(true)
                    .withDataClassification("Confidential")
                    .withPolicies(
                        List.of(
                            new Policy()
                                .withAccessPolicy("analyst")
                                .withIdentities(List.of("alice")))))
            .withTermsOfUse(new TermsOfUse().withInherited(true).withContent("Internal only"));

    ODCSExportContext context = new ODCSExportContext("Sales", "Marketing");
    JsonNode exported = exporter.export(effective, version, context).requireValid();

    if (version.startsWith("v2")) {
      assertEquals("Sales", exported.path("quantumName").asText());
      assertEquals("Marketing", exported.path("datasetDomain").asText());
      assertEquals("my_schema", exported.path("datasetName").asText());
    } else {
      assertEquals("Sales", exported.path("dataProduct").asText());
      assertEquals("Marketing", exported.path("domain").asText());
    }
    assertEquals(24, exported.at("/slaProperties/0/value").asInt());
    assertEquals("analyst", exported.at("/roles/0/role").asText());
    assertEquals("terms-of-use", exported.at("/tags/0").asText());
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void exportOmitsDataProductAndDomainWhenAssetHasNone(String version) {
    DataContract contract =
        new DataContract()
            .withId(UUID.randomUUID())
            .withName("orders_contract")
            .withEntityStatus(EntityStatus.APPROVED)
            .withEntity(
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType(Entity.TABLE)
                    .withName("orders")
                    .withFullyQualifiedName("my_service.my_db.my_schema.orders"));

    JsonNode exported = exporter.export(contract, version, ODCSExportContext.EMPTY).requireValid();

    if (version.startsWith("v2")) {
      assertEquals("orders_contract", exported.path("quantumName").asText());
      assertFalse(exported.has("datasetDomain"));
      assertEquals("my_schema", exported.path("datasetName").asText());
    } else {
      assertFalse(exported.has("dataProduct"));
      assertFalse(exported.has("domain"));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void liveGovernanceMetadataWinsOverPreservedImportedDomainAndDataProduct(String version)
      throws Exception {
    JsonNode importedDoc =
        JSON.readTree(
            """
            {
              "apiVersion": "v3.1.0",
              "kind": "DataContract",
              "id": "11111111-1111-1111-1111-111111111111",
              "name": "orders_contract",
              "version": "1.0.0",
              "status": "active",
              "dataProduct": "LegacyProduct",
              "domain": "LegacyDomain"
            }
            """);
    DataContract contract =
        ODCSConverter.fromODCS(
            ODCSLenientReader.readOrReject(JSON, importedDoc.deepCopy()),
            new EntityReference()
                .withId(UUID.randomUUID())
                .withType(Entity.TABLE)
                .withName("orders")
                .withFullyQualifiedName("my_service.my_db.my_schema.orders"),
            null,
            ODCSImportIssues.discarding(),
            importedDoc);

    String productField = version.startsWith("v2") ? "quantumName" : "dataProduct";
    String domainField = version.startsWith("v2") ? "datasetDomain" : "domain";

    JsonNode withGovernance =
        exporter
            .export(contract, version, new ODCSExportContext("Sales", "Marketing"))
            .requireValid();
    assertEquals("Sales", withGovernance.path(productField).asText());
    assertEquals("Marketing", withGovernance.path(domainField).asText());
  }

  /** Exports before #38981 wrote FQN-derived labels; an import must not bring them back. */
  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void labelsFromAnImportedDocumentAreNotRestoredForAnAssetWithoutGovernance(String version)
      throws Exception {
    JsonNode importedDoc =
        JSON.readTree(
            """
            {
              "apiVersion": "v3.1.0",
              "kind": "DataContract",
              "id": "11111111-1111-1111-1111-111111111111",
              "name": "orders_contract",
              "version": "1.0.0",
              "status": "active",
              "dataProduct": "my_service.my_db.my_schema.orders",
              "domain": "my_service.my_db"
            }
            """);
    DataContract contract =
        ODCSConverter.fromODCS(
            ODCSLenientReader.readOrReject(JSON, importedDoc.deepCopy()),
            new EntityReference()
                .withId(UUID.randomUUID())
                .withType(Entity.TABLE)
                .withName("orders")
                .withFullyQualifiedName("my_service.my_db.my_schema.orders"),
            null,
            ODCSImportIssues.discarding(),
            importedDoc);

    JsonNode exported = exporter.export(contract, version, ODCSExportContext.EMPTY).requireValid();

    if (version.startsWith("v2")) {
      // v2.2 requires quantumName, so the contract's own name stands in for a data product.
      assertEquals("orders_contract", exported.path("quantumName").asText());
      assertFalse(exported.has("datasetDomain"));
    } else {
      assertFalse(exported.has("dataProduct"));
      assertFalse(exported.has("domain"));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"v3.1.0", "v3.0.2", "v2.2.2"})
  void exportFallsBackToDataProductEntityNameWhenContextIsEmpty(String version) {
    DataContract dpContract =
        new DataContract()
            .withId(UUID.randomUUID())
            .withName("sales_dp_contract")
            .withEntityStatus(EntityStatus.APPROVED)
            .withEntity(
                new EntityReference()
                    .withId(UUID.randomUUID())
                    .withType(Entity.DATA_PRODUCT)
                    .withName("Sales")
                    .withFullyQualifiedName("Sales"));

    JsonNode exported =
        exporter.export(dpContract, version, ODCSExportContext.EMPTY).requireValid();

    String productField = version.startsWith("v2") ? "quantumName" : "dataProduct";
    String domainField = version.startsWith("v2") ? "datasetDomain" : "domain";
    assertEquals("Sales", exported.path(productField).asText());
    assertFalse(exported.has(domainField));
  }
}
