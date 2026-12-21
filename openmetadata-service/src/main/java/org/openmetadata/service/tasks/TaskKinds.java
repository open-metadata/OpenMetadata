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

package org.openmetadata.service.tasks;

import java.util.Set;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/** Which workflow a task belongs to, read from the task alone. */
public final class TaskKinds {
  /** The payload key naming the change request a review task decides. */
  public static final String CHANGE_REQUEST_ID_KEY = "changeRequestId";

  /** The entity types an ontology review approves. */
  public static final Set<String> ONTOLOGY_REVIEW_TYPES = Set.of(Entity.ONTOLOGY_RELEASE);

  private TaskKinds() {}

  public static boolean isOntologyReview(Task task) {
    return task.getOntologyReview() != null
        || (task.getType() == TaskEntityType.RequestApproval
            && task.getAbout() != null
            && ONTOLOGY_REVIEW_TYPES.contains(task.getAbout().getType()));
  }

  public static boolean reviewsChangeRequest(Task task) {
    return task.getPayload() != null
        && JsonUtils.getMap(task.getPayload()).get(CHANGE_REQUEST_ID_KEY) != null;
  }
}
