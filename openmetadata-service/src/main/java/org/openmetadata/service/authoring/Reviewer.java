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

package org.openmetadata.service.authoring;

import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;

/**
 * Who comments, suggests or decides.
 *
 * @param reference the person, or the bot when an agent acts
 * @param isAgent whether an agent acts, also on behalf of a person
 * @param canEdit whether they may edit the text
 */
public record Reviewer(EntityReference reference, boolean isAgent, boolean canEdit) {

  /** The agent people can ask for an edit. */
  static Reviewer agent() {
    return new Reviewer(agentReference(), true, false);
  }

  public static EntityReference agentReference() {
    return Entity.getEntityReferenceByName(
        Entity.USER, WorkflowEventConsumer.GOVERNANCE_BOT, Include.NON_DELETED);
  }

  /** An agent proposes and a person decides, whatever the agent's own rights are. */
  boolean mayDecideSuggestions() {
    return canEdit && !isAgent;
  }

  boolean wrote(EntityReference author) {
    return reference.getId().equals(author.getId());
  }
}
