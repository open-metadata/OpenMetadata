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
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

/**
 * A {@link WorkflowUnit} for tests of the code that calls it: it takes no database lock, reads each
 * task with the function given and each subject through {@link Entity#getEntity}, while deciding,
 * deferring and refusing as the real one does.
 * A test stubs WorkflowUnit's static methods to answer from it.
 */
public final class FakeWorkflowUnit {
  private final WorkflowUnit unit;

  public FakeWorkflowUnit(Function<UUID, Task> readTask) {
    this.unit = new WorkflowUnit(new FakeUnits(), new ReadingRows(readTask));
  }

  public WorkflowUnit.TaskUnit forTask(UUID taskId) {
    return unit.task(taskId, null);
  }

  public WorkflowUnit.TaskUnit forTask(Task asRead) {
    return unit.task(asRead.getId(), asRead);
  }

  public WorkflowUnit.RunUnit forRun(Supplier<List<UUID>> openTasks) {
    return unit.run(openTasks);
  }

  public <T> void forSubject(EntityLink subject, String fields, Consumer<T> work) {
    unit.onSubject(subject, fields, work);
  }

  public boolean isResolving(UUID taskId) {
    return unit.resolves(taskId);
  }

  private record ReadingRows(Function<UUID, Task> readTask) implements WorkflowRows {
    @Override
    public void lockSubjects(String type, List<String> ids) {}

    @Override
    public List<String> lockExistingSubjects(List<String> ids) {
      return List.of();
    }

    @Override
    public List<Task> lockTasks(List<String> ids) {
      return ids.stream().map(UUID::fromString).map(readTask).filter(Objects::nonNull).toList();
    }

    @Override
    public EntityReference subjectOf(UUID taskId) {
      return null;
    }

    @Override
    public EntityReference subjectOf(EntityLink link) {
      return new EntityReference()
          .withType(link.getEntityType())
          .withId(UUID.nameUUIDFromBytes(link.getEntityFQN().getBytes()));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T readSubject(EntityLink link, String fields) {
      return (T) Entity.getEntity(link, fields, Include.ALL);
    }
  }
}
