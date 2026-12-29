package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.impl;

import static org.openmetadata.service.Entity.DATA_PRODUCT;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.INHERITED_CHANGE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.WorkflowDelegateFailure;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler.InputNamespaces;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.rules.RuleEngine;
import org.openmetadata.service.rules.RuleFields;

@Slf4j
public class CheckEntityAttributesImpl implements JavaDelegate {
  static final String OUTPUT_PORTS_COUNT = "outputPortsCount";
  static final String ASSETS_COUNT = "assetsCount";
  private static final String UPDATED_BY_FIELD = "updatedBy";
  private static final String ALL_FIELDS = "*";
  // Lists of nested items whose content a repository fills from other fields (a table's columns
  // take tags, extension and custom metrics from those fields), so they are loaded with every
  // field.
  private static final Set<String> FIELDS_LOADED_WITH_OTHERS =
      Set.of(
          "columns",
          "charts",
          "tasks",
          "schemaFields",
          "messageSchema",
          "dataModel",
          "mlFeatures",
          "requestSchema",
          "responseSchema",
          "children");

  private Expression rulesExpr;
  private Expression inputNamespaceMapExpr;
  private Expression batchExecutionExpr;
  private Expression batchSourceExpr;
  private Expression batchBranchesExpr;
  private Expression batchContinuingOutcomeExpr;

  @Override
  public void execute(DelegateExecution execution) {
    WorkflowVariableHandler varHandler = new WorkflowVariableHandler(execution);
    try {
      InputNamespaces inputNamespaces = InputNamespaces.from(inputNamespaceMapExpr, execution);
      String rules = (String) rulesExpr.getValue(execution);
      // Per node run, keyed by the batch's entity types; batch work reads it from pool threads.
      Map<String, String> fieldsByEntityType = new ConcurrentHashMap<>();
      Function<String, String> fieldsOf =
          entityType ->
              fieldsByEntityType.computeIfAbsent(entityType, type -> fieldsToLoad(type, rules));
      BatchEntities.evaluateConditionOnBatch(
          new BatchEntities.NodeExecution(
              new BatchEntities.BatchFields(
                  batchExecutionExpr,
                  batchContinuingOutcomeExpr,
                  batchSourceExpr,
                  batchBranchesExpr),
              execution,
              varHandler,
              inputNamespaces),
          entityLinks ->
              checkBatchEntity(BatchReads.withFields(entityLinks, fieldsOf), rules, fieldsOf),
          () -> checkRelatedEntity(execution, varHandler, inputNamespaces, rules));
    } catch (Exception exc) {
      throw WorkflowDelegateFailure.raise(LOG, execution, varHandler, exc);
    }
  }

  private boolean checkRelatedEntity(
      DelegateExecution execution,
      WorkflowVariableHandler varHandler,
      InputNamespaces inputNamespaces,
      String rules) {
    MessageParser.EntityLink entityLink =
        MessageParser.EntityLink.parse(
            (String)
                varHandler.getNamespacedVariable(
                    inputNamespaces.namespaceFor(RELATED_ENTITY_VARIABLE),
                    RELATED_ENTITY_VARIABLE));
    EntityInterface<?> entity =
        varHandler.getRelatedEntity(
            entityLink, fieldsToLoad(entityLink.getEntityType(), rules), Include.ALL);
    return !AIAssetApprovalWorkflow.bypassesSkillReview(execution, entityLink.getEntityType())
        && checkAttributes(entityLink, entity, rules, inheritedRunAuthor(varHandler));
  }

  /**
   * Who a run a parent's change started is judged as edited by: the run's own author, the
   * governance bot, since nobody edited the entity. Its stored {@code updatedBy} names its own last
   * editor, who had no part in the parent's change, so rules such as "updated by a reviewer" would
   * otherwise judge that person. Null for any other run.
   */
  private static String inheritedRunAuthor(WorkflowVariableHandler varHandler) {
    return varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, INHERITED_CHANGE_VARIABLE) != null
        ? (String) varHandler.getNamespacedVariable(GLOBAL_NAMESPACE, UPDATED_BY_VARIABLE)
        : null;
  }

  // Each entity the batch's bulk read returned is checked without reading it again; any other is
  // read on its own.
  private Predicate<String> checkBatchEntity(
      BatchReads entities, String rules, Function<String, String> fieldsOf) {
    return entityLinkValue -> {
      MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(entityLinkValue);
      EntityInterface<?> entity =
          entities
              .get(entityLinkValue)
              .orElseGet(
                  () ->
                      Entity.getEntity(
                          entityLink, fieldsOf.apply(entityLink.getEntityType()), Include.ALL));
      return checkAttributes(entityLink, entity, rules, null);
    };
  }

  /**
   * The fields to load for {@code rules}: the ones it reads that the entity type has, or every
   * field when the rule may read any, or reads a field whose content depends on other fields being
   * loaded with it.
   */
  static String fieldsToLoad(String entityType, String rules) {
    Set<String> allowedFields = Entity.getEntityRepository(entityType).getAllowedFieldsCopy();
    return RuleFields.readBy(rules)
        .map(read -> read.stream().filter(allowedFields::contains).sorted().toList())
        .filter(fields -> fields.stream().noneMatch(FIELDS_LOADED_WITH_OTHERS::contains))
        .map(fields -> String.join(",", fields))
        .orElse(ALL_FIELDS);
  }

  private Boolean checkAttributes(
      MessageParser.EntityLink entityLink,
      EntityInterface<?> entity,
      String rules,
      String inheritedRunAuthor) {
    Map<String, Object> entityMap = attributesOf(entityLink.getEntityType(), entity);
    if (inheritedRunAuthor != null) {
      entityMap.put(UPDATED_BY_FIELD, inheritedRunAuthor);
    }

    boolean result;
    try {
      result = (boolean) RuleEngine.getInstance().apply(rules, entityMap);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
    return result;
  }

  /**
   * Whether the entity meets a JSON Logic rule as a Check Entity Attributes step judges it, so a
   * check made outside a workflow run agrees with the run's own.
   */
  public static boolean meetsRules(String entityType, EntityInterface<?> entity, String rules) {
    return Boolean.TRUE.equals(
        RuleEngine.getInstance().apply(rules, attributesOf(entityType, entity)));
  }

  /** The entity as the rules see it, including the counts a data product does not store. */
  public static Map<String, Object> attributesOf(String entityType, EntityInterface<?> entity) {
    Map<String, Object> entityMap = JsonUtils.getMap(entity);
    enrichTransientCounts(entityType, entity, entityMap);
    return entityMap;
  }

  private static void enrichTransientCounts(
      String entityType, EntityInterface<?> entity, Map<String, Object> entityMap) {
    if (!DATA_PRODUCT.equals(entityType)) {
      return;
    }
    var relationshipDAO = Entity.getCollectionDAO().relationshipDAO();
    int outputPortsCount =
        relationshipDAO.countFindTo(
            entity.getId(), DATA_PRODUCT, List.of(Relationship.OUTPUT_PORT.ordinal()));
    int assetsCount =
        relationshipDAO.countFindTo(
            entity.getId(), DATA_PRODUCT, List.of(Relationship.HAS.ordinal()));
    entityMap.put(OUTPUT_PORTS_COUNT, outputPortsCount);
    entityMap.put(ASSETS_COUNT, assetsCount);
  }
}
