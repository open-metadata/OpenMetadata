/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.WorkflowTransaction;

/**
 * A resolution in progress on another server: a transaction of its own that locked the task's
 * subject and the task, as every workflow command does first, and holds them. Closing it runs
 * {@code finish} in that transaction and commits. The database is all the servers share, so these
 * row locks are all this server can see of the other one. Needs the embedded server's JVM.
 */
final class ResolutionInProgress implements AutoCloseable {
  private static final Duration MAX_HOLD = Duration.ofMinutes(2);
  private final CountDownLatch locked = new CountDownLatch(1);
  private final CountDownLatch finishing = new CountDownLatch(1);
  private final CompletableFuture<Void> holder;

  private ResolutionInProgress(UUID taskId, Runnable finish) {
    holder =
        CompletableFuture.runAsync(
            () ->
                WorkflowTransaction.run(
                    () -> {
                      ((TaskRepository) Entity.getEntityRepository(Entity.TASK))
                          .lockForWorkflow(taskId);
                      locked.countDown();
                      awaitFinishing();
                      finish.run();
                      return null;
                    }));
  }

  static ResolutionInProgress holding(Task task) throws InterruptedException {
    return finishingWith(task, () -> {});
  }

  static ResolutionInProgress finishingWith(Task task, Runnable finish)
      throws InterruptedException {
    ResolutionInProgress resolution = new ResolutionInProgress(task.getId(), finish);
    assertTrue(resolution.locked.await(30, TimeUnit.SECONDS), "the task's rows are locked");
    return resolution;
  }

  private void awaitFinishing() {
    try {
      finishing.await(MAX_HOLD.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() throws Exception {
    finishing.countDown();
    holder.get(1, TimeUnit.MINUTES);
  }
}
