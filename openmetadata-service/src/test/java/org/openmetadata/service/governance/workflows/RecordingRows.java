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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;

/** Records every lock in order and answers from tasks and subjects the test sets up. */
final class RecordingRows implements WorkflowRows {
  final List<String> statements = new ArrayList<>();
  final Map<UUID, Task> tasks = new HashMap<>();
  final Map<UUID, EntityReference> subjects = new HashMap<>();
  final Set<String> existingSubjects = new HashSet<>();
  RuntimeException refusal;

  /** A unit whose held rows behave as the real one's, without a database. */
  static UnitOfWork unitHolding() {
    Set<String> held = new HashSet<>();
    UnitOfWork unit = mock(UnitOfWork.class);
    when(unit.hold(anyString())).thenAnswer(call -> held.add(call.getArgument(0)));
    when(unit.holds(anyString())).thenAnswer(call -> held.contains(call.<String>getArgument(0)));
    when(unit.holdsAny(any()))
        .thenAnswer(call -> held.stream().anyMatch(call.<Predicate<String>>getArgument(0)));
    return unit;
  }

  @Override
  public void lockSubjects(String type, List<String> ids) {
    statements.add("lock " + type + " " + ids);
  }

  @Override
  public List<String> lockExistingSubjects(List<String> ids) {
    statements.add("lock existing " + ids);
    return ids.stream().filter(existingSubjects::contains).toList();
  }

  @Override
  public List<Task> lockTasks(List<String> ids) {
    statements.add("lock task " + ids);
    if (refusal != null) {
      throw refusal;
    }
    return ids.stream().map(UUID::fromString).filter(tasks::containsKey).map(tasks::get).toList();
  }

  @Override
  public EntityReference subjectOf(UUID taskId) {
    return subjects.get(taskId);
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
    statements.add("read " + link.getEntityFQN());
    return (T) link.getEntityFQN();
  }
}
