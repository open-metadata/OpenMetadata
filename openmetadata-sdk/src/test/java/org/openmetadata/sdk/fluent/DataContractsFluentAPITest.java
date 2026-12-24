/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 *  except in compliance with the License. You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software distributed under the
 *  License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 *  either express or implied. See the License for the specific language governing permissions
 *  and limitations under the License.
 */
package org.openmetadata.sdk.fluent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.data.ContractSLA;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.fluent.DataContracts.FluentDataContract;
import org.openmetadata.sdk.fluent.DataContracts.ResultBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.datacontracts.DataContractService;

/**
 * The requests the {@link DataContracts} fluent API sends. A real {@link DataContractService} runs
 * on a {@link RecordingHttpClient}, so each test sees what goes over the wire.
 *
 * <p>{@code DataContracts.defaultClient} is a static by production design; each test sets it and
 * {@code @AfterEach} clears it, so the class runs on one thread.
 */
@Execution(ExecutionMode.SAME_THREAD)
public class DataContractsFluentAPITest {

  private static final UUID CONTRACT_ID = UUID.fromString("6f1c2d3e-4a5b-4c6d-8e7f-901234567890");
  private static final UUID TABLE_ID = UUID.fromString("0a1b2c3d-4e5f-4a6b-8c7d-8e9f0a1b2c3d");
  private static final String CONTRACT_FQN = "svc.db.schema.orders.dataContract_orders";
  private static final String CONTRACT_PATH =
      "/v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890";

  private RecordingHttpClient http;
  private OpenMetadataClient client;

  @BeforeEach
  void setUp() {
    http = new RecordingHttpClient();
    DataContractService service = new DataContractService(http);
    client =
        new OpenMetadataClient(OpenMetadataConfig.builder().baseUrl("http://localhost").build()) {
          @Override
          public DataContractService dataContracts() {
            return service;
          }
        };
    DataContracts.setDefaultClient(client);
  }

  @AfterEach
  void clearDefaultClient() {
    DataContracts.setDefaultClient(null);
  }

  @Test
  void createSendsTheNameEntityDescriptionAndStatus() {
    EntityReference table = new EntityReference().withId(TABLE_ID).withType("table");
    http.respond(HttpMethod.POST, "/v1/dataContracts", contract());

    DataContracts.create()
        .name("orders")
        .forEntity(table)
        .withDescription("Created using fluent API")
        .withStatus(EntityStatus.APPROVED)
        .execute();

    CreateDataContract sent = http.lastBody(CreateDataContract.class);
    assertEquals(List.of("POST /v1/dataContracts"), http.requestLines(), "requests sent");
    assertEquals("orders", sent.getName(), "name");
    assertSame(table, sent.getEntity(), "entity");
    assertEquals("Created using fluent API", sent.getDescription(), "description");
    assertEquals(EntityStatus.APPROVED, sent.getEntityStatus(), "entity status");
  }

  @Test
  void createSendsTheSchemaSlaAndReviewers() {
    EntityReference reviewer = new EntityReference().withId(TABLE_ID).withType("user");
    http.respond(HttpMethod.POST, "/v1/dataContracts", contract());

    DataContracts.create()
        .name("orders")
        .withSchema(List.of(new Column().withName("id")))
        .withSla(new ContractSLA().withAvailabilityTime("08:00 UTC"))
        .withReviewers(List.of(reviewer))
        .execute();

    CreateDataContract sent = http.lastBody(CreateDataContract.class);
    assertEquals(
        List.of("id"), sent.getSchema().stream().map(Column::getName).toList(), "schema columns");
    assertEquals("08:00 UTC", sent.getSla().getAvailabilityTime(), "SLA availability");
    assertEquals(List.of(reviewer), sent.getReviewers(), "reviewers");
  }

  @Test
  void createOrUpdateSendsAPutSoASecondCallUpdates() {
    http.respond(HttpMethod.PUT, "/v1/dataContracts", contract());

    DataContracts.create().name("orders").withDescription("Updated description").createOrUpdate();

    assertEquals(List.of("PUT /v1/dataContracts"), http.requestLines(), "requests sent");
    assertEquals(
        "Updated description",
        http.lastBody(CreateDataContract.class).getDescription(),
        "description");
  }

