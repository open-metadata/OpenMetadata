package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.events.consumer.runtime.store.ConsumerStoreDao;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * What a store test relies on: a copy holds none of the server's rows, numbers its rows from its
 * own sequence, holds only the tables it copied, and is gone once closed.
 */
@Execution(ExecutionMode.CONCURRENT)
class ScratchSchemaIT {
  private static final String EVENT =
      "{\"eventType\":\"entityUpdated\",\"entityType\":\"table\",\"userName\":\"alice\","
          + "\"timestamp\":1}";

  @AutoClose private final ScratchSchema copy = ScratchSchema.cloning("change_event");

  @Test
  void aCopyHoldsNoneOfTheServersRows() {
    assertEquals(
        0L,
        copy.jdbi().withExtension(ConsumerStoreDao.class, ConsumerStoreDao::newestOffset),
        "the newest offset of an empty copy");
  }

  @Test
  void aCopyNumbersItsRowsFromItsOwnSequence() {
    insertEvent(copy.jdbi());
    assertEquals(
        1L,
        copy.jdbi().withExtension(ConsumerStoreDao.class, ConsumerStoreDao::newestOffset),
        "the offset of the copy's first event");
  }

  @Test
  void aTableThatWasNotCopiedIsNotThere() {
    assertThrows(
        UnableToExecuteStatementException.class,
        () ->
            copy.jdbi()
                .withHandle(
                    handle ->
                        handle
                            .createQuery("SELECT COUNT(*) FROM consumer_claim")
                            .mapTo(Long.class)
                            .one()));
  }

  @Test
  void aClosedCopyIsGone() {
    ScratchSchema closed = ScratchSchema.cloning("consumer_claim");
    closed.close();
    assertEquals(List.of(), schemasNamed(closed.name()), "schemas left by the closed copy");
  }

  private static void insertEvent(Jdbi jdbi) {
    String sql =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL
            ? "INSERT INTO change_event (json) VALUES (:json)"
            : "INSERT INTO change_event (json) VALUES (CAST(:json AS jsonb))";
    jdbi.useHandle(handle -> handle.createUpdate(sql).bind("json", EVENT).execute());
  }

  private static List<String> schemasNamed(String name) {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT schema_name FROM information_schema.schemata"
                            + " WHERE schema_name = :name")
                    .bind("name", name)
                    .mapTo(String.class)
                    .list());
  }
}
