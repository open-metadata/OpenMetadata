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
import org.openmetadata.schema.api.data.CreateProcessModel;
import org.openmetadata.schema.entity.data.ProcessModel;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.governance.ProcessModelService;

@Execution(ExecutionMode.CONCURRENT)
public class ProcessModelResourceIT extends BaseEntityIT<ProcessModel, CreateProcessModel> {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  {
    supportsEntityStatus = true;
    supportsDataContract = false;
    supportsBulkAPI = false;
  }

  @Override
  protected CreateProcessModel createMinimalRequest(TestNamespace ns) {
    return new CreateProcessModel()
        .withName(ns.prefix("process"))
        .withDescription("Test process model created by integration test");
  }

  @Override
  protected CreateProcessModel createRequest(String name, TestNamespace ns) {
    return new CreateProcessModel().withName(name);
  }

  @Override
  protected ProcessModel createEntity(CreateProcessModel createRequest) {
    return service().create(createRequest);
  }

  @Override
  protected ProcessModel getEntity(String id) {
    return service().get(id);
  }

  @Override
  protected ProcessModel getEntityByName(String fqn) {
    return service().getByName(fqn);
  }

  @Override
  protected ProcessModel patchEntity(String id, ProcessModel entity) {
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
    return "processModel";
  }

  @Override
  protected void validateCreatedEntity(ProcessModel entity, CreateProcessModel createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertEquals(createRequest.getName(), entity.getFullyQualifiedName());
  }

  @Override
  protected ListResponse<ProcessModel> listEntities(ListParams params) {
    return service().list(params);
  }

  @Override
  protected ProcessModel getEntityWithFields(String id, String fields) {
    return service().get(id, fields);
  }

  @Override
  protected ProcessModel getEntityByNameWithFields(String fqn, String fields) {
    return service().getByName(fqn, fields);
  }

  @Override
  protected ProcessModel getEntityIncludeDeleted(String id) {
    return service().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return service().getVersionList(id);
  }

  @Override
  protected ProcessModel getVersion(UUID id, Double version) {
    return service().getVersion(id.toString(), version);
  }

  private ProcessModelService service() {
    return SdkClients.adminClient().processModels();
  }

  @Test
  void patch_clientCannotSetDocument(TestNamespace ns) throws Exception {
    ProcessModel created = service().create(createMinimalRequest(ns));
    JsonNode patch =
        MAPPER.readTree(
            """
            [{"op": "add", "path": "/document",
              "value": {"sha256": "deadbeef", "sizeBytes": 10}}]
            """);

    ProcessModel patched = service().patch(created.getId(), patch);

    assertNull(patched.getDocument());
    assertEquals(created.getVersion(), patched.getVersion());
    assertNull(service().get(created.getId().toString(), "document").getDocument());
  }

  @Test
  void put_rejectsClientDocument(TestNamespace ns) {
    ProcessModel created = service().create(createMinimalRequest(ns));
    Map<String, Object> body = new HashMap<>();
    body.put("name", created.getName());
    body.put("document", Map.of("sha256", "deadbeef", "sizeBytes", 10));

    assertThrows(
        InvalidRequestException.class,
        () ->
            SdkClients.adminClient()
                .getHttpClient()
                .execute(HttpMethod.PUT, "/v1/processModels", body, ProcessModel.class));

    assertNull(service().get(created.getId().toString(), "document").getDocument());
  }
}
