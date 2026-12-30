package org.openmetadata.service.migration.utils.v170;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.openmetadata.schema.governance.workflows.LifecycleConfiguration;
import org.openmetadata.schema.governance.workflows.WorkflowConfiguration;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.DataInsightSystemChartRepository;
import org.openmetadata.service.jdbi3.WorkflowDefinitionRepository;

class MigrationUtilTest {

  private static final String LIFECYCLE =
      """
      {"version": 1, "entityType": "dataProduct",
       "gates": [{"stage": "Draft", "checks": [{"field": "description"}]}]}
      """;

  @BeforeAll
  static void loadWithoutDatabase() throws ClassNotFoundException {
    // MigrationUtil builds a chart repository, which needs a database, when the class loads.
    try (MockedConstruction<DataInsightSystemChartRepository> charts =
        mockConstruction(DataInsightSystemChartRepository.class)) {
      Class.forName(MigrationUtil.class.getName());
    }
  }

  @Test
  void rerunKeepsAStoredWorkflowConfiguration() {
    WorkflowConfiguration stored =
        new WorkflowConfiguration()
            .withStoreStageStatus(true)
            .withLifecycle(JsonUtils.readValue(LIFECYCLE, LifecycleConfiguration.class));

    WorkflowConfiguration saved = runOn(workflow("DataProductLifecycle").withConfig(stored));

    assertSame(stored, saved);
    assertTrue(saved.getStoreStageStatus());
    assertNotNull(saved.getLifecycle());
    assertEquals(1, saved.getLifecycle().getGates().size());
  }

  @Test
  void stepGivesAWorkflowWithoutConfigurationTheDefault() {
    WorkflowConfiguration saved = runOn(workflow("Legacy"));

    assertEquals(new WorkflowConfiguration(), saved);
  }

  private static WorkflowDefinition workflow(String name) {
    return JsonUtils.readValue(
        """
            {"name": "%s", "nodes": [], "edges": [],
             "trigger": {"type": "eventBasedEntity", "output": ["relatedEntity"],
                         "config": {"entityTypes": ["dataProduct"], "events": ["Created"]}}}
            """
            .formatted(name),
        WorkflowDefinition.class);
  }

  private static WorkflowConfiguration runOn(WorkflowDefinition workflow) {
    WorkflowDefinitionRepository repository = mock(WorkflowDefinitionRepository.class);
    when(repository.listAll(any(), any())).thenReturn(List.of(workflow));
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityRepository(Entity.WORKFLOW_DEFINITION))
          .thenReturn(repository);
      MigrationUtil.updateGovernanceWorkflowDefinitions();
    }
    ArgumentCaptor<WorkflowDefinition> saved = ArgumentCaptor.forClass(WorkflowDefinition.class);
    verify(repository).createOrUpdate(isNull(), saved.capture(), eq(Entity.ADMIN_USER_NAME));
    return saved.getValue().getConfig();
  }
}
