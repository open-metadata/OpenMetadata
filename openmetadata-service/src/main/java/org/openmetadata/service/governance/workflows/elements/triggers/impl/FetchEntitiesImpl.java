package org.openmetadata.service.governance.workflows.elements.triggers.impl;

import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger.BATCH_SLOT_FREE_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger.CARDINALITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger.COLLECTION_VARIABLE;
import static org.openmetadata.service.governance.workflows.elements.triggers.PeriodicBatchEntityTrigger.HAS_FINISHED_VARIABLE;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.WorkflowInstanceListener;
import org.openmetadata.service.governance.workflows.WorkflowStopRequests;
import org.openmetadata.service.governance.workflows.elements.TriggerFactory;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchResultListMapper;
import org.openmetadata.service.search.SearchSortFilter;

@Slf4j
public class FetchEntitiesImpl implements JavaDelegate {
  // Entity types whose fullyQualifiedName is mapped as "text" (not "keyword")
  // and require the .keyword subfield for reliable sorting in deep pagination.
  private static final Set<String> ENTITIES_NEEDING_KEYWORD_SORT =
      Set.of("testCase", "user", "team");

  /** Field naming how many batches of one run may work at once; set when they run side by side. */
  public static final String BATCH_SLOTS_FIELD = "batchSlotsExpr";

  /** Whether the WorkflowInstance of a business key was asked to stop; replaced in tests. */
  Predicate<String> isStopRequested = WorkflowStopRequests::isStopRequested;

  /** Working batches of a run; replaced in tests. */
  BatchSlots batchSlots = BatchSlots.FLOWABLE;

  private Expression entityTypesExpr;
  private Expression searchFilterExpr;
  private Expression batchSizeExpr;
  private Expression batchSlotsExpr;

  /** What the fetch asks Flowable about the run's batches when they run side by side. */
  public interface BatchSlots {
    BatchSlots FLOWABLE =
        new BatchSlots() {
          @Override
          public long workingBatches(String runId, String mainWorkflow) {
            return WorkflowHandler.getInstance().countWorkingBatches(runId, mainWorkflow);
          }

          @Override
          public boolean earlierRunOpen(DelegateExecution execution) {
            return WorkflowHandler.getInstance()
                .hasEarlierOpenRun(
                    WorkflowHandler.getProcessDefinitionKeyFromId(
                        execution.getProcessDefinitionId()));
          }
        };

    long workingBatches(String runId, String mainWorkflow);

    boolean earlierRunOpen(DelegateExecution execution);
  }

  @Override
  public void execute(DelegateExecution execution) {
    // For PeriodicBatchEntityTrigger: extract entity type from process definition key
    // Format: triggerWorkflowId-EntityType (e.g., "workflowTrigger-Table")
    final String processDefinitionKey =
        WorkflowHandler.getProcessDefinitionKeyFromId(execution.getProcessDefinitionId());
    String entityTypeToFetch = extractEntityTypeFromProcessKey(processDefinitionKey);

    // If not a batch trigger process, use the configured entity types
    if (entityTypeToFetch == null) {
      Object entityTypesValue = entityTypesExpr.getValue(execution);
      List<String> entityTypes = new ArrayList<>();
      if (entityTypesValue instanceof List) {
        entityTypes = (List<String>) entityTypesValue;
      } else if (entityTypesValue instanceof String) {
        entityTypeToFetch = (String) entityTypesValue;
      } else if (entityTypesValue != null) {
        try {
          entityTypes = JsonUtils.readOrConvertValue(entityTypesValue, List.class);
        } catch (IllegalArgumentException e) {
          try {
            entityTypeToFetch = JsonUtils.readOrConvertValue(entityTypesValue, String.class);
          } catch (IllegalArgumentException ex) {
            LOG.error("Failed to parse entityTypes expression value: {}", entityTypesValue, ex);
            throw new IllegalArgumentException(
                "entityTypes must be either a List or String, got: " + entityTypesValue.getClass(),
                ex);
          }
        }
      }
      if (entityTypes != null && !entityTypes.isEmpty()) {
        // For non-batch triggers, only process the first entity type to avoid performance issues
        entityTypeToFetch = entityTypes.getFirst();
        if (entityTypes.size() > 1) {
          LOG.warn(
              "Multiple entity types {} configured for non-batch process. Only processing: {}",
              entityTypes,
              entityTypeToFetch);
        }
      }
    }

    if (entityTypeToFetch == null) {
      LOG.error("No entity type found for process {}", processDefinitionKey);
      throw new IllegalStateException("Entity type is required but not found");
    }

    String searchFilter =
        Optional.ofNullable(searchFilterExpr)
            .map(expr -> (String) expr.getValue(execution))
            .orElse(null);

    // Log the filter being used for this entity type
    if (searchFilter != null && entityTypeToFetch != null) {
      LOG.debug("Using filter for entity type '{}': {}", entityTypeToFetch, searchFilter);
    }

    int batchSize = Integer.parseInt((String) batchSizeExpr.getValue(execution));

    // The trigger process's business key is its WorkflowInstance id. Fetching nothing once a stop
    // was requested sets hasFinished, so the batch loop ends and the process ends on its own.
    // A suspended workflow starts no new run, so a scheduled batch fetches nothing
    // (ADR:2026-12-03-a-suspended-workflow-finishes-the-runs-it-already-started).
    boolean isStopped =
        isStopRequested.test(execution.getProcessInstanceBusinessKey())
            || startedWhileSuspended(execution)
            || WorkflowHandler.stopsNewRuns(mainWorkflowName(processDefinitionKey));
    if (isStopped) {
      LOG.info(
          "[WorkflowTerminate] Process {} fetches no further entities: a stop was requested",
          execution.getProcessInstanceId());
    }
    List<Object> cursor =
        JsonUtils.readOrConvertValues(execution.getVariable("searchAfter"), Object.class);
    boolean sideBySide = batchSlotsExpr != null;
    if (!isStopped && sideBySide && cursor.isEmpty() && batchSlots.earlierRunOpen(execution)) {
      // A run that starts while an earlier run of the same trigger is open fetches nothing, so two
      // runs never decide on the same entities and the earlier one's waiting batches stay its own.
      LOG.info(
          "[WorkflowTrigger] Process {} fetches nothing: an earlier run of {} is still open",
          execution.getProcessInstanceId(),
          processDefinitionKey);
      isStopped = true;
    }
    if (!isStopped && sideBySide && !hasFreeBatchSlot(execution, processDefinitionKey)) {
      execution.setVariable(BATCH_SLOT_FREE_VARIABLE, false);
      execution.setVariable(HAS_FINISHED_VARIABLE, false);
    } else {
      fetchBatch(
          execution,
          isStopped ? null : entityTypeToFetch,
          searchFilter,
          batchSize,
          cursor,
          sideBySide);
    }
  }