  @Test
  void eachSemanticRuleIsAddedInOrder() {
    http.respond(HttpMethod.POST, "/v1/dataContracts", contract());

    DataContracts.create()
        .name("orders")
        .withSemanticRule(new SemanticsRule().withName("Rule 1"))
        .withSemanticRule(new SemanticsRule().withName("Rule 2"))
        .execute();

    assertEquals(
        List.of("Rule 1", "Rule 2"),
        http.lastBody(CreateDataContract.class).getSemantics().stream()
            .map(SemanticsRule::getName)
            .toList(),
        "semantic rule names in the request");
  }

  @Test
  void findWithIncludeAllFetchesTheContractWithReviewersOwnersAndLatestResult() {
    http.respond(HttpMethod.GET, CONTRACT_PATH, contract());

    FluentDataContract loaded = DataContracts.find(CONTRACT_ID).includeAll().fetch();

    assertEquals(
        List.of("GET /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890"),
        http.requestLines(),
        "requests sent");
    assertEquals(
        Set.of("reviewers", "owners", "latestResult"),
        Set.copyOf(Arrays.asList(http.lastQueryParams().get("fields").split(","))),
        "fields query parameter");
    assertEquals(CONTRACT_ID, loaded.getId(), "loaded id");
    assertEquals(CONTRACT_FQN, loaded.getFqn(), "loaded fqn");
  }

  @Test
  void findByNameFetchesTheContractByItsFqn() {
    http.respond(
        HttpMethod.GET,
        "/v1/dataContracts/name/svc.db.schema.orders.dataContract_orders",
        contract());

    FluentDataContract loaded = DataContracts.findByName(CONTRACT_FQN).fetch();

    assertEquals(
        List.of("GET /v1/dataContracts/name/svc.db.schema.orders.dataContract_orders"),
        http.requestLines(),
        "requests sent");
    assertEquals(CONTRACT_ID, loaded.getId(), "loaded id");
  }

  @Test
  void findByEntityFetchesTheContractOfThatEntity() {
    http.respond(HttpMethod.GET, "/v1/dataContracts/entity", contract());

    FluentDataContract loaded = DataContracts.findByEntity(TABLE_ID, "table").fetch();

    assertEquals(List.of("GET /v1/dataContracts/entity"), http.requestLines(), "requests sent");
    assertEquals(
        Map.of("entityId", "0a1b2c3d-4e5f-4a6b-8c7d-8e9f0a1b2c3d", "entityType", "table"),
        http.lastQueryParams(),
        "query parameters");
    assertEquals(CONTRACT_ID, loaded.getId(), "loaded id");
  }

  @Test
  void addResultSendsTheMessageAndExecutionTimeUnderTheContractsFqn() {
    http.respond(HttpMethod.GET, CONTRACT_PATH, contract())
        .respond(HttpMethod.PUT, CONTRACT_PATH + "/results", new DataContractResult());

    DataContracts.forContract(CONTRACT_ID)
        .addResult()
        .success()
        .withMessage("All validations passed")
        .withExecutionTime(1500L)
        .execute();

    DataContractResult sent = http.lastBody(DataContractResult.class);
    assertEquals(
        List.of(
            "GET /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890",
            "PUT /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890/results"),
        http.requestLines(),
        "requests sent");
    assertEquals(CONTRACT_FQN, sent.getDataContractFQN(), "contract fqn");
    assertEquals("All validations passed", sent.getResult(), "message");
    assertEquals(1500L, sent.getExecutionTime(), "execution time");
  }

