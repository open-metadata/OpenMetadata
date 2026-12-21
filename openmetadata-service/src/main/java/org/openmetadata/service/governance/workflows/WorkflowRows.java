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

package org.openmetadata.service.governance.workflows;

import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

/** The rows a workflow unit locks and reads; {@link #OM} on a server. */
interface WorkflowRows {
  WorkflowRows OM = new OpenMetadataRows();

  /** Locks the rows of the entities of one type, in id order. */
  void lockSubjects(String type, List<String> ids);

  /** Locks the task rows in id order and returns the tasks that exist, as committed now. */
  List<Task> lockTasks(List<String> ids);

  /** The entity a task is about, or null. */
  EntityReference subjectOf(UUID taskId);

  EntityReference subjectOf(EntityLink link);

  <T> T readSubject(EntityLink link, String fields);

  final class OpenMetadataRows implements WorkflowRows {
    private OpenMetadataRows() {}

    @Override
    public void lockSubjects(String type, List<String> ids) {
      EntityDAO<?> dao = Entity.getEntityRepository(type).getDao();
      dao.lockIdsForUpdate(dao.getTableName(), ids);
    }

    @Override
    public List<Task> lockTasks(List<String> ids) {
      EntityDAO<?> dao = Entity.getEntityRepository(Entity.TASK).getDao();
      return dao.lockJsonForUpdate(dao.getTableName(), ids).stream()
          .map(json -> JsonUtils.readValue(json, Task.class))
          .toList();
    }

    @Override
    public EntityReference subjectOf(UUID taskId) {
      return ((TaskRepository) Entity.getEntityRepository(Entity.TASK)).subjectOf(taskId);
    }

    @Override
    public EntityReference subjectOf(EntityLink link) {
      return Entity.getEntityReferenceByName(
          link.getEntityType(), link.getEntityFQN(), Include.ALL);
    }

    @Override
    public <T> T readSubject(EntityLink link, String fields) {
      return Entity.getEntity(link, fields, Include.ALL);
    }
  }
}