  // A null entity type fetches nothing, which ends the run's fetch loop.
  private void fetchBatch(
      DelegateExecution execution,
      String entityType,
      String searchFilter,
      int batchSize,
      List<Object> cursor,
      boolean sideBySide) {
    List<String> entityList = new ArrayList<>();
    if (entityType != null) {
      SearchResultListMapper response = fetchEntities(cursor, entityType, searchFilter, batchSize);
      entityList.addAll(
          response.getResults().stream()
              .map(
                  result ->
                      new MessageParser.EntityLink(
                              entityType, (String) result.get("fullyQualifiedName"))
                          .getLinkString())
              .toList());
      execution.setVariable("searchAfter", response.getLastDocumentsInBatch());
    }

    boolean hasFinished = entityList.isEmpty();
    execution.setVariable(CARDINALITY_VARIABLE, entityList.size());
    execution.setVariable(HAS_FINISHED_VARIABLE, hasFinished);
    execution.setVariable(COLLECTION_VARIABLE, entityList);
    if (sideBySide) {
      // The main workflow requires relatedEntity at its start; a batch carries its first entity.
      execution.setVariable(BATCH_SLOT_FREE_VARIABLE, true);
      execution.setVariable(RELATED_ENTITY_VARIABLE, hasFinished ? null : entityList.getFirst());
    }
  }

  private boolean hasFreeBatchSlot(DelegateExecution execution, String processDefinitionKey) {
    int slots = Integer.parseInt((String) batchSlotsExpr.getValue(execution));
    long working =
        batchSlots.workingBatches(
            execution.getProcessInstanceBusinessKey(), mainWorkflowName(processDefinitionKey));
    return working < slots;
  }

  // The run's start listener decided it was a suspended start; a resume before this asynchronous
  // step must not turn it into a run that was never recorded.
  private static boolean startedWhileSuspended(DelegateExecution execution) {
    return Boolean.TRUE.equals(
        execution.getVariable(WorkflowInstanceListener.SUSPENDED_START_VARIABLE));
  }

  private static String mainWorkflowName(String processKey) {
    return TriggerFactory.getMainWorkflowDefinitionNameFromTriggerProcess(processKey);
  }

  private String extractEntityTypeFromProcessKey(String processKey) {
    // PeriodicBatchEntityTrigger format: triggerWorkflowId-EntityType
    if (processKey.contains("-")) {
      String[] parts = processKey.split("-");
      if (parts.length >= 2) {
        return parts[parts.length - 1]; // Return the entity type suffix
      }
    }
    return null;
  }

  private SearchResultListMapper fetchEntities(
      List<Object> searchAfterList, String entityType, String searchFilter, int batchSize) {
    SearchRepository searchRepository = Entity.getSearchRepository();

    // Skip entity types that don't have search indices (e.g., dataContract, dataInsightChart,
    // report)
    if (!searchRepository.checkIfIndexingIsSupported(entityType)) {
      LOG.warn(
          "Entity type '{}' does not have a search index. Skipping fetch for this type.",
          entityType);
      return new SearchResultListMapper(List.of(), 0);
    }

    // Use .keyword suffix for entities with text fields
    String sortField = "fullyQualifiedName";
    if (ENTITIES_NEEDING_KEYWORD_SORT.contains(entityType)) {
      sortField = "fullyQualifiedName.keyword";
    }
    SearchSortFilter searchSortFilter = new SearchSortFilter(sortField, null, null, null);
    Object[] searchAfter = searchAfterList.isEmpty() ? null : searchAfterList.toArray();

    try {
      return searchRepository.listWithDeepPagination(
          entityType,
          null,
          searchFilter,
          new String[] {"fullyQualifiedName"},
          searchSortFilter,
          batchSize,
          searchAfter);
    } catch (IOException e) {
      LOG.error(
          "Failed to fetch entities of type '{}' with filter: {}", entityType, searchFilter, e);
      throw new RuntimeException(
          String.format("Failed to fetch %s entities: %s", entityType, e.getMessage()), e);
    } catch (Exception e) {
      LOG.error(
          "Unexpected error fetching entities of type '{}' with filter: {}",
          entityType,
          searchFilter,
          e);
      throw new RuntimeException(
          String.format("Unexpected error fetching %s entities: %s", entityType, e.getMessage()),
          e);
    }
  }
}
