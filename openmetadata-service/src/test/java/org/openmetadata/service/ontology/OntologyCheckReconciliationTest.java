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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.ontology.OntologyCheckReconciler.Outcome;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Binding;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.CancelTask;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Checks;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Compiled;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.CreateTask;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.DeleteTest;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Held;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Proposed;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Refused;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.ReplaceTask;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.RestoreTest;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.TaskState;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.TestState;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.UpdateTest;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Wanted;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Write;

class OntologyCheckReconciliationTest {
  private static final UUID CLASS = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
  private static final UUID OTHER_CLASS = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
  private static final UUID ASSET = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  private static final UUID ID_1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID ID_2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final UUID ID_3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
  private static final UUID ID_4 = UUID.fromString("00000000-0000-0000-0000-000000000004");
  private static final List<Binding> REV_3 = List.of(new Binding(CLASS, ASSET, 3));
  private static final List<Binding> REV_4 = List.of(new Binding(CLASS, ASSET, 4));

  private static Wanted check(final String identity, final String digest, final List<Binding> b) {
    return new Wanted(identity, digest, b);
  }

  private static Held test(
      final UUID id, final String identity, final String digest, final TestState state) {
    return new Held(id, CLASS, "test-" + id, identity, digest, REV_3, state);
  }

  private static Proposed task(
      final UUID id, final String identity, final String digest, final TaskState state) {
    return new Proposed(id, CLASS, identity, digest, REV_3, state, "made-by-" + id);
  }

  /** The task that was approved and created the test with this id, as {@code test} names it. */
  private static Proposed approvedTestOf(final UUID testId) {
    return new Proposed(ID_2, CLASS, "a", "d1", REV_3, TaskState.APPROVED, "test-" + testId);
  }

  private static List<Write> decide(
      final Compiled compiled, final List<Held> tests, final List<Proposed> tasks) {
    final Map<UUID, Compiled> classes = new LinkedHashMap<>();
    classes.put(CLASS, compiled);
    return OntologyCheckReconciliation.decide(classes, tests, tasks);
  }

  @Test
  void aCheckWithNoTestAndNoTaskGetsANewTask() {
    final List<Write> writes =
        decide(new Checks(List.of(check("a", "d1", REV_3))), List.of(), List.of());
    assertEquals(List.of(new CreateTask(CLASS, "a")), writes);
  }

