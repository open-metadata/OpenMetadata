/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.openlineage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.openlineage.ColumnLineageFacet;
import org.openmetadata.schema.api.lineage.openlineage.ColumnLineageField;
import org.openmetadata.schema.api.lineage.openlineage.EventType;
import org.openmetadata.schema.api.lineage.openlineage.Fields;
import org.openmetadata.schema.api.lineage.openlineage.InputField;
import org.openmetadata.schema.api.lineage.openlineage.JobFacets;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageInputDataset;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageJob;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageOutputDataset;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageRun;
import org.openmetadata.schema.api.lineage.openlineage.OpenLineageRunEvent;
import org.openmetadata.schema.api.lineage.openlineage.OutputDatasetFacets;
import org.openmetadata.schema.api.lineage.openlineage.ParentJobFacet;
import org.openmetadata.schema.api.lineage.openlineage.ParentRunFacet;
import org.openmetadata.schema.api.lineage.openlineage.RunFacets;
import org.openmetadata.schema.api.lineage.openlineage.SqlJobFacet;
import org.openmetadata.schema.api.lineage.openlineage.UnresolvedEntity;
import org.openmetadata.schema.api.lineage.openlineage.UnresolvedReason;
import org.openmetadata.schema.configuration.OpenLineageEventType;
import org.openmetadata.schema.configuration.OpenLineageSettings;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.utils.JsonUtils;

@ExtendWith(MockitoExtension.class)
class OpenLineageMapperTest {

  @Mock private OpenLineageEntityResolver entityResolver;

  private OpenLineageMapper mapper;
  private static final String UPDATED_BY = "test_user";
  private static final String INPUT_FQN = "service.db.schema.input_table";
  private static final String OUTPUT_FQN = "service.db.schema.output_table";

  @BeforeEach
  void setUp() {
    mapper = new OpenLineageMapper(entityResolver);
  }

  @Test
  void mapRunEvent_nullEvent_returnsEmptyList() {
    List<AddLineage> result = mapper.mapRunEvent(null, UPDATED_BY).lineageRequests();

    assertTrue(result.isEmpty());
    verifyNoInteractions(entityResolver);
  }

