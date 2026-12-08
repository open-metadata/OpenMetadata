package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseResultRepository.OperationType;

class TestCaseResultRepositoryTest {

  private static final String FQN = "svc.db.schema.table.row_count";

  private static TestCaseResult result(long timestamp) {
    return new TestCaseResult().withTimestamp(timestamp).withTestCaseStatus(TestCaseStatus.Success);
  }

  @Test
  void aResultIsCurrentWhenNothingNewerIsStored() {
    assertTrue(TestCaseResultRepository.isCurrentResult(result(10), null));
    assertTrue(TestCaseResultRepository.isCurrentResult(result(10), result(5)));
    assertTrue(TestCaseResultRepository.isCurrentResult(result(10), result(10)));
  }

  @Test
  void anOlderResultIsNotCurrent() {
    assertFalse(TestCaseResultRepository.isCurrentResult(result(5), result(10)));
  }

  @Test
  void theTestCaseIsSnapshottedBeforeItsNewestResultIsRead() {
    // A newer result stored after the snapshot must make the optimistic update conflict. Reading
    // the
    // newest result first would let an older write pass the version check and overwrite it.
    List<String> calls = new ArrayList<>();
    TestCaseResultRepository repository =
        mock(TestCaseResultRepository.class, Mockito.CALLS_REAL_METHODS);
    doAnswer(
            invocation -> {
              calls.add("newest result");
              return result(20);
            })
        .when(repository)
        .getLatestRecord(FQN);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityByName(eq(Entity.TEST_CASE), eq(FQN), anyString(), any()))
          .thenAnswer(
              invocation -> {
                calls.add("test case");
                return new TestCase();
              });

      repository.syncTestCaseStatus(result(10).withTestCaseFQN(FQN), OperationType.CREATE, true);
    }

    assertEquals(List.of("test case", "newest result"), calls);
  }

  @Test
  void syncingTheStatusOnlyComparesTheFieldsItChanges() throws ReflectiveOperationException {
    // Comparing every field would validate the test case's inherited tags again, which can reject
    // the result with a mutually exclusive tags error.
    TestCaseResultRepository repository =
        mock(TestCaseResultRepository.class, Mockito.CALLS_REAL_METHODS);
    TestCaseRepository testCaseRepository = mock(TestCaseRepository.class);
    Field field = TestCaseResultRepository.class.getDeclaredField("testCaseRepository");
    field.setAccessible(true);
    field.set(repository, testCaseRepository);
    @SuppressWarnings("unchecked")
    EntityRepository<TestCase>.EntityUpdater updater = mock(EntityRepository.EntityUpdater.class);
    when(testCaseRepository.getUpdater(
            any(), any(), eq(EntityRepository.Operation.PATCH), isNull(), eq(false)))
        .thenReturn(updater);
    doReturn(result(10)).when(repository).getLatestRecord(FQN);

    try (MockedStatic<Entity> entity = Mockito.mockStatic(Entity.class)) {
      entity
          .when(() -> Entity.getEntityByName(eq(Entity.TEST_CASE), eq(FQN), anyString(), any()))
          .thenReturn(new TestCase());

      repository.syncTestCaseStatus(result(10).withTestCaseFQN(FQN), OperationType.CREATE, false);
    }

    InOrder order = inOrder(updater);
    order.verify(updater).setPatchedFields(Set.of("testCaseResult", "testCaseStatus"));
    order.verify(updater).update();
  }
}
