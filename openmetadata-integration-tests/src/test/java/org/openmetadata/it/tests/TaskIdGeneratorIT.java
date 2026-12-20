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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.UnitOfWork;
import org.openmetadata.service.tasks.TaskIdGenerator;

/**
 * A task number is taken inside the creating transaction yet holds no lock until that transaction
 * commits, so a second creation never waits behind a first that is still open.
 */
class TaskIdGeneratorIT {

  private static final Duration WELL_UNDER_A_LOCK_WAIT = Duration.ofSeconds(3);

  @Test
  void aSecondCreationTakesItsNumberWhileTheFirstTransactionIsStillOpen() throws Exception {
    CountDownLatch firstTaken = new CountDownLatch(1);
    CountDownLatch secondTaken = new CountDownLatch(1);
    CompletableFuture<Long> first =
        CompletableFuture.supplyAsync(
            () ->
                UnitOfWork.run(
                    () -> {
                      long number = takeNumber();
                      firstTaken.countDown();
                      awaitQuietly(secondTaken);
                      return number;
                    }));
    try {
      assertTrue(firstTaken.await(1, TimeUnit.MINUTES), "the first creation took its number");

      long second =
          assertTimeoutPreemptively(
              WELL_UNDER_A_LOCK_WAIT, () -> UnitOfWork.run(TaskIdGeneratorIT::takeNumber));

      secondTaken.countDown();
      assertTrue(second > first.get(1, TimeUnit.MINUTES), "numbers only move forward");
    } finally {
      secondTaken.countDown();
    }
  }

  private static long takeNumber() {
    String taskId = TaskIdGenerator.generateTaskId(Entity.getCollectionDAO());
    return Long.parseLong(taskId.substring("TASK-".length()));
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(1, TimeUnit.MINUTES);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