  @Test
  void mapRunEvent_emptyInputs_returnsEmptyList() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    event.setInputs(new ArrayList<>());
    event.setOutputs(List.of(createOutputDataset("ns", "output_table")));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertTrue(result.isEmpty());
  }

  @Test
  void mapRunEvent_emptyOutputs_returnsEmptyList() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    event.setInputs(List.of(createInputDataset("ns", "input_table")));
    event.setOutputs(new ArrayList<>());

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertTrue(result.isEmpty());
  }

  @Test
  void mapRunEvent_nullInputs_returnsEmptyList() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    event.setInputs(null);
    event.setOutputs(List.of(createOutputDataset("ns", "output_table")));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertTrue(result.isEmpty());
  }

  @Test
  void mapRunEvent_startEvent_skippedByDefault() {
    OpenLineageRunEvent event = createBaseEvent(EventType.START);
    event.setInputs(List.of(createInputDataset("ns", "input_table")));
    event.setOutputs(List.of(createOutputDataset("ns", "output_table")));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertTrue(result.isEmpty());
  }

  @Test
  void mapRunEvent_runningEvent_skippedByDefault() {
    OpenLineageRunEvent event = createBaseEvent(EventType.RUNNING);
    event.setInputs(List.of(createInputDataset("ns", "input_table")));
    event.setOutputs(List.of(createOutputDataset("ns", "output_table")));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertTrue(result.isEmpty());
  }

  @Test
  void mapRunEvent_failEvent_skippedByDefault() {
    OpenLineageRunEvent event = createBaseEvent(EventType.FAIL);
    event.setInputs(List.of(createInputDataset("ns", "input_table")));
    event.setOutputs(List.of(createOutputDataset("ns", "output_table")));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertTrue(result.isEmpty());
  }

  @Test
  void mapRunEvent_completeEvent_createsLineage() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("input-ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("output-ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef =
        createEntityReference("input-table-id", "service.db.schema.input_table");
    EntityReference outputRef =
        createEntityReference("output-table-id", "service.db.schema.output_table");
    EntityReference pipelineRef = createPipelineReference("pipeline-id", "service.pipeline");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString()))
        .thenReturn(pipeline(pipelineRef));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    AddLineage lineage = result.get(0);
    assertEquals(inputRef, lineage.getEdge().getFromEntity());
    assertEquals(outputRef, lineage.getEdge().getToEntity());
    assertEquals(
        LineageDetails.Source.OPEN_LINEAGE, lineage.getEdge().getLineageDetails().getSource());
    assertEquals(pipelineRef, lineage.getEdge().getLineageDetails().getPipeline());
  }

  @Test
  void mapRunEvent_outputIsResolvedAwayFromTablesOfDifferentlyNamedInputs() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset otherInput =
        createInputDataset("trino://trino:8080", "catalog_a.first_schema.table");
    OpenLineageInputDataset sameNameInput =
        createInputDataset("trino://trino:8080", "catalog_b.first_schema.table");
    OpenLineageOutputDataset output =
        createOutputDataset("trino://trino:8080", "catalog_b.first_schema.table");
    event.setInputs(List.of(otherInput, sameNameInput));
    event.setOutputs(List.of(output));

    EntityReference otherRef =
        createEntityReference("other-id", "trino.catalog_a.first_schema.table");
    EntityReference sameNameRef =
        createEntityReference("same-id", "trino.catalog_b.first_schema.table");
    when(entityResolver.resolveDataset(eq(otherInput), eq(UPDATED_BY)))
        .thenReturn(dataset(otherRef));
    when(entityResolver.resolveDataset(eq(sameNameInput), eq(UPDATED_BY)))
        .thenReturn(dataset(sameNameRef));
    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(sameNameRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    mapper.mapRunEvent(event, UPDATED_BY);

    // The input with the output's own name is the table being read and rewritten, so only the
    // other input's table is kept away from the output.
    verify(entityResolver)
        .resolveDataset(output, UPDATED_BY, Set.of("trino.catalog_a.first_schema.table"));
  }

  @Test
  void mapRunEvent_laterOutputIsResolvedAwayFromAnEarlierOutputsTable() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("trino://trino:8080", "src.s.input_table");
    OpenLineageOutputDataset first =
        createOutputDataset("trino://trino:8080", "catalog_a.first_schema.table");
    OpenLineageOutputDataset second =
        createOutputDataset("trino://trino:8080", "catalog_b.first_schema.table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(first, second));

    EntityReference inputRef = createEntityReference("input-id", "trino.src.s.input_table");
    EntityReference firstRef =
        createEntityReference("first-id", "trino.catalog_a.first_schema.table");
    EntityReference secondRef =
        createEntityReference("second-id", "trino.catalog_b.first_schema.table");
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolveDataset(eq(first), eq(UPDATED_BY), any()))
        .thenReturn(dataset(firstRef));
    when(entityResolver.resolveDataset(eq(second), eq(UPDATED_BY), any()))
        .thenReturn(dataset(secondRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    mapper.mapRunEvent(event, UPDATED_BY);

    verify(entityResolver).resolveDataset(first, UPDATED_BY, Set.of("trino.src.s.input_table"));
    verify(entityResolver)
        .resolveDataset(
            second,
            UPDATED_BY,
            Set.of("trino.src.s.input_table", "trino.catalog_a.first_schema.table"));
  }

  @Test
  void mapRunEvent_outputThatLandedOnALaterOutputsTable_isResolvedAgainAwayFromIt() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("trino://trino:8080", "src.s.input_table");
    OpenLineageOutputDataset missing =
        createOutputDataset("trino://trino:8080", "catalog_b.first_schema.table");
    OpenLineageOutputDataset existing =
        createOutputDataset("trino://trino:8080", "catalog_a.first_schema.table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(missing, existing));

    EntityReference inputRef = createEntityReference("input-id", "trino.src.s.input_table");
    EntityReference existingRef =
        createEntityReference("existing-id", "trino.catalog_a.first_schema.table");
    EntityReference createdRef =
        createEntityReference("created-id", "trino.catalog_b.first_schema.table");
    Set<String> allOtherTables =
        Set.of("trino.src.s.input_table", "trino.catalog_a.first_schema.table");
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    // Resolved first, the missing output falls back onto the table the later output names exactly.
    when(entityResolver.resolveDataset(
            eq(missing), eq(UPDATED_BY), eq(Set.of("trino.src.s.input_table"))))
        .thenReturn(dataset(existingRef));
    when(entityResolver.resolveDataset(eq(missing), eq(UPDATED_BY), eq(allOtherTables)))
        .thenReturn(dataset(createdRef));
    when(entityResolver.resolveDataset(eq(existing), eq(UPDATED_BY), any()))
        .thenReturn(dataset(existingRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(
        List.of(createdRef, existingRef),
        result.stream().map(lineage -> lineage.getEdge().getToEntity()).toList());
    verify(entityResolver).resolveDataset(missing, UPDATED_BY, allOtherTables);
    verify(entityResolver, never())
        .resolveDataset(eq(existing), eq(UPDATED_BY), eq(Set.of("trino.src.s.input_table")));
  }

  @Test
  void mapRunEvent_outputsOnTablesOfTheirOwn_areNotResolvedAgain() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("trino://trino:8080", "src.s.input_table");
    OpenLineageOutputDataset first = createOutputDataset("trino://trino:8080", "a.s.first");
    OpenLineageOutputDataset second = createOutputDataset("trino://trino:8080", "a.s.second");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(first, second));

    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY)))
        .thenReturn(dataset(createEntityReference("input-id", "trino.src.s.input_table")));
    when(entityResolver.resolveDataset(eq(first), eq(UPDATED_BY), any()))
        .thenReturn(dataset(createEntityReference("first-id", "trino.a.s.first")));
    when(entityResolver.resolveDataset(eq(second), eq(UPDATED_BY), any()))
        .thenReturn(dataset(createEntityReference("second-id", "trino.a.s.second")));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    mapper.mapRunEvent(event, UPDATED_BY);

    verify(entityResolver, times(1)).resolveDataset(eq(first), eq(UPDATED_BY), any());
    verify(entityResolver, times(1)).resolveDataset(eq(second), eq(UPDATED_BY), any());
  }

  @Test
  void mapRunEvent_inputsSharingANameAndRefsWithoutFqn_areHandled() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset one = createInputDataset("trino://trino:8080", "a.s.t");
    // Same name, but a datasource facet that points it at another service's table.
    OpenLineageInputDataset two =
        createInputDataset("trino://trino:8080", "a.s.t")
            .withFacets(
                new org.openmetadata.schema.api.lineage.openlineage.DatasetFacets()
                    .withDatasource(
                        new org.openmetadata.schema.api.lineage.openlineage.DatasourceFacet()
                            .withName("hive_svc")));
    OpenLineageInputDataset noFqn = createInputDataset("trino://trino:8080", "c.s.t");
    OpenLineageOutputDataset output =
        createOutputDataset("trino://trino:8080", "catalog_b.first_schema.table");
    event.setInputs(List.of(one, two, noFqn));
    event.setOutputs(List.of(output));

    when(entityResolver.resolveDataset(same(one), eq(UPDATED_BY)))
        .thenReturn(dataset(createEntityReference("one-id", "trino.a.s.t")));
    when(entityResolver.resolveDataset(same(two), eq(UPDATED_BY)))
        .thenReturn(dataset(createEntityReference("two-id", "hive_svc.a.s.t")));
    when(entityResolver.resolveDataset(same(noFqn), eq(UPDATED_BY)))
        .thenReturn(dataset(createEntityReference("no-fqn-id", null)));
    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(createEntityReference("out-id", "trino.catalog_b.first_schema.table")));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    assertDoesNotThrow(() -> mapper.mapRunEvent(event, UPDATED_BY));

    verify(entityResolver)
        .resolveDataset(output, UPDATED_BY, Set.of("trino.a.s.t", "hive_svc.a.s.t"));
  }

  @Test
  void mapRunEvent_nullEventType_processedAsComplete() {
    OpenLineageRunEvent event = createBaseEvent(null);
    OpenLineageInputDataset input = createInputDataset("input-ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("output-ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef =
        createEntityReference("input-table-id", "service.db.schema.input_table");
    EntityReference outputRef =
        createEntityReference("output-table-id", "service.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
  }

  @Test
  void mapRunEvent_multipleInputsAndOutputs_createsMultipleLineages() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input1 = createInputDataset("ns", "input1");
    OpenLineageInputDataset input2 = createInputDataset("ns", "input2");
    OpenLineageOutputDataset output1 = createOutputDataset("ns", "output1");
    OpenLineageOutputDataset output2 = createOutputDataset("ns", "output2");
    event.setInputs(List.of(input1, input2));
    event.setOutputs(List.of(output1, output2));

    EntityReference inputRef1 = createEntityReference("i1", "service.db.schema.input1");
    EntityReference inputRef2 = createEntityReference("i2", "service.db.schema.input2");
    EntityReference outputRef1 = createEntityReference("o1", "service.db.schema.output1");
    EntityReference outputRef2 = createEntityReference("o2", "service.db.schema.output2");

    when(entityResolver.resolveDataset(eq(output1), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef1));
    when(entityResolver.resolveDataset(eq(output2), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef2));
    when(entityResolver.resolveDataset(eq(input1), eq(UPDATED_BY))).thenReturn(dataset(inputRef1));
    when(entityResolver.resolveDataset(eq(input2), eq(UPDATED_BY))).thenReturn(dataset(inputRef2));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    // 2 outputs * 2 inputs = 4 lineage edges
    assertEquals(4, result.size());
  }

  @Test
  void mapRunEvent_unresolvedOutput_skipsOutputAndReportsIt() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "service.db.schema.input_table");
    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(
            OpenLineageResolution.unresolved(UnresolvedReason.NAMESPACE_NOT_MAPPED, "no mapping"));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    OpenLineageEventPlan plan = mapper.mapRunEvent(event, UPDATED_BY);

    assertFalse(plan.skipped());
    assertTrue(plan.lineageRequests().isEmpty());
    assertEquals(1, plan.unresolvedDatasets().size());
    UnresolvedEntity unresolved = plan.unresolvedDatasets().getFirst();
    assertEquals("ns", unresolved.getNamespace());
    assertEquals("output_table", unresolved.getName());
    assertEquals(UnresolvedReason.NAMESPACE_NOT_MAPPED, unresolved.getReason());
    assertEquals("no mapping", unresolved.getMessage());
  }

  @Test
  void mapRunEvent_unresolvedJob_writesEdgesWithoutPipelineAndReportsJob() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "service.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "service.db.schema.output_table");
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolvePipeline("test-namespace", "test-job")).thenReturn(pipeline(null));

    OpenLineageEventPlan plan = mapper.mapRunEvent(event, UPDATED_BY);

    assertEquals(1, plan.lineageRequests().size());
    assertNull(plan.lineageRequests().getFirst().getEdge().getLineageDetails().getPipeline());
    assertTrue(plan.unresolvedDatasets().isEmpty());
    assertEquals(1, plan.unresolvedJobs().size());
    UnresolvedEntity job = plan.unresolvedJobs().getFirst();
    assertEquals("test-namespace", job.getNamespace());
    assertEquals("test-job", job.getName());
    assertEquals(UnresolvedReason.PIPELINE_NOT_FOUND, job.getReason());
  }

  @Test
  void mapRunEvent_datasetUnresolvedAsInputAndOutput_isReportedOnce() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("ns", "shared_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "shared_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(null));
    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(null));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    OpenLineageEventPlan plan = mapper.mapRunEvent(event, UPDATED_BY);

    assertEquals(1, plan.unresolvedDatasets().size());
    assertEquals("shared_table", plan.unresolvedDatasets().getFirst().getName());
  }

  @Test
  void mapRunEvent_filteredEvent_isSkippedWithoutResolvingAnything() {
    OpenLineageRunEvent event = createBaseEvent(EventType.START);
    event.setInputs(List.of(createInputDataset("ns", "input_table")));
    event.setOutputs(List.of(createOutputDataset("ns", "output_table")));

    OpenLineageEventPlan plan = mapper.mapRunEvent(event, UPDATED_BY);

    assertTrue(plan.skipped());
    assertTrue(plan.lineageRequests().isEmpty());
    assertTrue(plan.unresolvedDatasets().isEmpty());
    verifyNoInteractions(entityResolver);
  }

  @Test
  void mapRunEvent_unresolvedInput_skipsInput() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference outputRef = createEntityReference("o1", "service.db.schema.output_table");
    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(null));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertTrue(result.isEmpty());
  }

  @Test
  void mapRunEvent_withSqlQuery_extractsSqlIntoLineageDetails() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    String sqlQuery = "SELECT a, b FROM input_table";
    event.getJob().setFacets(new JobFacets().withSql(new SqlJobFacet().withQuery(sqlQuery)));

    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "service.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "service.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    assertEquals(sqlQuery, result.get(0).getEdge().getLineageDetails().getSqlQuery());
  }

  @Test
  void mapRunEvent_withParentRunFacet_usesPipelineFromParent() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    ParentJobFacet parentJobFacet =
        new ParentJobFacet().withNamespace("parent-namespace").withName("parent-job");
    ParentRunFacet parentFacet = new ParentRunFacet().withJob(parentJobFacet);
    event.getRun().setFacets(new RunFacets().withParent(parentFacet));

    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "service.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "service.db.schema.output_table");
    EntityReference parentPipelineRef =
        createPipelineReference("parent-pipe-id", "service.parent-namespace_parent-job");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline("parent-namespace", "parent-job"))
        .thenReturn(pipeline(parentPipelineRef));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    assertEquals(parentPipelineRef, result.get(0).getEdge().getLineageDetails().getPipeline());
    verify(entityResolver).resolvePipeline("parent-namespace", "parent-job");
    verify(entityResolver, never()).resolvePipeline(eq("test-namespace"), eq("test-job"));
  }

  @Test
  void mapRunEvent_withColumnLineage_extractsColumnLineage() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);

    String inputNamespace = "input-ns";
    String inputName = "schema.input_table";
    OpenLineageInputDataset input = createInputDataset(inputNamespace, inputName);

    String outputNamespace = "output-ns";
    String outputName = "schema.output_table";
    OpenLineageOutputDataset output = createOutputDataset(outputNamespace, outputName);

    // Set up column lineage facet
    InputField inputField =
        new InputField().withNamespace(inputNamespace).withName(inputName).withField("source_col");

    ColumnLineageField columnLineageField =
        new ColumnLineageField()
            .withInputFields(List.of(inputField))
            .withTransformationDescription("IDENTITY");

    Fields fields = new Fields();
    fields.setAdditionalProperty("target_col", columnLineageField);

    ColumnLineageFacet columnLineageFacet = new ColumnLineageFacet().withFields(fields);
    output.setOutputFacets(new OutputDatasetFacets().withColumnLineage(columnLineageFacet));

    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "service.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "service.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    List<ColumnLineage> columnLineages =
        result.get(0).getEdge().getLineageDetails().getColumnsLineage();
    assertNotNull(columnLineages);
    assertEquals(1, columnLineages.size());

    ColumnLineage cl = columnLineages.get(0);
    assertEquals("service.db.schema.output_table.target_col", cl.getToColumn());
    assertTrue(cl.getFromColumns().contains("service.db.schema.input_table.source_col"));
    assertEquals("IDENTITY", cl.getFunction());
  }

  @Test
  void mapRunEvent_preservesEachInputsTransformationsFromJson() {
    OpenLineageRunEvent event =
        JsonUtils.readValue(
            """
        {
          "eventType":"COMPLETE","eventTime":"2024-01-15T10:00:00Z",
          "producer":"https://example.org/producer","schemaURL":"https://openlineage.io/spec/2-0-2/OpenLineage.json",
          "run":{"runId":"4ae4c65c-60b3-4ce5-80ac-c68e5fa0fe51"},"job":{"namespace":"ns","name":"totals"},
          "inputs":[{"namespace":"ns","name":"orders"}],
          "outputs":[{"namespace":"ns","name":"summary","facets":{"columnLineage":{"fields":{
            "total":{"transformationType":"IDENTITY","inputFields":[
              {"namespace":"ns","name":"orders","field":"amount","transformations":[{"type":"DIRECT","subtype":"AGGREGATION"}]},
              {"namespace":"ns","name":"orders","field":"tax","transformations":[{"type":"DIRECT","subtype":"AGGREGATION"}]},
              {"namespace":"ns","name":"orders","field":"customer","transformations":[
                {"type":"INDIRECT","subtype":"FILTER","description":"active only","masking":true},
                {"type":"INDIRECT","subtype":"JOIN"}]},
              {"namespace":"ns","name":"orders","field":"legacy","transformations":[]}
            ]}
          }}}}]
        }
        """,
            OpenLineageRunEvent.class);
    when(entityResolver.resolveDataset(event.getInputs().getFirst(), UPDATED_BY))
        .thenReturn(dataset(createEntityReference("i1", INPUT_FQN)));
    when(entityResolver.resolveDataset(eq(event.getOutputs().getFirst()), eq(UPDATED_BY), any()))
        .thenReturn(dataset(createEntityReference("o1", OUTPUT_FQN)));

    when(entityResolver.resolvePipeline("ns", "totals")).thenReturn(pipeline(null));

    List<ColumnLineage> mappings =
        mapper
            .mapRunEvent(event, UPDATED_BY)
            .lineageRequests()
            .getFirst()
            .getEdge()
            .getLineageDetails()
            .getColumnsLineage();

    assertEquals(
        List.of(
            new ColumnLineage()
                .withToColumn(OUTPUT_FQN + ".total")
                .withFromColumns(List.of(INPUT_FQN + ".amount", INPUT_FQN + ".tax"))
                .withFunction("DIRECT/AGGREGATION"),
            new ColumnLineage()
                .withToColumn(OUTPUT_FQN + ".total")
                .withFromColumns(List.of(INPUT_FQN + ".customer"))
                .withFunction("INDIRECT/FILTER (active only) [masked], INDIRECT/JOIN"),
            new ColumnLineage()
                .withToColumn(OUTPUT_FQN + ".total")
                .withFromColumns(List.of(INPUT_FQN + ".legacy"))
                .withFunction("IDENTITY")),
        mappings);
  }

  @Test
  void mapRunEvent_withMultipleColumnLineageEntries_extractsAll() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);

    String inputNamespace = "input-ns";
    String inputName = "schema.input_table";
    OpenLineageInputDataset input = createInputDataset(inputNamespace, inputName);

    String outputNamespace = "output-ns";
    String outputName = "schema.output_table";
    OpenLineageOutputDataset output = createOutputDataset(outputNamespace, outputName);

    InputField inputField1 =
        new InputField().withNamespace(inputNamespace).withName(inputName).withField("col_a");
    InputField inputField2 =
        new InputField().withNamespace(inputNamespace).withName(inputName).withField("col_b");

    ColumnLineageField columnLineageField1 =
        new ColumnLineageField()
            .withInputFields(List.of(inputField1))
            .withTransformationDescription("COPY");
    ColumnLineageField columnLineageField2 =
        new ColumnLineageField()
            .withInputFields(List.of(inputField2))
            .withTransformationDescription("TRANSFORM");

    Fields fields = new Fields();
    fields.setAdditionalProperty("out_a", columnLineageField1);
    fields.setAdditionalProperty("out_b", columnLineageField2);

    ColumnLineageFacet columnLineageFacet = new ColumnLineageFacet().withFields(fields);
    output.setOutputFacets(new OutputDatasetFacets().withColumnLineage(columnLineageFacet));

    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "service.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "service.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    List<ColumnLineage> columnLineages =
        result.get(0).getEdge().getLineageDetails().getColumnsLineage();
    assertNotNull(columnLineages);
    assertEquals(2, columnLineages.size());
  }

  @Test
  void mapRunEvent_withColumnLineageFromDifferentInputs_filtersCorrectly() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);

    String inputNamespace1 = "ns1";
    String inputName1 = "schema.table1";
    String inputNamespace2 = "ns2";
    String inputName2 = "schema.table2";
    OpenLineageInputDataset input1 = createInputDataset(inputNamespace1, inputName1);
    OpenLineageInputDataset input2 = createInputDataset(inputNamespace2, inputName2);

    String outputNamespace = "out-ns";
    String outputName = "schema.output_table";
    OpenLineageOutputDataset output = createOutputDataset(outputNamespace, outputName);

    InputField inputFieldFromTable1 =
        new InputField()
            .withNamespace(inputNamespace1)
            .withName(inputName1)
            .withField("col_from_t1");
    InputField inputFieldFromTable2 =
        new InputField()
            .withNamespace(inputNamespace2)
            .withName(inputName2)
            .withField("col_from_t2");

    ColumnLineageField columnLineageField =
        new ColumnLineageField()
            .withInputFields(List.of(inputFieldFromTable1, inputFieldFromTable2))
            .withTransformationDescription("MERGE");

    Fields fields = new Fields();
    fields.setAdditionalProperty("merged_col", columnLineageField);

    ColumnLineageFacet columnLineageFacet = new ColumnLineageFacet().withFields(fields);
    output.setOutputFacets(new OutputDatasetFacets().withColumnLineage(columnLineageFacet));

    event.setInputs(List.of(input1, input2));
    event.setOutputs(List.of(output));

    EntityReference inputRef1 = createEntityReference("i1", "svc.db.schema.table1");
    EntityReference inputRef2 = createEntityReference("i2", "svc.db.schema.table2");
    EntityReference outputRef = createEntityReference("o1", "svc.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input1), eq(UPDATED_BY))).thenReturn(dataset(inputRef1));
    when(entityResolver.resolveDataset(eq(input2), eq(UPDATED_BY))).thenReturn(dataset(inputRef2));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    // 2 lineage edges (output <- input1, output <- input2)
    assertEquals(2, result.size());

    // Each edge should have column lineage filtered to the specific input
    for (AddLineage addLineage : result) {
      List<ColumnLineage> columnLineages =
          addLineage.getEdge().getLineageDetails().getColumnsLineage();
      assertNotNull(columnLineages);
      assertEquals(1, columnLineages.size());

      ColumnLineage cl = columnLineages.get(0);
      assertEquals(1, cl.getFromColumns().size());
    }
  }

  @Test
  void mapRunEvent_configuredEventFilter_processesMultipleEventTypes() {
    OpenLineageSettings settings =
        new OpenLineageSettings()
            .withEventTypeFilter(
                List.of(
                    OpenLineageEventType.COMPLETE,
                    OpenLineageEventType.START,
                    OpenLineageEventType.FAIL));

    mapper = new OpenLineageMapper(entityResolver, settings);

    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");

    EntityReference inputRef = createEntityReference("i1", "svc.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "svc.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    // Test START event
    OpenLineageRunEvent startEvent = createBaseEvent(EventType.START);
    startEvent.setInputs(List.of(input));
    startEvent.setOutputs(List.of(output));
    List<AddLineage> startResult = mapper.mapRunEvent(startEvent, UPDATED_BY).lineageRequests();
    assertEquals(1, startResult.size());

    // Test FAIL event
    OpenLineageRunEvent failEvent = createBaseEvent(EventType.FAIL);
    failEvent.setInputs(List.of(input));
    failEvent.setOutputs(List.of(output));
    List<AddLineage> failResult = mapper.mapRunEvent(failEvent, UPDATED_BY).lineageRequests();
    assertEquals(1, failResult.size());

    // Test RUNNING event (should be skipped as it's not in the filter)
    OpenLineageRunEvent runningEvent = createBaseEvent(EventType.RUNNING);
    runningEvent.setInputs(List.of(input));
    runningEvent.setOutputs(List.of(output));
    List<AddLineage> runningResult = mapper.mapRunEvent(runningEvent, UPDATED_BY).lineageRequests();
    assertTrue(runningResult.isEmpty());
  }

  @Test
  void mapRunEvent_nullConfig_defaultsToCompleteOnly() {
    mapper = new OpenLineageMapper(entityResolver, null);

    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");

    EntityReference inputRef = createEntityReference("i1", "svc.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "svc.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    OpenLineageRunEvent completeEvent = createBaseEvent(EventType.COMPLETE);
    completeEvent.setInputs(List.of(input));
    completeEvent.setOutputs(List.of(output));
    List<AddLineage> completeResult =
        mapper.mapRunEvent(completeEvent, UPDATED_BY).lineageRequests();
    assertEquals(1, completeResult.size());

    OpenLineageRunEvent startEvent = createBaseEvent(EventType.START);
    startEvent.setInputs(List.of(input));
    startEvent.setOutputs(List.of(output));
    List<AddLineage> startResult = mapper.mapRunEvent(startEvent, UPDATED_BY).lineageRequests();
    assertTrue(startResult.isEmpty());
  }

  @Test
  void mapRunEvent_descriptionIncludesJobAndRunInfo() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    event.getJob().setNamespace("my-namespace");
    event.getJob().setName("my-job");

    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "svc.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "svc.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    String description = result.get(0).getEdge().getLineageDetails().getDescription();
    assertNotNull(description);
    assertTrue(description.contains("OpenLineage"));
    assertTrue(description.contains("my-namespace"));
    assertTrue(description.contains("my-job"));
  }

  @Test
  void mapRunEvent_storageOutputDataset_resolvesContainer() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("ns", "schema.input_table");
    OpenLineageOutputDataset output = createOutputDataset("gs://my-bucket", "data/output.csv");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "svc.db.schema.input_table");
    EntityReference containerRef =
        new EntityReference()
            .withId(
                UUID.fromString(
                    "00000000-0000-0000-0000-"
                        + String.format("%012d", "c1".hashCode() & 0xFFFFFFFFL)))
            .withType("container")
            .withFullyQualifiedName("storage.my-bucket.data_output");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(containerRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    assertEquals(containerRef, result.get(0).getEdge().getToEntity());
  }

  @Test
  void mapRunEvent_storageInputDataset_resolvesContainer() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("s3://my-bucket", "data/input.parquet");
    OpenLineageOutputDataset output = createOutputDataset("ns", "schema.output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference outputRef = createEntityReference("o1", "svc.db.schema.output_table");
    EntityReference containerRef =
        new EntityReference()
            .withId(
                UUID.fromString(
                    "00000000-0000-0000-0000-"
                        + String.format("%012d", "c2".hashCode() & 0xFFFFFFFFL)))
            .withType("container")
            .withFullyQualifiedName("storage.my-bucket.data_input");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY)))
        .thenReturn(dataset(containerRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    assertEquals(containerRef, result.get(0).getEdge().getFromEntity());
  }

  @Test
  void mapRunEvent_columnLineageInDatasetFacets_extractsColumnLineage() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);

    String inputNamespace = "input-ns";
    String inputName = "schema.input_table";
    OpenLineageInputDataset input = createInputDataset(inputNamespace, inputName);

    String outputNamespace = "output-ns";
    String outputName = "schema.output_table";
    OpenLineageOutputDataset output = createOutputDataset(outputNamespace, outputName);

    InputField inputField =
        new InputField().withNamespace(inputNamespace).withName(inputName).withField("src_col");

    ColumnLineageField columnLineageField =
        new ColumnLineageField()
            .withInputFields(List.of(inputField))
            .withTransformationDescription("IDENTITY");

    Fields fields = new Fields();
    fields.setAdditionalProperty("dst_col", columnLineageField);

    ColumnLineageFacet columnLineageFacet = new ColumnLineageFacet().withFields(fields);

    // Set column lineage on dataset facets (NOT outputFacets) to cover line 219
    org.openmetadata.schema.api.lineage.openlineage.DatasetFacets datasetFacets =
        new org.openmetadata.schema.api.lineage.openlineage.DatasetFacets()
            .withColumnLineage(columnLineageFacet);
    output.setFacets(datasetFacets);

    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "service.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "service.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    List<ColumnLineage> columnLineages =
        result.get(0).getEdge().getLineageDetails().getColumnsLineage();
    assertNotNull(columnLineages);
    assertEquals(1, columnLineages.size());
    assertEquals("service.db.schema.output_table.dst_col", columnLineages.get(0).getToColumn());
  }

  @Test
  void mapRunEvent_fieldWithReservedCharacter_reachesTheStoredColumn() {
    ColumnLineage columnLineage =
        columnLineageBetween(
            "a>b",
            List.of(storedColumn("a__reserved__arrow__b", INPUT_FQN + ".a__reserved__arrow__b")),
            "a>b",
            List.of(storedColumn("a__reserved__arrow__b", OUTPUT_FQN + ".a__reserved__arrow__b")));

    assertEquals(OUTPUT_FQN + ".a__reserved__arrow__b", columnLineage.getToColumn());
    assertEquals(List.of(INPUT_FQN + ".a__reserved__arrow__b"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_fieldWithControlCharacter_reachesTheStoredColumn() {
    String stored = "Order__reserved__x0b__Total";

    ColumnLineage columnLineage =
        columnLineageBetween(
            "Order\u000bTotal",
            List.of(storedColumn(stored, INPUT_FQN + "." + stored)),
            "Order\u000bTotal",
            List.of(storedColumn(stored, OUTPUT_FQN + "." + stored)));

    assertEquals(OUTPUT_FQN + "." + stored, columnLineage.getToColumn());
    assertEquals(List.of(INPUT_FQN + "." + stored), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_fieldWithDot_reachesTheQuotedColumn() {
    ColumnLineage columnLineage =
        columnLineageBetween(
            "c.d",
            List.of(storedColumn("c.d", INPUT_FQN + ".\"c.d\"")),
            "c.d",
            List.of(storedColumn("c.d", OUTPUT_FQN + ".\"c.d\"")));

    assertEquals(OUTPUT_FQN + ".\"c.d\"", columnLineage.getToColumn());
    assertEquals(List.of(INPUT_FQN + ".\"c.d\""), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_fieldWithDotAndReservedCharacter_reachesTheQuotedStoredColumn() {
    String stored = "e.__reserved__arrow__f";

    ColumnLineage columnLineage =
        columnLineageBetween(
            "e.>f",
            List.of(storedColumn(stored, INPUT_FQN + ".\"" + stored + "\"")),
            "e.>f",
            List.of(storedColumn(stored, OUTPUT_FQN + ".\"" + stored + "\"")));

    assertEquals(OUTPUT_FQN + ".\"" + stored + "\"", columnLineage.getToColumn());
    assertEquals(List.of(INPUT_FQN + ".\"" + stored + "\""), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_dottedPathOfNestedColumn_reachesTheChild() {
    Column struct =
        storedColumn("s", INPUT_FQN + ".s")
            .withChildren(List.of(storedColumn("x", INPUT_FQN + ".s.x")));

    ColumnLineage columnLineage = columnLineageBetween("s.x", List.of(struct), "target", List.of());

    assertEquals(List.of(INPUT_FQN + ".s.x"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_columnStoredWithReservedCharacter_keepsItsName() {
    ColumnLineage columnLineage =
        columnLineageBetween(
            "a>b", List.of(storedColumn("a>b", INPUT_FQN + ".a>b")), "target", List.of());

    assertEquals(List.of(INPUT_FQN + ".a>b"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_fieldInAnotherCase_reachesTheStoredColumn() {
    ColumnLineage columnLineage =
        columnLineageBetween(
            "UserUUID",
            List.of(storedColumn("useruuid", INPUT_FQN + ".useruuid")),
            "UserId",
            List.of(storedColumn("userid", OUTPUT_FQN + ".userid")));

    assertEquals(OUTPUT_FQN + ".userid", columnLineage.getToColumn());
    assertEquals(List.of(INPUT_FQN + ".useruuid"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_fieldMatchingItsCase_keepsThatColumnOverAnotherCase() {
    ColumnLineage columnLineage =
        columnLineageBetween(
            "Id",
            List.of(storedColumn("id", INPUT_FQN + ".id"), storedColumn("Id", INPUT_FQN + ".Id")),
            "target",
            List.of());

    assertEquals(List.of(INPUT_FQN + ".Id"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_nestedFieldInAnotherCase_reachesTheStoredChild() {
    Column struct =
        storedColumn("payload", INPUT_FQN + ".payload")
            .withChildren(List.of(storedColumn("userid", INPUT_FQN + ".payload.userid")));

    ColumnLineage columnLineage =
        columnLineageBetween("Payload.UserId", List.of(struct), "target", List.of());

    assertEquals(List.of(INPUT_FQN + ".payload.userid"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_reservedCharacterFieldInAnotherCase_reachesTheStoredColumn() {
    ColumnLineage columnLineage =
        columnLineageBetween(
            "A>B",
            List.of(storedColumn("a__reserved__arrow__b", INPUT_FQN + ".a__reserved__arrow__b")),
            "target",
            List.of());

    assertEquals(List.of(INPUT_FQN + ".a__reserved__arrow__b"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_rawReservedCharacterFieldInAnotherCase_reachesTheStoredColumn() {
    ColumnLineage columnLineage =
        columnLineageBetween(
            "A>B", List.of(storedColumn("a>b", INPUT_FQN + ".a>b")), "target", List.of());

    assertEquals(List.of(INPUT_FQN + ".a>b"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_fieldWithoutStoredColumn_keepsItsSpelling() {
    ColumnLineage columnLineage =
        columnLineageBetween("missing.col", List.of(), "target", List.of());

    assertEquals(OUTPUT_FQN + ".target", columnLineage.getToColumn());
    assertEquals(List.of(INPUT_FQN + ".missing.col"), columnLineage.getFromColumns());
  }

  @Test
  void mapRunEvent_severalOutputs_readEachReferencedInputOnce() {
    OpenLineageInputDataset referenced = createInputDataset("ns", "schema.referenced");
    OpenLineageInputDataset unreferenced = createInputDataset("ns", "schema.unreferenced");
    OpenLineageOutputDataset first = outputFedBy("schema.first", "schema.referenced", "a", "a");
    OpenLineageOutputDataset second = outputFedBy("schema.second", "schema.referenced", "b", "b");
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    event.setInputs(List.of(referenced, unreferenced));
    event.setOutputs(List.of(first, second));

    EntityReference referencedRef = createEntityReference("i1", "svc.db.schema.referenced");
    EntityReference unreferencedRef = createEntityReference("i2", "svc.db.schema.unreferenced");
    when(entityResolver.resolveDataset(eq(referenced), eq(UPDATED_BY)))
        .thenReturn(dataset(referencedRef));
    when(entityResolver.resolveDataset(eq(unreferenced), eq(UPDATED_BY)))
        .thenReturn(dataset(unreferencedRef));
    when(entityResolver.resolveDataset(eq(first), eq(UPDATED_BY), any()))
        .thenReturn(dataset(createEntityReference("o1", "svc.db.schema.first")));
    when(entityResolver.resolveDataset(eq(second), eq(UPDATED_BY), any()))
        .thenReturn(dataset(createEntityReference("o2", "svc.db.schema.second")));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    mapper.mapRunEvent(event, UPDATED_BY);

    verify(entityResolver, times(1)).storedColumns(referencedRef);
    verify(entityResolver, never()).storedColumns(unreferencedRef);
  }

  @Test
  void mapRunEvent_noColumnLineageFacet_noColumnLineageInResult() {
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    OpenLineageInputDataset input = createInputDataset("ns", "input_table");
    OpenLineageOutputDataset output = createOutputDataset("ns", "output_table");
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", "svc.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "svc.db.schema.output_table");

    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    assertEquals(1, result.size());
    assertNull(result.get(0).getEdge().getLineageDetails().getColumnsLineage());
  }

  private static Stream<Arguments> validRfc3339EventTimes() {
    return Stream.of(
        Arguments.of("2026-09-08T08:29:49.711594Z", 1788856189711L),
        Arguments.of("2026-09-08T08:29:49.711594+00:00", 1788856189711L),
        Arguments.of("2026-09-08T08:29:49.711Z", 1788856189711L),
        Arguments.of("2026-09-08T08:29:49.711+00:00", 1788856189711L),
        Arguments.of("2026-09-08T08:29:49Z", 1788856189000L),
        Arguments.of("2026-09-08T08:29:49+00:00", 1788856189000L),
        Arguments.of("2026-09-08T13:59:49.711594+05:30", 1788856189711L),
        Arguments.of("2026-09-08T01:29:49.711594123-07:00", 1788856189711L));
  }

  @ParameterizedTest(name = "[{index}] {0} -> {1}")
  @MethodSource("validRfc3339EventTimes")
  void mapRunEvent_airflowUtcOffsetAndSparkMicrosecondEventTimes_resolveExactEpochMillis(
      String eventTime, long expectedEpochMillis) {
    EntityReference inputRef = createEntityReference("i1", "svc.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "svc.db.schema.output_table");
    when(entityResolver.resolveDataset(any(OpenLineageOutputDataset.class), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(any(OpenLineageInputDataset.class), eq(UPDATED_BY)))
        .thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    String payload =
        """
        {
          "eventType": "COMPLETE",
          "eventTime": "%s",
          "run": { "runId": "%s" },
          "job": { "namespace": "airflow-ns", "name": "daily_orders" },
          "inputs": [{ "namespace": "ns", "name": "input_table" }],
          "outputs": [{ "namespace": "ns", "name": "output_table" }],
          "producer": "https://github.com/apache/airflow",
          "schemaURL": "https://openlineage.io/spec/2-0-2/OpenLineage.json"
        }
        """
            .formatted(eventTime, UUID.randomUUID());

    OpenLineageRunEvent decoded = JsonUtils.readValue(payload, OpenLineageRunEvent.class);
    assertEquals(eventTime, decoded.getEventTime());

    List<AddLineage> edges = mapper.mapRunEvent(decoded, UPDATED_BY).lineageRequests();
    assertEquals(1, edges.size(), eventTime);
    LineageDetails details = edges.getFirst().getEdge().getLineageDetails();
    assertEquals(expectedEpochMillis, details.getCreatedAt(), eventTime);
    assertEquals(expectedEpochMillis, details.getUpdatedAt(), eventTime);
  }

  @Test
  void mapRunEvent_missingEventTime_fallsBackToNominalStartTimeThenCurrentTime() {
    EntityReference inputRef = createEntityReference("i1", "svc.db.schema.input_table");
    EntityReference outputRef = createEntityReference("o1", "svc.db.schema.output_table");
    when(entityResolver.resolveDataset(any(OpenLineageOutputDataset.class), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolveDataset(any(OpenLineageInputDataset.class), eq(UPDATED_BY)))
        .thenReturn(dataset(inputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));

    OpenLineageRunEvent withNominalStart = createBaseEvent(EventType.COMPLETE);
    withNominalStart.setEventTime(null);
    withNominalStart.setInputs(List.of(createInputDataset("ns", "input_table")));
    withNominalStart.setOutputs(List.of(createOutputDataset("ns", "output_table")));
    RunFacets facets = new RunFacets();
    facets.setAdditionalProperty(
        "nominalTime", Map.of("nominalStartTime", "2026-09-08T08:29:49.711Z"));
    withNominalStart.getRun().setFacets(facets);

    LineageDetails nominalDetails =
        mapper
            .mapRunEvent(withNominalStart, UPDATED_BY)
            .lineageRequests()
            .getFirst()
            .getEdge()
            .getLineageDetails();
    assertEquals(1788856189711L, nominalDetails.getCreatedAt());
    assertEquals(1788856189711L, nominalDetails.getUpdatedAt());

    OpenLineageRunEvent withoutTimestamps = createBaseEvent(EventType.COMPLETE);
    withoutTimestamps.setEventTime(null);
    withoutTimestamps.setInputs(List.of(createInputDataset("ns", "input_table")));
    withoutTimestamps.setOutputs(List.of(createOutputDataset("ns", "output_table")));

    long before = System.currentTimeMillis();
    LineageDetails fallbackDetails =
        mapper
            .mapRunEvent(withoutTimestamps, UPDATED_BY)
            .lineageRequests()
            .getFirst()
            .getEdge()
            .getLineageDetails();
    long after = System.currentTimeMillis();
    assertTrue(fallbackDetails.getCreatedAt() >= before && fallbackDetails.getCreatedAt() <= after);
  }

  @ParameterizedTest(name = "[{index}] rejects {0}")
  @ValueSource(
      strings = {
        "not-a-timestamp",
        "2026-09-08T08:29:49",
        "2026-09-08",
        "2026-02-30T00:00:00Z",
        "2026-09-08T08:29:49+0530",
        "",
        "+999999999-12-31T23:59:59Z"
      })
  void mapRunEvent_unparseableEventTime_throwsBadRequestNamingValue(String invalidEventTime) {
    OpenLineageRunEvent completeEvent = createBaseEvent(EventType.COMPLETE);
    completeEvent.setEventTime(invalidEventTime);
    completeEvent.setInputs(List.of(createInputDataset("ns", "input_table")));
    completeEvent.setOutputs(List.of(createOutputDataset("ns", "output_table")));

    BadRequestException completeError =
        assertThrows(
            BadRequestException.class, () -> mapper.mapRunEvent(completeEvent, UPDATED_BY));
    assertTrue(completeError.getMessage().contains(invalidEventTime), completeError.getMessage());
    verifyNoInteractions(entityResolver);

    OpenLineageRunEvent startEvent = createBaseEvent(EventType.START);
    startEvent.setEventTime(invalidEventTime);

    BadRequestException startError =
        assertThrows(BadRequestException.class, () -> mapper.mapRunEvent(startEvent, UPDATED_BY));
    assertTrue(startError.getMessage().contains(invalidEventTime), startError.getMessage());
  }

  // Helper methods

  private OpenLineageRunEvent createBaseEvent(EventType eventType) {
    return new OpenLineageRunEvent()
        .withEventTime(Instant.now().toString())
        .withProducer(URI.create("https://test.openlineage.io/producer"))
        .withSchemaURL(URI.create("https://openlineage.io/spec/1-0-5/OpenLineage.json"))
        .withEventType(eventType)
        .withRun(new OpenLineageRun().withRunId(UUID.randomUUID()))
        .withJob(new OpenLineageJob().withNamespace("test-namespace").withName("test-job"));
  }

  /** Maps an event with one column-lineage entry over tables holding the given stored columns. */
  private ColumnLineage columnLineageBetween(
      String inputField,
      List<Column> inputColumns,
      String outputField,
      List<Column> outputColumns) {
    OpenLineageInputDataset input = createInputDataset("ns", "schema.input_table");
    OpenLineageOutputDataset output =
        outputFedBy("schema.output_table", "schema.input_table", inputField, outputField);
    OpenLineageRunEvent event = createBaseEvent(EventType.COMPLETE);
    event.setInputs(List.of(input));
    event.setOutputs(List.of(output));

    EntityReference inputRef = createEntityReference("i1", INPUT_FQN);
    EntityReference outputRef = createEntityReference("o1", OUTPUT_FQN);
    when(entityResolver.resolveDataset(eq(input), eq(UPDATED_BY))).thenReturn(dataset(inputRef));
    when(entityResolver.resolveDataset(eq(output), eq(UPDATED_BY), any()))
        .thenReturn(dataset(outputRef));
    when(entityResolver.resolvePipeline(anyString(), anyString())).thenReturn(pipeline(null));
    when(entityResolver.storedColumns(inputRef)).thenReturn(inputColumns);
    when(entityResolver.storedColumns(outputRef)).thenReturn(outputColumns);

    List<AddLineage> result = mapper.mapRunEvent(event, UPDATED_BY).lineageRequests();

    return result.getFirst().getEdge().getLineageDetails().getColumnsLineage().getFirst();
  }

  private OpenLineageOutputDataset outputFedBy(
      String outputName, String inputName, String inputField, String outputField) {
    Fields fields = new Fields();
    fields.setAdditionalProperty(
        outputField,
        new ColumnLineageField()
            .withInputFields(
                List.of(
                    new InputField()
                        .withNamespace("ns")
                        .withName(inputName)
                        .withField(inputField))));
    OpenLineageOutputDataset output = createOutputDataset("ns", outputName);
    output.setOutputFacets(
        new OutputDatasetFacets().withColumnLineage(new ColumnLineageFacet().withFields(fields)));
    return output;
  }

  private static Column storedColumn(String name, String fullyQualifiedName) {
    return new Column().withName(name).withFullyQualifiedName(fullyQualifiedName);
  }

  private OpenLineageInputDataset createInputDataset(String namespace, String name) {
    return new OpenLineageInputDataset().withNamespace(namespace).withName(name);
  }

  private OpenLineageOutputDataset createOutputDataset(String namespace, String name) {
    return new OpenLineageOutputDataset().withNamespace(namespace).withName(name);
  }

  private static OpenLineageResolution dataset(EntityReference ref) {
    return ref == null
        ? OpenLineageResolution.unresolved(UnresolvedReason.NOT_FOUND, "dataset not found")
        : OpenLineageResolution.resolved(ref);
  }

  private static OpenLineageResolution pipeline(EntityReference ref) {
    return ref == null
        ? OpenLineageResolution.unresolved(UnresolvedReason.PIPELINE_NOT_FOUND, "no pipeline")
        : OpenLineageResolution.resolved(ref);
  }

  private EntityReference createEntityReference(String id, String fqn) {
    return new EntityReference()
        .withId(
            UUID.fromString(
                "00000000-0000-0000-0000-" + String.format("%012d", id.hashCode() & 0xFFFFFFFFL)))
        .withType("table")
        .withFullyQualifiedName(fqn);
  }

  private EntityReference createPipelineReference(String id, String fqn) {
    return new EntityReference()
        .withId(
            UUID.fromString(
                "00000000-0000-0000-0000-" + String.format("%012d", id.hashCode() & 0xFFFFFFFFL)))
        .withType("pipeline")
        .withFullyQualifiedName(fqn);
  }
}
