package org.openmetadata.service.governance.workflows.trigger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;

/** The workflow definitions the server seeds, as stored, with their names as their FQNs. */
final class SeededWorkflows {
  private static final String SEEDED = ".*json/data/governance/workflows/.*\\.json$";

  private SeededWorkflows() {}

  static List<WorkflowDefinition> all() {
    try {
      List<WorkflowDefinition> workflows =
          EntityRepository.getEntitiesFromSeedData(
              Entity.WORKFLOW_DEFINITION, SEEDED, WorkflowDefinition.class);
      workflows.forEach(workflow -> workflow.setFullyQualifiedName(workflow.getName()));
      return workflows;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
