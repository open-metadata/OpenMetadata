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

package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.service.search.EntityManagementClient.ChildUpdateStatus;
import org.openmetadata.service.search.InheritedFieldPropagationCheck.Origin;
import org.slf4j.LoggerFactory;

class InheritedFieldPropagationCheckTest {
  private static final long PARENT_UPDATED_AT = 1_000L;
  private static final Database PARENT =
      new Database().withId(UUID.randomUUID()).withUpdatedAt(PARENT_UPDATED_AT);
  private static final ChangeDescription CHANGE = new ChangeDescription().withPreviousVersion(0.1);
  private static final ChangeDescription NEXT_CHANGE =
      new ChangeDescription().withPreviousVersion(0.2);
  private static final ChildUpdateStatus SCROLLS_REFUSED =
      new ChildUpdateStatus(true, "search_phase_execution_exception: Partial shards failure");
  private static final ChildUpdateStatus SKIPPED_ON_CONFLICT =
      ChildUpdateStatus.failedWith("2 version conflict(s)", Set.of());
  private static final ChildUpdateStatus SCRIPT_ERROR =
      ChildUpdateStatus.failedWith(
          "script_exception: compile error",
          Set.of("script_exception", "illegal_argument_exception"));

  private record Scheduled(Runnable check, Duration delay) {}

  private final Queue<Scheduled> pendingChecks = new ArrayDeque<>();
  private final List<String> replays = new ArrayList<>();
  private final AtomicLong nanos = new AtomicLong();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private InheritedFieldPropagationCheck.StatusReader reader;
  private Long parentLastChange = PARENT_UPDATED_AT;

  @BeforeEach
  void addMeters() {
    Metrics.addRegistry(meters);
  }

  @AfterEach
  void removeMeters() {
    Metrics.removeRegistry(meters);
  }

  @Test
  void aPropagationTheEngineFailedIsQueuedForReplayWithItsChange() {
    watch(taskId -> SCROLLS_REFUSED);

    runChecks();

    assertEquals(
        List.of(
            "%s %s propagateInheritedFields: %s"
                .formatted(PARENT.getId(), CHANGE.getPreviousVersion(), SCROLLS_REFUSED.failure())),
        replays);
  }

  @Test
  void aScriptErrorIsReportedOnceAndNotReplayed() {
    watch(taskId -> SCRIPT_ERROR);

    runChecks();

    assertTrue(replays.isEmpty());
  }

  @Test
  void aSucceededPropagationQueuesNothing() {
    watch(taskId -> ChildUpdateStatus.succeeded());

    runChecks();

    assertTrue(replays.isEmpty());
  }

  @Test
  void aRunningTaskIsCheckedAgainUntilItFinishes() {
    List<ChildUpdateStatus> statuses =
        new ArrayList<>(
            List.of(ChildUpdateStatus.running(), ChildUpdateStatus.running(), SCROLLS_REFUSED));
    watch(taskId -> statuses.removeFirst());

    assertEquals(3, runChecks());
    assertEquals(1, replays.size());
  }

  @Test
  void aStatusReadThatFailsIsTriedAgain() {
    List<Boolean> readFails = new ArrayList<>(List.of(true, false));
    watch(
        taskId -> {
          if (readFails.removeFirst()) {
            throw new IOException("429 Too Many Requests");
          }
          return SCROLLS_REFUSED;
        });

    assertEquals(2, runChecks());
    assertEquals(1, replays.size());
  }

  @Test
  void aTaskStillRunningAtTheDeadlineIsLeftAlone() {
    watch(taskId -> ChildUpdateStatus.running());

    runChecks();

    assertTrue(replays.isEmpty());
  }

  @Test
  void theTasksOfOnePropagationThatAllSkippedChildrenAreReplayedOnce() {
    reader = taskId -> SKIPPED_ON_CONFLICT;
    check().watch(List.of("node:columns", "node:tables"), PARENT, CHANGE, Origin.CHANGE);

    runChecks();

    assertEquals(1, replays.size(), replays.toString());
  }

