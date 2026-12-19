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

package org.openmetadata.service.ontology;

import java.util.UUID;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TaskRepository;

/**
 * Lets an integration test run the reconcile of shape checks outside the queue of this server, as
 * the queue of a second server would, and close a suggestion task the way a person who cancels it
 * does.
 */
public final class OntologyCheckReconcileAccess {
  private OntologyCheckReconcileAccess() {}

  /** One run over every class of the ontology, made by the calling thread. */
  public static OntologyCheckReconciler.Outcome runAsAnotherServer(final UUID ontologyId) {
    return new OntologyCheckReconciler(Entity.getCollectionDAO(), Entity.getAuthorizer())
        .run(ontologyId, OntologyCheckReconciler.Scope.everything(), "admin");
  }

  public static void cancel(final UUID taskId) {
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    final Task task = tasks.get(null, taskId, tasks.getFields("*"));
    tasks.closeTaskAndCancelWorkflowRun(task, "admin", "Cancelled by a test");
  }
}
