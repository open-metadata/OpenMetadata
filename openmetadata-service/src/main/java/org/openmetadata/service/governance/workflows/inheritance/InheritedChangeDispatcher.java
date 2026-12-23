/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.governance.workflows.inheritance;

import static org.openmetadata.service.governance.workflows.Workflow.CHANGED_BY_BOT_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.INHERITED_CHANGE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_ID_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.RELATED_ENTITY_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_EVENT_TYPE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.UPDATED_BY_VARIABLE;
import static org.openmetadata.service.governance.workflows.WorkflowVariableHandler.getNamespacedVariableName;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.governance.workflows.elements.triggers.EventBasedEntityTrigger;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Starts one entity's workflows that start on inherited changes, through the signal only they
 * listen to. The start only queues each run: the engine's job executor filters and runs it, so a
 * caller starting many entities never waits on a run, nor on an approval a run opens.
 */
public final class InheritedChangeDispatcher {
  private InheritedChangeDispatcher() {}

  /**
   * Starts the runs of one entity. {@code triggeringBot} is the bot that changed the parent, or null
   * for a person: each workflow's filter checks it against the bots it lists.
   */
  public static void start(
      final String entityType,
      final UUID entityId,
      final String entityFqn,
      final InheritedChange change,
      final String triggeringBot) {
    WorkflowHandler.getInstance()
        .triggerWithSignal(
            EventBasedEntityTrigger.getInheritedChangeSignalId(entityType),
            variables(entityType, entityId, entityFqn, change, triggeringBot));
  }

  /**
   * The variables an entity's own change event gives its runs, without a version: the run judges
   * the inherited change instead. Nobody edited the entity, so its runs act as the governance bot:
   * a rule such as "updated by a reviewer" never holds because a reviewer edited the parent, and
   * whatever the run writes is recorded as the system's, not as a person's who never touched it.
   */
  static Map<String, Object> variables(
      final String entityType,
      final UUID entityId,
      final String entityFqn,
      final InheritedChange change,
      final String triggeringBot) {
    final Map<String, Object> variables = new HashMap<>();
    variables.put(
        global(RELATED_ENTITY_VARIABLE),
        new MessageParser.EntityLink(entityType, entityFqn).getLinkString());
    variables.put(global(RELATED_ENTITY_ID_VARIABLE), entityId.toString());
    variables.put(global(TRIGGERING_EVENT_TYPE_VARIABLE), EventType.ENTITY_UPDATED.value());
    variables.put(global(INHERITED_CHANGE_VARIABLE), change.toVariable());
    variables.put(global(UPDATED_BY_VARIABLE), WorkflowEventConsumer.GOVERNANCE_BOT);
    if (triggeringBot != null) {
      variables.put(global(CHANGED_BY_BOT_VARIABLE), triggeringBot);
    }
    return variables;
  }

  private static String global(final String variable) {
    return getNamespacedVariableName(GLOBAL_NAMESPACE, variable);
  }
}