  @Test
  void aPropagationIsConcludedOnlyOnceEachOfItsTasksFinished() {
    List<ChildUpdateStatus> columnStatuses =
        new ArrayList<>(List.of(ChildUpdateStatus.running(), SKIPPED_ON_CONFLICT));
    reader =
        taskId ->
            "node:columns".equals(taskId)
                ? columnStatuses.removeFirst()
                : ChildUpdateStatus.succeeded();
    check().watch(List.of("node:columns", "node:tables"), PARENT, CHANGE, Origin.CHANGE);

    runChecks();

    assertEquals(1, replays.size(), replays.toString());
  }

  @Test
  void aScriptErrorBesideAnIncompleteTaskStillReplaysTheIncompleteOne() {
    reader = taskId -> "node:columns".equals(taskId) ? SCRIPT_ERROR : SKIPPED_ON_CONFLICT;
    check().watch(List.of("node:columns", "node:tables"), PARENT, CHANGE, Origin.CHANGE);

    runChecks();

    assertEquals(1, replays.size(), replays.toString());
    assertTrue(replays.getFirst().contains(SKIPPED_ON_CONFLICT.failure()), replays.toString());
  }

  @Test
  void repairsOfOneChangeAreCapped() {
    InheritedFieldPropagationCheck check = check();
    for (int i = 0; i < InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE + 2; i++) {
      check.watch(List.of("node:" + i), PARENT, CHANGE, Origin.REPLAY);
    }

    runChecksBefore(taskId -> SCROLLS_REFUSED, InheritedFieldPropagationCheck.REPAIR_WINDOW);

    assertEquals(InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE, replays.size());
  }

  @Test
  void anotherChangeOfACappedParentHasRepairsOfItsOwn() {
    InheritedFieldPropagationCheck check = check();
    for (int i = 0; i <= InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE; i++) {
      check.watch(List.of("node:" + i), PARENT, CHANGE, Origin.REPLAY);
    }
    check.watch(List.of("node:next"), PARENT, NEXT_CHANGE, Origin.CHANGE);

    runChecksBefore(taskId -> SKIPPED_ON_CONFLICT, InheritedFieldPropagationCheck.REPAIR_WINDOW);

    assertEquals(
        1, replays.stream().filter(replay -> replay.contains(" 0.2 ")).count(), replays.toString());
  }

  @Test
  void aChangePastItsCapIsReportedOnceAsAWarningAndReplayedOnceWhenItsWindowEnds() {
    Logger logger = (Logger) LoggerFactory.getLogger(InheritedFieldPropagationCheck.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      InheritedFieldPropagationCheck check = check();
      for (int i = 0; i < InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE + 3; i++) {
        check.watch(List.of("node:" + i), PARENT, CHANGE, Origin.REPLAY);
      }

      runChecksBefore(taskId -> SKIPPED_ON_CONFLICT, InheritedFieldPropagationCheck.REPAIR_WINDOW);

      assertEquals(InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE, replays.size());
      List<Scheduled> deferred = List.copyOf(pendingChecks);
      assertEquals(1, deferred.size(), "one replay is scheduled for the end of the window");
      assertEquals(InheritedFieldPropagationCheck.REPAIR_WINDOW, deferred.getFirst().delay());
      List<ILoggingEvent> capReports =
          appender.list.stream()
              .filter(event -> event.getFormattedMessage().contains("replaying it again in"))
              .toList();
      assertEquals(1, capReports.size());
      assertEquals(Level.WARN, capReports.getFirst().getLevel());
      assertTrue(
          capReports.getFirst().getFormattedMessage().contains(PARENT.getId().toString()),
          capReports.getFirst().getFormattedMessage());

      nanos.addAndGet(InheritedFieldPropagationCheck.REPAIR_WINDOW.toNanos());
      pendingChecks.poll().check().run();

      assertEquals(InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE + 1, replays.size());
      assertTrue(replays.getLast().contains("deferred past the repair cap"), replays.getLast());
    } finally {
      logger.detachAppender(appender);
    }
  }

  @Test
  void theDeferredReplayOpensANewWindowOfRepairs() {
    InheritedFieldPropagationCheck check = check();
    for (int i = 0; i <= InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE; i++) {
      check.watch(List.of("node:" + i), PARENT, CHANGE, Origin.REPLAY);
    }
    runChecksBefore(taskId -> SKIPPED_ON_CONFLICT, InheritedFieldPropagationCheck.REPAIR_WINDOW);
    nanos.addAndGet(InheritedFieldPropagationCheck.REPAIR_WINDOW.toNanos());
    pendingChecks.poll().check().run();
    int beforeTheNewWindow = replays.size();

    check.watch(List.of("node:after-deferred"), PARENT, CHANGE, Origin.REPLAY);
    runChecksBefore(taskId -> SKIPPED_ON_CONFLICT, InheritedFieldPropagationCheck.REPAIR_WINDOW);

    assertEquals(beforeTheNewWindow + 1, replays.size(), replays.toString());
  }

