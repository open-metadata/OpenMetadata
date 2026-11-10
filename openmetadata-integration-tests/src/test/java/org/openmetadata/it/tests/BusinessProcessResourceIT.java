package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateBusinessProcess;
import org.openmetadata.schema.entity.data.BusinessProcess;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.governance.BusinessProcessService;

@Execution(ExecutionMode.CONCURRENT)
public class BusinessProcessResourceIT
    extends BaseEntityIT<BusinessProcess, CreateBusinessProcess> {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  {
    supportsEntityStatus = false;
    supportsDataContract = false;
    supportsBulkAPI = false;
  }

  @Override
  protected CreateBusinessProcess createMinimalRequest(TestNamespace ns) {
    return new CreateBusinessProcess()
        .withName(ns.prefix("process"))
        .withDescription("Test business process created by integration test");
  }

  @Override
  protected CreateBusinessProcess createRequest(String name, TestNamespace ns) {
    return new CreateBusinessProcess().withName(name);
  }

  @Override
  protected BusinessProcess createEntity(CreateBusinessProcess createRequest) {
    return service().create(createRequest);
  }

  @Override
  protected BusinessProcess getEntity(String id) {
    return service().get(id);
  }

  @Override
  protected BusinessProcess getEntityByName(String fqn) {
    return service().getByName(fqn);
  }

  @Override
  protected BusinessProcess patchEntity(String id, BusinessProcess entity) {
    return service().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    service().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    service().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    service().delete(id, Map.of("hardDelete", "true"));
  }

  @Override
  protected String getEntityType() {
    return "businessProcess";
  }

  @Override
  protected void validateCreatedEntity(
      BusinessProcess entity, CreateBusinessProcess createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertEquals(createRequest.getName(), entity.getFullyQualifiedName());
  }

  @Override
  protected ListResponse<BusinessProcess> listEntities(ListParams params) {
    return service().list(params);
  }

  @Override
  protected BusinessProcess getEntityWithFields(String id, String fields) {
    return service().get(id, fields);
  }

  @Override
  protected BusinessProcess getEntityByNameWithFields(String fqn, String fields) {
    return service().getByName(fqn, fields);
  }

  @Override
  protected BusinessProcess getEntityIncludeDeleted(String id) {
    return service().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return service().getVersionList(id);
  }

  @Override
  protected BusinessProcess getVersion(UUID id, Double version) {
    return service().getVersion(id.toString(), version);
  }

  private BusinessProcessService service() {
    return SdkClients.adminClient().businessProcesses();
  }

  @Test
  void patch_clientCannotSetDocument(TestNamespace ns) throws Exception {
    BusinessProcess created = service().create(createMinimalRequest(ns));
    JsonNode patch =
        MAPPER.readTree(
            """
            [{"op": "add", "path": "/document",
              "value": {"sha256": "deadbeef", "sizeBytes": 10}}]
            """);

    BusinessProcess patched = service().patch(created.getId(), patch);

    assertNull(patched.getDocument());
    assertEquals(created.getVersion(), patched.getVersion());
    assertNull(service().get(created.getId().toString(), "document").getDocument());
  }

  @Test
  void put_rejectsClientDocument(TestNamespace ns) {
    BusinessProcess created = service().create(createMinimalRequest(ns));
    Map<String, Object> body = new HashMap<>();
    body.put("name", created.getName());
    body.put("document", Map.of("sha256", "deadbeef", "sizeBytes", 10));

    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .getHttpClient()
                .execute(HttpMethod.PUT, "/v1/businessProcesses", body, BusinessProcess.class));

    assertNull(service().get(created.getId().toString(), "document").getDocument());
  }
}
