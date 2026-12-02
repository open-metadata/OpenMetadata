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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The decision of the reconcile that keeps the tests of shape checks in step with the active
 * release and the table bindings (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
 * It is a function from what the compile says, what test cases exist and what suggestion tasks
 * exist to the list of writes that bring them in line. It reads and writes nothing, so a second
 * run over the state that the first one wrote is an empty list.
 */
final class OntologyCheckReconciliation {
  /** What closes an open task whose check no longer appears. */
  static final String NO_LONGER_CHECKED = "The shape no longer asks for this check";

  /** What closes an open task whose check already has a test. */
  static final String ALREADY_TESTED = "A test of this check exists";

  /** What closes a second open task of one check. */
  static final String ANOTHER_OPEN = "Another open suggestion proposes this check";

  private OntologyCheckReconciliation() {}

  /** One table binding a check was built from. */
  record Binding(UUID conceptId, UUID assetId, long revision) {}

  /** One check the compile of a class produced. */
  record Wanted(String identity, String digest, List<Binding> readBindings) {}

  /** What the compile of one class answered. */
  sealed interface Compiled permits Checks, Refused {}

  /** The compile answered with these checks, none included. */
  record Checks(List<Wanted> checks) implements Compiled {}

  /** The compile refused, so nothing can be said about the class. */
  record Refused(String reason) implements Compiled {}

  /** A test case that was generated from a check. */
  record Held(
      UUID id,
      UUID classId,
      String identity,
      String digest,
      List<Binding> readBindings,
      boolean deleted) {}

  /** Where a suggestion task of a check stands. */
  enum TaskState {
    OPEN,
    REJECTED,
    OTHER
  }

  /** A suggestion task that proposes a check. */
  record Proposed(
      UUID id,
      UUID classId,
      String identity,
      String digest,
      List<Binding> readBindings,
      TaskState state) {}

  /** One write the reconcile makes. */
  sealed interface Write permits UpdateTest, DeleteTest, ReplaceTask, CancelTask, CreateTask {}

  record UpdateTest(UUID testId, UUID classId, String identity) implements Write {}

  record DeleteTest(UUID testId) implements Write {}

  record ReplaceTask(UUID taskId, UUID classId, String identity) implements Write {}

  record CancelTask(UUID taskId, String reason) implements Write {}

  record CreateTask(UUID classId, String identity) implements Write {}

  /**
   * The writes that bring the tests and the tasks of each class in line with its checks. A class
   * whose compile was refused is left as it is, and so are the tests and tasks of a class that is
   * not named.
   */
  static List<Write> decide(
      final Map<UUID, Compiled> classes, final List<Held> tests, final List<Proposed> tasks) {
    final List<Write> writes = new ArrayList<>();
    classes.forEach(
        (classId, compiled) -> {
          if (compiled instanceof Checks checks) {
            writes.addAll(
                decide(classId, checks.checks(), of(tests, classId), ofTasks(tasks, classId)));
          }
        });
    return List.copyOf(writes);
  }

  private static List<Held> of(final List<Held> tests, final UUID classId) {
    return tests.stream().filter(test -> classId.equals(test.classId())).toList();
  }

  private static List<Proposed> ofTasks(final List<Proposed> tasks, final UUID classId) {
    return tasks.stream().filter(task -> classId.equals(task.classId())).toList();
  }

  private static List<Write> decide(
      final UUID classId,
      final List<Wanted> checks,
      final List<Held> tests,
      final List<Proposed> tasks) {
    final List<Write> writes = new ArrayList<>();
    final Set<String> wanted = new HashSet<>();
    final Set<UUID> claimed = new HashSet<>();
    for (final Wanted check : checks) {
      if (wanted.add(check.identity())) {
        writes.addAll(forCheck(classId, check, tests, tasks, claimed));
      }
    }
    tests.stream()
        .filter(test -> !test.deleted() && !wanted.contains(test.identity()))
        .forEach(test -> writes.add(new DeleteTest(test.id())));
    tasks.stream()
        .filter(task -> task.state() == TaskState.OPEN && !claimed.contains(task.id()))
        .forEach(task -> writes.add(new CancelTask(task.id(), reasonFor(task, wanted, tests))));
    return writes;
  }

  private static String reasonFor(
      final Proposed task, final Set<String> wanted, final List<Held> tests) {
    if (!wanted.contains(task.identity())) {
      return NO_LONGER_CHECKED;
    }
    final boolean tested =
        tests.stream().anyMatch(test -> !test.deleted() && test.identity().equals(task.identity()));
    return tested ? ALREADY_TESTED : ANOTHER_OPEN;
  }

  private static List<Write> forCheck(
      final UUID classId,
      final Wanted check,
      final List<Held> tests,
      final List<Proposed> tasks,
      final Set<UUID> claimed) {
    final List<Held> mine =
        tests.stream().filter(test -> test.identity().equals(check.identity())).toList();
    final List<Held> live = mine.stream().filter(test -> !test.deleted()).toList();
    if (!live.isEmpty()) {
      return changed(check, live.getFirst().digest(), live.getFirst().readBindings())
          ? List.of(new UpdateTest(live.getFirst().id(), classId, check.identity()))
          : List.of();
    }
    final List<Proposed> open =
        tasks.stream()
            .filter(task -> task.identity().equals(check.identity()))
            .filter(task -> task.state() == TaskState.OPEN)
            .toList();
    if (!open.isEmpty()) {
      claimed.add(open.getFirst().id());
      return changed(check, open.getFirst().digest(), open.getFirst().readBindings())
          ? List.of(new ReplaceTask(open.getFirst().id(), classId, check.identity()))
          : List.of();
    }
    return alreadyAnswered(check, mine, tasks)
        ? List.of()
        : List.of(new CreateTask(classId, check.identity()));
  }

  /** A person rejected this content, or deleted the test generated from it. */
  private static boolean alreadyAnswered(
      final Wanted check, final List<Held> mine, final List<Proposed> tasks) {
    return mine.stream().anyMatch(test -> test.deleted() && test.digest().equals(check.digest()))
        || tasks.stream()
            .anyMatch(
                task ->
                    task.identity().equals(check.identity())
                        && task.state() == TaskState.REJECTED
                        && task.digest().equals(check.digest()));
  }

  private static boolean changed(
      final Wanted check, final String digest, final List<Binding> bindings) {
    return !check.digest().equals(digest) || !sameBindings(check.readBindings(), bindings);
  }

  private static boolean sameBindings(final List<Binding> left, final List<Binding> right) {
    return new HashSet<>(left).equals(new HashSet<>(right));
  }

  /** Keeps the order the classes were named in. */
  static Map<UUID, Compiled> ordered() {
    return new LinkedHashMap<>();
  }
}