  @Test
  void aReplayWhoseParentChangedWhileItRanIsReplayedAgain() {
    reader = taskId -> ChildUpdateStatus.succeeded();
    parentLastChange = PARENT_UPDATED_AT + 1;
    check().watch(List.of("node:replay"), PARENT, CHANGE, Origin.REPLAY);

    runChecks();

    assertEquals(1, replays.size(), replays.toString());
    assertTrue(replays.getFirst().contains("the parent changed"), replays.getFirst());
  }

  @Test
  void aReplayWhoseParentDidNotChangeQueuesNothing() {
    reader = taskId -> ChildUpdateStatus.succeeded();
    check().watch(List.of("node:replay"), PARENT, CHANGE, Origin.REPLAY);

    runChecks();

    assertTrue(replays.isEmpty(), replays.toString());
  }

  @Test
  void aReplayOfADeletedParentQueuesNothing() {
    reader = taskId -> ChildUpdateStatus.succeeded();
    parentLastChange = null;
    check().watch(List.of("node:replay"), PARENT, CHANGE, Origin.REPLAY);

    runChecks();

    assertTrue(replays.isEmpty(), replays.toString());
  }

  @Test
  void aPropagationOfTheChangeItselfIsLeftToTheNextChange() {
    reader = taskId -> ChildUpdateStatus.succeeded();
    parentLastChange = PARENT_UPDATED_AT + 1;
    check().watch(List.of("node:change"), PARENT, CHANGE, Origin.CHANGE);

    runChecks();

    assertTrue(replays.isEmpty(), replays.toString());
  }

  @Test
  void incompleteAndCappedPropagationsAreCounted() {
    InheritedFieldPropagationCheck check = check();
    for (int i = 0; i <= InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE; i++) {
      check.watch(List.of("node:" + i), PARENT, CHANGE, Origin.REPLAY);
    }

    runChecksBefore(taskId -> SKIPPED_ON_CONFLICT, InheritedFieldPropagationCheck.REPAIR_WINDOW);

    assertEquals(
        Map.of(
            "incomplete",
            (double) InheritedFieldPropagationCheck.MAX_REPAIRS_PER_CHANGE + 1,
            "capped",
            1.0),
        Map.of(
            "incomplete",
                meters
                    .get(InheritedFieldPropagationCheck.INCOMPLETE_METRIC)
                    .tag("origin", Origin.REPLAY.name())
                    .counter()
                    .count(),
            "capped", meters.get(InheritedFieldPropagationCheck.CAPPED_METRIC).counter().count()));
  }

  private InheritedFieldPropagationCheck check() {
    return new InheritedFieldPropagationCheck(
        (check, delay) -> pendingChecks.add(new Scheduled(check, delay)),
        taskId -> reader.read(taskId),
        (parent, change, reason) ->
            replays.add("%s %s %s".formatted(parent.getId(), change.getPreviousVersion(), reason)),
        parent -> parentLastChange,
        nanos::get);
  }

  private void watch(InheritedFieldPropagationCheck.StatusReader statusReader) {
    reader = statusReader;
    check().watch(List.of("node:1"), PARENT, CHANGE, Origin.CHANGE);
  }

  private int runChecksBefore(
      InheritedFieldPropagationCheck.StatusReader statusReader, Duration limit) {
    reader = statusReader;
    int checks = 0;
    Scheduled next = nextDueBefore(limit);
    while (next != null) {
      next.check().run();
      checks++;
      next = nextDueBefore(limit);
    }
    return checks;
  }

  private Scheduled nextDueBefore(Duration limit) {
    Scheduled due =
        pendingChecks.stream()
            .filter(scheduled -> scheduled.delay().compareTo(limit) < 0)
            .findFirst()
            .orElse(null);
    pendingChecks.remove(due);
    return due;
  }

  private int runChecks() {
    return runChecksBefore(reader, InheritedFieldPropagationCheck.DEADLINE.plusDays(1));
  }
}
