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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.UnitOfWork;

class LockPlanTest {
  private static final UUID TABLE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
  private static final UUID TERM = UUID.fromString("00000000-0000-0000-0000-00000000000b");
  private static final UUID OTHER_TERM = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID FIRST = UUID.fromString("00000000-0000-0000-0000-000000000011");
  private static final UUID SECOND = UUID.fromString("00000000-0000-0000-0000-000000000012");

  private final RecordingRows rows = new RecordingRows();
  private final UnitOfWork unit = RecordingRows.unitHolding();

  @Test
  void locksSubjectsGroupedByTypeInTypeOrderThenTheTasksInOneStatement() {
    new LockPlan(
            List.of(
                reference(Entity.TABLE, TABLE),
                reference(Entity.GLOSSARY_TERM, TERM),
                reference(Entity.GLOSSARY_TERM, OTHER_TERM)),
            List.of(SECOND, FIRST))
        .take(unit, rows);

    assertEquals(
        List.of(
            "lock glossaryTerm [%s, %s]".formatted(OTHER_TERM, TERM),
            "lock table [%s]".formatted(TABLE),
            "lock task [%s, %s]".formatted(FIRST, SECOND)),
        rows.statements);
  }

  @Test
  void aRefusedLockFailsTheUnitEvenWhereTheCallerCatchesIt() {
    rows.refusal =
        new RuntimeException(
            "lock refused",
            new SQLException(
                "Lock wait timeout exceeded; try restarting transaction", "40001", 1205));

    RuntimeException thrown =
        assertThrows(
            RuntimeException.class, () -> new LockPlan(List.of(), List.of(FIRST)).take(unit, rows));

    assertSame(rows.refusal, thrown);
    verify(unit).markRollbackOnly(rows.refusal);
  }

  @Test
  void noTasksLockNothing() {
    new LockPlan(List.of(), List.of()).take(unit, rows);

    assertTrue(rows.statements.isEmpty());
  }

  @Test
  void aSubjectTheUnitHoldsIsNotLockedAgain() {
    new LockPlan(List.of(reference(Entity.GLOSSARY_TERM, TERM)), List.of(FIRST)).take(unit, rows);
    new LockPlan(List.of(reference(Entity.GLOSSARY_TERM, TERM)), List.of(SECOND)).take(unit, rows);

    assertEquals(
        List.of(
            "lock glossaryTerm [%s]".formatted(TERM),
            "lock task [%s]".formatted(FIRST),
            "lock task [%s]".formatted(SECOND)),
        rows.statements);
  }

  @Test
  void aNewSubjectAfterATaskRowIsRefusedBeforeItWaits() {
    new LockPlan(List.of(), List.of(FIRST)).take(unit, rows);
    LockPlan outOfOrder = new LockPlan(List.of(reference(Entity.GLOSSARY_TERM, TERM)), List.of());

    assertThrows(IllegalStateException.class, () -> outOfOrder.take(unit, rows));
    assertEquals(List.of("lock task [%s]".formatted(FIRST)), rows.statements);
  }

  @Test
  void aDeleteLocksTheGuardRowsThatExistOnceInIdOrderAndHoldsOnlyThose() {
    rows.existingSubjects.add(TERM.toString());

    LockPlan.takeExisting(unit, rows, Entity.GLOSSARY_TERM, List.of(TERM, OTHER_TERM, TERM));
    LockPlan.takeExisting(unit, rows, Entity.GLOSSARY_TERM, List.of(TERM));

    assertEquals(List.of("lock existing [%s, %s]".formatted(OTHER_TERM, TERM)), rows.statements);
    assertTrue(unit.holds("glossaryTerm:" + TERM));
    assertFalse(unit.holds("glossaryTerm:" + OTHER_TERM));
  }

  @Test
  void aDeleteAfterATaskRowStillLocksItsGuardRows() {
    rows.existingSubjects.add(TERM.toString());
    new LockPlan(List.of(), List.of(FIRST)).take(unit, rows);

    LockPlan.takeExisting(unit, rows, Entity.GLOSSARY_TERM, List.of(TERM));

    assertEquals(
        List.of("lock task [%s]".formatted(FIRST), "lock existing [%s]".formatted(TERM)),
        rows.statements);
  }

  private static EntityReference reference(String type, UUID id) {
    return new EntityReference().withType(type).withId(id);
  }
}
