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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.type.ContractExecutionStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.DataContracts.FluentDataContract;
import org.openmetadata.sdk.fluent.DataContracts.ResultBuilder;
import org.openmetadata.sdk.services.datacontracts.DataContractService;

/**
 * The requests the {@link DataContracts} fluent API builds. Each call must reach
 * {@link DataContractService} with the values the caller set.
 *
 * <p>{@code DataContracts.defaultClient} is a production static; each test sets it to its mock and
 * clears it afterwards.
 */
public class DataContractsFluentAPITest {

  private static final UUID CONTRACT_ID = UUID.fromString("6f1c2d3e-4a5b-4c6d-8e7f-901234567890");
  private static final UUID TABLE_ID = UUID.fromString("0a1b2c3d-4e5f-4a6b-8c7d-8e9f0a1b2c3d");
  private static final String CONTRACT_FQN = "svc.db.schema.orders.dataContract_orders";

  @Mock private OpenMetadataClient client;
  @Mock private DataContractService service;

  @BeforeEach
  void setUp() {
    MockitoAnnotations.openMocks(this);
    when(client.dataContracts()).thenReturn(service);
    DataContracts.setDefaultClient(client);
  }

  @AfterEach
  void clearDefaultClient() {
    DataContracts.setDefaultClient(null);
  }

  @Test
  void createSendsTheNameEntityDescriptionAndStatus() {
    EntityReference table = new EntityReference().withId(TABLE_ID).withType("table");
    ArgumentCaptor<CreateDataContract> request = ArgumentCaptor.forClass(CreateDataContract.class);
    when(service.create(request.capture())).thenReturn(contract());

    DataContracts.create()
        .name("orders")
        .forEntity(table)
        .withDescription("Created using fluent API")
        .withStatus(EntityStatus.APPROVED)
        .execute();

    assertEquals("orders", request.getValue().getName());
    assertSame(table, request.getValue().getEntity());
    assertEquals("Created using fluent API", request.getValue().getDescription());
    assertEquals(EntityStatus.APPROVED, request.getValue().getEntityStatus());
  }

  @Test
  void eachSemanticRuleIsAddedInOrder() {
    ArgumentCaptor<CreateDataContract> request = ArgumentCaptor.forClass(CreateDataContract.class);
    when(service.create(request.capture())).thenReturn(contract());

    DataContracts.create()
        .name("orders")
        .withSemanticRule(new SemanticsRule().withName("Rule 1"))
        .withSemanticRule(new SemanticsRule().withName("Rule 2"))
        .execute();

    assertEquals(
        List.of("Rule 1", "Rule 2"),
        request.getValue().getSemantics().stream().map(SemanticsRule::getName).toList());
  }

  @Test
  void findWithIncludeAllFetchesTheContractWithReviewersOwnersAndLatestResult() {
    ArgumentCaptor<String> fields = ArgumentCaptor.forClass(String.class);
    when(service.get(eq(CONTRACT_ID.toString()), fields.capture())).thenReturn(contract());

    FluentDataContract loaded = DataContracts.find(CONTRACT_ID).includeAll().fetch();

    assertEquals(
        Set.of("reviewers", "owners", "latestResult"),
        Set.copyOf(Arrays.asList(fields.getValue().split(","))));
    assertEquals(CONTRACT_ID, loaded.getId());
    assertEquals(CONTRACT_FQN, loaded.getFqn());
  }

  @Test
  void findByNameFetchesTheContractByItsFqn() {
    when(service.getByName(CONTRACT_FQN)).thenReturn(contract());

    FluentDataContract loaded = DataContracts.findByName(CONTRACT_FQN).fetch();

    assertEquals(CONTRACT_ID, loaded.getId());
  }

  @Test
  void findByEntityFetchesTheContractOfThatEntity() {
    when(service.getByEntityId(TABLE_ID, "table")).thenReturn(contract());

    FluentDataContract loaded = DataContracts.findByEntity(TABLE_ID, "table").fetch();

    assertEquals(CONTRACT_ID, loaded.getId());
  }

  @Test
  void addResultSendsTheMessageAndExecutionTimeUnderTheContractsFqn() {
    when(service.get(CONTRACT_ID.toString())).thenReturn(contract());
    ArgumentCaptor<DataContractResult> result = ArgumentCaptor.forClass(DataContractResult.class);
    when(service.addResult(eq(CONTRACT_ID), result.capture())).thenReturn(new DataContractResult());

    DataContracts.forContract(CONTRACT_ID)
        .addResult()
        .success()
        .withMessage("All validations passed")
        .withExecutionTime(1500L)
        .execute();

    assertEquals(CONTRACT_FQN, result.getValue().getDataContractFQN());
    assertEquals("All validations passed", result.getValue().getResult());
    assertEquals(1500L, result.getValue().getExecutionTime());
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
    when(service.get(CONTRACT_ID.toString())).thenReturn(contract());
    ArgumentCaptor<DataContractResult> result = ArgumentCaptor.forClass(DataContractResult.class);
    when(service.addResult(eq(CONTRACT_ID), result.capture())).thenReturn(new DataContractResult());

    shortcut.apply(DataContracts.forContract(CONTRACT_ID).addResult()).execute();

    assertEquals(expected, result.getValue().getContractExecutionStatus());
  }

  @Test
  void saveSendsTheChangedDescriptionAndStatus() {
    when(service.get(CONTRACT_ID.toString())).thenReturn(contract());
    ArgumentCaptor<DataContract> sent = ArgumentCaptor.forClass(DataContract.class);
    when(service.update(eq(CONTRACT_ID.toString()), sent.capture())).thenReturn(contract());

    DataContracts.find(CONTRACT_ID)
        .fetch()
        .withDescription("Updated description")
        .withStatus(EntityStatus.APPROVED)
        .save();

    assertEquals("Updated description", sent.getValue().getDescription());
    assertEquals(EntityStatus.APPROVED, sent.getValue().getEntityStatus());
  }

  @Test
  void deleteSoftDeletesTheContract() {
    DataContracts.find(CONTRACT_ID).delete().confirm();

    verify(service).delete(CONTRACT_ID.toString());
  }

  @Test
  void deletePermanentlyHardDeletesTheContract() {
    DataContracts.find(CONTRACT_ID).delete().permanently().confirm();

    verify(service).delete(CONTRACT_ID.toString(), Map.of("hardDelete", "true"));
  }

  @Test
  void aLoadedContractAddsResultsUnderItsOwnIdAndFqn() {
    ArgumentCaptor<DataContractResult> result = ArgumentCaptor.forClass(DataContractResult.class);
    when(service.addResult(eq(CONTRACT_ID), result.capture())).thenReturn(new DataContractResult());

    new FluentDataContract(contract(), client)
        .addResult()
        .success()
        .withMessage("Added from fluent entity")
        .execute();

    assertEquals(CONTRACT_FQN, result.getValue().getDataContractFQN());
    assertEquals("Added from fluent entity", result.getValue().getResult());
  }

  @Test
  void aLoadedContractValidatesItself() {
    DataContractResult validated = new DataContractResult().withResult("validated");
    when(service.validate(CONTRACT_ID)).thenReturn(validated);

    assertSame(validated, new FluentDataContract(contract(), client).validate());
  }

  @Test
  void aLoadedContractReadsItsOwnLatestResult() {
    DataContractResult latest = new DataContractResult().withResult("latest");
    when(service.getLatestResult(CONTRACT_ID)).thenReturn(latest);

    assertSame(latest, new FluentDataContract(contract(), client).getLatestResult());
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