  static Stream<Arguments> resultStatuses() {
    return Stream.of(
        Arguments.of(
            ContractExecutionStatus.Success, (UnaryOperator<ResultBuilder>) b -> b.success()),
        Arguments.of(
            ContractExecutionStatus.Running, (UnaryOperator<ResultBuilder>) b -> b.running()),
        Arguments.of(
            ContractExecutionStatus.Failed, (UnaryOperator<ResultBuilder>) b -> b.failed()),
        Arguments.of(
            ContractExecutionStatus.Aborted, (UnaryOperator<ResultBuilder>) b -> b.aborted()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("resultStatuses")
  void eachResultStatusShortcutSendsItsStatus(
      ContractExecutionStatus expected, UnaryOperator<ResultBuilder> shortcut) {
    http.respond(HttpMethod.GET, CONTRACT_PATH, contract())
        .respond(HttpMethod.PUT, CONTRACT_PATH + "/results", new DataContractResult());

    shortcut.apply(DataContracts.forContract(CONTRACT_ID).addResult()).execute();

    assertEquals(
        expected,
        http.lastBody(DataContractResult.class).getContractExecutionStatus(),
        "status sent");
  }

  @Test
  void saveSendsTheChangedDescriptionAndStatus() {
    http.respond(HttpMethod.GET, CONTRACT_PATH, contract())
        .respond(HttpMethod.PATCH, CONTRACT_PATH, contract());

    DataContracts.find(CONTRACT_ID)
        .fetch()
        .withDescription("Updated description")
        .withStatus(EntityStatus.APPROVED)
        .save();

    assertEquals(
        List.of(
            "GET /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890",
            "PATCH /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890"),
        http.requestLines(),
        "requests sent");
    assertEquals(
        "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"Updated description\"},"
            + "{\"op\":\"replace\",\"path\":\"/entityStatus\",\"value\":\"Approved\"}]",
        http.lastBody(JsonNode.class).toString(),
        "JSON patch sent");
  }

  @Test
  void aLoadedContractAddsResultsUnderItsOwnIdAndFqn() {
    http.respond(HttpMethod.PUT, CONTRACT_PATH + "/results", new DataContractResult());

    new FluentDataContract(contract(), client)
        .addResult()
        .success()
        .withMessage("Added from fluent entity")
        .execute();

    DataContractResult sent = http.lastBody(DataContractResult.class);
    assertEquals(
        List.of("PUT /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890/results"),
        http.requestLines(),
        "requests sent");
    assertEquals(CONTRACT_FQN, sent.getDataContractFQN(), "contract fqn");
    assertEquals("Added from fluent entity", sent.getResult(), "message");
  }

  @Test
  void aLoadedContractPostsValidateToItsOwnPath() {
    http.respond(HttpMethod.POST, CONTRACT_PATH + "/validate", new DataContractResult());

    new FluentDataContract(contract(), client).validate();

    assertEquals(
        List.of("POST /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890/validate"),
        http.requestLines(),
        "requests sent");
  }

  @Test
  void aLoadedContractReadsItsLatestResultFromItsOwnPath() {
    http.respond(HttpMethod.GET, CONTRACT_PATH + "/results/latest", new DataContractResult());

    new FluentDataContract(contract(), client).getLatestResult();

    assertEquals(
        List.of("GET /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890/results/latest"),
        http.requestLines(),
        "requests sent");
  }

  @Test
  void deleteSendsADeleteWithoutHardDelete() {
    http.respond(HttpMethod.DELETE, CONTRACT_PATH, null);

    DataContracts.find(CONTRACT_ID).delete().confirm();

    assertEquals(
        List.of("DELETE /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890"),
        http.requestLines(),
        "requests sent");
    assertEquals(Map.of(), http.lastQueryParams(), "a soft delete sends no hardDelete");
  }

  @Test
  void deletePermanentlySendsHardDelete() {
    http.respond(HttpMethod.DELETE, CONTRACT_PATH, null);

    DataContracts.find(CONTRACT_ID).delete().permanently().confirm();

    assertEquals(
        List.of("DELETE /v1/dataContracts/6f1c2d3e-4a5b-4c6d-8e7f-901234567890"),
        http.requestLines(),
        "requests sent");
    assertEquals(Map.of("hardDelete", "true"), http.lastQueryParams(), "query parameters");
  }

  private static DataContract contract() {
    return new DataContract()
        .withId(CONTRACT_ID)
        .withName("orders")
        .withFullyQualifiedName(CONTRACT_FQN)
        .withDescription("Initial description")
        .withEntityStatus(EntityStatus.DRAFT);
  }
}
