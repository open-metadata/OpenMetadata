package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.GovernanceWorkflowActions;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * The data product ODPS YAML contract: export, validate, import a re-identified export as a new
 * product, and merge an export back without losing the product's domain and owners. The server
 * half of playwright/e2e/Pages/DataProductODPS.spec.ts's "REST contract" group.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class DataProductOdpsContractIT {

  private static final YAMLMapper YAML = new YAMLMapper();
  private static final RequestOptions SEND_YAML =
      RequestOptions.builder()
          .header("Content-Type", "application/yaml")
          .header("Accept", "application/json")
          .build();

  private static Domain domain(TestNamespace ns) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix("odps_domain_" + UUID.randomUUID().toString().substring(0, 8)))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("ODPS contract"));
  }

  private static DataProduct product(
      Domain domain, CreateDataProduct.DataProductType type, List<EntityReference> owners) {
    String name = "odps-contract-" + UUID.randomUUID().toString().substring(0, 8);
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(name)
                .withDisplayName(name)
                .withDescription("ODPS contract product")
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDataProductType(type)
                .withOwners(owners));
  }

  private static String exportYaml(DataProduct product) {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/dataProducts/" + product.getId() + "/odps/yaml",
            null,
            RequestOptions.builder().header("Accept", "application/yaml").build());
  }

  private static String exportJsonByName(DataProduct product) {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/dataProducts/name/" + product.getFullyQualifiedName() + "/odps",
            null);
  }

  private static JsonNode sendJson(HttpMethod method, String path, String json) {
    return JsonUtils.readTree(
        SdkClients.adminClient().getHttpClient().executeForString(method, path, json));
  }

  private static EntityStatus storedStatus(String id) {
    return SdkClients.adminClient().dataProducts().get(id).getEntityStatus();
  }

  private static JsonNode sendYaml(HttpMethod method, String path, String yaml) {
    return JsonUtils.readTree(
        SdkClients.adminClient().getHttpClient().executeForString(method, path, yaml, SEND_YAML));
  }

  /** The export with its productID (the imported entity's name) and display name replaced. */
  private static String reidentified(String yaml, String productId) throws Exception {
    JsonNode doc = YAML.readTree(yaml);
    doc.path("product")
        .path("details")
        .forEach(
            details -> ((ObjectNode) details).put("productID", productId).put("name", productId));
    return YAML.writeValueAsString(doc);
  }

  @Test
  void exportedYaml_carriesTheOdpsVersionAndTheProductName(TestNamespace ns) throws Exception {
    DataProduct product = product(domain(ns), CreateDataProduct.DataProductType.DATASET, null);

    JsonNode doc = YAML.readTree(exportYaml(product));

    assertTrue(doc.hasNonNull("version"), "the export names its ODPS version");
    assertTrue(
        doc.toString().toLowerCase().contains(product.getName().toLowerCase()),
        "the export carries the product's name");
  }

  @Test
  void exportedYaml_takesItsStatusFromTheEntityStatus(TestNamespace ns) throws Exception {
    DataProduct product = product(domain(ns), CreateDataProduct.DataProductType.DATASET, null);
    GovernanceWorkflowActions.moveToStage(
        Entity.DATA_PRODUCT, product.getId(), EntityStatus.DEPRECATED);

    JsonNode doc = YAML.readTree(exportYaml(product));

    assertEquals(
        "sunset",
        doc.path("product").path("details").path("en").path("status").asText(),
        "a Deprecated product exports the ODPS status sunset");
  }

  @Test
  void get_doesNotReturnTheRemovedLifecycleStage(TestNamespace ns) {
    DataProduct product = product(domain(ns), CreateDataProduct.DataProductType.DATASET, null);

    JsonNode stored =
        JsonUtils.readTree(
            SdkClients.adminClient()
                .getHttpClient()
                .executeForString(HttpMethod.GET, "/v1/dataProducts/" + product.getId(), null));

    assertFalse(stored.has("lifecycleStage"), "lifecycleStage was removed from data products");
  }

  @Test
  void validateYaml_acceptsAnExportedDocument(TestNamespace ns) {
    DataProduct product = product(domain(ns), CreateDataProduct.DataProductType.DATASET, null);

    JsonNode summary =
        sendYaml(HttpMethod.POST, "/v1/dataProducts/odps/validate/yaml", exportYaml(product));

    assertTrue(summary.path("valid").asBoolean(), "an export validates");
    assertFalse(summary.path("version").asText().isEmpty(), "the summary names the version");
  }

  @Test
  void validateYaml_refusesADocumentThatIsNotOdps() {
    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                sendYaml(
                    HttpMethod.POST,
                    "/v1/dataProducts/odps/validate/yaml",
                    "not: a valid odps document\nfoo: bar\n"));

    assertEquals(400, refused.getStatusCode());
  }

  @Test
  void importYaml_createsANewProductFromAReidentifiedExport(TestNamespace ns) throws Exception {
    Domain domain = domain(ns);
    DataProduct source = product(domain, CreateDataProduct.DataProductType.REPORTS, null);
    String newName = "odps-imported-" + UUID.randomUUID().toString().substring(0, 8);

    JsonNode imported =
        sendYaml(
            HttpMethod.POST,
            "/v1/dataProducts/odps/yaml?domain=" + domain.getFullyQualifiedName(),
            reidentified(exportYaml(source), newName));

    assertNotEquals(source.getId().toString(), imported.path("id").asText());
    assertEquals(newName, imported.path("name").asText());
    assertEquals("REPORTS", imported.path("dataProductType").asText());
  }

  @Test
  void mergeYaml_keepsTheProductsDomainAndOwners(TestNamespace ns) {
    Domain domain = domain(ns);
    User admin = SdkClients.adminClient().users().getByName("admin");
    DataProduct product =
        product(
            domain,
            CreateDataProduct.DataProductType.DATASET,
            List.of(new EntityReference().withId(admin.getId()).withType("user")));

    JsonNode merged =
        sendYaml(
            HttpMethod.PUT,
            "/v1/dataProducts/odps/yaml?strategy=merge&domain=" + domain.getFullyQualifiedName(),
            exportYaml(product));

    assertEquals(product.getId().toString(), merged.path("id").asText());
    DataProduct refetched =
        SdkClients.adminClient().dataProducts().get(product.getId().toString(), "domains,owners");
    assertEquals(domain.getId(), refetched.getDomains().get(0).getId());
    assertEquals(admin.getId(), refetched.getOwners().get(0).getId());
  }

  @Test
  void replaceJson_ofAnExportKeepsTheStoredEntityStatus(TestNamespace ns) {
    Domain domain = domain(ns);
    DataProduct product = product(domain, CreateDataProduct.DataProductType.DATASET, null);
    GovernanceWorkflowActions.moveToStage(
        Entity.DATA_PRODUCT, product.getId(), EntityStatus.DEPRECATED);

    JsonNode replaced =
        sendJson(
            HttpMethod.PUT,
            "/v1/dataProducts/odps?strategy=replace&domain=" + domain.getFullyQualifiedName(),
            exportJsonByName(product));

    assertEquals(product.getId().toString(), replaced.path("id").asText());
    assertEquals(
        EntityStatus.DEPRECATED,
        storedStatus(product.getId().toString()),
        "replacing a product with its own export keeps its entityStatus");
    assertEquals(
        "sunset",
        JsonUtils.readTree(exportJsonByName(product))
            .path("product")
            .path("details")
            .path("en")
            .path("status")
            .asText(),
        "the product still exports sunset after the round trip");
  }

  @Test
  void importJson_ignoresTheStatusTheDocumentCarries(TestNamespace ns) throws Exception {
    Domain domain = domain(ns);
    DataProduct source = product(domain, CreateDataProduct.DataProductType.DATASET, null);
    String newName = "odps-imported-" + UUID.randomUUID().toString().substring(0, 8);
    ObjectNode doc = (ObjectNode) JsonUtils.readTree(exportJsonByName(source));
    ObjectNode details = (ObjectNode) doc.path("product").path("details").path("en");
    details.put("productID", newName).put("name", newName).put("status", "production");

    JsonNode imported =
        sendJson(
            HttpMethod.POST,
            "/v1/dataProducts/odps?domain=" + domain.getFullyQualifiedName(),
            doc.toString());

    assertNotEquals(source.getId().toString(), imported.path("id").asText());
    assertEquals(newName, imported.path("name").asText());
    assertEquals(
        EntityStatus.UNPROCESSED,
        storedStatus(imported.path("id").asText()),
        "an ODPS status of production leaves the imported product Unprocessed, not Approved");
  }
}