  @Test
  void aTestWhoseDigestChangedIsUpdatedInPlace() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(test(ID_1, "a", "d1", TestState.LIVE)),
            List.of());
    assertEquals(List.of(new UpdateTest(ID_1, CLASS, "a")), writes);
  }

  @Test
  void aTestWhoseReadBindingsChangedIsUpdatedInPlace() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_4))),
            List.of(test(ID_1, "a", "d1", TestState.LIVE)),
            List.of());
    assertEquals(List.of(new UpdateTest(ID_1, CLASS, "a")), writes);
  }

  @Test
  void aTestWithTheSameDigestAndBindingsIsLeftAlone() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(test(ID_1, "a", "d1", TestState.LIVE)),
            List.of());
    assertEquals(List.of(), writes);
  }

  @Test
  void aTestMakesTheOpenTaskOfTheSameCheckWait() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(test(ID_1, "a", "d1", TestState.LIVE)),
            List.of(task(ID_2, "a", "d1", TaskState.OPEN)));
    assertEquals(
        List.of(
            new UpdateTest(ID_1, CLASS, "a"), new CancelTask(ID_2, "A test of this check exists")),
        writes);
  }

  @Test
  void anOpenTaskWhoseContentChangedGetsItsValueReplaced() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(),
            List.of(task(ID_2, "a", "d1", TaskState.OPEN)));
    assertEquals(List.of(new ReplaceTask(ID_2, CLASS, "a")), writes);
  }

  @Test
  void anOpenTaskWithTheSameContentIsLeftAlone() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(),
            List.of(task(ID_2, "a", "d1", TaskState.OPEN)));
    assertEquals(List.of(), writes);
  }

  @Test
  void aRejectedTaskOfTheSameContentProposesNothing() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(),
            List.of(task(ID_2, "a", "d1", TaskState.REJECTED)));
    assertEquals(List.of(), writes);
  }

  @Test
  void aRejectedTaskOfOtherContentIsProposedAgain() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(),
            List.of(task(ID_2, "a", "d1", TaskState.REJECTED)));
    assertEquals(List.of(new CreateTask(CLASS, "a")), writes);
  }

  @Test
  void aTestAPersonDeletedWithTheSameDigestProposesNothing() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(test(ID_1, "a", "d1", TestState.DELETED_BY_PERSON)),
            List.of());
    assertEquals(List.of(), writes);
  }

  @Test
  void aTestAPersonDeletedWithOtherContentIsProposedAgain() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(test(ID_1, "a", "d1", TestState.DELETED_BY_PERSON)),
            List.of());
    assertEquals(List.of(new CreateTask(CLASS, "a")), writes);
  }

  @Test
  void aTestWhoseCheckNoLongerAppearsIsDeletedAndItsOpenTaskCancelled() {
    final List<Write> writes =
        decide(
            new Checks(List.of()),
            List.of(test(ID_1, "a", "d1", TestState.LIVE)),
            List.of(task(ID_2, "b", "d1", TaskState.OPEN)));
    assertEquals(
        List.of(
            new DeleteTest(ID_1),
            new CancelTask(ID_2, OntologyCheckReconciliation.NO_LONGER_CHECKED)),
        writes);
  }

  @Test
  void aTestAlreadyDeletedOrATaskAlreadyClosedWhoseCheckVanishedIsNotTouched() {
    final List<Write> writes =
        decide(
            new Checks(List.of()),
            List.of(test(ID_1, "a", "d1", TestState.DELETED_BY_PERSON)),
            List.of(
                task(ID_2, "b", "d1", TaskState.REJECTED),
                task(UUID.randomUUID(), "c", "d1", TaskState.OTHER)));
    assertEquals(List.of(), writes);
  }

  @Test
  void aRefusedCompileChangesNothingForItsClassAndStillReconcilesAnother() {
    final Map<UUID, Compiled> classes = new LinkedHashMap<>();
    classes.put(CLASS, new Refused("Binding property inheritance exceeds the 10000 axiom limit"));
    classes.put(OTHER_CLASS, new Checks(List.of()));
    final Held kept = test(ID_1, "a", "d1", TestState.LIVE);
    final Held goes = new Held(ID_2, OTHER_CLASS, "t-z", "z", "d1", REV_3, TestState.LIVE);
    final Proposed openTask = task(UUID.randomUUID(), "b", "d1", TaskState.OPEN);
    final List<Write> writes =
        OntologyCheckReconciliation.decide(classes, List.of(kept, goes), List.of(openTask));
    assertEquals(List.of(new DeleteTest(ID_2)), writes);
  }

  @Test
  void anEmptyRunWritesNothing() {
    assertEquals(List.of(), OntologyCheckReconciliation.decide(Map.of(), List.of(), List.of()));
    assertEquals(List.of(), decide(new Checks(List.of()), List.of(), List.of()));
  }

  @Test
  void aSecondRunOverTheStateTheFirstRunWroteWritesNothing() {
    final Wanted created = check("a", "d2", REV_4);
    final Wanted replaced = check("b", "d2", REV_4);
    final Wanted fresh = check("c", "d1", REV_3);
    final List<Held> tests = List.of(test(ID_1, "a", "d1", TestState.LIVE));
    final List<Proposed> tasks = List.of(task(ID_2, "b", "d1", TaskState.OPEN));
    final List<Write> first = decide(new Checks(List.of(created, replaced, fresh)), tests, tasks);
    assertEquals(
        List.of(
            new UpdateTest(ID_1, CLASS, "a"),
            new ReplaceTask(ID_2, CLASS, "b"),
            new CreateTask(CLASS, "c")),
        first);
    final List<Held> testsAfter =
        List.of(new Held(ID_1, CLASS, "test-" + ID_1, "a", "d2", REV_4, TestState.LIVE));
    final List<Proposed> tasksAfter =
        List.of(
            new Proposed(ID_2, CLASS, "b", "d2", REV_4, TaskState.OPEN, "made-by-" + ID_2),
            new Proposed(UUID.randomUUID(), CLASS, "c", "d1", REV_3, TaskState.OPEN, "made-by-c"));
    assertEquals(
        List.of(), decide(new Checks(List.of(created, replaced, fresh)), testsAfter, tasksAfter));
  }

  @Test
  void twoOpenTasksOfOneCheckKeepOneAndCancelTheOther() {
    final UUID duplicate = UUID.fromString("00000000-0000-0000-0000-000000000003");
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(),
            List.of(
                task(ID_2, "a", "d1", TaskState.OPEN), task(duplicate, "a", "d1", TaskState.OPEN)));
    assertEquals(
        List.of(new CancelTask(duplicate, "Another open suggestion proposes this check")), writes);
  }

  @Test
  void theTestsOfAClassThatIsNotNamedAreNotTouched() {
    final Held elsewhere = new Held(ID_1, OTHER_CLASS, "t-z", "z", "d1", REV_3, TestState.LIVE);
    assertEquals(
        List.of(),
        OntologyCheckReconciliation.decide(
            Map.of(CLASS, new Checks(List.of())), List.of(elsewhere), List.of()));
  }

  @Test
  void aTestTheReconcileDeletedComesBackWhenItsCheckIsWantedAgain() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(test(ID_1, "a", "d1", TestState.DELETED_BY_RECONCILE)),
            List.of(approvedTestOf(ID_1)));
    assertEquals(List.of(new RestoreTest(ID_1)), writes);
  }

  @Test
  void aRestoreIsReportedAsARestoreAndNotAsAnUpdate() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(test(ID_1, "a", "d1", TestState.DELETED_BY_RECONCILE)),
            List.of(approvedTestOf(ID_1)));

    assertEquals(new Outcome(0, 0, 0, 0, 1, 0, 0), Outcome.tally(writes, 0));
  }

  @Test
  void aRestoreThatAlsoChangedTheContentIsReportedAsARestoreAndAnUpdate() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_4))),
            List.of(test(ID_1, "a", "d1", TestState.DELETED_BY_RECONCILE)),
            List.of(approvedTestOf(ID_1)));

    assertEquals(new Outcome(0, 0, 0, 1, 1, 0, 0), Outcome.tally(writes, 0));
  }

  @Test
  void everyKindOfWriteIsCountedOnceAndTheRefusedCountIsKept() {
    final List<Write> writes =
        List.of(
            new CreateTask(CLASS, "a"),
            new ReplaceTask(ID_2, CLASS, "b"),
            new CancelTask(ID_3, "gone"),
            new UpdateTest(ID_1, CLASS, "c"),
            new RestoreTest(ID_4),
            new DeleteTest(ID_1));

    final Outcome outcome = Outcome.tally(writes, 2);

    assertEquals(new Outcome(1, 1, 1, 1, 1, 1, 2), outcome);
    assertEquals(6, outcome.writes());
  }

  @Test
  void aTestTheReconcileDeletedComesBackUpdatedWhenItsContentChanged() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_4))),
            List.of(test(ID_1, "a", "d1", TestState.DELETED_BY_RECONCILE)),
            List.of(approvedTestOf(ID_1)));
    assertEquals(List.of(new RestoreTest(ID_1), new UpdateTest(ID_1, CLASS, "a")), writes);
  }

  @Test
  void aTestTheReconcileDeletedStaysDeletedWhenAPersonDeletedAnotherOfTheSameContent() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(
                test(ID_1, "a", "d1", TestState.DELETED_BY_RECONCILE),
                test(ID_2, "a", "d1", TestState.DELETED_BY_PERSON)),
            List.of());
    assertEquals(List.of(), writes);
  }

  @Test
  void aTestTheReconcileDeletedGivesWayToANewTaskWhenAPersonDeletedAnotherOfOtherContent() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(
                test(ID_1, "a", "d1", TestState.DELETED_BY_RECONCILE),
                test(ID_2, "a", "d1", TestState.DELETED_BY_PERSON)),
            List.of());
    assertEquals(List.of(new CreateTask(CLASS, "a")), writes);
  }

  @Test
  void ofSeveralTestsTheReconcileDeletedTheOneWithTheLowestIdComesBack() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(
                test(ID_3, "a", "d1", TestState.DELETED_BY_RECONCILE),
                test(ID_1, "a", "d1", TestState.DELETED_BY_RECONCILE),
                test(ID_2, "a", "d1", TestState.DELETED_BY_RECONCILE)),
            List.of());
    assertEquals(List.of(new RestoreTest(ID_1)), writes);
  }

  @Test
  void anApprovedTaskWhoseTestWasHardDeletedProposesNothingForTheSameDigest() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(),
            List.of(task(ID_2, "a", "d1", TaskState.APPROVED)));
    assertEquals(List.of(), writes);
  }

  @Test
  void anApprovedTaskWhoseTestWasHardDeletedIsProposedAgainForOtherContent() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(),
            List.of(task(ID_2, "a", "d1", TaskState.APPROVED)));
    assertEquals(List.of(new CreateTask(CLASS, "a")), writes);
  }

  @Test
  void anApprovedTaskWhoseTestStillHasARowIsNotAHardDelete() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(test(ID_1, "a", "d1", TestState.DELETED_BY_RECONCILE)),
            List.of(approvedTestOf(ID_1)));
    assertEquals(List.of(new RestoreTest(ID_1), new UpdateTest(ID_1, CLASS, "a")), writes);
  }

  @Test
  void threeLiveTestsOfOneCheckKeepTheLowestIdAndDeleteTheOthersInIdOrder() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d2", REV_3))),
            List.of(
                test(ID_3, "a", "d1", TestState.LIVE),
                test(ID_1, "a", "d1", TestState.LIVE),
                test(ID_2, "a", "d1", TestState.LIVE)),
            List.of());
    assertEquals(
        List.of(new UpdateTest(ID_1, CLASS, "a"), new DeleteTest(ID_2), new DeleteTest(ID_3)),
        writes);
  }

  @Test
  void twoLiveTestsOfOneCheckThatAreCurrentLoseOnlyTheHigherId() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(test(ID_4, "a", "d1", TestState.LIVE), test(ID_2, "a", "d1", TestState.LIVE)),
            List.of());
    assertEquals(List.of(new DeleteTest(ID_4)), writes);
  }

  @Test
  void aSecondRunAfterTheDuplicatesWereDeletedWritesNothing() {
    final List<Write> writes =
        decide(
            new Checks(List.of(check("a", "d1", REV_3))),
            List.of(
                test(ID_1, "a", "d1", TestState.LIVE),
                test(ID_2, "a", "d1", TestState.DELETED_BY_RECONCILE)),
            List.of());
    assertEquals(List.of(), writes);
  }
}
