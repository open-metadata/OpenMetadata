package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.RefreshFrequency;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The effective contract of an asset in a Data Product: what `GET /dataContracts/entity` answers
 * when the product has an approved contract, alone or merged with the asset's own, and how adding,
 * removing and deleting change it. Server halves of
 * playwright/e2e/Pages/DataContractInheritance.spec.ts and DataContractSchemaContract.spec.ts;
 * the Contract tab rendering those answers is in
 * openmetadata-ui/src/main/resources/ui/src/test/browser/data-contracts/.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class DataContractInheritanceIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String PRODUCT_RULE = "product_rule";
  private static final String ASSET_RULE = "asset_rule";
  private static final String TERMS = "Data Product terms of service";
  private static final String ALWAYS_TRUE = "{\"!=\":[{\"var\":\"fullyQualifiedName\"},null]}";

  @Test
  void anAssetWithoutAContractInheritsTheDataProductsWholeContract(TestNamespace ns) {
    Setup setup = assetInProduct(ns);

    DataContract effective = effectiveContract(setup.table());

    assertEquals(setup.productContract().getName(), effective.getName());
    assertEquals(setup.table().getId(), effective.getEntity().getId());
    assertTrue(effective.getInherited());
    assertTrue(effective.getTermsOfUse().getInherited());
    assertTrue(effective.getSla().getInherited());
    assertTrue(effective.getSemantics().getFirst().getInherited());
  }

  @Test
  void anAssetContractKeepsItsOwnPartsAndInheritsTheRest(TestNamespace ns) {
    Setup setup = assetInProduct(ns);
    DataContract own = assetContract(ns, setup.table(), List.of(rule(ASSET_RULE)));

    DataContract effective = effectiveContract(setup.table());
    Map<String, SemanticsRule> rules = byName(effective.getSemantics());

    assertEquals(own.getName(), effective.getName());
    assertFalse(Boolean.TRUE.equals(effective.getInherited()));
    assertTrue(effective.getTermsOfUse().getInherited());
    assertTrue(effective.getSla().getInherited());
    assertTrue(rules.get(PRODUCT_RULE).getInherited());
    assertFalse(Boolean.TRUE.equals(rules.get(ASSET_RULE).getInherited()));
  }

  @Test
  void addingAnSlaToAnAssetContractReplacesTheInheritedOne(TestNamespace ns) {
    Setup setup = assetInProduct(ns);
    DataContract own = assetContract(ns, setup.table(), null);
    JsonNode sla = MAPPER.valueToTree(new ContractSLA().withRefreshFrequency(hours(2)));

    client().dataContracts().patch(own.getId(), addOperation("/sla", sla));
    DataContract effective = effectiveContract(setup.table());

    assertFalse(Boolean.TRUE.equals(effective.getSla().getInherited()));
    assertEquals(hours(2), effective.getSla().getRefreshFrequency());
  }

  @Test
  void validatingAnAssetThatOnlyInheritsStoresTheResultOnTheAsset(TestNamespace ns) {
    Setup setup = assetInProduct(ns);

    DataContractResult result =
        client()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/dataContracts/entity/validate?entityId="
                    + setup.table().getId()
                    + "&entityType="
                    + Entity.TABLE,
                null,
                DataContractResult.class);

    assertTrue(result.getDataContractFQN().startsWith(setup.table().getFullyQualifiedName()));
    assertNotEquals(
        setup.productContract().getId(),
        client().dataContracts().getByEntityId(setup.table().getId(), Entity.TABLE).getId());
  }

  @Test
  void removingTheAssetFromTheDataProductDropsTheInheritedContract(TestNamespace ns) {
    Setup setup = assetInProduct(ns);
    assertTrue(effectiveContract(setup.table()).getInherited());

    client()
        .dataProducts()
        .bulkRemoveAssets(
            setup.product().getFullyQualifiedName(),
            new BulkAssets().withAssets(List.of(setup.table().getEntityReference())));

    assertThrows(OpenMetadataException.class, () -> effectiveContract(setup.table()));
  }

  @Test
  void deletingTheAssetContractFallsBackToTheInheritedOne(TestNamespace ns) {
    Setup setup = assetInProduct(ns);
    DataContract own = assetContract(ns, setup.table(), null);
    assertEquals(own.getName(), effectiveContract(setup.table()).getName());

    client()
        .dataContracts()
        .delete(own.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    DataContract effective = effectiveContract(setup.table());

    assertEquals(setup.productContract().getName(), effective.getName());
    assertTrue(effective.getInherited());
    assertEquals(TERMS, effective.getTermsOfUse().getContent());
  }

  @Test
  void aTableInheritsOnlyAnApprovedSchemaContract(TestNamespace ns) {
    Table approvedSchemaTable = table(ns);
    Table draftSchemaTable = table(ns);
    DataContract approved = schemaContract(ns, approvedSchemaTable, EntityStatus.APPROVED);
    schemaContract(ns, draftSchemaTable, EntityStatus.DRAFT);

    DataContract effective = effectiveContract(approvedSchemaTable);

    assertEquals(approved.getName(), effective.getName());
    assertEquals(approvedSchemaTable.getId(), effective.getEntity().getId());
    assertTrue(effective.getInherited());
    assertEquals(hours(1), effective.getSla().getRefreshFrequency());
    assertThrows(OpenMetadataException.class, () -> effectiveContract(draftSchemaTable));
  }

  // ------------------------------------------------------------- Helpers

  private record Setup(Table table, DataProduct product, DataContract productContract) {}

  /** A table in a Data Product whose approved contract has terms, an SLA and one rule. */
  private static Setup assetInProduct(TestNamespace ns) {
    Domain domain = domain(ns);
    DataProduct product = dataProduct(ns, domain);
    DataContract productContract =
        client()
            .dataContracts()
            .create(
                new CreateDataContract()
                    // Unprefixed: running an inherited contract names the asset's copy
                    // "<product contract> - <asset>", which must fit the 256-character name.
                    .withName("product_contract")
                    .withEntity(product.getEntityReference())
                    .withEntityStatus(EntityStatus.APPROVED)
                    .withTermsOfUse(TERMS)
                    .withSla(new ContractSLA().withRefreshFrequency(hours(1)))
                    .withSemantics(List.of(rule(PRODUCT_RULE))));
    Table table = table(ns);
    setDomain(table, domain);
    client()
        .dataProducts()
        .bulkAddAssets(
            product.getFullyQualifiedName(),
            new BulkAssets().withAssets(List.of(table.getEntityReference())));
    return new Setup(table, product, productContract);
  }

  private static DataContract assetContract(
      TestNamespace ns, Table table, List<SemanticsRule> semantics) {
    return client()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("asset_contract"))
                .withEntity(table.getEntityReference())
                .withSemantics(semantics));
  }

  private static DataContract schemaContract(TestNamespace ns, Table table, EntityStatus status) {
    return client()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("schema_contract"))
                .withEntity(table.getDatabaseSchema())
                .withSla(new ContractSLA().withRefreshFrequency(hours(1)))
                .withEntityStatus(status));
  }

  private static DataContract effectiveContract(Table table) {
    return client().dataContracts().getByEntityId(table.getId(), Entity.TABLE);
  }

  private static SemanticsRule rule(String name) {
    return new SemanticsRule()
        .withName(name)
        .withDescription("Every asset has a name")
        .withEnabled(true)
        .withRule(ALWAYS_TRUE);
  }

  private static Map<String, SemanticsRule> byName(List<SemanticsRule> rules) {
    return rules.stream().collect(Collectors.toMap(SemanticsRule::getName, Function.identity()));
  }

  private static RefreshFrequency hours(int interval) {
    return new RefreshFrequency().withInterval(interval).withUnit(RefreshFrequency.Unit.HOUR);
  }

  private static Table table(TestNamespace ns) {
    return TableTestFactory.createSimple(
        ns, DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName());
  }

  private static Domain domain(TestNamespace ns) {
    return ns.trackRoot(
        Entity.DOMAIN,
        client()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("contract_domain"))
                    .withDescription("Contract inheritance")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)));
  }

  private static DataProduct dataProduct(TestNamespace ns, Domain domain) {
    return client()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix("contract_product"))
                .withDescription("Contract inheritance")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static void setDomain(Table table, Domain domain) {
    ArrayNode domains = MAPPER.createArrayNode();
    domains.addObject().put("id", domain.getId().toString()).put("type", Entity.DOMAIN);
    client().tables().patch(table.getId(), addOperation("/domains", domains));
  }

  private static JsonNode addOperation(String path, JsonNode value) {
    ArrayNode patch = MAPPER.createArrayNode();
    patch.addObject().put("op", "add").put("path", path).set("value", value);
    return patch;
  }

  private static OpenMetadataClient client() {
    return SdkClients.adminClient();
  }
}
